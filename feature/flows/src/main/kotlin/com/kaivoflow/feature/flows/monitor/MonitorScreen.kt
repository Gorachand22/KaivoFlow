package com.kaivoflow.feature.flows.monitor

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.data.RunRepository
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.engine.reliability.DayBucket
import com.kaivoflow.core.engine.reliability.FlowInsightReport
import com.kaivoflow.core.engine.reliability.FlowInsights
import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.feature.flows.ai.agent.AgentIds
import com.kaivoflow.feature.flows.ai.agent.AgentRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/** What the monitor shows for one Flow or agent. */
data class MonitorUiState(
    val loading: Boolean = true,
    val title: String = "",
    val isAgent: Boolean = false,
    val isLive: Boolean = false,
    val hasErrorFlow: Boolean = false,
    val report: FlowInsightReport? = null,
    val recent: List<RunRecord> = emptyList(),
)

@HiltViewModel
class MonitorViewModel @Inject constructor(
    flows: FlowRepository,
    runs: RunRepository,
    agents: AgentRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val kind: String = savedStateHandle.get<String>("kind").orEmpty()
    val targetId: String = savedStateHandle.get<String>("id").orEmpty()
    private val isAgent = kind == KIND_AGENT

    val state: StateFlow<MonitorUiState> = if (isAgent) {
        // An agent's 24/7 runs are Runs of its compiled Flow; its test runs live on the agent. Both count.
        combine(agents.observeAgents(), runs.observeForFlow(AgentIds.flowId(targetId), RUN_LIMIT)) { list, stored ->
            val agent = list.firstOrNull { it.id == targetId }
            val tests = agent?.sessions.orEmpty().map { s ->
                RunRecord(
                    id = s.id, flowId = targetId, flowName = agent?.name.orEmpty(),
                    status = if (s.status.equals("Success", true)) RunStatus.Succeeded else RunStatus.Failed,
                    startedAt = s.timestamp, finishedAt = s.timestamp + s.durationMs, trigger = "test",
                    error = if (s.status.equals("Success", true)) null else s.response.lineSequence().drop(1).firstOrNull()?.ifBlank { null } ?: s.response.take(200),
                )
            }
            val all = (stored + tests).sortedByDescending { it.startedAt }
            MonitorUiState(
                loading = false,
                title = agent?.name ?: "Agent",
                isAgent = true,
                report = FlowInsights.analyze(all, System.currentTimeMillis()),
                recent = all.take(RECENT),
            )
        }
    } else {
        combine(flows.observeFlow(targetId), runs.observeForFlow(targetId, RUN_LIMIT)) { flow, stored ->
            MonitorUiState(
                loading = false,
                title = flow?.name ?: "Flow",
                isLive = flow?.isActive == true,
                hasErrorFlow = flow?.settings?.errorFlowId != null,
                report = FlowInsights.analyze(stored, System.currentTimeMillis()),
                recent = stored.take(RECENT),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MonitorUiState())

    companion object {
        const val KIND_FLOW = "flow"
        const val KIND_AGENT = "agent"
        private const val RUN_LIMIT = 300
        private const val RECENT = 30
    }
}

/**
 * The monitor of one Flow or agent: is it healthy, what stands out, how busy and how fast it has been, which Steps fail
 * or slow it down, the errors grouped by cause, what starts it, and the latest runs. Everything is read from stored Runs.
 */
@Composable
fun MonitorScreen(
    onBack: () -> Unit,
    onOpenTarget: (kind: String, id: String) -> Unit,
    viewModel: MonitorViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val colors = KaivoTheme.colors
    val r = state.report

    LazyColumn(
        Modifier
            .fillMaxSize()
            .background(colors.canvasVoid)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) { Icon(KaivoIcons.icon("back"), contentDescription = "Back", tint = colors.inkPrimary) }
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.title, style = MaterialTheme.typography.titleLarge, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        (if (state.isAgent) "Agent monitor" else "Workflow monitor") + if (state.isLive) " · live 24/7" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                }
                Text(
                    if (state.isAgent) "Open agent" else "Open flow",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.royalGold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .border(1.dp, colors.royalGold.copy(alpha = 0.5f), RoundedCornerShape(50))
                        .clickable { onOpenTarget(viewModel.kind, viewModel.targetId) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        if (r == null) {
            item { Text("Reading runs…", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary) }
            return@LazyColumn
        }

        item { HealthHero(r, state) }
        item { FindingsCard(r.findings) }
        item { ActivityCard(r.days) }
        if (state.recent.isNotEmpty()) item { SpeedCard(r, state.recent) }
        if (r.steps.isNotEmpty()) item { StepsCard(r) }
        if (r.errors.isNotEmpty()) item { ErrorsCard(r) }
        if (r.triggers.isNotEmpty()) item { TriggersCard(r.triggers) }
        if (state.recent.isNotEmpty()) {
            item { SectionTitle("Latest runs", "${r.total} stored") }
            items(state.recent, key = { it.id }) { RunRow(it) }
        }
    }
}

// ---------------------------------------------------------------- sections

@Composable
private fun Panel(content: @Composable () -> Unit) {
    val colors = KaivoTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clip(KaivoShapes.stepCard)
            .background(colors.surfaceCard)
            .border(1.dp, colors.hairline, KaivoShapes.stepCard)
            .padding(16.dp)
            .animateContentSize(),
    ) { content() }
}

@Composable
private fun SectionTitle(title: String, sub: String? = null) {
    val colors = KaivoTheme.colors
    Row(verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f))
        sub?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.inkMuted) }
    }
}

