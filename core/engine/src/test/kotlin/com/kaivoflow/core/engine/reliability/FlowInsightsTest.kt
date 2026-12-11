package com.kaivoflow.core.engine.reliability

import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.StepRun
import com.kaivoflow.core.model.StepRunStatus
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class FlowInsightsTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 24L * 60 * 60 * 1000
    private val now = 20_000L * day + 12 * 60 * 60 * 1000 // noon UTC

    private fun run(id: String, status: RunStatus, ago: Long, ms: Long = 200, trigger: String = "schedule", failStep: String? = null) =
        RunRecord(
            id = id, flowId = "f", flowName = "F", status = status, startedAt = now - ago, finishedAt = now - ago + ms, trigger = trigger,
            stepRuns = persistentListOf(
                StepRun("t", "Trigger", StepRunStatus.Succeeded, now - ago, now - ago + 1),
                StepRun(
                    "h", "HTTP", if (failStep != null) StepRunStatus.Failed else StepRunStatus.Succeeded,
                    now - ago, now - ago + ms - 1, error = failStep,
                ),
            ),
        )

    @Test fun `totals, percentiles, days, triggers and steps`() {
        val runs = listOf(
            run("1", RunStatus.Succeeded, 1_000, ms = 100),
            run("2", RunStatus.Failed, 2_000, ms = 300, failStep = "Timeout after 30000 ms"),
            run("3", RunStatus.Failed, 3_000, ms = 300, failStep = "Timeout after 30001 ms"),
            run("4", RunStatus.Succeeded, day + 10, ms = 200, trigger = "manual"),
            run("5", RunStatus.Canceled, 2 * day),
        )
        val r = FlowInsights.analyze(runs, now, days = 7, zone = utc)
        assertEquals(5, r.total)
        assertEquals(2, r.succeeded)
        assertEquals(2, r.failed)
        assertEquals(1, r.canceled)
        assertEquals(0.5, r.successRate!!, 1e-9)
        assertEquals(7, r.days.size)
        assertEquals(1, r.days.last().succeeded)
        assertEquals(2, r.days.last().failed)
        assertEquals(1, r.days[r.days.lastIndex - 2].other)
        assertEquals("schedule" to 4, r.triggers.first())
        // The failing Step comes first, and timeouts that differ only by a number are one cause.
        assertEquals("HTTP", r.steps.first().name)
        assertEquals(2, r.steps.first().failures)
        assertEquals(1, r.errors.size)
        assertEquals(2, r.errors.single().count)
        assertTrue(r.findings.any { it.contains("HTTP") })
        assertTrue(r.findings.any { it.contains("same error happened 2 times") })
    }

    @Test fun `failures in a row are reported and an empty history says so`() {
        val r = FlowInsights.analyze(
            listOf(run("a", RunStatus.Failed, 10, failStep = "x"), run("b", RunStatus.Failed, 20, failStep = "y"), run("c", RunStatus.Succeeded, 30)),
            now, zone = utc,
        )
        assertEquals(2, r.failureStreak)
        assertTrue(r.findings.first().contains("last 2 runs failed"))

        val empty = FlowInsights.analyze(emptyList(), now, zone = utc)
        assertNull(empty.successRate)
        assertTrue(empty.findings.single().startsWith("No runs yet"))
    }

    @Test fun `all good says nothing needs attention`() {
        val r = FlowInsights.analyze(listOf(run("a", RunStatus.Succeeded, 10), run("b", RunStatus.Succeeded, 20)), now, zone = utc)
        assertEquals("Every finished run succeeded. Nothing needs attention.", r.findings.single())
    }
}
