package com.kaivoflow.core.engine.reliability

import com.kaivoflow.core.engine.ExecutionMode
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.FlowSettings
import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.RunTrigger
import com.kaivoflow.core.model.StepRun
import com.kaivoflow.core.model.StepRunStatus
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RunHealthTest {
    private val now = 10_000_000_000L
    private fun run(flow: String, status: RunStatus, agoMs: Long, error: String? = null) =
        RunRecord(id = "r$agoMs$flow", flowId = flow, flowName = flow, status = status, startedAt = now - agoMs,
            finishedAt = now - agoMs + 100, error = error)

    @Test fun `states follow the documented rules`() {
        val flows = listOf(
            RunHealthFlow("ok", "Ok", active = true),
            RunHealthFlow("bad", "Bad", active = true),
            RunHealthFlow("shaky", "Shaky", active = true),
            RunHealthFlow("new", "New", active = true),
            RunHealthFlow("off", "Off", active = false),
        )
        val runs = listOf(
            run("ok", RunStatus.Succeeded, 1_000), run("ok", RunStatus.Succeeded, 2_000),
            run("bad", RunStatus.Failed, 1_000, "boom"), run("bad", RunStatus.Failed, 2_000), run("bad", RunStatus.Failed, 3_000),
            run("shaky", RunStatus.Failed, 1_000), run("shaky", RunStatus.Succeeded, 2_000), run("shaky", RunStatus.Succeeded, 3_000),
            run("ok", RunStatus.Running, 10), run("ok", RunStatus.Canceled, 20),
        )
        val report = RunHealth.report(flows, runs, now)
        val state = report.rows.associate { it.flowId to it.state }
        assertEquals(RunHealthState.Healthy, state["ok"])
        assertEquals(RunHealthState.Failing, state["bad"])
        assertEquals(RunHealthState.Degraded, state["shaky"])
        assertEquals(RunHealthState.Idle, state["new"])
        assertEquals(RunHealthState.Paused, state["off"])
        assertEquals("bad", report.rows.first().flowId)
        val bad = report.rows.first()
        assertEquals(3, bad.failureStreak)
        assertEquals("boom", bad.lastError)
        // 8 finished runs in 24h, 4 failed: running and canceled are ignored.
        assertEquals(8, report.runs24h)
        assertEquals(4, report.failures24h)
        assertEquals(50, report.score)
        assertEquals(4, report.activeFlows)
    }

    @Test fun `nothing ran means a perfect score`() {
        val report = RunHealth.report(listOf(RunHealthFlow("a", "A", true)), emptyList(), now)
        assertEquals(100, report.score)
        assertNull(report.rows.single().successRate)
    }

    private val failedRecord = RunRecord(
        id = "run1", flowId = "f", flowName = "F", status = RunStatus.Failed, startedAt = 1, finishedAt = 2, trigger = "schedule",
        stepRuns = persistentListOf(StepRun("s1", "HTTP", StepRunStatus.Failed, 1, 2, error = "500")),
    )
    private val flow = Flow(id = "f", name = "F", settings = FlowSettings(errorFlowId = "alerts"))

    @Test fun `a failed automatic run starts the error flow with the failure details`() {
        val plan = ErrorFlowPlan.of(flow, RunTrigger(kind = "schedule"), ExecutionMode.Production, failedRecord)
        assertNotNull(plan)
        assertEquals("alerts", plan!!.errorFlowId)
        assertEquals("error", plan.trigger.kind)
        val item = plan.trigger.items.single().json
        assertEquals("500", item["error"])
        assertEquals("HTTP", item["failedStep"])
        assertEquals("run1", item["runId"])
    }

    @Test fun `manual runs, successes, self references and error runs never start it`() {
        assertNull(ErrorFlowPlan.of(flow, RunTrigger(kind = "manual"), ExecutionMode.Manual, failedRecord))
        assertNull(ErrorFlowPlan.of(flow, RunTrigger(kind = "schedule"), ExecutionMode.Production, failedRecord.copy(status = RunStatus.Succeeded)))
        assertNull(ErrorFlowPlan.of(flow, RunTrigger(kind = "error"), ExecutionMode.Production, failedRecord))
        assertNull(ErrorFlowPlan.of(flow.copy(settings = FlowSettings(errorFlowId = "f")), RunTrigger(kind = "schedule"), ExecutionMode.Production, failedRecord))
        assertNull(ErrorFlowPlan.of(flow.copy(settings = FlowSettings()), RunTrigger(kind = "schedule"), ExecutionMode.Production, failedRecord))
    }

    @Test fun `the error trigger kind selects the When a Flow fails spark`() {
        // Guards the FlowRunner mapping "error" -> "spark.error".
        assertEquals("error", ErrorFlowPlan.TRIGGER_KIND)
    }
}
