package com.kaivoflow.core.nodes.ai.knowledge

import com.kaivoflow.core.ai.ChatMessage
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.knowledge.AiStorage
import com.kaivoflow.core.ai.knowledge.KnowledgeChunk
import com.kaivoflow.core.ai.knowledge.KnowledgeSearch
import com.kaivoflow.core.ai.knowledge.TextChunker
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.nodes.ai.shared.AiSlots
import com.kaivoflow.core.nodes.ai.shared.ChatModelFactory
import com.kaivoflow.core.nodes.ai.shared.EmbeddingClient
import com.kaivoflow.core.nodes.ai.shared.EmbeddingParams
import com.kaivoflow.core.nodes.ai.shared.OneShot
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.security.MessageDigest

private fun opts(vararg p: Pair<String, String>) = persistentListOf(*p.map { ParamOption(it.first, it.second) }.toTypedArray())

private fun fail(ctx: StepContext, msg: String): Nothing = throw StepExecutionException(ctx.step.id, ctx.step.name, msg)

private fun sha(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

private val collectionParam = ParamSpec("collection", "Knowledge base", ParamType.Text, required = true, default = "my_knowledge",
    hint = "A name you choose, like price_list or shop_faq. Steps that use the same name share the same knowledge.")

/** Embeds a query when the knowledge base was built with a model; null means search by words only. */
private suspend fun queryVector(ctx: StepContext, embed: EmbeddingClient, values: Map<String, Any?>, query: String): Pair<FloatArray?, String> {
    val cfg = EmbeddingParams.from(values)
    if (cfg.isLocalOnly) return null to ""
    return embed.embed(ctx, cfg, listOf(query)).firstOrNull() to cfg.model
}

/**
 * Knowledge base on the phone (a vector store in n8n terms). Add text, search it, remove a document or empty it. Text is
 * cut into passages and saved in KaivoFlow's own database; with an embedding model the passages are also searched by
 * meaning, and without one they are searched by words, so it works offline too.
 */
class KnowledgeBaseNode(
    private val storage: AiStorage,
    private val embed: EmbeddingClient = EmbeddingClient.Default,
    private val devices: com.kaivoflow.core.nodes.DeviceGateway = com.kaivoflow.core.nodes.NoopDeviceGateway,
) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.knowledge",
        title = "Knowledge base",
        category = StepCategory.Ai,
        subtitle = "Save text on the phone and find it again",
        iconKey = "book",
        params = (listOf(
            ParamSpec("operation", "Action", ParamType.Select, default = "add", options = opts(
                "add" to "Add text", "search" to "Search", "delete" to "Remove a document", "clear" to "Empty the knowledge base", "list" to "List knowledge bases")),
            collectionParam,
            ParamSpec("source", "Add from", ParamType.Select, default = "text", showWhen = mapOf("operation" to listOf("add")), options = opts(
                "text" to "Text", "file" to "A file on the item (PDF, TXT, CSV, JSON, Markdown)")),
            ParamSpec("text", "Text to add", ParamType.Multiline, showWhen = mapOf("source" to listOf("text")), placeholder = "{{ \$json.text }}"),
            ParamSpec("binaryField", "File field", ParamType.Text, default = "data", showWhen = mapOf("source" to listOf("file"))),
            ParamSpec("title", "Title", ParamType.Text, showWhen = mapOf("operation" to listOf("add")), placeholder = "{{ \$json.fileName }}"),
            ParamSpec("docId", "Document id", ParamType.Text, showWhen = mapOf("operation" to listOf("add", "delete")),
                hint = "Adding with the same id replaces that document, so a price list can be refreshed every day."),
            ParamSpec("metadata", "Extra details", ParamType.Json, showWhen = mapOf("operation" to listOf("add")), advanced = true, placeholder = "{\"source\":\"whatsapp\"}"),
            ParamSpec("query", "Search for", ParamType.Text, showWhen = mapOf("operation" to listOf("search")), placeholder = "{{ \$json.question }}"),
            ParamSpec("topK", "How many results", ParamType.Number, default = 4, showWhen = mapOf("operation" to listOf("search"))),
            ParamSpec("minScore", "Minimum match (0 to 1)", ParamType.Number, default = 0.0, showWhen = mapOf("operation" to listOf("search")), advanced = true),
            ParamSpec("chunkSize", "Passage size", ParamType.Number, default = 900, showWhen = mapOf("operation" to listOf("add")), advanced = true),
        ) + EmbeddingParams.params()).toImmutableList(),
        keywords = listOf("vector store", "knowledge", "rag", "embeddings", "search", "memory", "documents", "faq", "retriever").toImmutableList(),
    )

    override val requiresNetwork: Boolean get() = false

    /** Document loader: text out of a PDF's text layer, or plain text files as they are. */
    private suspend fun readDocument(ctx: StepContext, ref: com.kaivoflow.core.model.BinaryDataRef): String {
        val b64 = devices.loadBinary(ref.uri) ?: fail(ctx, "the file could not be opened on this phone")
        val bytes = com.kaivoflow.core.nodes.BinarySupport.decode(b64) ?: fail(ctx, "the file is unreadable or too large")
        val isPdf = ref.mimeType == "application/pdf" || ref.fileName.endsWith(".pdf", true)
        return if (isPdf) com.kaivoflow.core.nodes.files.document.PdfLite.extractText(bytes) else String(bytes, Charsets.UTF_8)
    }

    override suspend fun execute(ctx: StepContext): StepResult {
        val global = ctx.resolved()
        return when (global.string("operation", "add")) {
            "list" -> ctx.output(storage.knowledge.collections().map { FlowData(mapOf("collection" to it.name, "passages" to it.chunks, "documents" to it.documents)) })
            "clear" -> {
                val name = AiStorage.scopeOf(global.string("collection", ""))
                ctx.outputOf("collection" to name, "removed" to storage.knowledge.delete(name, null))
            }
            else -> ctx.perItem { index, item ->
                val row = ctx.resolvedFor(index)
                val collection = AiStorage.scopeOf(row.string("collection", "").ifBlank { fail(ctx, "name the knowledge base") })
                when (row.string("operation", "add")) {
                    "delete" -> {
                        val doc = row.string("docId", "").ifBlank { fail(ctx, "give the id of the document to remove") }
                        listOf(item.copy(json = item.json + mapOf("collection" to collection, "docId" to doc, "removed" to storage.knowledge.delete(collection, doc))))
                    }
                    "search" -> {
                        val query = row.string("query", "")
                        if (query.isBlank()) fail(ctx, "type what to search for")
                        val (vector, model) = queryVector(ctx, embed, row.toMap(), query)
                        val hits = KnowledgeSearch.search(storage.knowledge.chunks(collection), query, vector, model, row.int("topK", 4), row.double("minScore", 0.0))
                        listOf(item.copy(json = item.json + mapOf(
                            "query" to query,
                            "results" to hits.map { mapOf("text" to it.chunk.text, "title" to it.chunk.title, "docId" to it.chunk.docId, "score" to it.score, "matchedBy" to it.by, "metadata" to it.chunk.metadata) },
                            "context" to hits.joinToString("\n\n---\n\n") { "[${it.chunk.title}] ${it.chunk.text}" },
                        )))
                    }
                    else -> {
                        val fromFile = row.string("source", "text") == "file"
                        val fileRef = if (fromFile) item.binaryRef(row.string("binaryField", "data")) ?: item.binary.values.firstOrNull() else null
                        val text = if (!fromFile) row.string("text", "") else readDocument(ctx, fileRef ?: fail(ctx, "this item has no file to add"))
                        if (text.isBlank()) fail(ctx, if (fromFile) "no text could be read from the file (a scanned PDF needs \"Read an image with AI\" first)" else "the text to add is empty")
                        val doc = row.string("docId", "").ifBlank { fileRef?.fileName?.takeIf { it.isNotBlank() } ?: sha(text) }
                        val title = row.string("title", "").ifBlank { fileRef?.fileName?.takeIf { it.isNotBlank() } ?: text.lineSequence().first().take(60) }
                        val meta = (row.mapOrNull("metadata") ?: emptyMap()).mapValues { it.value?.toString().orEmpty() }
                        val parts = TextChunker.split(text, row.int("chunkSize", 900), 120)
                        val cfg = EmbeddingParams.from(row.toMap())
                        val vectors = if (cfg.isLocalOnly) emptyList() else embed.embed(ctx, cfg, parts)
                        val now = ctx.clock()
                        // Same id replaces the document: remove the old passages first, so a shorter version leaves no tail behind.
                        storage.knowledge.delete(collection, doc)
                        storage.knowledge.upsert(parts.mapIndexed { i, p ->
                            KnowledgeChunk("$doc#$i", collection, doc, title, p, meta, vectors.getOrNull(i), cfg.model, now)
                        })
                        listOf(item.copy(json = item.json + mapOf("collection" to collection, "docId" to doc, "passages" to parts.size, "searchBy" to if (cfg.isLocalOnly) "words" else "meaning")))
                    }
                }
            }
        }
    }
}

