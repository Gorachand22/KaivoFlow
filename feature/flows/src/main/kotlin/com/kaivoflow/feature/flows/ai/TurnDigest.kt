package com.kaivoflow.feature.flows.ai

import com.kaivoflow.core.ai.ChatMessage

/**
 * The earlier chat as the model reads it on the next turn.
 *
 * A reply alone says what the assistant said, not what it did. So each finished assistant turn carries a short record of its
 * tool work (which Steps it added, removed or connected, what the checks and tests said) and of the questions it asked. The
 * next turn then builds on the real state of the work instead of guessing, and does not redo or contradict it.
 */
object TurnDigest {
    private const val MAX_STEPS = 14
    private const val MAX_CHARS = 1_200

    fun history(chat: List<AiChatMessage>, maxMessages: Int = 40): List<ChatMessage> =
        chat.takeLast(maxMessages)
            .filter { it.sender == MessageSender.User || it.status == TurnStatus.Completed }
            .map { msg -> if (msg.sender == MessageSender.User) ChatMessage.user(msg.text) else ChatMessage.assistant(assistantText(msg)) }

    fun assistantText(msg: AiChatMessage): String {
        val work = workRecord(msg)
        return if (work == null) msg.text else "${msg.text}\n\n$work"
    }

    /** The tool work of one turn in a few lines, or null when it used no tools and asked nothing. */
    fun workRecord(msg: AiChatMessage): String? {
        val steps = msg.thought?.steps.orEmpty().filter { it.callId != null || it.subAgentId != null }
        val lines = ArrayList<String>()
        steps.takeLast(MAX_STEPS).forEach { s ->
            val label = s.label.trimEnd(' ', '>').trim()
            val result = s.resultJson?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(110).orEmpty()
            val mark = if (s.isSuccess) "" else " (failed)"
            lines += "- $label$mark" + if (result.isNotEmpty()) ": $result" else ""
        }
        if (steps.size > MAX_STEPS) lines.add(0, "- (${steps.size - MAX_STEPS} earlier tool calls left out)")
        msg.questions?.takeIf { it.isNotEmpty() }?.let { qs -> lines += "- Asked the person: " + qs.joinToString(" | ") { it.question } }
        if (msg.flowProposal != null) lines += "- Proposed a draft with ${msg.flowProposal.steps.size} Steps (the person sees an Apply button)."
        if (lines.isEmpty()) return null
        val text = "[What I did in that turn]\n" + lines.joinToString("\n")
        return if (text.length > MAX_CHARS) text.take(MAX_CHARS).trimEnd() + "…" else text
    }
}
