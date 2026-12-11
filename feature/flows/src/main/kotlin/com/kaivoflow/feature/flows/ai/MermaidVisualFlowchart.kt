package com.kaivoflow.feature.flows.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.ai.flowedit.FlowchartLayout
import com.kaivoflow.core.ai.flowedit.MermaidWorkflowCodec
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoTheme

/**
 * Interactive visual flowchart card for Mermaid diagrams in AI chat messages.
 * Parses Mermaid flowchart syntax into visual node cards with directed connection arrows
 * and port labels, matching the reference visual workflow experience.
 */
@Composable
fun MermaidVisualFlowchartCard(
    mermaidCode: String,
    modifier: Modifier = Modifier,
) {
    val colors = KaivoTheme.colors
    var showRawCode by remember { mutableStateOf(false) }

    val graph = remember(mermaidCode) {
        MermaidWorkflowCodec.parseStructure(mermaidCode)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF14141A))
            .border(1.dp, Color(0xFF262634), RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        // Card Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(colors.royalGold.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        KaivoIcons.icon("sparkles"),
                        contentDescription = null,
                        tint = colors.royalGold,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = "Workflow Topology",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = colors.inkPrimary,
                        fontSize = 13.sp,
                    ),
                )
            }

            // View toggle: Diagram vs Code
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1E1E28))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (!showRawCode) colors.royalGold.copy(alpha = 0.2f) else Color.Transparent)
                        .clickable { showRawCode = false }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "Visual",
                        fontSize = 11.sp,
                        fontWeight = if (!showRawCode) FontWeight.Bold else FontWeight.Normal,
                        color = if (!showRawCode) colors.royalGold else colors.inkSecondary,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (showRawCode) colors.royalGold.copy(alpha = 0.2f) else Color.Transparent)
                        .clickable { showRawCode = true }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "Mermaid",
                        fontSize = 11.sp,
                        fontWeight = if (showRawCode) FontWeight.Bold else FontWeight.Normal,
                        color = if (showRawCode) colors.royalGold else colors.inkSecondary,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (showRawCode || graph.nodes.isEmpty()) {
            // Raw Mermaid Syntax View
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0D0D12), RoundedCornerShape(8.dp))
                    .border(1.dp, Color(0xFF22222E), RoundedCornerShape(8.dp))
                    .padding(10.dp)
                    .horizontalScroll(rememberScrollState()),
            ) {
                Text(
                    text = mermaidCode.trim(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Color(0xFFCAD4E0),
                    lineHeight = 18.sp,
                )
            }
        } else {
            // Structured Visual Flowchart View
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(0.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Run order from the Trigger; an arrow only where a real connection exists (see FlowchartLayout).
                val layout = FlowchartLayout.of(graph)
                layout.rows.forEachIndexed { index, row ->
                    if (index == layout.firstUnreachable) {
                        Text(
                            text = "Not connected to the Trigger, so these never run:",
                            color = Color(0xFFF87171),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
                        )
                    }
                    VisualNodeCard(node = row.node, warning = when {
                        row.unreachable && row.noInput -> "NOT CONNECTED"
                        row.unreachable -> "NEVER RUNS"
                        else -> null
                    })
                    row.otherTargets.forEach { t ->
                        Text(
                            text = "↳ goes to ${t.label}" + (t.port?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""),
                            color = colors.inkSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 3.dp),
                        )
                    }
                    val arrow = row.arrowToNext
                    if (arrow != null) {
                        FlowConnectorArrow(portLabel = arrow.ifBlank { null }, isDotted = false)
                    } else if (index < layout.rows.lastIndex) {
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun VisualNodeCard(node: MermaidWorkflowCodec.ParsedMermaidNode, warning: String? = null) {
    val colors = KaivoTheme.colors

    val borderColor = when {
        warning != null -> Color(0xFFF87171)
        node.isTrigger -> colors.royalGold
        node.isBranching -> Color(0xFFF59E0B) // Amber
        node.type.startsWith("net.") || node.type.startsWith("app.") -> Color(0xFF38BDF8) // Sky
        node.type.startsWith("ai.") -> Color(0xFFA855F7) // Purple
        else -> Color(0xFF3B82F6) // Blue
    }

    val iconText = when {
        node.isTrigger -> "⚡"
        node.isBranching -> "❓"
        node.type.startsWith("device.") -> "📱"
        node.type.startsWith("net.") || node.type.startsWith("app.") -> "🌐"
        node.type.startsWith("ai.") -> "🤖"
        else -> "⚙️"
    }

    val badgeText = when {
        warning != null -> warning
        node.isTrigger -> "TRIGGER"
        node.isBranching -> "BRANCH"
        else -> "STEP"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1A1A24))
            .border(1.dp, borderColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Node Type Icon
        Text(
            text = iconText,
            fontSize = 18.sp,
        )

        // Node Title & Type
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = node.label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = colors.inkPrimary,
                    fontSize = 13.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (node.type.isNotBlank()) {
                Text(
                    text = node.type,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = colors.inkSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Badge Pill
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(borderColor.copy(alpha = 0.15f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    color = borderColor,
                    fontSize = 9.sp,
                ),
            )
        }
    }
}

@Composable
private fun FlowConnectorArrow(
    portLabel: String?,
    isDotted: Boolean,
) {
    val colors = KaivoTheme.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(vertical = 2.dp),
    ) {
        if (!portLabel.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFF262634))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(
                    text = portLabel,
                    fontSize = 9.sp,
                    color = colors.royalGold,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        Text(
            text = if (isDotted) "⋮" else "↓",
            color = Color(0xFF6B7280),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