/**
 * Answer from my knowledge (Retrieval QA). Finds the best passages, then asks the model to answer only from them and to
 * name its sources. When nothing matches, it says it does not know instead of guessing.
 */
class KnowledgeAnswerNode(
    private val storage: AiStorage,
    private val factory: ChatModelFactory = ChatModelFactory.Default,
    private val embed: EmbeddingClient = EmbeddingClient.Default,
) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.knowledge_answer",
        title = "Answer from my knowledge",
        category = StepCategory.Ai,
        subtitle = "AI answers only from your saved documents",
        iconKey = "book",
        params = (AiSlots.modelParams() + listOf(
            collectionParam,
            ParamSpec("question", "Question", ParamType.Text, required = true, placeholder = "{{ \$json.message }}"),
            ParamSpec("topK", "Passages to read", ParamType.Number, default = 4, advanced = true),
            ParamSpec("betterSearch", "Smarter search", ParamType.Boolean, default = false, advanced = true,
                hint = "The AI first rewrites the question three ways, so \"money back\" also finds \"refund\". One extra model call."),
            ParamSpec("instructions", "Instructions", ParamType.Multiline, advanced = true, placeholder = "Answer politely in Hinglish, like a shop assistant"),
            ParamSpec("fallback", "When nothing is found", ParamType.Text, default = "Sorry, I don't have that information yet."),
            ParamSpec("outputField", "Put the answer in", ParamType.Text, default = "answer"),
        ) + EmbeddingParams.params()).toImmutableList(),
        keywords = listOf("qa", "question answering", "rag", "retrieval", "knowledge", "faq bot", "chatbot", "answer").toImmutableList(),
    )

    override val requiresNetwork: Boolean get() = true

    override suspend fun execute(ctx: StepContext): StepResult {
        val ai = OneShot.of(ctx, factory)
        return ctx.perItem { index, item ->
            val row = ctx.resolvedFor(index)
            val collection = AiStorage.scopeOf(row.string("collection", ""))
            val question = row.string("question", "")
            if (question.isBlank()) fail(ctx, "the question is empty")
            val field = row.string("outputField", "answer")
            val chunks = storage.knowledge.chunks(collection)
            val queries = if (row.bool("betterSearch", false) && chunks.isNotEmpty()) {
                listOf(question) + ai.ask("Rewrite the question three different ways for a search, using other words people might use. One per line, nothing else.",
                    "Question: $question", null).text.lines().map { it.trim().trimStart('-', '*', '1', '2', '3', '.', ' ') }.filter { it.isNotBlank() }.take(3)
            } else listOf(question)
            val topK = row.int("topK", 4)
            val hits = queries.flatMap { q ->
                val (vector, model) = queryVector(ctx, embed, row.toMap(), q)
                KnowledgeSearch.search(chunks, q, vector, model, topK)
            }.groupBy { it.chunk.id }.map { (_, same) -> same.maxBy { it.score } }.sortedByDescending { it.score }.take(topK)
            val sources = hits.map { mapOf("title" to it.chunk.title, "docId" to it.chunk.docId, "score" to it.score) }
            if (hits.isEmpty()) {
                return@perItem listOf(item.copy(json = item.json + mapOf(field to row.string("fallback", "Sorry, I don't have that information yet."), "found" to false, "sources" to sources)))
            }
            val system = buildString {
                append("Answer the question using only the passages in the data. If they do not contain the answer, say you do not know. ")
                append("Do not invent prices, dates or policies. Be short.")
                row.stringOrNull("instructions")?.takeIf { it.isNotBlank() }?.let { append("\n").append(it) }
            }
            val context = hits.joinToString("\n\n") { "[${it.chunk.title}]\n${it.chunk.text}" }
            val answer = ai.ask(system, "Question: $question", context).text.trim()
            listOf(item.copy(json = item.json + mapOf(field to answer, "found" to true, "sources" to sources)))
        }
    }
}

