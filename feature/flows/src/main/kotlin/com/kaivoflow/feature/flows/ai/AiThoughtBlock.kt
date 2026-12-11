package com.kaivoflow.feature.flows.ai

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoTheme

/**
 * The agent's work as one calm timeline: what it is doing now at the top, then every step in order on a rail, each step
 * sliding in as it starts. While the turn runs the timeline is open; when it ends it folds into "Worked for 12s · 6 steps".
 * Parallel sub-agents show as small chips; a tap opens that worker's own live timeline.
 */
@Composable
fun AiThoughtBlock(
    thought: AiThoughtTrace,
    modifier: Modifier = Modifier,
    initialExpanded: Boolean = false,
) {
    val colors = KaivoTheme.colors
    val live = thought.isActive
    // Open while the agent works, folded once it is done (the person can open it again).
    var expanded by rememberSaveable(live) { mutableStateOf(live || initialExpanded) }
    var openWorkerId by rememberSaveable { mutableStateOf<String?>(null) }
    val chevron by animateFloatAsState(if (expanded) 180f else 0f, label = "thoughtChevron")
    val toolSteps = thought.steps.count { it.subAgentId == null }
    val workers = thought.steps.count { it.subAgentId != null }

    Column(modifier.fillMaxWidth().animateContentSize()) {
        // ---------- header ----------
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 4.dp, vertical = 6.dp),
        ) {
            if (live) ThinkingOrb() else Icon(
                KaivoIcons.icon("check"),
                contentDescription = null,
                tint = colors.statusSuccess,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            if (live) {
                ShimmerText("Working")
                Text(
                    if (thought.durationSec > 0) "  ${thought.durationSec}s" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkMuted,
                )
            } else {
                Text(
                    buildString {
                        append("Worked for ").append(formatSeconds(thought.durationSec))
                        if (toolSteps > 0) append(" · ").append(toolSteps).append(if (toolSteps == 1) " step" else " steps")
                        if (workers > 0) append(" · ").append(workers).append(if (workers == 1) " sub-agent" else " sub-agents")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                KaivoIcons.icon("expandMore"),
                contentDescription = if (expanded) "Hide steps" else "Show steps",
                tint = colors.inkMuted,
                modifier = Modifier.size(16.dp).graphicsRotate(chevron),
            )
        }

        // What it is doing right now, swapping with a small slide.
        if (live && !thought.currentActivity.isNullOrBlank()) {
            AnimatedContent(
                targetState = thought.currentActivity,
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 2 }) togetherWith
                        (fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 2 })
                },
                label = "currentActivity",
            ) { activity ->
                Text(
                    ToolLabels.human(activity),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.royalGold.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 26.dp, bottom = 4.dp),
                )
            }
        }

        // ---------- timeline ----------
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceCard.copy(alpha = 0.55f))
                    .border(1.dp, colors.hairline, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                val reasoning = thought.reasoningText?.trim().orEmpty()
                val groups = groupSteps(thought.steps)
                val total = groups.size + if (reasoning.isNotEmpty()) 1 else 0
                var index = 0
                if (reasoning.isNotEmpty()) {
                    AppearingEntry {
                        ReasoningEntry(reasoning, isLast = total == 1)
                    }
                    index++
                }
                groups.forEach { group ->
                    val isLast = index == total - 1
                    AppearingEntry(key = group.key) {
                        when (group) {
                            is StepGroup.Single -> StepEntry(group.step, isLast)
                            is StepGroup.Workers -> WorkersEntry(group.steps, isLast) { openWorkerId = it }
                        }
                    }
                    index++
                }
                if (total == 0) {
                    Text("Getting ready…", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
                }
            }
        }
    }

    // Live popup for one sub-agent: resolved from the newest trace, so it keeps updating while open.
    val worker = openWorkerId?.let { id -> thought.steps.firstOrNull { it.id == id } }
    if (worker != null) {
        SubAgentSheet(worker, onDismiss = { openWorkerId = null })
    }
}

// ---------------------------------------------------------------- grouping

private sealed interface StepGroup {
    val key: String

    data class Single(val step: AiActivityStep) : StepGroup {
        override val key get() = step.id
    }

    /** Sub-agents started one after another (usually in parallel) share one row of chips. */
    data class Workers(val steps: List<AiActivityStep>) : StepGroup {
        override val key get() = "workers-" + steps.first().id
    }
}

