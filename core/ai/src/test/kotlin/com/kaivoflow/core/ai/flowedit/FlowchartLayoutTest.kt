package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StreamEdge
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The chat used to draw an arrow between every two cards; a Flow whose Steps were not connected looked connected. */
class FlowchartLayoutTest {
    // The exact Flow from the real chat: two unconnected notifications listed first, then Trigger -> location.
    private val flow = Flow(
        id = "f", name = "New Flow",
        steps = persistentListOf(
            StepNode(id = "n1", type = "device.notify", name = "Low Battery Alert"),
            StepNode(id = "n2", type = "device.notify", name = "Low Battery Alert 2"),
            StepNode(id = "t", type = "spark.battery", name = "Battery Low Trigger"),
            StepNode(id = "l", type = "device.location", name = "Get Current Location"),
        ),
        streams = persistentListOf(StreamEdge("e", "t", "l")),
    )

    @Test fun `only real connections get an arrow and unconnected Steps are listed apart`() {
        val layout = FlowchartLayout.of(MermaidWorkflowCodec.parseStructure(MermaidWorkflowCodec.toMermaid(flow)))
        val ids = layout.rows.map { it.node.id }
        assertEquals(listOf("t", "l", "n1", "n2"), ids)
        assertEquals("", layout.rows[0].arrowToNext) // trigger -> location is real
        assertNull("no arrow from location to the stray notification", layout.rows[1].arrowToNext)
        assertNull(layout.rows[2].arrowToNext)
        assertEquals(2, layout.firstUnreachable)
        assertTrue(layout.rows[2].unreachable && layout.rows[2].noInput)
    }

    @Test fun `list views order Steps by run order and only join connected neighbours`() {
        assertEquals(listOf("t", "l", "n1", "n2"), FlowchartLayout.runOrder(flow).map { it.id })
        assertTrue(FlowchartLayout.connects(flow, "t", "l"))
        assertEquals(setOf("n1", "n2"), FlowchartLayout.unreachable(flow))
    }

    @Test fun `a branch shows where each port goes`() {
        val branched = Flow(
            id = "b", name = "b",
            steps = persistentListOf(
                StepNode(id = "t", type = "spark.manual", name = "Start"),
                StepNode(id = "i", type = "flow.if", name = "Check"),
                StepNode(id = "y", type = "device.notify", name = "Yes"),
                StepNode(id = "n", type = "device.notify", name = "No"),
            ),
            streams = persistentListOf(StreamEdge("1", "t", "i"), StreamEdge("2", "i", "y", 0), StreamEdge("3", "i", "n", 1)),
        )
        val rows = FlowchartLayout.of(MermaidWorkflowCodec.parseStructure(MermaidWorkflowCodec.toMermaid(branched))).rows
        val check = rows.first { it.node.id == "i" }
        // one branch is drawn as the arrow to the next card, the other is written on the card
        assertEquals(1, check.otherTargets.size)
        assertTrue(rows.none { it.unreachable })
    }

    @Test fun `the diagram a model really wrote is read in full, nodes defined inline included`() {
        // Word for word from the live phone run: nodes defined on the edge lines, an emoji in every label, a labelled branch.
        val mermaid = """
            ```mermaid
            flowchart TD
            step_d167d5["⚡ Battery Low Trigger"] --> step_592ba7["📱 Get Location"]
            step_592ba7 --> step_9173fa["🚦 Check Home Location"]
            step_9173fa -- True --> step_d53952["🔔 Send Battery Alert"]
            ```
        """.trimIndent()
        val g = MermaidWorkflowCodec.parseStructure(mermaid)
        assertEquals(listOf("Battery Low Trigger", "Get Location", "Check Home Location", "Send Battery Alert"), g.nodes.map { it.label })
        assertEquals(3, g.edges.size)
        assertEquals("True", g.edges.last().portLabel)
        assertTrue(g.nodes.first().isTrigger)
        assertTrue(g.nodes[2].isBranching)
        // a label without "(type)" does not pretend to be a type
        assertTrue(g.nodes.all { it.type.isEmpty() })
        val rows = FlowchartLayout.of(g).rows
        assertEquals(4, rows.size)
        assertTrue(rows.dropLast(1).all { it.arrowToNext != null })
        assertTrue(rows.none { it.unreachable })
    }

    @Test fun `chained edges on one line and pipe labels are understood`() {
        val g = MermaidWorkflowCodec.parseStructure("flowchart TD\nA[\"⚡ Start (spark.manual)\"] --> B{\"Check\"} -->|false| C[\"Done\"]")
        assertEquals(listOf("A", "B", "C"), g.nodes.map { it.id })
        assertEquals("spark.manual", g.nodes[0].type)
        assertEquals(listOf("A" to "B", "B" to "C"), g.edges.map { it.fromId to it.toId })
        assertEquals("false", g.edges[1].portLabel)
    }
}
