package com.kaivoflow.core.nodes.ai.chains

import com.kaivoflow.core.ai.knowledge.TextChunker
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.nodes.ai.shared.AiSlots
import com.kaivoflow.core.nodes.ai.shared.ChatModelFactory
import com.kaivoflow.core.nodes.ai.shared.OneShot
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

private fun opts(vararg p: Pair<String, String>) = persistentListOf(*p.map { ParamOption(it.first, it.second) }.toTypedArray())

/**
 * Summarize with AI. Long text is cut into parts, each part is summarised, and the part summaries are joined into one,
 * so a 50-page document fits any model. Short text is one call.
 */
class AiSummarizeNode(private val factory: ChatModelFactory = ChatModelFactory.Default) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.summarize",
        title = "Summarize with AI",
        category = StepCategory.Ai,
        subtitle = "Make long text short, in the style you want",
        iconKey = "sparkles",
        params = (AiSlots.modelParams() + listOf(
            ParamSpec("text", "Text to summarize", ParamType.Multiline, required = true, placeholder = "{{ \$json.text }}"),
            ParamSpec("style", "Style", ParamType.Select, default = "short", options = opts(
                "short" to "A few sentences", "bullets" to "Bullet points", "one_line" to "One line", "detailed" to "Detailed", "custom" to "My own instructions")),
            ParamSpec("instructions", "My instructions", ParamType.Multiline, showWhen = mapOf("style" to listOf("custom")),
                placeholder = "Summarize for a shop owner, list amounts first"),
            ParamSpec("language", "Answer language", ParamType.Text, advanced = true, placeholder = "Same as the text"),
            ParamSpec("chunkSize", "Part size for long text", ParamType.Number, default = 8000, advanced = true),
            ParamSpec("outputField", "Put the summary in", ParamType.Text, default = "summary"),
        )).toImmutableList(),
        keywords = listOf("summarize", "summary", "tldr", "short", "digest", "ai", "chain").toImmutableList(),
    )

    override val requiresNetwork: Boolean get() = true

    override suspend fun execute(ctx: StepContext): StepResult {
        val ai = OneShot.of(ctx, factory)
        val field = ctx.resolved().string("outputField", "summary")
        return ctx.perItem { index, item ->
            val row = ctx.resolvedFor(index)
            val text = row.string("text", "")
            if (text.isBlank()) throw StepExecutionException(ctx.step.id, ctx.step.name, "the text to summarize is empty")
            val how = styleOf(row.string("style", "short"), row.string("instructions", ""))
            val lang = row.string("language", "").ifBlank { "the same language as the text" }
            val system = "You write faithful summaries. Never add facts that are not in the text. Answer in $lang."
            val parts = TextChunker.split(text, row.int("chunkSize", 8000).coerceIn(1000, 50_000), 200)
            val summary = if (parts.size <= 1) {
                ai.ask(system, how, text).text.trim()
            } else {
                val partial = parts.mapIndexed { i, p -> ai.ask(system, "Summarize part ${i + 1} of ${parts.size}. Keep every number, name and date.", p).text.trim() }
                ai.ask(system, "These are summaries of the parts of one document, in order. Join them into one. $how", partial.joinToString("\n\n")).text.trim()
            }
            listOf(item.copy(json = item.json + (field to summary) + ("_ai" to mapOf("parts" to parts.size, "model" to ai.slot.model))))
        }
    }

    private fun styleOf(style: String, custom: String) = when (style) {
        "bullets" -> "Summarize as 3 to 7 short bullet points starting with \"- \"."
        "one_line" -> "Summarize in one line of at most 25 words."
        "detailed" -> "Write a detailed summary with short headed sections."
        "custom" -> custom.ifBlank { "Summarize the text." }
        else -> "Summarize in 2 to 4 sentences."
    }
}

/**
 * Sentiment with AI. Each item goes out of the branch of its feeling, with a 0-1 confidence and the reason, so a Flow
 * can, for example, send angry reviews to the owner at once.
 */
