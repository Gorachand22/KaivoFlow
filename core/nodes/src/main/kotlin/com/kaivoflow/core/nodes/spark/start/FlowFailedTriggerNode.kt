package com.kaivoflow.core.nodes.spark.start

import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.nodes.TriggerSpecs
import com.kaivoflow.core.nodes.spark.PassThroughTrigger
import kotlinx.collections.immutable.persistentListOf

/**
 * The start of an error Flow (n8n's "Error Trigger"). Another Flow names this Flow as its error Flow; when one of its
 * automatic Runs fails, this Flow runs with one item describing the failure:
 * `flowId`, `flowName`, `runId`, `error`, `failedStep`, `failedStepId`, `trigger`, `startedAt`, `finishedAt`.
 */
class FlowFailedTriggerNode : PassThroughTrigger() {
    override val spec = NodeSpec(
        id = TriggerSpecs.FLOW_FAILED,
        title = "When a Flow fails",
        category = StepCategory.Trigger,
        subtitle = "Starts when a Flow that uses this as its error Flow fails",
        iconKey = "error",
        kind = NodeKind.Trigger,
        canStartFlow = true,
        keywords = persistentListOf("error trigger", "error workflow", "on failure", "alert", "failed run", "monitor"),
    )
}