private fun groupSteps(steps: List<AiActivityStep>): List<StepGroup> {
    val out = mutableListOf<StepGroup>()
    steps.forEach { step ->
        val last = out.lastOrNull()
        if (step.subAgentId != null) {
            if (last is StepGroup.Workers) out[out.lastIndex] = StepGroup.Workers(last.steps + step)
            else out += StepGroup.Workers(listOf(step))
        } else {
            out += StepGroup.Single(step)
        }
    }
    return out
}

// ---------------------------------------------------------------- entries

/** Slides each new entry in once; entries already shown never animate again. */
@Composable
private fun AppearingEntry(key: String = "", content: @Composable () -> Unit) {
    val state = remember(key) { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = state,
        enter = fadeIn(tween(260)) + expandVertically(tween(260)) + slideInHorizontally(tween(260)) { -it / 12 },
    ) { content() }
}

/** The left rail: a node and a line down to the next entry. */
@Composable
private fun RailRow(
    isLast: Boolean,
    node: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = KaivoTheme.colors
    val line = colors.hairline
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                if (!isLast) {
                    val x = 8.dp.toPx()
                    drawLine(line, Offset(x, 20.dp.toPx()), Offset(x, size.height), strokeWidth = 1.5.dp.toPx())
                }
            },
    ) {
        Box(Modifier.width(16.dp).padding(top = 5.dp), contentAlignment = Alignment.TopCenter) { node() }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(bottom = if (isLast) 0.dp else 10.dp)) { content() }
    }
}

@Composable
private fun StepNode(running: Boolean, ok: Boolean) {
    val colors = KaivoTheme.colors
    when {
        running -> CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp, color = colors.royalGold)
        ok -> Box(Modifier.size(10.dp).clip(CircleShape).background(colors.statusSuccess.copy(alpha = 0.9f)))
        else -> Box(Modifier.size(10.dp).clip(CircleShape).background(colors.statusError))
    }
}

@Composable
private fun ReasoningEntry(text: String, isLast: Boolean) {
    val colors = KaivoTheme.colors
    var open by remember { mutableStateOf(false) }
    RailRow(isLast, node = {
        Icon(KaivoIcons.icon("sparkles"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(12.dp))
    }) {
        Text("Reasoning", style = MaterialTheme.typography.labelMedium, color = colors.inkPrimary)
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic, lineHeight = 17.sp),
            color = colors.inkSecondary,
            maxLines = if (open) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { open = !open }.padding(top = 2.dp),
        )
    }
}