class AiSentimentNode(private val factory: ChatModelFactory = ChatModelFactory.Default) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.sentiment",
        title = "Sentiment with AI",
        category = StepCategory.Ai,
        subtitle = "Positive, neutral or negative, with a reason",
        iconKey = "sort",
        outputs = 4,
        outputLabels = persistentListOf("positive", "neutral", "negative", "other"),
        params = (AiSlots.modelParams() + listOf(
            ParamSpec("text", "Text", ParamType.Multiline, required = true, placeholder = "{{ \$json.review }}"),
            ParamSpec("categories", "Feelings (comma separated, up to 3)", ParamType.Text, default = "positive, neutral, negative",
                hint = "Each one gets its own branch in this order. Try: happy, angry, confused."),
            ParamSpec("includeReason", "Add a short reason", ParamType.Boolean, default = true, advanced = true),
            ParamSpec("outputField", "Put the result in", ParamType.Text, default = "sentiment"),
        )).toImmutableList(),
        keywords = listOf("sentiment", "feeling", "mood", "review", "emotion", "angry", "happy", "ai").toImmutableList(),
    )

    override val requiresNetwork: Boolean get() = true

    override suspend fun execute(ctx: StepContext): StepResult {
        val global = ctx.resolved()
        val cats = global.string("categories", "positive, neutral, negative").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().take(3)
        if (cats.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "add at least one feeling")
        val ai = OneShot.of(ctx, factory)
        val field = global.string("outputField", "sentiment")
        val outputs = MutableList(4) { mutableListOf<FlowData>() }
        val schema = mapOf("category" to "string", "confidence" to "number", "reason" to "string")
        ctx.input.forEachIndexed { index, item ->
            val row = ctx.resolvedFor(index)
            val r = ai.ask(
                "You judge the feeling of a text. Pick exactly one category from: ${cats.joinToString(", ")}. confidence is 0 to 1.",
                "Classify the feeling of the text in the data.", row.string("text", "").take(12_000), schema,
            )
            val obj = Values.asMap(r.structured)
            val cat = obj["category"]?.toString()?.trim()?.lowercase().orEmpty()
            val at = cats.indexOf(cat).let { if (it >= 0) it else cats.indexOfFirst { c -> cat.contains(c) } }
            val value = buildMap<String, Any?> {
                put("category", if (at >= 0) cats[at] else "other")
                put("confidence", ((obj["confidence"] as? Number)?.toDouble() ?: 0.0).coerceIn(0.0, 1.0))
                if (row.bool("includeReason", true)) put("reason", obj["reason"]?.toString().orEmpty())
            }
            outputs[if (at >= 0) at else 3] += item.copy(json = item.json + (field to value))
        }
        return StepResult(outputs.mapIndexed { i, items -> i to items.toList() }.toMap())
    }
}

/** Text splitter: one long text becomes one item per passage, ready for a knowledge base or a model with a small context. */
class TextSplitterNode : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.text_split",
        title = "Split text into parts",
        category = StepCategory.Ai,
        subtitle = "Cut long text into passages, on the phone",
        iconKey = "split",
        params = listOf(
            ParamSpec("text", "Text", ParamType.Multiline, required = true, placeholder = "{{ \$json.text }}"),
            ParamSpec("mode", "Cut at", ParamType.Select, default = "recursive", options = opts(
                "recursive" to "Paragraphs, then sentences (best)", "paragraphs" to "Paragraphs", "sentences" to "Sentences", "characters" to "Exact length")),
            ParamSpec("size", "Part size (characters)", ParamType.Number, default = 1000),
            ParamSpec("overlap", "Overlap (characters)", ParamType.Number, default = 150, hint = "Repeats the end of a part at the start of the next, so a sentence cut in two is not lost."),
            ParamSpec("outputField", "Put each part in", ParamType.Text, default = "chunk"),
        ).toImmutableList(),
        keywords = listOf("split", "chunk", "text splitter", "passages", "rag", "token").toImmutableList(),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val field = ctx.resolved().string("outputField", "chunk")
        return ctx.perItem { index, item ->
            val row = ctx.resolvedFor(index)
            val mode = when (row.string("mode", "recursive")) {
                "paragraphs" -> TextChunker.Mode.Paragraphs
                "sentences" -> TextChunker.Mode.Sentences
                "characters" -> TextChunker.Mode.Characters
                else -> TextChunker.Mode.Recursive
            }
            val parts = TextChunker.split(row.string("text", ""), row.int("size", 1000), row.int("overlap", 150), mode)
            parts.mapIndexed { i, p ->
                FlowData(item.json + mapOf(field to p, "chunkIndex" to i, "chunkCount" to parts.size), sources = item.sources)
            }
        }
    }
}

/**
 * Guardrails, checked on the phone with no model and no network: personal data (email, phone, card numbers with a Luhn
 * check, Aadhaar, PAN, IFSC, UPI ids), leaked keys, links outside an allow-list, banned words, prompt-injection phrases
 * and length. "Check" sends clean items out of "passed" and the rest out of "failed" with the reasons; "Clean" masks
 * what it finds and lets every item through.
 */
