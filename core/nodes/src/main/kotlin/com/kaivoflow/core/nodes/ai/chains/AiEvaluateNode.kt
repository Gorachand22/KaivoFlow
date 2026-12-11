package com.kaivoflow.core.nodes.ai.chains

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

/**
 * Check an AI answer (n8n's Evaluation): score each item's answer against what you expected and send it out of "passed"
 * or "failed" with the score. Four checks run on the phone with no model; the AI judge asks a model to grade correctness
 * from 1 to 5. Put it after an agent with a table of test questions to know if a change made the agent better or worse.
 */
class AiEvaluateNode(private val factory: ChatModelFactory = ChatModelFactory.Default) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.evaluate",
        title = "Check an AI answer",
        category = StepCategory.Ai,
        subtitle = "Score answers against what you expected",
        iconKey = "check",
        outputs = 2,
        outputLabels = persistentListOf("passed", "failed"),
        params = (listOf(
            ParamSpec("actual", "Answer to check", ParamType.Multiline, required = true, placeholder = "{{ \$json.answer }}"),
            ParamSpec("expected", "Expected answer", ParamType.Multiline, placeholder = "{{ \$json.expected }}"),
            ParamSpec("metric", "How to check", ParamType.Select, default = "similar", options = persistentListOf(
                ParamOption("exact", "Exactly the same (ignoring case and spaces)"),
                ParamOption("contains", "Contains the expected words"),
                ParamOption("similar", "Similar text (0 to 1)"),
                ParamOption("json", "Same values in the JSON fields"),
                ParamOption("judge", "AI judge: is it correct? (1 to 5)"),
            )),
            ParamSpec("passAt", "Pass at score", ParamType.Number, default = 0.8,
                hint = "0 to 1 for the phone checks. For the AI judge, 4 means good or better."),
            ParamSpec("criteria", "What a good answer has", ParamType.Multiline, showWhen = mapOf("metric" to listOf("judge")),
                placeholder = "Polite, in Hinglish, gives the right price, no made-up delivery dates"),
        ) + AiSlots.modelParams().map { it.copy(required = false, advanced = false, showWhen = mapOf("metric" to listOf("judge"))) }).toImmutableList(),
        keywords = listOf("evaluation", "evaluate", "test", "score", "grade", "accuracy", "quality", "judge", "compare answers").toImmutableList(),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val metric = ctx.resolved().string("metric", "similar")
        val judge = if (metric == "judge") OneShot.of(ctx, factory) else null
        val passed = mutableListOf<FlowData>()
        val failed = mutableListOf<FlowData>()
        ctx.input.forEachIndexed { index, item ->
            val row = ctx.resolvedFor(index)
            val actual = row.string("actual", "")
            val expected = row.string("expected", "")
            var reason = ""
            val score: Double = when (metric) {
                "exact" -> if (Eval.norm(actual) == Eval.norm(expected)) 1.0 else 0.0
                "contains" -> Eval.containsScore(actual, expected)
                "json" -> Eval.jsonScore(actual, expected)
                "judge" -> {
                    val r = judge!!.ask(
                        "You grade answers. 5 = fully correct and complete, 1 = wrong. Be strict about facts and numbers." +
                            row.string("criteria", "").let { if (it.isBlank()) "" else "\nA good answer: $it" },
                        "Grade the answer in the data.", "EXPECTED:\n$expected\n\nANSWER:\n$actual",
                        mapOf("type" to "object", "properties" to mapOf("score" to mapOf("type" to "number"), "reason" to mapOf("type" to "string")), "required" to listOf("score")),
                    )
                    val m = Values.asMap(r.structured)
                    reason = m["reason"]?.toString().orEmpty()
                    ((m["score"] as? Number)?.toDouble() ?: 1.0).coerceIn(1.0, 5.0)
                }
                else -> Eval.similarity(actual, expected)
            }
            val passAt = row.double("passAt", if (metric == "judge") 4.0 else 0.8)
            val ok = score >= passAt
            val out = item.copy(json = item.json + ("evaluation" to buildMap {
                put("score", Math.round(score * 1000) / 1000.0); put("passed", ok); put("metric", metric)
                if (reason.isNotEmpty()) put("reason", reason)
            }))
            if (ok) passed += out else failed += out
        }
        if (ctx.input.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "there is nothing to check")
        return StepResult(mapOf(0 to passed.toList(), 1 to failed.toList()))
    }
}

/** The phone-side scores, kept pure for tests. */
object Eval {
    fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ").trimEnd('.', '!', '?')

    /** Share of the expected words that appear in the answer. */
    fun containsScore(actual: String, expected: String): Double {
        val words = norm(expected).split(' ').filter { it.length > 1 }.distinct()
        if (words.isEmpty()) return if (actual.isBlank()) 1.0 else 0.0
        val a = norm(actual)
        return words.count { a.contains(it) }.toDouble() / words.size
    }

    /** 1 minus the edit distance over the longer length, on normalised text. */
    fun similarity(actual: String, expected: String): Double {
        val a = norm(actual).take(2_000); val b = norm(expected).take(2_000)
        if (a.isEmpty() && b.isEmpty()) return 1.0
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return 1.0 - prev[b.length].toDouble() / maxOf(a.length, b.length)
    }

    /** Share of the expected JSON fields whose value matches in the answer. */
    fun jsonScore(actual: String, expected: String): Double {
        val e = parse(expected) ?: return 0.0
        val a = parse(actual) ?: return 0.0
        if (e.isEmpty()) return 1.0
        return e.count { (k, v) -> norm(str(v)) == norm(str(a[k])) }.toDouble() / e.size
    }

    /** 285 and 285.0 are the same value. */
    private fun str(v: Any?): String = if (v is Number && v.toDouble() == Math.floor(v.toDouble()) && !v.toDouble().isInfinite()) v.toLong().toString() else v?.toString().orEmpty()

    private fun parse(s: String): Map<String, Any?>? = AiSlots.asObject(s.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
}