/** Embeddings: turns text into a list of numbers with the person's own model, for their own search or clustering. */
class EmbeddingsNode(private val embed: EmbeddingClient = EmbeddingClient.Default) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.embeddings",
        title = "Text to embeddings",
        category = StepCategory.Ai,
        subtitle = "Turn text into numbers that capture meaning",
        iconKey = "sparkles",
        params = (listOf(
            ParamSpec("text", "Text", ParamType.Multiline, required = true, placeholder = "{{ \$json.text }}"),
            ParamSpec("outputField", "Put the vector in", ParamType.Text, default = "embedding"),
        ) + EmbeddingParams.params().map { if (it.key == "embedProvider") it.copy(default = "openai", options = EmbeddingParams.providerOptions.drop(1).toImmutableList()) else it }).toImmutableList(),
        keywords = listOf("embeddings", "vector", "embedding", "similarity", "semantic").toImmutableList(),
    )

    override val requiresNetwork: Boolean get() = true

    override suspend fun execute(ctx: StepContext): StepResult {
        val global = ctx.resolved()
        val cfg = EmbeddingParams.from(global.toMap() + ("embedProvider" to (global.stringOrNull("embedProvider")?.takeIf { it != "local" } ?: "openai")))
        val texts = ctx.input.indices.map { ctx.resolvedFor(it).string("text", "") }
        val vectors = embed.embed(ctx, cfg, texts)
        val field = global.string("outputField", "embedding")
        return ctx.output(ctx.input.mapIndexed { i, item ->
            item.copy(json = item.json + mapOf(field to vectors.getOrNull(i)?.map { it.toDouble() }, "dimensions" to (vectors.getOrNull(i)?.size ?: 0), "model" to cfg.model))
        })
    }
}