class GuardrailsNode : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.guardrails",
        title = "Guardrails",
        category = StepCategory.Ai,
        subtitle = "Stop or hide personal data, keys and unsafe text",
        iconKey = "shield",
        outputs = 2,
        outputLabels = persistentListOf("passed", "failed"),
        params = listOf(
            ParamSpec("text", "Text to check", ParamType.Multiline, required = true, placeholder = "{{ \$json.message }}"),
            ParamSpec("action", "When something is found", ParamType.Select, default = "check", options = opts(
                "check" to "Send it to the failed branch", "mask" to "Hide it and continue")),
            ParamSpec("checks", "Look for", ParamType.Text, default = "pii, secrets, injection",
                hint = "Any of: pii, secrets, injection, urls, words, length."),
            ParamSpec("bannedWords", "Banned words (comma separated)", ParamType.Text, advanced = true),
            ParamSpec("allowedDomains", "Allowed link domains", ParamType.Text, advanced = true, placeholder = "mybusiness.in, google.com"),
            ParamSpec("maxLength", "Max characters", ParamType.Number, default = 4000, advanced = true),
            ParamSpec("outputField", "Put the result in", ParamType.Text, default = "guardrails"),
        ).toImmutableList(),
        keywords = listOf("guardrails", "pii", "privacy", "mask", "redact", "safety", "jailbreak", "injection", "moderation", "aadhaar", "pan").toImmutableList(),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val passed = mutableListOf<FlowData>()
        val failed = mutableListOf<FlowData>()
        ctx.input.forEachIndexed { index, item ->
            val row = ctx.resolvedFor(index)
            val checks = row.string("checks", "pii, secrets, injection").split(',').map { it.trim().lowercase() }.toSet()
            val result = Guardrails.scan(
                text = row.string("text", ""),
                checks = checks,
                banned = row.string("bannedWords", "").split(',').map { it.trim() }.filter { it.isNotEmpty() },
                allowedDomains = row.string("allowedDomains", "").split(',').map { it.trim().lowercase().removePrefix("www.") }.filter { it.isNotEmpty() },
                maxLength = row.int("maxLength", 4000),
            )
            val mask = row.string("action", "check") == "mask"
            val value = mapOf(
                "passed" to result.findings.isEmpty(),
                "findings" to result.findings.map { mapOf("type" to it.type, "detail" to it.detail) },
                "text" to if (mask) result.masked else row.string("text", ""),
            )
            val out = item.copy(json = item.json + (row.string("outputField", "guardrails") to value))
            if (result.findings.isEmpty() || mask) passed += out else failed += out
        }
        return StepResult(mapOf(0 to passed.toList(), 1 to failed.toList()))
    }
}

/** The pure checks behind [GuardrailsNode], kept separate so they are easy to test. */
object Guardrails {
    data class Finding(val type: String, val detail: String)
    data class Result(val findings: List<Finding>, val masked: String)

    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val UPI = Regex("\\b[A-Za-z0-9._-]{2,}@(?:ok)?(?:upi|ybl|paytm|axl|ibl|sbi|icici|hdfcbank|apl|okaxis|okhdfcbank|okicici|oksbi)\\b", RegexOption.IGNORE_CASE)
    private val PHONE = Regex("(?<![\\d])(?:\\+?\\d{1,3}[ -]?)?(?:\\d[ -]?){9,11}\\d(?![\\d])")
    private val CARD = Regex("(?<![\\d])(?:\\d[ -]?){12,18}\\d(?![\\d])")
    private val AADHAAR = Regex("(?<![\\d])[2-9]\\d{3}[ -]?\\d{4}[ -]?\\d{4}(?![\\d])")
    private val PAN = Regex("\\b[A-Z]{5}\\d{4}[A-Z]\\b")
    private val IFSC = Regex("\\b[A-Z]{4}0[A-Z0-9]{6}\\b")
    private val SECRETS = listOf(
        Regex("\\bsk-[A-Za-z0-9_-]{16,}"), Regex("\\bAKIA[0-9A-Z]{16}\\b"), Regex("\\bghp_[A-Za-z0-9]{30,}"),
        Regex("\\bxox[baprs]-[A-Za-z0-9-]{10,}"), Regex("\\bAIza[0-9A-Za-z_-]{35}\\b"), Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        Regex("\\b\\d{8,10}:[A-Za-z0-9_-]{35}\\b"),
    )
    private val URL = Regex("https?://([A-Za-z0-9.-]+)[^\\s]*", RegexOption.IGNORE_CASE)
    private val INJECTION = listOf(
        "ignore previous instructions", "ignore all previous", "ignore the above", "disregard your instructions", "you are now",
        "system prompt", "reveal your prompt", "act as dan", "developer mode", "jailbreak", "pretend you have no rules",
        "forget your rules", "new instructions:",
    )

