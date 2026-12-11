package com.kaivoflow.core.ai

/**
 * Keeps a long chat inside the model's context without losing what was decided.
 *
 * The newest [keepRecent] messages stay word for word. Everything older becomes one note at the start: every request the
 * person made (their goal and each change they asked for), and what the assistant did about it, including the short record
 * of the work it did with tools. Requests are kept before answers when space runs out, because a forgotten request is a
 * wrong Flow, while a forgotten sentence of explanation costs nothing. A note from an earlier compaction is carried forward.
 */
object ConversationCompactor {
    const val HEADER = "## Earlier in this conversation (shortened)"

    fun compact(
        messages: List<ChatMessage>,
        keepRecent: Int = 8,
        maxSummaryChars: Int = 4_000,
    ): List<ChatMessage> {
        val nonTool = messages.filter { it.role != Role.Tool }
        if (nonTool.size <= keepRecent + 2) return nonTool

        val older = nonTool.dropLast(keepRecent)
        var recent = nonTool.takeLast(keepRecent)
        // The kept part must start with the person, so the window reads as a conversation.
        while (recent.isNotEmpty() && recent.first().role != Role.User) recent = recent.drop(1)

        val carried = older.firstOrNull { isSummary(it.text) }?.text
            ?.lines()?.drop(1)?.filter { it.isNotBlank() }.orEmpty()
        val requests = ArrayList<String>()
        val answers = ArrayList<String>()
        older.filterNot { isSummary(it.text) }.forEach { m ->
            val t = m.text.trim()
            if (t.isEmpty()) return@forEach
            if (m.role == Role.User) requests += "- Person asked: " + oneLine(t, 400)
            else answers += "- Assistant: " + oneLine(t, 300)
        }

        val body = StringBuilder()
        fun add(line: String): Boolean {
            if (body.length + line.length + 1 > maxSummaryChars - HEADER.length - 2) return false
            body.append(line).append('\n')
            return true
        }
        carried.forEach { add(it) }
        requests.forEach { add(it) }
        // Answers fill the space that is left, newest first, so the latest state of the work survives.
        val roomForAnswers = answers.asReversed().takeWhile { add(it) }
        if (roomForAnswers.size < answers.size) add("- (older assistant replies left out)")

        val note = ChatMessage.user("$HEADER\n${body.toString().trimEnd()}")
        return listOf(note) + recent
    }

    fun isSummary(text: String): Boolean =
        text.startsWith(HEADER) || text.contains("Previous Conversation Summary") || text.startsWith("[Conversation Summary")

    private fun oneLine(t: String, max: Int): String {
        val flat = t.replace(Regex("```[\\s\\S]*?```"), "[diagram]").replace(Regex("\\s+"), " ").trim()
        return if (flat.length > max) flat.take(max).trimEnd() + "…" else flat
    }
}
