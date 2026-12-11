package com.kaivoflow.core.engine.reliability

import com.kaivoflow.core.engine.ExecutionMode
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.RunTrigger
import com.kaivoflow.core.model.StepRunStatus
import kotlinx.collections.immutable.persistentListOf

/**
 * Decides whether a finished Run starts its Flow's error Flow (n8n's error workflow), and with which item.
 *
 * Only automatic (production) Runs that failed qualify. A manual or test Run never does, because the person is already
 * watching it. A Run that was itself started by an error Flow never starts another one, so a broken error Flow cannot loop.
 */
data class ErrorFlowPlan(val errorFlowId: String, val trigger: RunTrigger) {
    companion object {
        const val TRIGGER_KIND = "error"

        fun of(flow: Flow, trigger: RunTrigger, mode: ExecutionMode, record: RunRecord): ErrorFlowPlan? {
            val target = flow.settings.errorFlowId?.takeIf { it.isNotBlank() } ?: return null
            if (target == flow.id) return null
            if (mode != ExecutionMode.Production) return null
            if (record.status != RunStatus.Failed) return null
            val kind = trigger.kind.lowercase()
            if (kind == TRIGGER_KIND || kind == "manual" || kind == "test") return null
            val failed = record.stepRuns.lastOrNull { it.status == StepRunStatus.Failed }
            val item = FlowData(
                mapOf(
                    "flowId" to flow.id,
                    "flowName" to flow.name,
                    "runId" to record.id,
                    "error" to (failed?.error ?: record.error ?: "The Run failed."),
                    "failedStep" to failed?.stepName,
                    "failedStepId" to failed?.stepId,
                    "trigger" to record.trigger,
                    "startedAt" to record.startedAt,
                    "finishedAt" to record.finishedAt,
                ),
            )
            return ErrorFlowPlan(target, RunTrigger(kind = TRIGGER_KIND, items = persistentListOf(item)))
        }
    }
}