@Composable
private fun HealthHero(r: FlowInsightReport, state: MonitorUiState) {
    val colors = KaivoTheme.colors
    val rate = r.successRate
    val (label, tint, icon) = when {
        rate == null -> Triple("No runs yet", colors.inkSecondary, "history")
        r.failureStreak >= 3 || rate < 0.5 -> Triple("Failing", colors.statusError, "error")
        r.failureStreak >= 1 || rate < 0.9 -> Triple("Unstable", colors.statusWarning, "warning")
        else -> Triple("Healthy", colors.statusSuccess, "check")
    }
    val sweep by animateFloatAsState(((rate ?: 0.0) * 360).toFloat(), tween(900), label = "healthSweep")
    val track = colors.hairline
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(96.dp)) {
                    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 10.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    // Inset by half the stroke so the ring is never clipped at the edge.
                    val inset = stroke.width / 2
                    val arcSize = Size(size.width - stroke.width, size.height - stroke.width)
                    drawArc(track, -90f, 360f, false, topLeft = Offset(inset, inset), size = arcSize, style = stroke)
                    if (sweep > 0f) drawArc(tint, -90f, sweep, false, topLeft = Offset(inset, inset), size = arcSize, style = stroke)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(rate?.let { "${(it * 100).toInt()}%" } ?: "-", style = MaterialTheme.typography.headlineSmall, color = colors.inkPrimary, fontWeight = FontWeight.Bold)
                    Text("success", style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(tint.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(KaivoIcons.icon(icon), contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(label, style = MaterialTheme.typography.labelLarge, color = tint)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    r.lastRun?.let { "Last run ${ago(it.startedAt)} · ${statusWord(it.status)}" } ?: "Never ran",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
                r.lastFailureAt?.let { Text("Last failure ${ago(it)}", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted) }
                if (!state.isAgent && !state.hasErrorFlow && r.failed > 0) {
                    Text("No error Flow set, so failures stay silent.", style = MaterialTheme.typography.labelSmall, color = colors.statusWarning)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("Runs", r.total.toString())
            Stat("Failed", r.failed.toString(), if (r.failed > 0) colors.statusError else null)
            Stat("Avg", r.avgMs?.let(FlowInsights::formatMs) ?: "-")
            Stat("Slowest 5%", r.p95Ms?.let(FlowInsights::formatMs) ?: "-")
        }
    }
}

@Composable
private fun Stat(label: String, value: String, tint: Color? = null) {
    val colors = KaivoTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, color = tint ?: colors.inkPrimary, fontWeight = FontWeight.SemiBold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
    }
}

@Composable
private fun FindingsCard(findings: List<String>) {
    val colors = KaivoTheme.colors
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(KaivoIcons.icon("sparkles"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("What stands out", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
        }
        Spacer(Modifier.height(8.dp))
        findings.forEach { f ->
            Row(Modifier.padding(vertical = 3.dp)) {
                Box(Modifier.padding(top = 7.dp).size(6.dp).clip(CircleShape).background(colors.royalGold))
                Spacer(Modifier.width(10.dp))
                Text(f, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
            }
        }
    }
}

/** Runs per day, succeeded and failed stacked; tap a day for its numbers. */
@Composable
private fun ActivityCard(days: List<DayBucket>) {
    val colors = KaivoTheme.colors
    var picked by rememberSaveable { mutableStateOf(-1) }
    val ok = colors.statusSuccess
    val bad = colors.statusError
    val other = colors.inkMuted
    val grid = colors.hairline
    val max = (days.maxOfOrNull { it.total } ?: 0).coerceAtLeast(1)
    val dayFmt = remember { SimpleDateFormat("EEE d MMM", Locale.getDefault()) }
    Panel {
        SectionTitle("Activity", "last ${days.size} days")
        Spacer(Modifier.height(4.dp))
        val shown = days.getOrNull(picked)
        Text(
            shown?.let { "${dayFmt.format(Date(it.dayStart))} · ${it.succeeded} succeeded · ${it.failed} failed" + if (it.other > 0) " · ${it.other} other" else "" }
                ?: "Tap a day to see its runs",
            style = MaterialTheme.typography.labelMedium,
            color = if (shown != null) colors.inkPrimary else colors.inkMuted,
        )
        Spacer(Modifier.height(10.dp))
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .pointerInput(days) {
                    detectTapGestures { pos ->
                        val slot = size.width / days.size.toFloat()
                        picked = (pos.x / slot).toInt().coerceIn(0, days.lastIndex)
                    }
                },
        ) {
            val slot = size.width / days.size
            val barW = (slot * 0.56f).coerceAtMost(18.dp.toPx())
            val gap = 2.dp.toPx()
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
            days.forEachIndexed { i, d ->
                val x = i * slot + (slot - barW) / 2
                var top = size.height
                val alpha = if (picked == -1 || picked == i) 1f else 0.35f
                listOf(d.succeeded to ok, d.failed to bad, d.other to other).filter { it.first > 0 }.forEachIndexed { segIndex, (count, color) ->
                    val h = (count / max.toFloat()) * (size.height - 6.dp.toPx())
                    val segTop = top - h
                    val isTopSeg = segIndex == listOf(d.succeeded, d.failed, d.other).count { it > 0 } - 1
                    drawRoundRect(
                        color = color.copy(alpha = alpha),
                        topLeft = Offset(x, segTop + if (segIndex > 0) gap else 0f),
                        size = Size(barW, (h - if (segIndex > 0) gap else 0f).coerceAtLeast(1f)),
                        cornerRadius = if (isTopSeg) CornerRadius(4.dp.toPx()) else CornerRadius.Zero,
                    )
                    top = segTop
                }
                if (d.total == 0) {
                    drawCircle(grid, radius = 2.dp.toPx(), center = Offset(x + barW / 2, size.height - 3.dp.toPx()))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Legend(ok, "Succeeded")
            Legend(bad, "Failed")
            if (days.any { it.other > 0 }) Legend(other, "Canceled")
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    val colors = KaivoTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.inkSecondary)
    }
}

/** How long each of the latest runs took, oldest to newest; failures marked. Tap a bar for that run. */
@Composable
private fun SpeedCard(r: FlowInsightReport, recent: List<RunRecord>) {
    val colors = KaivoTheme.colors
    val runs = recent.take(20).reversed()
    val durations = runs.map { run -> run.finishedAt?.let { it - run.startedAt }?.coerceAtLeast(0) ?: 0L }
    val max = (durations.maxOrNull() ?: 0L).coerceAtLeast(1L)
    var picked by rememberSaveable { mutableStateOf(-1) }
    val ok = colors.royalGold
    val bad = colors.statusError
    val grid = colors.hairline
    Panel {
        SectionTitle("Speed", "last ${runs.size} runs")
        Spacer(Modifier.height(4.dp))
        val p = runs.getOrNull(picked)
        Text(
            p?.let { "${ago(it.startedAt)} · ${FlowInsights.formatMs(durations[picked])} · ${statusWord(it.status)}" }
                ?: "Typical ${r.p50Ms?.let(FlowInsights::formatMs) ?: "-"} · slowest 5% ${r.p95Ms?.let(FlowInsights::formatMs) ?: "-"}",
            style = MaterialTheme.typography.labelMedium,
            color = if (p != null) colors.inkPrimary else colors.inkMuted,
        )
        Spacer(Modifier.height(10.dp))
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(72.dp)
                .pointerInput(runs) {
                    detectTapGestures { pos ->
                        val slot = size.width / runs.size.coerceAtLeast(1).toFloat()
                        picked = (pos.x / slot).toInt().coerceIn(0, runs.lastIndex)
                    }
                },
        ) {
            if (runs.isEmpty()) return@Canvas
            val slot = size.width / runs.size
            val barW = (slot * 0.56f).coerceAtMost(12.dp.toPx())
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
            runs.forEachIndexed { i, run ->
                val h = (durations[i] / max.toFloat()) * (size.height - 4.dp.toPx())
                val failed = run.status == RunStatus.Failed
                val alpha = if (picked == -1 || picked == i) 1f else 0.35f
                drawRoundRect(
                    color = (if (failed) bad else ok).copy(alpha = alpha),
                    topLeft = Offset(i * slot + (slot - barW) / 2, size.height - h.coerceAtLeast(2.dp.toPx())),
                    size = Size(barW, h.coerceAtLeast(2.dp.toPx())),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Legend(ok, "Run time")
            if (runs.any { it.status == RunStatus.Failed }) Legend(bad, "Failed run")
        }
    }
}

@Composable
private fun StepsCard(r: FlowInsightReport) {
    val colors = KaivoTheme.colors
    var showAll by rememberSaveable { mutableStateOf(false) }
    val steps = if (showAll) r.steps else r.steps.take(6)
    val slowest = r.steps.maxOfOrNull { it.avgMs ?: 0L }?.coerceAtLeast(1L) ?: 1L
    Panel {
        SectionTitle("Steps", "failing first, then slowest")
        Spacer(Modifier.height(8.dp))
        steps.forEach { s ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (s.failures > 0) colors.statusError else colors.statusSuccess))
                    Spacer(Modifier.width(8.dp))
                    Text(s.name, style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.avgMs?.let(FlowInsights::formatMs) ?: "-", style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
                }
                // Share of time against the slowest Step.
                Box(Modifier.padding(start = 16.dp, top = 4.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(colors.hairline)) {
                    Box(
                        Modifier
                            .fillMaxWidth(((s.avgMs ?: 0L).toFloat() / slowest).coerceIn(0.02f, 1f))
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (s.failures > 0) colors.statusError.copy(alpha = 0.8f) else colors.royalGold.copy(alpha = 0.8f)),
                    )
                }
                Text(
                    buildString {
                        append("${s.executions} runs")
                        if (s.failures > 0) append(" · ${s.failures} failed (${(s.failureRate * 100).toInt()}%)")
                        s.maxMs?.let { append(" · max ").append(FlowInsights.formatMs(it)) }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (s.failures > 0) colors.statusError else colors.inkMuted,
                    modifier = Modifier.padding(start = 16.dp, top = 3.dp),
                )
                s.lastError?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = colors.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp))
                }
            }
        }
        if (r.steps.size > 6) {
            Text(
                if (showAll) "Show less" else "Show all ${r.steps.size} steps",
                style = MaterialTheme.typography.labelLarge,
                color = colors.royalGold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { showAll = !showAll }.padding(vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ErrorsCard(r: FlowInsightReport) {
    val colors = KaivoTheme.colors
    Panel {
        SectionTitle("Errors", "grouped by cause")
        Spacer(Modifier.height(8.dp))
        r.errors.take(5).forEach { e ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                Text(
                    "${e.count}×",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.statusError,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(colors.statusError.copy(alpha = 0.12f)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.message, style = MaterialTheme.typography.bodySmall, color = colors.inkPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(e.stepName?.let { "in \"$it\"" }, "last ${ago(e.lastSeen)}").joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkMuted,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriggersCard(triggers: List<Pair<String, Int>>) {
    val colors = KaivoTheme.colors
    Panel {
        SectionTitle("What starts it")
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            triggers.forEach { (kind, count) ->
                Text(
                    "${triggerLabel(kind)} · $count",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, colors.hairline, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun RunRow(run: RunRecord) {
    val colors = KaivoTheme.colors
    val tint = when (run.status) {
        RunStatus.Succeeded, RunStatus.PartialSuccess -> colors.statusSuccess
        RunStatus.Failed -> colors.statusError
        RunStatus.Running, RunStatus.Queued -> colors.royalGold
        else -> colors.inkMuted
    }
    var open by remember(run.id) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(KaivoShapes.chip)
            .background(colors.surfaceCard)
            .border(1.dp, colors.hairline, KaivoShapes.chip)
            .clickable(enabled = run.error != null || run.stepRuns.isNotEmpty()) { open = !open }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(10.dp))
            Text(statusWord(run.status), style = MaterialTheme.typography.labelLarge, color = tint)
            Spacer(Modifier.width(8.dp))
            Text(triggerLabel(run.trigger), style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
            Spacer(Modifier.weight(1f))
            run.finishedAt?.let { Text(FlowInsights.formatMs((it - run.startedAt).coerceAtLeast(0)), style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary) }
            Spacer(Modifier.width(10.dp))
            Text(ago(run.startedAt), style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
        }
        run.error?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = colors.statusError, maxLines = if (open) 8 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 18.dp, top = 4.dp))
        }
        if (open && run.stepRuns.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            run.stepRuns.forEach { s ->
                Row(Modifier.padding(start = 18.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "• ${s.stepName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (s.status == com.kaivoflow.core.model.StepRunStatus.Failed) colors.statusError else colors.inkSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${s.itemsOut} items · ${s.durationMs?.let(FlowInsights::formatMs) ?: "-"}", style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
                }
            }
        }
    }
}

/** How a Run started, in plain words. */
private fun triggerLabel(kind: String): String = when (kind.lowercase()) {
    "mcp" -> "MCP client"
    "subflow" -> "Another Flow"
    "error" -> "Error Flow"
    "scheduled", "schedule" -> "Schedule"
    "manual" -> "Manual"
    "test" -> "Test"
    "webhook" -> "Webhook"
    else -> kind.removePrefix("spark.").replace('_', ' ').replaceFirstChar { it.uppercase() }
}

private fun statusWord(s: RunStatus): String = when (s) {
    RunStatus.Succeeded -> "Succeeded"
    RunStatus.PartialSuccess -> "Partly succeeded"
    RunStatus.Failed -> "Failed"
    RunStatus.Canceled -> "Canceled"
    RunStatus.Running -> "Running"
    RunStatus.Queued -> "Queued"
}

private fun ago(t: Long): String {
    val d = (System.currentTimeMillis() - t).coerceAtLeast(0)
    return when {
        d < 60_000 -> "just now"
        d < 3_600_000 -> "${d / 60_000} min ago"
        d < 86_400_000 -> "${d / 3_600_000} h ago"
        d < 7 * 86_400_000L -> "${d / 86_400_000} d ago"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(t))
    }
}
