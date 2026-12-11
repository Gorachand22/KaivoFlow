package com.kaivoflow.core.nodes.spark.start

import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.nodes.TriggerSpecs
import com.kaivoflow.core.nodes.spark.PassThroughTrigger
import kotlinx.collections.immutable.persistentListOf

/**
 * The start of a sub-workflow (n8n's "When Executed by Another Workflow"): it receives the items the calling Flow's "Run
 * another Flow" Step sends, and what this Flow's last Step returns goes back to the caller.
 */
class CalledByFlowTriggerNode : PassThroughTrigger() {
    override val spec = NodeSpec(
        id = TriggerSpecs.CALLED_BY_FLOW,
        title = "When called by another Flow",
        category = StepCategory.Trigger,
        subtitle = "Starts when a \"Run another Flow\" Step calls it",
        iconKey = "flow",
        kind = NodeKind.Trigger,
        canStartFlow = true,
        params = persistentListOf(
            ParamSpec("expectedFields", "Fields it expects", ParamType.Text,
                hint = "Optional, comma separated, e.g. message, chatId. Shown to the calling Flow and to Ask AI."),
        ),
        keywords = persistentListOf("subflow", "sub-workflow", "called", "execute workflow trigger", "child flow", "reusable"),
    )
}
