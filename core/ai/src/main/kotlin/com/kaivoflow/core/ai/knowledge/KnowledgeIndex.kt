package com.kaivoflow.core.ai.knowledge

import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRisk
import kotlin.math.ln

/** A document the author gave an agent. */
data class KnowledgeDoc(val title: String, val content: String)

/** When knowledge is pasted into the instructions and when it is searched instead. */
object KnowledgeLimits {
    /** Up to this many characters in total, every document goes into the instructions (cheap and exact for small notes). */
    const val INLINE_CHARS = 6_000

    fun fitsInline(docs: List<KnowledgeDoc>): Boolean = docs.sumOf { it.title.length + it.content.length } <= INLINE_CHARS
}

/**
 * Retrieval over an agent's documents, on the phone, with no network and no embedding model: the documents are cut into
 * overlapping passages and ranked with BM25, the ranking classic search engines use. The agent asks with words, and gets the
 * few passages that contain them, so a long manual costs a handful of passages per question instead of the whole text on
 * every call. Words are compared in lower case and by letters and digits, which works for any script.
 */
class KnowledgeIndex(docs: List<KnowledgeDoc>, private val chunkChars: Int = 900, private val overlapChars: Int = 150) {
    data class Passage(val title: String, val text: String, val position: Int)
    data class Hit(val passage: Passage, val score: Double)

    val passages: List<Passage> = docs.flatMap { chunk(it) }
    private val terms: List<Map<String, Int>> = passages.map { p -> tokens(p.title + " " + p.text).groupingBy { it }.eachCount() }
    private val lengths = terms.map { it.values.sum().toDouble() }
    private val avgLength = lengths.average().takeIf { !it.isNaN() && it > 0 } ?: 1.0
    private val docFreq: Map<String, Int> = HashMap<String, Int>().also { df -> terms.forEach { t -> t.keys.forEach { df[it] = (df[it] ?: 0) + 1 } } }

    fun search(query: String, limit: Int = 4): List<Hit> {
        val q = tokens(query).distinct()
        if (q.isEmpty() || passages.isEmpty()) return emptyList()
        val n = passages.size.toDouble()
        return passages.indices.map { i ->
            var score = 0.0
            for (term in q) {
                val f = terms[i][term] ?: continue
                val df = docFreq[term] ?: continue
                val idf = ln(1 + (n - df + 0.5) / (df + 0.5))
                score += idf * (f * (K1 + 1)) / (f + K1 * (1 - B + B * lengths[i] / avgLength))
            }
            Hit(passages[i], score)
        }.filter { it.score > 0 }.sortedByDescending { it.score }.take(limit)
    }

    private fun chunk(doc: KnowledgeDoc): List<Passage> {
        val text = doc.content.trim()
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<Passage>()
        var start = 0
        while (start < text.length) {
            var end = (start + chunkChars).coerceAtMost(text.length)
            // End on a paragraph or sentence when one is near, so a passage reads as a whole.
            if (end < text.length) {
                val window = text.substring(start, end)
                val cut = listOf(window.lastIndexOf("\n\n"), window.lastIndexOf(". "), window.lastIndexOf('\n')).maxOrNull() ?: -1
                if (cut > chunkChars / 2) end = start + cut + 1
            }
            out += Passage(doc.title, text.substring(start, end).trim(), out.size)
            if (end >= text.length) break
            start = (end - overlapChars).coerceAtLeast(start + 1)
        }
        return out
    }

    companion object {
        private const val K1 = 1.2
        private const val B = 0.75

        fun tokens(text: String): List<String> =
            text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in STOP }

        private val STOP = setOf("the", "and", "for", "are", "was", "with", "that", "this", "from", "you", "your", "have", "has", "not", "but", "can", "what", "how", "is", "of", "to", "in", "on", "a", "an", "it", "be", "or", "as", "at", "by")
    }
}

/** The search tool the agent gets when its knowledge is too big to paste into the instructions. */
class SearchKnowledgeTool(private val index: KnowledgeIndex, titles: List<String>) : AgentTool {
    override val name = "search_knowledge"
    override val description =
        "Searches the documents you were given (${titles.take(8).joinToString { "\"$it\"" }}${if (titles.size > 8) " and ${titles.size - 8} more" else ""}) " +
            "and returns the passages that match. Use the words you expect in the answer. Search before answering anything those documents cover, " +
            "and say so when nothing relevant is found instead of guessing."
    override val parameters: Map<String, Any?> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "query" to mapOf("type" to "string", "description" to "Words to search for"),
            "limit" to mapOf("type" to "integer", "description" to "How many passages, 1 to 8 (default 4)"),
        ),
        "required" to listOf("query"),
        "additionalProperties" to false,
    )
    override val risk = ToolRisk.Read

    override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome {
        val query = arguments["query"]?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return ToolOutcome("query is required.", isError = true)
        val limit = (arguments["limit"] as? Number)?.toInt()?.coerceIn(1, 8) ?: 4
        val hits = index.search(query, limit)
        if (hits.isEmpty()) return ToolOutcome("No passage matches \"${query.take(80)}\". Try other words, or tell the person the documents do not cover it.")
        return ToolOutcome(hits.joinToString("\n\n") { h -> "[${h.passage.title}, part ${h.passage.position + 1}]\n${h.passage.text}" })
    }
}
