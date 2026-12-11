package com.kaivoflow.core.ai.knowledge

import com.kaivoflow.core.ai.InMemoryStore
import com.kaivoflow.core.ai.MemoryStore
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/**
 * One passage saved in an on-phone knowledge base. [embedding] is present when a model turned the text into numbers;
 * without it the passage is still found by words (BM25), so a knowledge base works with no network at all.
 */
data class KnowledgeChunk(
    val id: String,
    val collection: String,
    val docId: String,
    val title: String,
    val text: String,
    val metadata: Map<String, String> = emptyMap(),
    val embedding: FloatArray? = null,
    val embeddingModel: String = "",
    val createdAt: Long = 0L,
) {
    override fun equals(other: Any?): Boolean = other is KnowledgeChunk && other.id == id && other.collection == collection
    override fun hashCode(): Int = 31 * id.hashCode() + collection.hashCode()
}

data class CollectionInfo(val name: String, val chunks: Int, val documents: Int)

/** Where knowledge bases live. Room backs it in the app; tests and previews use [InMemoryKnowledgeStore]. */
interface KnowledgeStore {
    suspend fun upsert(chunks: List<KnowledgeChunk>)
    suspend fun chunks(collection: String): List<KnowledgeChunk>
    /** Deletes one document's passages, or the whole collection when [docId] is null. Returns how many passages went. */
    suspend fun delete(collection: String, docId: String? = null): Int
    suspend fun collections(): List<CollectionInfo>
}

class InMemoryKnowledgeStore : KnowledgeStore {
    private val map = ConcurrentHashMap<String, KnowledgeChunk>()
    override suspend fun upsert(chunks: List<KnowledgeChunk>) { chunks.forEach { map["${it.collection}\u0000${it.id}"] = it } }
    override suspend fun chunks(collection: String): List<KnowledgeChunk> = map.values.filter { it.collection == collection }.sortedBy { it.createdAt }
    override suspend fun delete(collection: String, docId: String?): Int {
        val gone = map.entries.filter { it.value.collection == collection && (docId == null || it.value.docId == docId) }
        gone.forEach { map.remove(it.key) }
        return gone.size
    }
    override suspend fun collections(): List<CollectionInfo> = map.values.groupBy { it.collection }
        .map { (name, list) -> CollectionInfo(name, list.size, list.map { it.docId }.distinct().size) }.sortedBy { it.name }
}

/** Everything the AI Steps keep on the phone: conversation memory by scope, and knowledge bases. */
interface AiStorage {
    /** [scope] is an id without ':' (an agent, a Flow Step, or a memory space a person named). */
    fun memory(scope: String): MemoryStore
    val knowledge: KnowledgeStore

    companion object {
        /** Lives as long as the process. Production passes the Room-backed storage. */
        fun inMemory(): AiStorage = object : AiStorage {
            private val stores = ConcurrentHashMap<String, MemoryStore>()
            override fun memory(scope: String): MemoryStore = stores.getOrPut(scope) { InMemoryStore() }
            override val knowledge: KnowledgeStore = InMemoryKnowledgeStore()
        }

        /** Turns any text into a valid scope id. */
        fun scopeOf(raw: String): String = raw.trim().lowercase().replace(Regex("[^a-z0-9_.-]+"), "_").trim('_').take(120).ifEmpty { "default" }
    }
}

/**
 * Ranks passages for a question. With a query vector, passages that have embeddings from the same model are ranked by
 * cosine similarity; everything else (or every passage, with no vector) is ranked by words. Hybrid mode mixes both, so a
 * rare word such as an invoice number is still found when the meaning search misses it.
 */
object KnowledgeSearch {
    data class Hit(val chunk: KnowledgeChunk, val score: Double, val by: String)

