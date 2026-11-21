package com.kaivoflow.core.ai.memory

import com.kaivoflow.core.ai.flowedit.AssistantCatalog
import com.kaivoflow.core.ai.flowedit.AssistantTurn
import com.kaivoflow.core.ai.flowedit.FlowDraft
import com.kaivoflow.core.ai.ScriptedModel
import com.kaivoflow.core.ai.call
import com.kaivoflow.core.ai.say
import com.kaivoflow.core.engine.NodeRegistry
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.Lifecycle
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeRole
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.StepCategory
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodicMemoryTest {

    private class FakeExecutor(override val spec: NodeSpec) : StepExecutor {
        override suspend fun execute(context: StepContext): StepResult = StepResult(mapOf(0 to context.input))
    }

    private val specs = listOf(
        NodeSpec(
            id = "device.notify",
            title = "Notify",
            category = StepCategory.Device,
            categoryPath = "",
            subtitle = "",
            iconKey = "icon",
            kind = NodeKind.Action,
            role = NodeRole.Main,
            lifecycle = Lifecycle.Stable,
            keywords = persistentListOf(),
            params = persistentListOf(),
            outputs = 1,
            outputLabels = persistentListOf(),
        ),
    )
    private val catalog = AssistantCatalog(NodeRegistry(specs.map { FakeExecutor(it) }))

    @Test
    fun storeRemembersAndRetrievesByQuery() = runBlocking {
        val store = InMemoryEpisodicMemoryStore()

        store.remember("User prefers Telegram alerts instead of SMS", category = "preference", tags = listOf("telegram", "alerts"))
        store.remember("Always set battery check threshold to 15%", category = "rule", tags = listOf("battery"))
        store.remember("Workflows for morning commute use geofence triggers", category = "pattern", tags = listOf("commute", "geofence"))

        // Query for telegram
        val telegramResults = store.search("telegram alerts")
        assertFalse(telegramResults.isEmpty())
        assertTrue(telegramResults.first().content.contains("Telegram alerts"))

        // Query for battery
        val batteryResults = store.search("battery")
        assertFalse(batteryResults.isEmpty())
        assertTrue(batteryResults.first().content.contains("battery check threshold"))
    }

    @Test
    fun recallToolReturnsFormattedLearnings() = runBlocking {
        val store = InMemoryEpisodicMemoryStore()
        store.remember("User prefers dark mode notifications", category = "preference")

        val tools = RecallMemoryTools(store)
        val recall = tools.all.first { it.name == "recall_memory" }

        val outcome = recall.execute(mapOf("query" to "notifications"))
        assertFalse(outcome.isError)
        assertTrue(outcome.text.contains("Retrieved Past Learnings"))
        assertTrue(outcome.text.contains("User prefers dark mode notifications"))
    }

    @Test
    fun rememberToolSavesNewPreference() = runBlocking {
        val store = InMemoryEpisodicMemoryStore()
        val tools = RecallMemoryTools(store)
        val remember = tools.all.first { it.name == "remember_preference" }

        val outcome = remember.execute(mapOf("preference" to "Always silence notifications after 10 PM", "category" to "rule"))
        assertFalse(outcome.isError)
        assertTrue(outcome.text.contains("Saved to long-term memory"))

        val all = store.all()
        assertEquals(1, all.size)
        assertEquals("Always silence notifications after 10 PM", all[0].content)
        assertEquals("rule", all[0].category)
    }

    @Test
    fun assistantTurnUsesRecallMemory() = runBlocking {
        val store = InMemoryEpisodicMemoryStore()
        store.remember("User preferred channel is Telegram bot", category = "preference")

        // Coordinator model calls recall_memory then answers
        val model = ScriptedModel(
            call("recall_memory", mapOf("query" to "user channel preference")),
            say("Based on your preferences, I will configure the alert to use Telegram bot."),
        )

        val turn = AssistantTurn(
            model = model,
            catalog = catalog,
            episodicStore = store,
        )

        val result = turn.run(
            prompt = "Where should my notification go?",
            base = null,
            history = emptyList(),
        )

        assertFalse(result.text.isBlank())
        assertTrue(result.text.contains("Telegram bot"))
    }
}
