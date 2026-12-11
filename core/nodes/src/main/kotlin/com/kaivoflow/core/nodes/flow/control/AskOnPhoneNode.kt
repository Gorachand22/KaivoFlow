package com.kaivoflow.core.nodes.flow.control

import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.nodes.DeviceGateway
import kotlinx.collections.immutable.persistentListOf

/**
 * Ask me on the phone (human in the loop). Shows a notification with up to three buttons and waits for a tap. Each
 * answer has its own branch, plus one for "no answer in time", so a Flow can wait for a yes before it sends a payment
 * reminder, posts a message or deletes something.
 */
class AskOnPhoneNode(private val devices: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "logic.approval",
        title = "Ask me on the phone",
        category = StepCategory.Logic,
        subtitle = "Wait for your tap: approve, reject or choose",
        iconKey = "check",
        outputs = 4,
        outputLabels = persistentListOf("answer 1", "answer 2", "answer 3", "no answer"),
        params = persistentListOf(
            ParamSpec("title", "Question", ParamType.Text, required = true, default = "Send this?", placeholder = "Send the reminder to {{ \$json.name }}?"),
            ParamSpec("message", "Details", ParamType.Multiline, placeholder = "{{ \$json.message }}"),
            ParamSpec("options", "Buttons (comma separated, up to 3)", ParamType.Text, default = "Approve, Reject",
                hint = "Each button gets its own branch in this order."),
            ParamSpec("timeoutMinutes", "Wait up to (minutes)", ParamType.Number, default = 30,
                hint = "After this, the item goes out of \"no answer\". At most 24 hours."),
            ParamSpec("outputField", "Put the answer in", ParamType.Text, default = "answer", advanced = true),
        ),
        keywords = persistentListOf("approval", "approve", "human in the loop", "confirm", "ask", "dialog", "yes no", "choice", "wait for answer"),
    )

    override val requiresNetwork: Boolean get() = false

    override suspend fun execute(ctx: StepContext): StepResult {
        val outputs = MutableList(4) { mutableListOf<FlowData>() }
        ctx.input.forEachIndexed { index, item ->
            val row = ctx.resolvedFor(index)
            val options = row.string("options", "Approve, Reject").split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3)
            if (options.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "add at least one button")
            val minutes = row.double("timeoutMinutes", 30.0).coerceIn(0.1, 24 * 60.0)
            val answer = devices.askOnPhone(row.string("title", "Send this?"), row.string("message", ""), options, (minutes * 60_000).toLong())
            val at = answer?.let { options.indexOf(it) } ?: -1
            val field = row.string("outputField", "answer")
            outputs[if (at >= 0) at else 3] += item.copy(json = item.json + (field to (answer ?: "no answer")))
        }
        return StepResult(outputs.mapIndexed { i, l -> i to l.toList() }.toMap())
    }
}