/**
 * Chat memory: read, add to or clear the saved conversation of one person or chat. It shares the same on-phone memory as
 * the AI Agent when both use the same memory space and key, so a Flow can show, edit or forget what the agent remembers.
 */
class ChatMemoryNode(private val storage: AiStorage) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.memory",
        title = "Chat memory",
        category = StepCategory.Ai,
        subtitle = "Read, add or forget what an agent remembers",
        iconKey = "history",
        params = listOf(
            ParamSpec("operation", "Action", ParamType.Select, default = "read", options = opts(
                "read" to "Read the conversation", "add" to "Add a message", "clear" to "Forget the conversation")),
            ParamSpec("space", "Memory space", ParamType.Text, required = true, default = "chats",
                hint = "Use the same name in an AI Agent's memory to share it."),
            ParamSpec("conversation", "Conversation key", ParamType.Text, required = true, placeholder = "{{ \$json.chatId }}",
                hint = "One key per person or chat, like their phone number."),
            ParamSpec("role", "Who said it", ParamType.Select, default = "user", options = opts("user" to "The person", "assistant" to "The assistant"),
                showWhen = mapOf("operation" to listOf("add"))),
            ParamSpec("message", "Message", ParamType.Multiline, showWhen = mapOf("operation" to listOf("add"))),
            ParamSpec("lastN", "Only the last messages", ParamType.Number, default = 20, showWhen = mapOf("operation" to listOf("read"))),
            ParamSpec("maxMessages", "Keep at most", ParamType.Number, default = 50, advanced = true, showWhen = mapOf("operation" to listOf("add"))),
        ).toImmutableList(),
        keywords = listOf("memory", "chat history", "conversation", "remember", "forget", "memory manager").toImmutableList(),
    )

    override suspend fun execute(ctx: StepContext): StepResult = ctx.perItem { index, item ->
        val row = ctx.resolvedFor(index)
        val store = storage.memory(AiStorage.scopeOf("space_" + row.string("space", "chats")))
        val key = row.string("conversation", "").ifBlank { fail(ctx, "item ${index + 1} has an empty conversation key") }
        when (row.string("operation", "read")) {
            "clear" -> { store.clear(key); listOf(item.copy(json = item.json + mapOf("cleared" to true))) }
            "add" -> {
                val text = row.string("message", "")
                if (text.isBlank()) fail(ctx, "the message is empty")
                val msg = if (row.string("role", "user") == "assistant") ChatMessage.assistant(text) else ChatMessage.user(text)
                val next = (store.read(key) + msg).takeLast(row.int("maxMessages", 50).coerceIn(2, 200))
                store.write(key, next)
                listOf(item.copy(json = item.json + mapOf("messages" to next.size)))
            }
            else -> {
                val list = store.read(key).takeLast(row.int("lastN", 20).coerceIn(1, 200))
                listOf(item.copy(json = item.json + mapOf(
                    "history" to list.map { mapOf("role" to if (it.role == Role.Assistant) "assistant" else "user", "text" to it.text) },
                    "transcript" to list.joinToString("\n") { (if (it.role == Role.Assistant) "Assistant: " else "User: ") + it.text },
                )))
            }
        }
    }
}
