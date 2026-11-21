package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StreamEdge
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import java.util.UUID

/**
 * Encodes and decodes KaivoFlow workflows into concise Mermaid flowchart syntax.
 * Consumes up to 70% fewer tokens than raw JSON while providing clear visual topologies
 * for LLM reasoning and interactive chat rendering.
 */
object MermaidWorkflowCodec {

    fun toMermaid(flow: Flow, catalog: AssistantCatalog? = null): String = buildString {
        appendLine("```mermaid")
        appendLine("graph TD")
        if (flow.steps.isEmpty()) {
            appendLine("  empty[\"Empty Flow\"]")
            appendLine("```")
            return@buildString
        }

        // 1. Declare Nodes with semantic shapes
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
        val clean = mermaidText
            .replace("```mermaid", "")
            .replace("```", "")
            .trim()

        val lines = clean.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("graph") }
        if (lines.isEmpty()) return null

        val nodeRegex = Regex("""^([a-zA-Z0-9_-]+)\s*(\[|\{|\()\"?([^"\]\)\}]*)\"?(\]|\}|\))""")
        val edgeRegex = Regex("""^([a-zA-Z0-9_-]+)\s*(?:--\s*\"?([^"-]*)\"?\s*-->|-->)\s*([a-zA-Z0-9_-]+)""")

        val steps = LinkedHashMap<String, StepNode>()
        val streams = mutableListOf<StreamEdge>()

        var yOffset = 0f

        lines.forEach { line ->
            // Try matching edge
            val edgeMatch = edgeRegex.find(line)
            if (edgeMatch != null) {
                val fromId = edgeMatch.groupValues[1]
                val portLabel = edgeMatch.groupValues[2].trim()
                val toId = edgeMatch.groupValues[3]
                val fromStep = steps[fromId]
                val fromSpec = fromStep?.let { catalog.spec(it.type) }
                val portIndex = if (portLabel.isNotEmpty() && fromSpec != null) {
                    val idx = fromSpec.outputLabels.indexOfFirst { it.equals(portLabel, ignoreCase = true) }
                    if (idx >= 0) idx else 0
                } else 0

                streams.add(
                    StreamEdge(
                        id = "stream_${newId().take(6)}",
                        fromStepId = fromId,
                        toStepId = toId,
                        fromPort = portIndex,
                    )
                )
                return@forEach
            }

            // Try matching node definition
            val nodeMatch = nodeRegex.find(line)
            if (nodeMatch != null) {
                val rawId = nodeMatch.groupValues[1]
                val rawLabel = nodeMatch.groupValues[3].trim()

                // Parse type and name e.g. "⚡ Battery Trigger (spark.battery)"
                val typeFromLabel = rawLabel.substringAfterLast('(').substringBeforeLast(')').trim()
                val canonicalType = catalog.canonicalId(typeFromLabel) ?: "flow.noop"
                val name = rawLabel.substringBeforeLast('(').replace("⚡", "").replace("❓", "").replace("📱", "").replace("🌐", "").replace("🤖", "").trim().ifEmpty {
                    catalog.spec(canonicalType)?.title ?: rawId
                }

                val step = StepNode(
                    id = rawId,
                    type = canonicalType,
                    name = name,
                    params = emptyMap<String, Any?>().toImmutableMap(),
                    x = 100f,
                    y = yOffset,
                )
                steps[rawId] = step
                yOffset += 160f
            }
        }

        if (steps.isEmpty()) return null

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
