package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.engine.NodeRegistry
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StreamEdge
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MermaidWorkflowCodecTest {

    private fun mockExecutor(spec: NodeSpec) = object : StepExecutor {
        override val spec = spec
        override suspend fun execute(context: StepContext): StepResult = StepResult()
    }

    private val manualTriggerSpec = NodeSpec(
        id = "spark.manual",
        title = "Manual Trigger",
        category = StepCategory.Trigger,
        subtitle = "Starts a flow when tapped",
        iconKey = "spark",
        kind = NodeKind.Trigger,
    )

    private val notifySpec = NodeSpec(
        id = "device.notify",
        title = "Send Notification",
        category = StepCategory.Device,
        subtitle = "Shows a push notification",
        iconKey = "notify",
    )

    private val ifSpec = NodeSpec(
        id = "flow.if",
        title = "If Condition",
        category = StepCategory.Logic,
        subtitle = "Branches based on a condition",
        iconKey = "if",
        outputs = 2,
        outputLabels = persistentListOf("true", "false"),
    )

    private val registry = NodeRegistry(
        listOf(
            mockExecutor(manualTriggerSpec),
            mockExecutor(notifySpec),
            mockExecutor(ifSpec),
        )
    )

    private val catalog = AssistantCatalog(registry)

    @Test
    fun `toMermaid generates valid mermaid markdown with shapes and port labels`() {
        val flow = Flow(
            id = "flow-1",
            name = "Battery Notification Flow",
            steps = persistentListOf(
                StepNode(id = "s1", type = "spark.manual", name = "Start"),
                StepNode(id = "s2", type = "flow.if", name = "Check Condition"),
                StepNode(id = "s3", type = "device.notify", name = "Alert User"),
            ),
            streams = persistentListOf(
                StreamEdge("e1", "s1", "s2"),
                StreamEdge("e2", "s2", "s3", fromPort = 0),
            ),
        )

        val mermaid = MermaidWorkflowCodec.toMermaid(flow, catalog)
        assertTrue(mermaid.startsWith("```mermaid"))
        assertTrue(mermaid.contains("graph TD"))
        assertTrue(mermaid.contains("s1[\"⚡ Start (spark.manual)\"]"))
        assertTrue(mermaid.contains("s2{\"❓ Check Condition (flow.if)\"}"))
        assertTrue(mermaid.contains("s3[\"📱 Alert User (device.notify)\"]"))
        assertTrue(mermaid.contains("s1 --> s2"))
        assertTrue(mermaid.contains("s2 -- \"true\" --> s3"))
        assertTrue(mermaid.endsWith("```"))
    }

    @Test
    fun `fromMermaid parses mermaid diagram into full Flow graph`() {
        val mermaid = """
            ```mermaid
            graph TD
              s1["⚡ Start (spark.manual)"]
              s2{"❓ Check Condition (flow.if)"}
              s3["📱 Alert User (device.notify)"]
              s1 --> s2
              s2 -- "true" --> s3
            ```
        """.trimIndent()

        val flow = MermaidWorkflowCodec.fromMermaid(mermaid, catalog, flowName = "Imported Flow")
        assertNotNull(flow)
        assertEquals("Imported Flow", flow!!.name)
        assertEquals(3, flow.steps.size)
        assertEquals(2, flow.streams.size)

        val s1 = flow.steps.first { it.id == "s1" }
        assertEquals("spark.manual", s1.type)
        assertEquals("Start", s1.name)

        val s2 = flow.steps.first { it.id == "s2" }
        assertEquals("flow.if", s2.type)

        val edge2 = flow.streams.first { it.fromStepId == "s2" }
        assertEquals("s3", edge2.toStepId)
        assertEquals(0, edge2.fromPort)
    }
}
