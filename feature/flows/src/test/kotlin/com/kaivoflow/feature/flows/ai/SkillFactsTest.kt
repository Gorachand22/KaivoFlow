package com.kaivoflow.feature.flows.ai

import com.kaivoflow.core.ai.ChatMessage
import com.kaivoflow.core.ai.skills.BuiltInSkills
import com.kaivoflow.core.engine.ScopeBuilder
import com.kaivoflow.core.engine.SparkSamples
import com.kaivoflow.core.expressions.KaivoExpressionEvaluator
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.nodes.NodeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A skill that teaches a wrong name makes the assistant build a broken Flow and believe it is right. Every concrete fact the
 * built-in skills state is checked here against the real catalog, the real samples and the real expression engine.
 */
class SkillFactsTest {
    private val registry = NodeCatalog.registry()
    private val all = BuiltInSkills.defaultSkills.joinToString("\n") { it.instructions }

    @Test fun `every Step id a skill names exists`() {
        val ids = Regex("`([a-z]+\\.[a-z_.]+)`").findAll(all).map { it.groupValues[1] }.toSet()
        assertTrue(ids.size >= 8)
        ids.forEach { assertTrue("skills name `$it`, which is not a Step", registry.spec(it) != null) }
    }

    @Test fun `the settings the skills name are real settings of those Steps`() {
        val claims = mapOf(
            "spark.battery" to listOf("threshold", "alsoWhenCharging"),
            "device.location" to listOf("outputField"),
            "device.notify" to listOf("mode", "title", "body", "text", "channel", "deepLink"),
            "code.javascript" to listOf("mode", "code"),
            "flow.if" to listOf("combinator", "conditions"),
            "net.http" to listOf("url", "method", "query", "headers", "auth", "body", "bodyKind", "form", "timeoutSeconds", "ignoreHttpErrors", "splitItems", "outputField"),
        )
        claims.forEach { (id, keys) ->
            val have = registry.spec(id)!!.params.map { it.key }.toSet()
            keys.forEach { assertTrue("$id has no setting $it", it in have) }
        }
        assertEquals(listOf("true", "false"), registry.spec("flow.if")!!.outputLabels.toList())
        assertTrue(registry.spec("spark.geofence")!!.isTrigger)
        assertEquals(listOf("quiet", "default", "urgent"), registry.spec("device.notify")!!.params.first { it.key == "channel" }.options.map { it.value })
    }

    @Test fun `the output fields the skills promise are what the samples produce`() {
        val battery = SparkSamples.payload(StepNode(id = "b", type = "spark.battery", name = "b"), 0L, "", "test").keys
        assertTrue(battery.containsAll(listOf("level", "isCharging", "temperature", "timestamp")))
        val hook = SparkSamples.payload(StepNode(id = "w", type = "spark.webhook", name = "w"), 0L, "", "test").keys
        assertTrue(hook.containsAll(listOf("body", "headers", "query", "params", "path", "method", "timestamp")))
    }

    @Test fun `the operator names in the skills are real operators`() {
        val ops = com.kaivoflow.core.nodes.Operator.values().map { op -> op.name.lowercase() }.toSet()
        Regex("\"operator\": \"(\\w+)\"").findAll(all).map { it.groupValues[1].lowercase() }.forEach { assertTrue("unknown operator $it", it in ops) }
    }

    @Test fun `the expressions the skills teach evaluate the way they say`() {
        val eval = KaivoExpressionEvaluator()
        val scope = ScopeBuilder(
            flowVars = mapOf("HOME" to "x"), runId = "r",
            stepOutputs = mapOf("b" to listOf(FlowData(json = mapOf("level" to 12)))),
            stepNames = mapOf("b" to "Battery Low"),
            clock = { 1_795_000_000_000 }, flowId = "f1", flowName = "Flow",
        ).build(listOf(FlowData(json = mapOf("location" to mapOf("latitude" to 20.29), "nickname" to null, "name" to "Asha"))))
        fun ev(t: String) = eval.interpolate(t, scope)
        assertEquals(12, (ev("{{ \$step(\"Battery Low\").first.level }}") as Number).toInt())
        assertEquals(20.29, (ev("{{ \$json.location.latitude }}") as Number).toDouble(), 0.0)
        assertEquals("Asha", ev("{{ \$json.nickname ?? \$json.name }}"))
        assertEquals("x", ev("{{ \$vars.HOME }}"))
        assertEquals("f1", ev("{{ \$run.flowId }}"))
        assertTrue((ev("{{ \$now }}") as String).matches(Regex("\\d{4}-\\d\\d-\\d\\dT.*Z")))
        assertEquals(1_795_000_000_000L, (ev("{{ \$run.timestamp }}") as Number).toLong())
        // the form the assistant used to be taught does not work, which is why it is gone from every prompt
        assertNull(ev("{{ \$step(\"Battery Low\").json.level }}"))
        assertFalse(all.contains(").json."))
    }

    @Test fun `the work record of a turn reaches the next turn`() {
        val msg = AiChatMessage(
            sender = MessageSender.Assistant, text = "Built it.",
            thought = AiThoughtTrace(steps = listOf(
                AiActivityStep(label = "Adding step >", resultJson = "Added step id=step_1 (device.notify)", callId = "c1"),
                AiActivityStep(label = "check_flow >", resultJson = "No problems found.", callId = "c2"),
                AiActivityStep(label = "Auto-continuing", resultJson = null),
            )),
        )
        val h = TurnDigest.history(listOf(AiChatMessage(sender = MessageSender.User, text = "make it"), msg))
        assertEquals(listOf(ChatMessage.user("make it").text), h.take(1).map { it.text })
        val text = h[1].text
        assertTrue(text.startsWith("Built it."))
        assertTrue(text.contains("- Adding step: Added step id=step_1 (device.notify)"))
        assertTrue(text.contains("- check_flow: No problems found."))
        assertFalse("notices are not tool work", text.contains("Auto-continuing"))
    }
}
