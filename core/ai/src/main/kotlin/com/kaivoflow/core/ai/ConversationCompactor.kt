package com.kaivoflow.core.ai

/**
 * Multi-turn conversation compaction engine adapted from the reference industry architecture.
 *
 * Prevents context exhaustion while preserving crucial requirements, decisions, and workflow states
 * across long sessions. Older turns are consolidated into a structured architectural summary rather
 * than discarded, capturing:
 * 1. Overall Summary
 * 2. Key Decisions & Tool Actions
 * 3. Current Workflow State
 * 4. Next Steps
 */
object ConversationCompactor {

    data class CompactedSession(
        val summary: String,
        val keyDecisions: List<String>,
        val currentState: String,
        val nextSteps: String,
    )

    /**
     * Compacts [messages] if the total exceeds [keepRecent] + 2.
     * Keeps the most recent [keepRecent] messages intact, and generates a structured
     * summary of older turns placed as a synthetic context message at index 0.
     */
    fun compact(
        messages: List<ChatMessage>,
        keepRecent: Int = 8,
        maxSummaryChars: Int = 3_000,
    ): List<ChatMessage> {
        val nonTool = messages.filter { it.role != Role.Tool }
        if (nonTool.size <= keepRecent + 2) {
            return nonTool
        }

        val older = nonTool.dropLast(keepRecent)
        val recent = nonTool.takeLast(keepRecent)

        val previousDecisions = mutableListOf<String>()
        val conversationTurns = mutableListOf<String>()
        var previousSummaryText = ""
        var previousStateText = ""

        older.forEach { msg ->
            val text = msg.text.trim()
            if (text.contains("Previous Conversation Summary") || text.startsWith("[Conversation Summary")) {
                // Parse previous structured summary if present
                parsePreviousSummary(text, previousDecisions) { s, st ->
                    if (s.isNotBlank()) previousSummaryText = s
                    if (st.isNotBlank()) previousStateText = st
                }
            } else {
                val speaker = if (msg.role == Role.User) "User" else "Assistant"
                val snippet = text.lines().firstOrNull()?.take(160)?.trim() ?: ""
                if (snippet.isNotBlank()) {
                    conversationTurns.add("$speaker: $snippet")
                }
            }
        }

        val structured = generateStructuredSummary(
            turns = conversationTurns,
            previousSummary = previousSummaryText,
            previousDecisions = previousDecisions,
            previousState = previousStateText,
        )

        val formattedText = formatSummary(structured).take(maxSummaryChars)
        // Mark with User role so memory windowing (e.g. WindowMemory.load) preserves it as starting context
        val summaryMessage = ChatMessage.user(formattedText)
        return listOf(summaryMessage) + recent
    }

    private fun parsePreviousSummary(
        text: String,
        decisions: MutableList<String>,
        onState: (summary: String, state: String) -> Unit,
    ) {
        var summary = ""
        var state = ""
        var readingDecisions = false

        text.lines().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("**Summary:**") -> {
                    readingDecisions = false
                    summary = trimmed.removePrefix("**Summary:**").trim()
                }
                trimmed.startsWith("**Key Decisions:**") -> {
                    readingDecisions = true
                }
                trimmed.startsWith("**Current State:**") -> {
                    readingDecisions = false
                    state = trimmed.removePrefix("**Current State:**").trim()
                }
                trimmed.startsWith("**Next Steps:**") -> {
                    readingDecisions = false
                }
                readingDecisions && trimmed.startsWith("- ") -> {
                    decisions.add(trimmed.removePrefix("- ").trim())
                }
                trimmed.startsWith("• ") -> {
                    decisions.add(trimmed.removePrefix("• ").trim())
                }
            }
        }
        onState(summary, state)
    }

    private fun generateStructuredSummary(
        turns: List<String>,
        previousSummary: String,
        previousDecisions: List<String>,
        previousState: String,
    ): CompactedSession {
        val userIntents = turns.filter { it.startsWith("User:") }.map { it.removePrefix("User:").trim() }
        val assistantActions = turns.filter { it.startsWith("Assistant:") }.map { it.removePrefix("Assistant:").trim() }

        val mainIntent = userIntents.firstOrNull() ?: previousSummary.ifBlank { "Build automation workflow" }
        val summary = if (previousSummary.isNotBlank()) {
            "$previousSummary; Continued with user requests: ${userIntents.takeLast(2).joinToString(", ")}"
        } else {
            "User requested: $mainIntent. Processed ${turns.size} conversation turns."
        }

        val decisions = (previousDecisions + assistantActions.takeLast(4).map { "Executed: $it" })
            .distinct()
            .takeLast(8)

        val currentState = when {
            previousState.isNotBlank() -> "$previousState (Updated with latest turn actions)"
            assistantActions.isNotEmpty() -> "Draft modified with: ${assistantActions.last()}"
            else -> "Initial workflow draft established"
        }

        val nextSteps = "Review latest edits, verify step connections, and execute requested workflow mutations."

        return CompactedSession(
            summary = summary,
            keyDecisions = decisions,
            currentState = currentState,
            nextSteps = nextSteps,
        )
    }

    private fun formatSummary(compacted: CompactedSession): String = buildString {
        appendLine("## Previous Conversation Summary")
        appendLine()
        appendLine("**Summary:** ${compacted.summary}")
        appendLine()
        appendLine("**Key Decisions:**")
        if (compacted.keyDecisions.isEmpty()) {
            appendLine("- Initial requirements gathered")
        } else {
            compacted.keyDecisions.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("**Current State:** ${compacted.currentState}")
        appendLine()
        appendLine("**Next Steps:** ${compacted.nextSteps}")
    }.trim()
}
