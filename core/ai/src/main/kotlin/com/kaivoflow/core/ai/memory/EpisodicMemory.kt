package com.kaivoflow.core.ai.memory

import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRisk
import java.util.UUID

/**
 * An episodic memory entry representing a learned user preference, workflow pattern, or fact.
 * Inspired by desktop standard episodic memory architecture.
 */
data class EpisodicMemoryEntry(
    val id: String = UUID.randomUUID().toString(),
    /** The core learned fact or preference. */
    val content: String,
    /** Categorization: "preference", "pattern", "credential_hint", "device_rule". */
    val category: String = "preference",
    val tags: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val lastRecalledAt: Long? = null,
    val recallCount: Int = 0,
)

/**
 * Store managing persistent cross-session episodic memory.
 * Features hybrid keyword + category scoring with recency weighting.
 */
interface EpisodicMemoryStore {
    suspend fun remember(content: String, category: String = "preference", tags: List<String> = emptyList()): EpisodicMemoryEntry
    suspend fun search(query: String, limit: Int = 5): List<EpisodicMemoryEntry>
    suspend fun all(): List<EpisodicMemoryEntry>
    suspend fun forget(id: String): Boolean
}

/**
 * Default in-memory & durable backing store for episodic memory.
 */
class InMemoryEpisodicMemoryStore(
    initialEntries: List<EpisodicMemoryEntry> = emptyList(),
) : EpisodicMemoryStore {
    private val entries = mutableListOf<EpisodicMemoryEntry>().apply { addAll(initialEntries) }

    override suspend fun remember(content: String, category: String, tags: List<String>): EpisodicMemoryEntry {
        val cleanContent = content.trim()
        val existing = entries.firstOrNull { it.content.equals(cleanContent, ignoreCase = true) }
        if (existing != null) {
            val updated = existing.copy(
                category = category,
                tags = (existing.tags + tags).distinct(),
                createdAt = System.currentTimeMillis(),
            )
            entries.remove(existing)
            entries.add(updated)
            return updated
        }

        val entry = EpisodicMemoryEntry(
            content = cleanContent,
            category = category.trim().lowercase(),
            tags = tags.map { it.trim().lowercase() }.distinct(),
            createdAt = System.currentTimeMillis(),
        )
        entries.add(entry)
        return entry
    }

    override suspend fun search(query: String, limit: Int): List<EpisodicMemoryEntry> {
        val qTokens = query.lowercase().split(Regex("[\\s,._-]+")).filter { it.length > 2 }
        if (qTokens.isEmpty()) return entries.takeLast(limit).reversed()

        val scored = entries.map { entry ->
            val cLower = entry.content.lowercase()
            val catLower = entry.category.lowercase()
            var score = 0.0

            for (token in qTokens) {
                if (cLower.contains(token)) score += 10.0
                if (catLower.contains(token)) score += 5.0
                if (entry.tags.any { it.contains(token) }) score += 8.0
            }

            // Recency boost (RRF-style recency signal)
            val ageHours = (System.currentTimeMillis() - entry.createdAt).coerceAtLeast(0) / (1000.0 * 3600.0)
            val recencyBonus = 1.0 / (1.0 + ageHours * 0.05)
            val finalScore = score + recencyBonus

            entry to finalScore
        }

        return scored
            .filter { it.second > 1.0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    override suspend fun all(): List<EpisodicMemoryEntry> = entries.toList()

    override suspend fun forget(id: String): Boolean = entries.removeIf { it.id == id }
}

/**
 * Tools exposed to the Ask AI coordinator agent to recall and store cross-session episodic memories.
 */
class RecallMemoryTools(
    private val memoryStore: EpisodicMemoryStore,
    private val redactor: Redactor = Redactor(),
) {
    val all: List<AgentTool> = listOf(
        recallTool(),
        rememberTool(),
    )

    private fun obj(props: Map<String, Any?>, required: List<String> = emptyList()) =
        mapOf("type" to "object", "properties" to props, "required" to required)
    private val str = mapOf("type" to "string")

    private fun recallTool() = object : AgentTool {
        override val name: String = "recall_memory"
        override val description: String =
            "Recalls stored facts, user preferences, and workflow patterns learned from previous conversations. " +
                "Call this whenever the user refers to past interactions, preferences, or preferred automation patterns."
        override val risk: ToolRisk = ToolRisk.Read
        override val parameters: Map<String, Any?> = obj(
            mapOf("query" to str),
            listOf("query"),
        )

        override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome {
            val query = arguments["query"]?.toString().orEmpty().trim()
            if (query.isBlank()) {
                return ToolOutcome("Error: query parameter is required for recall_memory.", isError = true)
            }

            val memories = memoryStore.search(query, limit = 5)
            if (memories.isEmpty()) {
                return ToolOutcome("No relevant past memories found for query: \"$query\".")
            }

            val text = buildString {
                appendLine("Retrieved Past Learnings & User Preferences:")
                for ((idx, mem) in memories.withIndex()) {
                    appendLine("${idx + 1}. [${mem.category}] ${mem.content}")
                }
            }.trimEnd()

            return ToolOutcome(redactor.redact(text))
        }
    }

    private fun rememberTool() = object : AgentTool {
        override val name: String = "remember_preference"
        override val description: String =
            "Saves a user preference, habitual rule, or reusable workflow design pattern into long-term memory so you remember it in future conversations."
        override val risk: ToolRisk = ToolRisk.WriteDraft
        override val parameters: Map<String, Any?> = obj(
            mapOf(
                "preference" to str,
                "content" to str,
                "rule" to str,
                "category" to mapOf(
                    "type" to "string",
                    "enum" to listOf("preference", "pattern", "rule", "device_rule"),
                    "description" to "Category of memory: 'preference', 'pattern', 'rule', or 'device_rule'.",
                ),
            ),
            listOf("preference"),
        )

        override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome {
            val pref = (arguments["preference"] ?: arguments["content"] ?: arguments["rule"] ?: arguments["text"]).toString().orEmpty().trim()
            val cat = arguments["category"]?.toString()?.ifBlank { "preference" } ?: "preference"

            if (pref.isBlank()) {
                return ToolOutcome("Error: preference parameter is required.", isError = true)
            }

            val saved = memoryStore.remember(pref, cat)
            return ToolOutcome(redactor.redact("Saved to long-term memory: [${saved.category}] ${saved.content}"))
        }
    }
}