    fun search(chunks: List<KnowledgeChunk>, query: String, queryVector: FloatArray?, model: String, limit: Int, minScore: Double = 0.0): List<Hit> {
        if (chunks.isEmpty() || query.isBlank() && queryVector == null) return emptyList()
        val words = wordScores(chunks, query)
        val vectors: Map<String, Double> = if (queryVector == null) emptyMap() else chunks
            .filter { it.embedding != null && it.embedding.size == queryVector.size && (model.isBlank() || it.embeddingModel == model) }
            .associate { it.id to cosine(queryVector, it.embedding!!) }
        val maxWord = words.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        return chunks.mapNotNull { c ->
            val w = (words[c.id] ?: 0.0) / maxWord
            val v = vectors[c.id]
            val (score, by) = when {
                v != null && w > 0 -> (0.75 * v + 0.25 * w) to "hybrid"
                v != null -> v to "meaning"
                w > 0 -> w to "words"
                else -> return@mapNotNull null
            }
            Hit(c, score, by).takeIf { score > minScore }
        }.sortedByDescending { it.score }.take(limit.coerceIn(1, 50))
    }

    private fun wordScores(chunks: List<KnowledgeChunk>, query: String): Map<String, Double> {
        if (query.isBlank()) return emptyMap()
        val docs = chunks.map { KnowledgeDoc(it.id, it.title + "\n" + it.text) }
        // Each chunk is already small; a large chunk size keeps one passage per chunk, so the title maps back to the id.
        val index = KnowledgeIndex(docs, chunkChars = 100_000, overlapChars = 0)
        return index.search(query, limit = chunks.size).associate { it.passage.title to it.score }
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na == 0.0 || nb == 0.0) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }
}

/** Cuts text into passages. Shared by the Text splitter Step and the knowledge base. */
object TextChunker {
    enum class Mode { Recursive, Characters, Sentences, Paragraphs }

    fun split(text: String, size: Int, overlap: Int, mode: Mode = Mode.Recursive): List<String> {
        val t = text.replace("\r\n", "\n").trim()
        if (t.isEmpty()) return emptyList()
        val max = size.coerceIn(50, 20_000)
        val ov = overlap.coerceIn(0, max / 2)
        return when (mode) {
            Mode.Characters -> fixed(t, max, ov)
            Mode.Paragraphs -> pack(t.split(Regex("\n\\s*\n")), max, ov, "\n\n")
            Mode.Sentences -> pack(t.split(Regex("(?<=[.!?।])\\s+")), max, ov, " ")
            Mode.Recursive -> recursive(t, max, ov)
        }
    }

    private fun fixed(t: String, max: Int, ov: Int): List<String> {
        val out = ArrayList<String>()
        var start = 0
        while (start < t.length) {
            val end = (start + max).coerceAtMost(t.length)
            out += t.substring(start, end).trim()
            if (end >= t.length) break
            start = end - ov
        }
        return out.filter { it.isNotEmpty() }
    }

    private fun recursive(t: String, max: Int, ov: Int): List<String> {
        if (t.length <= max) return listOf(t)
        for (sep in listOf("\n\n", "\n", ". ", " ")) {
            val parts = t.split(sep)
            if (parts.size > 1) return pack(parts, max, ov, sep).flatMap { if (it.length > max) fixed(it, max, ov) else listOf(it) }
        }
        return fixed(t, max, ov)
    }

    /** Joins small pieces up to [max] characters, carrying the last [ov] characters of a passage into the next one. */
    private fun pack(pieces: List<String>, max: Int, ov: Int, glue: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (raw in pieces) {
            val p = raw.trim()
            if (p.isEmpty()) continue
            if (cur.isNotEmpty() && cur.length + glue.length + p.length > max) {
                out += cur.toString().trim()
                val tail = if (ov > 0) cur.takeLast(ov).toString() else ""
                cur.clear().append(tail)
            }
            if (cur.isNotEmpty()) cur.append(glue)
            cur.append(p)
        }
        if (cur.isNotBlank()) out += cur.toString().trim()
        return out
    }
}
