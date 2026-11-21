package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StreamEdge
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import java.util.UUID

/**
 * Encodes and decodes KaivoFlow workflows into concise Mermaid flowchart syntax,
 * adapted from the reference visual workflow architecture (mermaidStringify).
 *
 * Consumes up to 70% fewer tokens than raw JSON while providing clear visual topologies
 * for LLM reasoning, workflow validation, and interactive chat rendering.
 */
object MermaidWorkflowCodec {

    data class ParsedMermaidNode(
        val id: String,
        val label: String,
        val type: String,
        val isTrigger: Boolean,
        val isBranching: Boolean,
        val shape: String, // "rect", "diamond", "circle"
    )

    data class ParsedMermaidEdge(
        val fromId: String,
        val toId: String,
        val portLabel: String? = null,
        val isDotted: Boolean = false,
    )

    data class ParsedMermaidGraph(
        val title: String = "Workflow",
        val nodes: List<ParsedMermaidNode> = emptyList(),
        val edges: List<ParsedMermaidEdge> = emptyList(),
    )

    /**
     * Generates a Mermaid flowchart TD diagram from a [Flow].
     */
    fun toMermaid(flow: Flow, catalog: AssistantCatalog? = null): String = buildString {
        appendLine("```mermaid")
        appendLine("graph TD")
        if (flow.steps.isEmpty()) {
            appendLine("  empty[\"Empty Flow\"]")
            appendLine("```")
            return@buildString
        }

        // 1. Declare Nodes with semantic shapes matching reference system
        flow.steps.forEach { step ->
            val spec = catalog?.spec(step.type)
            val isTrigger = spec?.isTrigger ?: (step.type.startsWith("spark.") || step.isTrigger)
            val isBranching = (spec?.outputs ?: 1) > 1 || step.type == "flow.if" || step.type == "flow.switch"
            val safeName = step.name.replace("\"", "'").replace("\n", " ").trim()
            val icon = when {
                isTrigger -> "⚡ "
                isBranching -> "❓ "
                step.type.startsWith("device.") -> "📱 "
                step.type.startsWith("net.") || step.type.startsWith("app.") -> "🌐 "
                step.type.startsWith("ai.") -> "🤖 "
                else -> ""
            }
            val label = "$icon$safeName (${step.type})"
            if (isBranching) {
                appendLine("  ${step.id}{\"$label\"}")
            } else {
                appendLine("  ${step.id}[\"$label\"]")
            }
        }

        // 2. Declare Edges with port discriminators
        flow.streams.forEach { stream ->
            val fromSpec = catalog?.spec(flow.step(stream.fromStepId)?.type.orEmpty())
            val portLabel = if (stream.fromPort != 0 || (fromSpec?.outputs ?: 1) > 1) {
                val name = fromSpec?.outputLabels?.getOrNull(stream.fromPort) ?: "port ${stream.fromPort}"
                " -- \"$name\" --> "
            } else {
                " --> "
            }
            appendLine("  ${stream.fromStepId}$portLabel${stream.toStepId}")
        }
        append("```")
    }

    /**
     * Fast parsing of Mermaid text into a lightweight structured graph for Compose UI rendering.
     */
    fun parseStructure(mermaidText: String): ParsedMermaidGraph {
        val clean = mermaidText
            .replace("```mermaid", "")
            .replace("```", "")
            .trim()

        val lines = clean.lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.startsWith("graph") &&
                    !line.startsWith("flowchart") &&
                    !line.startsWith("%%") &&
                    !line.startsWith("subgraph") &&
                    line != "end"
            }

        val nodeRegex = Regex("""^([a-zA-Z0-9_-]+)\s*(\[|\{|\()\"?([^"\]\)\}]*)\"?(\]|\}|\))""")
        val edgeRegex = Regex("""^([a-zA-Z0-9_-]+)\s*(?:--\s*\"?([^"-]*)\"?\s*-->|-->|-\.\s*\"?([^"-]*)\"?\s*\.->|-\.->)\s*([a-zA-Z0-9_-]+)""")