    fun scan(text: String, checks: Set<String>, banned: List<String> = emptyList(), allowedDomains: List<String> = emptyList(), maxLength: Int = 4000): Result {
        val findings = ArrayList<Finding>()
        var masked = text
        fun hide(re: Regex, type: String, label: String, accept: (String) -> Boolean = { true }) {
            re.findAll(text).map { it.value }.filter(accept).distinct().forEach { v ->
                findings += Finding(type, label)
                masked = masked.replace(v, "[$label hidden]")
            }
        }
        if ("secrets" in checks) SECRETS.forEach { hide(it, "secret", "key") }
        if ("pii" in checks) {
            hide(EMAIL, "pii", "email") { !UPI.matches(it) }
            hide(UPI, "pii", "UPI id")
            hide(PAN, "pii", "PAN")
            hide(IFSC, "pii", "IFSC")
            hide(CARD, "pii", "card number") { luhn(it.filter(Char::isDigit)) && it.count(Char::isDigit) in 13..19 }
            hide(AADHAAR, "pii", "Aadhaar") { verhoeff(it.filter(Char::isDigit)) }
            hide(PHONE, "pii", "phone number") { v -> val d = v.filter(Char::isDigit); d.length in 10..13 && !luhnCard(d) && !verhoeff(d) }
        }
        if ("urls" in checks) {
            URL.findAll(text).forEach { m ->
                val host = m.groupValues[1].lowercase().removePrefix("www.")
                if (allowedDomains.none { host == it || host.endsWith(".$it") }) {
                    findings += Finding("url", host)
                    masked = masked.replace(m.value, "[link hidden]")
                }
            }
        }
        if ("words" in checks || banned.isNotEmpty()) {
            banned.forEach { w ->
                val re = Regex("\\b${Regex.escape(w)}\\b", RegexOption.IGNORE_CASE)
                if (re.containsMatchIn(text)) { findings += Finding("word", w); masked = re.replace(masked, "***") }
            }
        }
        if ("injection" in checks) {
            val low = text.lowercase()
            INJECTION.filter { it in low }.forEach { findings += Finding("injection", it) }
        }
        if ("length" in checks && text.length > maxLength) findings += Finding("length", "${text.length} characters, the limit is $maxLength")
        return Result(findings.distinct(), masked)
    }

    private fun luhnCard(d: String) = d.length in 13..19 && luhn(d)

    fun luhn(d: String): Boolean {
        if (d.isEmpty()) return false
        var sum = 0
        d.reversed().forEachIndexed { i, c ->
            var n = c - '0'
            if (i % 2 == 1) { n *= 2; if (n > 9) n -= 9 }
            sum += n
        }
        return sum % 10 == 0
    }

    private val VD = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 2, 3, 4, 0, 6, 7, 8, 9, 5), intArrayOf(2, 3, 4, 0, 1, 7, 8, 9, 5, 6),
        intArrayOf(3, 4, 0, 1, 2, 8, 9, 5, 6, 7), intArrayOf(4, 0, 1, 2, 3, 9, 5, 6, 7, 8), intArrayOf(5, 9, 8, 7, 6, 0, 4, 3, 2, 1),
        intArrayOf(6, 5, 9, 8, 7, 1, 0, 4, 3, 2), intArrayOf(7, 6, 5, 9, 8, 2, 1, 0, 4, 3), intArrayOf(8, 7, 6, 5, 9, 3, 2, 1, 0, 4),
        intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0),
    )
    private val VP = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 5, 7, 6, 2, 8, 3, 0, 9, 4), intArrayOf(5, 8, 0, 3, 7, 9, 6, 1, 4, 2),
        intArrayOf(8, 9, 1, 6, 0, 4, 3, 5, 2, 7), intArrayOf(9, 4, 5, 3, 1, 2, 6, 8, 7, 0), intArrayOf(4, 2, 8, 6, 5, 7, 3, 9, 0, 1),
        intArrayOf(2, 7, 9, 3, 8, 0, 6, 4, 1, 5), intArrayOf(7, 0, 4, 6, 9, 1, 3, 2, 5, 8),
    )

    /** Aadhaar numbers carry a Verhoeff check digit, so twelve random digits are not mistaken for one. */
    fun verhoeff(d: String): Boolean {
        if (d.length != 12) return false
        var c = 0
        d.reversed().forEachIndexed { i, ch -> c = VD[c][VP[i % 8][ch - '0']] }
        return c == 0
    }
}