@Composable
private fun StepEntry(step: AiActivityStep, isLast: Boolean) {
    val colors = KaivoTheme.colors
    var open by remember { mutableStateOf(false) }
    val hasPayload = !step.inputJson.isNullOrBlank() || !step.resultJson.isNullOrBlank()
    RailRow(isLast, node = { StepNode(step.running, step.isSuccess) }) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = hasPayload) { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                ToolLabels.human(step.label),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = if (step.isSuccess || step.running) colors.inkPrimary else colors.statusError,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            step.durationMs?.takeIf { !step.running }?.let {
                Text(formatMs(it), style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
            }
            if (hasPayload) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    KaivoIcons.icon("expandMore"),
                    contentDescription = if (open) "Hide details" else "Show details",
                    tint = colors.inkMuted,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        AnimatedVisibility(open && hasPayload, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.padding(top = 6.dp)) {
                step.inputJson?.takeIf { it.isNotBlank() }?.let { CodePanel("Sent", it, Color(0xFF4ADE80)) }
                step.resultJson?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(4.dp))
                    CodePanel("Got back", it, Color(0xFF7DD3FC))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkersEntry(workers: List<AiActivityStep>, isLast: Boolean, onOpen: (String) -> Unit) {
    val colors = KaivoTheme.colors
    val running = workers.count { it.running }
    RailRow(isLast, node = {
        Icon(KaivoIcons.icon("group"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(13.dp))
    }) {
        Text(
            when {
                running > 0 && workers.size > 1 -> "$running of ${workers.size} sub-agents working in parallel"
                running > 0 -> "Sub-agent working"
                workers.size > 1 -> "${workers.size} sub-agents finished"
                else -> "Sub-agent finished"
            },
            style = MaterialTheme.typography.labelMedium,
            color = colors.inkPrimary,
        )
        Text("Tap one to watch it work", style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            workers.forEach { WorkerChip(it) { onOpen(it.id) } }
        }
    }
}

@Composable
private fun WorkerChip(step: AiActivityStep, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    val tint = when {
        step.running -> colors.royalGold
        step.isSuccess -> colors.statusSuccess
        else -> colors.statusError
    }
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(tint.copy(alpha = 0.10f))
            .border(1.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(KaivoIcons.icon(workerIcon(step.subAgentId)), contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            step.subTaskName?.takeIf { it.isNotBlank() } ?: shortRole(step.subAgentRole),
            style = MaterialTheme.typography.labelMedium,
            color = colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 160.dp),
        )
        Spacer(Modifier.width(6.dp))
        if (step.running) {
            CircularProgressIndicator(modifier = Modifier.size(10.dp), strokeWidth = 1.5.dp, color = tint)
        } else {
            Icon(KaivoIcons.icon(if (step.isSuccess) "check" else "close"), contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
        }
    }
}

// ---------------------------------------------------------------- sub-agent popup

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SubAgentSheet(step: AiActivityStep, onDismiss: () -> Unit) {
    val colors = KaivoTheme.colors
    val tint = when {
        step.running -> colors.royalGold
        step.isSuccess -> colors.statusSuccess
        else -> colors.statusError
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.canvasVoid,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(tint.copy(alpha = 0.14f)).border(1.dp, tint.copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(KaivoIcons.icon(workerIcon(step.subAgentId)), contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(step.subAgentRole ?: "Sub-agent", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                    step.subTaskName?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary) }
                }
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(tint.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (step.running) {
                        CircularProgressIndicator(modifier = Modifier.size(10.dp), strokeWidth = 1.5.dp, color = tint)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        when {
                            step.running -> "Working"
                            step.isSuccess -> "Done" + (step.durationMs?.let { " · ${formatMs(it)}" } ?: "")
                            else -> "Failed"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = tint,
                    )
                }
            }

            step.inputJson?.removePrefix("Goal: ")?.takeIf { it.isNotBlank() }?.let { goal ->
                Spacer(Modifier.height(16.dp))
                Text("Task", style = MaterialTheme.typography.labelLarge, color = colors.royalGold)
                Text(goal, style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary, modifier = Modifier.padding(top = 4.dp))
            }

            Spacer(Modifier.height(16.dp))
            Text("Live work", style = MaterialTheme.typography.labelLarge, color = colors.royalGold)
            Spacer(Modifier.height(8.dp))
            if (step.subLog.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (step.running) ThinkingOrb()
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (step.running) step.subAgentStatus ?: "Starting…" else "No steps were recorded for this sub-agent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            } else {
                step.subLog.forEachIndexed { i, entry ->
                    val isLast = i == step.subLog.lastIndex
                    AppearingEntry(key = entry.id) {
                        when (entry.kind) {
                            SubAgentLogEntry.Kind.Thought -> RailRow(isLast, node = {
                                Icon(KaivoIcons.icon("sparkles"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(12.dp))
                            }) {
                                Text(
                                    entry.label,
                                    style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic, lineHeight = 17.sp),
                                    color = colors.inkSecondary,
                                    maxLines = 6,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            SubAgentLogEntry.Kind.Tool -> RailRow(isLast, node = { StepNode(entry.running, entry.ok) }) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        ToolLabels.human(entry.label),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                        color = if (entry.ok || entry.running) colors.inkPrimary else colors.statusError,
                                        modifier = Modifier.weight(1f),
                                    )
                                    entry.durationMs?.let { Text(formatMs(it), style = MaterialTheme.typography.labelSmall, color = colors.inkMuted) }
                                }
                                entry.detail?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, style = MaterialTheme.typography.labelSmall, color = colors.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            if (!step.running) {
                step.subAgentStatus?.let {
                    Spacer(Modifier.height(16.dp))
                    Text("Result", style = MaterialTheme.typography.labelLarge, color = colors.royalGold)
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "Works with the same tools as the main agent, in its own short-term memory. Only its final report goes back to the main agent.",
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

// ---------------------------------------------------------------- small pieces

/** A breathing gold dot with a soft halo: "the agent is working". */
@Composable
internal fun ThinkingOrb() {
    val colors = KaivoTheme.colors
    val t = rememberInfiniteTransition(label = "orb")
    val pulse by t.animateFloat(0.6f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "orbPulse")
    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(14.dp).scale(pulse).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.25f)))
        Box(Modifier.size(7.dp).clip(CircleShape).background(colors.royalGold))
    }
}

/** Text with a light sweeping across it. */
@Composable
private fun ShimmerText(text: String) {
    val colors = KaivoTheme.colors
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-200f, 600f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "shimmerX")
    Text(
        text,
        style = TextStyle(
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            brush = Brush.linearGradient(
                listOf(colors.royalGold.copy(alpha = 0.55f), Color.White, colors.royalGold.copy(alpha = 0.55f)),
                start = Offset(x, 0f),
                end = Offset(x + 160f, 0f),
            ),
        ),
    )
}

@Composable
private fun CodePanel(title: String, text: String, accent: Color) {
    val colors = KaivoTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF101216))
            .border(1.dp, colors.hairline, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp),
            color = accent,
            maxLines = 14,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun Modifier.graphicsRotate(degrees: Float): Modifier = this.graphicsLayer { rotationZ = degrees }

private fun workerIcon(id: String?): String = when (id) {
    "architecture_designer" -> "flow"
    "code_generator" -> "code"
    "flow_debugger" -> "search"
    else -> "sparkles"
}

private fun shortRole(role: String?): String = role?.substringBefore(' ')?.takeIf { it.isNotBlank() } ?: "Sub-agent"

private fun formatMs(ms: Long): String = when {
    ms < 1000 -> "${ms}ms"
    ms < 60_000 -> String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
    else -> "${ms / 60_000}m ${(ms / 1000) % 60}s"
}

private fun formatSeconds(sec: Int): String = when {
    sec < 1 -> "1s"
    sec < 60 -> "${sec}s"
    else -> "${sec / 60}m ${sec % 60}s"
}

/** Human names for the agent's tools; unknown names read as plain words. Display only: stored labels stay as they are. */
object ToolLabels {
    private val names = mapOf(
        "add_step" to "Added a step",
        "remove_step" to "Removed a step",
        "connect_steps" to "Connected steps",
        "disconnect_steps" to "Disconnected steps",
        "update_step_params" to "Set up a step",
        "rename_step" to "Renamed a step",
        "rename_flow" to "Renamed the Flow",
        "check_flow" to "Checked the Flow for problems",
        "get_flow_overview" to "Read the Flow",
        "get_step_context" to "Read a step's data",
        "get_node_schema" to "Looked up a step's settings",
        "search_nodes" to "Searched the step catalog",
        "list_categories" to "Browsed step categories",
        "list_steps" to "Listed steps",
        "list_skills" to "Looked at skills",
        "load_skill" to "Loaded a skill",
        "delegate_subagent" to "Handed work to a sub-agent",
        "submit_questions" to "Asked you a few questions",
        "test_flow" to "Test-ran the Flow",
        "test_step" to "Test-ran a step",
        "validate_expression" to "Checked an expression",
        "get_expression_data_mapping" to "Mapped the data",
        "diagnose_failed_run" to "Diagnosed a failed run",
        "get_execution" to "Opened a run",
        "get_execution_logs" to "Read run logs",
        "list_executions" to "Listed recent runs",
        "list_all_flows" to "Listed your Flows",
        "get_flow_by_id" to "Opened a Flow",
        "load_flow_for_editing" to "Opened a Flow for editing",
        "run_subflow" to "Ran another Flow",
        "list_credentials" to "Checked saved credentials",
        "list_variables" to "Checked variables",
        "list_data_tables" to "Checked data tables",
        "search_past_conversations" to "Searched past chats",
        "get_past_conversation" to "Opened a past chat",
        "list_agents" to "Listed your agents",
        "get_agent" to "Opened an agent",
        "create_agent" to "Designed an agent",
        "update_agent" to "Updated an agent",
        "test_agent" to "Test-ran an agent",
        "agent_capabilities" to "Checked what an agent can use",
        // Labels stored by older chats.
        "Adding step" to "Added a step",
        "Connecting steps" to "Connected steps",
        "Configuring parameters" to "Set up a step",
    )

    fun human(raw: String): String {
        val clean = raw.trim().trimEnd('>').trim()
        names[clean]?.let { return it }
        // "Running add_step..." / "add_step finished (12ms)" from progress lines.
        names.entries.firstOrNull { clean.contains(it.key) }?.let { (key, label) ->
            return when {
                clean.startsWith("Running") -> label.replaceFirst("ed ", "ing ").let { if (it == label) "$label…" else "$it…" }
                clean.contains("failed") -> "$label (failed)"
                else -> label
            }.let { if (clean == key) label else it }
        }
        return if (clean.contains('_') && !clean.contains(' ')) {
            clean.split('_').joinToString(" ").replaceFirstChar { it.uppercase() }
        } else clean
    }
}