        val nodes = LinkedHashMap<String, ParsedMermaidNode>()
        val edges = mutableListOf<ParsedMermaidEdge>()

        lines.forEach { line ->
            val edgeMatch = edgeRegex.find(line)
            if (edgeMatch != null) {
                val from = edgeMatch.groupValues[1]
                val solidLabel = edgeMatch.groupValues[2].trim()
                val dottedLabel = edgeMatch.groupValues[3].trim()
                val to = edgeMatch.groupValues[4]
                val label = solidLabel.ifBlank { dottedLabel.ifBlank { null } }
                val isDotted = line.contains("-.")
                edges.add(ParsedMermaidEdge(from, to, label, isDotted))
                return@forEach
            }

            val nodeMatch = nodeRegex.find(line)
            if (nodeMatch != null) {
                val id = nodeMatch.groupValues[1]
                val shapeOpen = nodeMatch.groupValues[2]
                val rawLabel = nodeMatch.groupValues[3].trim()
                val shape = if (shapeOpen == "{") "diamond" else "rect"
                val typeFromLabel = rawLabel.substringAfterLast('(').substringBeforeLast(')').trim()
                val title = rawLabel.substringBeforeLast('(').trim()
                val isTrigger = rawLabel.contains("⚡") || typeFromLabel.startsWith("spark.")
                val isBranching = shape == "diamond" || rawLabel.contains("❓")
                nodes[id] = ParsedMermaidNode(
                    id = id,
                    label = title.ifBlank { id },
                    type = typeFromLabel,
                    isTrigger = isTrigger,
                    isBranching = isBranching,
                    shape = shape,
                )
            }
        }

        return ParsedMermaidGraph(
            nodes = nodes.values.toList(),
            edges = edges,
        )
    }

    /**
     * Parses a Mermaid flowchart string back into a KaivoFlow [Flow].
     * Supports node definitions like `s1["Title (type)"]` and connections `s1 --> s2`.
     */
    fun fromMermaid(
        mermaidText: String,
        catalog: AssistantCatalog,
        flowName: String = "Flow from Mermaid",
        newId: () -> String = { UUID.randomUUID().toString() },
        clock: () -> Long = System::currentTimeMillis,
    ): Flow? {
        val parsed = parseStructure(mermaidText)
        if (parsed.nodes.isEmpty()) return null

        val steps = LinkedHashMap<String, StepNode>()
        val streams = mutableListOf<StreamEdge>()
        var yOffset = 0f

        parsed.nodes.forEach { n ->
            val canonicalType = catalog.canonicalId(n.type) ?: "flow.noop"
            val cleanTitle = n.label.replace("⚡", "").replace("❓", "").replace("📱", "").replace("🌐", "").replace("🤖", "").trim()
            val finalName = cleanTitle.ifEmpty { catalog.spec(canonicalType)?.title ?: n.id }
            val step = StepNode(
                id = n.id,
                type = canonicalType,
                name = finalName,
                params = emptyMap<String, Any?>().toImmutableMap(),
                x = 100f,
                y = yOffset,
            )
            steps[n.id] = step
            yOffset += 160f
        }

        parsed.edges.forEach { edge ->
            val fromStep = steps[edge.fromId]
            val fromSpec = fromStep?.let { catalog.spec(it.type) }
            val portIndex = if (edge.portLabel != null && fromSpec != null) {
                val idx = fromSpec.outputLabels.indexOfFirst { it.equals(edge.portLabel, ignoreCase = true) }
                if (idx >= 0) idx else 0
            } else 0

            streams.add(
                StreamEdge(
                    id = "stream_${newId().take(6)}",
                    fromStepId = edge.fromId,
                    toStepId = edge.toId,
                    fromPort = portIndex,
                )
            )
        }

        return Flow(
            id = "flow_${newId().take(8)}",
            name = flowName,
            steps = steps.values.toImmutableList(),
            streams = streams.toImmutableList(),
            createdAt = clock(),
            updatedAt = clock(),
        )
    }
}
