package com.kaivoflow.feature.settings

import android.content.Context
import android.content.Intent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntSize
import com.kaivoflow.core.design.AnimatedCounter
import com.kaivoflow.core.design.AnimatedStatusBadge
import com.kaivoflow.core.design.HealthRing
import com.kaivoflow.core.design.KaivoMotionTokens
import com.kaivoflow.core.design.MotionTokenValues
import com.kaivoflow.core.design.SuccessCheck
import com.kaivoflow.core.design.kaivoPressable
import com.kaivoflow.core.design.staggeredEntrance
import com.kaivoflow.core.design.tweenSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.data.ReliabilityEventEntity
import com.kaivoflow.core.design.BadgeKind
import com.kaivoflow.core.design.GhostButton
import com.kaivoflow.core.design.GoldButton
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.SectionHeader
import com.kaivoflow.core.design.SegmentedPill
import com.kaivoflow.core.design.StatusBadge
import com.kaivoflow.core.engine.LifecycleState
import com.kaivoflow.core.engine.reliability.CheckGroup
import com.kaivoflow.core.engine.reliability.CheckResult
import com.kaivoflow.core.engine.reliability.CheckState
import com.kaivoflow.core.engine.reliability.DayOutcome
import com.kaivoflow.core.engine.reliability.FailureText
import com.kaivoflow.core.engine.reliability.FixAction
import com.kaivoflow.core.engine.reliability.SelfTestId
import com.kaivoflow.core.engine.reliability.SelfTestOutcome
import com.kaivoflow.core.engine.reliability.SelfTestState
import com.kaivoflow.core.work.alwayson.FixLauncher
import com.kaivoflow.core.work.alwayson.FlowHealth
import com.kaivoflow.core.work.alwayson.ReliabilityCenterRepository
import com.kaivoflow.core.work.alwayson.ReliabilityDump
import com.kaivoflow.core.work.alwayson.ReliabilitySnapshot
import com.kaivoflow.core.work.alwayson.SelfTestRunner
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ReliabilityViewModel @Inject constructor(
    private val repo: ReliabilityCenterRepository,
    private val fixes: FixLauncher,
    private val selfTest: SelfTestRunner,
    private val dump: ReliabilityDump,
    private val flows: com.kaivoflow.core.data.FlowRepository,
    private val runs: com.kaivoflow.core.data.RunRepository,
) : ViewModel() {
    /** Run health per Flow (failing first): success rate, failures in a row, last error, error Flow set or not. */
    val runHealth: StateFlow<com.kaivoflow.core.engine.reliability.RunHealthReport?> =
        kotlinx.coroutines.flow.combine(flows.observeSummaries(), runs.observeRecent(RUN_SAMPLE)) { summaries, recent ->
            val withErrorFlow = runCatching { flows.all().filter { it.settings.errorFlowId != null }.map { it.id }.toSet() }
                .getOrDefault(emptySet())
            com.kaivoflow.core.engine.reliability.RunHealth.report(
                flows = summaries.map {
                    com.kaivoflow.core.engine.reliability.RunHealthFlow(it.id, it.name, it.lifecycle.isLive, it.id in withErrorFlow)
                },
                runs = recent,
                now = System.currentTimeMillis(),
            )
        }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), null)

    private companion object { const val RUN_SAMPLE = 500 }

    private val _snapshot = MutableStateFlow<ReliabilitySnapshot?>(null)
    val snapshot: StateFlow<ReliabilitySnapshot?> = _snapshot.asStateFlow()
    private val _events = MutableStateFlow<List<ReliabilityEventEntity>>(emptyList())
    val events: StateFlow<List<ReliabilityEventEntity>> = _events.asStateFlow()
    val selfTestResults: StateFlow<Map<SelfTestId, SelfTestOutcome>> = selfTest.results
    val unacknowledged = repo.unacknowledged()

    fun refresh() {
        viewModelScope.launch {
            _snapshot.value = runCatching { repo.snapshot() }.getOrNull() ?: _snapshot.value
            _events.value = runCatching { repo.events() }.getOrDefault(_events.value)
        }
    }

    fun fix(context: Context, action: FixAction) {
        if (action == FixAction.RestartEngine) {
            viewModelScope.launch { fixes.restartEngine(); refresh() }
        } else if (action == FixAction.OemGuide) {
            fixes.launch(context, action)
        } else {
            fixes.launch(context, action)
        }
    }

    fun attestOem() { repo.attestOem(); refresh() }
    fun acknowledgeAll() { viewModelScope.launch { repo.acknowledgeAll(); refresh() } }
    fun runSelfTest() { selfTest.start(setOf(SelfTestId.ST1, SelfTestId.ST2, SelfTestId.ST4, SelfTestId.ST5, SelfTestId.ST6)) }

    /** Shares the dump as text (no FileProvider needed, nothing written outside app storage). */
    fun export(context: Context) {
        viewModelScope.launch {
            val json = runCatching { dump.build() }.getOrNull() ?: return@launch
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "KaivoFlow diagnostics").putExtra(Intent.EXTRA_TEXT, json)
            runCatching { context.startActivity(Intent.createChooser(send, "Export diagnostics").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

@Composable
fun ReliabilityCenterScreen(
    onBack: () -> Unit,
    onOpenFlow: (flowId: String) -> Unit = {},
    viewModel: ReliabilityViewModel = hiltViewModel(),
) {
    val colors = KaivoTheme.colors
    val context = LocalContext.current
    val snapshot by viewModel.snapshot.collectAsState()
    val events by viewModel.events.collectAsState()
    val selfTests by viewModel.selfTestResults.collectAsState()
    var tab by remember { mutableStateOf(0) }

    // Refresh on resume (returning from a settings screen) and every 30 s while visible.
    val owner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = object : DefaultLifecycleObserver { override fun onResume(o: LifecycleOwner) { viewModel.refresh() } }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(Unit) { while (true) { viewModel.refresh(); delay(30_000) } }

    Column(
        Modifier.fillMaxSize().background(colors.canvasVoid).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Text("Reliability", style = MaterialTheme.typography.displayLarge, color = colors.inkPrimary)
        Spacer(Modifier.height(12.dp))
        SegmentedPill(listOf("Health", "Runs", "Event log"), tab, { tab = it })
        Spacer(Modifier.height(16.dp))
        val s = snapshot
        val policy = KaivoTheme.motionPolicy
        // 0 = measuring, 1 = health, 2 = event log, 3 = run health. Each view is its own Column so Crossfade does not stack siblings.
        val view = when {
            tab == 1 -> 3
            s == null -> 0
            tab == 0 -> 1
            else -> 2
        }
        val runHealth by viewModel.runHealth.collectAsState()
        Crossfade(
            targetState = view,
            animationSpec = tween(policy.ms(MotionTokenValues.STANDARD_MS)),
            label = "reliabilityView",
        ) { current ->
            Column(Modifier.fillMaxWidth()) {
                when {
                    current == 3 -> RunHealthTab(runHealth, onOpenFlow)
                    s == null -> Text("Measuring…", color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)
                    current == 1 -> HealthTab(s, selfTests, viewModel, context)
                    else -> EventsTab(events, viewModel)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        GhostButton("Back", onClick = onBack)
    }
}

private fun fmtTime(ms: Long?): String = if (ms == null) "never" else SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
private fun HealthTab(s: ReliabilitySnapshot, selfTests: Map<SelfTestId, SelfTestOutcome>, vm: ReliabilityViewModel, context: Context) {
    val colors = KaivoTheme.colors
    val kind = when (s.score.band.name) { "Reliable" -> BadgeKind.Success; "MostlyReliable" -> BadgeKind.Gold; "AtRisk" -> BadgeKind.Warning; else -> BadgeKind.Error }
    val ringColor = when (kind) {
        BadgeKind.Success -> colors.statusSuccess
        BadgeKind.Warning -> colors.statusWarning
        BadgeKind.Error -> colors.statusError
        else -> colors.royalGold
    }
    Column(Modifier.fillMaxWidth().clip(KaivoShapes.stepCard).background(colors.surfaceCard).border(1.dp, colors.hairline, KaivoShapes.stepCard).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The ring springs to the score; the number ticks up with it.
            HealthRing(score = s.score.score, color = ringColor) {
                AnimatedCounter(value = s.score.score, style = MaterialTheme.typography.displayLarge, color = colors.royalGold)
            }
            Spacer(Modifier.width(16.dp))
            AnimatedStatusBadge(s.score.band.label, kind)
        }
        s.score.capReason?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary) }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AnimatedStatusBadge("Engine ${s.engineState}", if (s.engineState.equals("running", true)) BadgeKind.Success else BadgeKind.Warning)
            StatusBadge("Heartbeat ${fmtTime(s.lastHeartbeatAt)}", BadgeKind.Neutral)
            StatusBadge("${s.publishedFlows} live", BadgeKind.Neutral)
        }
    }
    if (s.fixFirst.isNotEmpty()) {
        Spacer(Modifier.height(20.dp)); SectionHeader("Fix first")
        s.fixFirst.take(3).forEachIndexed { i, c -> CheckRow(c, vm, context, i) }
    }
    CheckGroup.values().forEach { g ->
        val rows = s.checks.filter { it.group == g && it.state != CheckState.NotNeeded }
        if (rows.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            SectionHeader(when (g) { CheckGroup.Critical -> "Critical"; CheckGroup.Recommended -> "Recommended"; CheckGroup.Informational -> "Good to know" })
            rows.forEachIndexed { i, c -> CheckRow(c, vm, context, i) }
        }
    }
    if (s.flowHealth.isNotEmpty()) {
        Spacer(Modifier.height(20.dp)); SectionHeader("Flow health", subtitle = "Last 14 days")
        s.flowHealth.forEach { FlowStrip(it) }
    }
    Spacer(Modifier.height(20.dp)); SectionHeader("Self-test", subtitle = "Checks alarms, inbox, webhook and listener on this phone")
    Spacer(Modifier.height(8.dp))
    selfTests.values.sortedBy { it.id }.forEach {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AnimatedStatusBadge(it.state.name, when (it.state) { SelfTestState.Pass -> BadgeKind.Success; SelfTestState.Fail -> BadgeKind.Error; else -> BadgeKind.Neutral })
            Text("${it.id.title}: ${it.detail}", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary, modifier = Modifier.weight(1f))
        }
    }
    Spacer(Modifier.height(8.dp))
    GoldButton("Run self-test", onClick = vm::runSelfTest, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(12.dp))
    GhostButton("Export diagnostics", onClick = { vm.export(context) })
}

@Composable
private fun CheckRow(c: CheckResult, vm: ReliabilityViewModel, context: Context, index: Int = 0) {
    val colors = KaivoTheme.colors
    val policy = KaivoTheme.motionPolicy
    var open by remember { mutableStateOf(false) }
    val (label, kind) = when (c.state) {
        CheckState.Ok -> "OK" to BadgeKind.Success
        CheckState.Warn -> "Warning" to BadgeKind.Warning
        CheckState.Fail -> "Action needed" to BadgeKind.Error
        // Unverified never reads as green: OEM settings Android cannot report stay neutral until the user attests.
        CheckState.Unknown -> "Cannot verify" to BadgeKind.Neutral
        CheckState.NotNeeded -> "Not needed" to BadgeKind.Neutral
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp)
            .staggeredEntrance(index, key = c.title)
            .animateContentSize(policy.tweenSpec<IntSize>(MotionTokenValues.STANDARD_MS, KaivoMotionTokens.flowing))
            .kaivoPressable(onClick = { open = !open }, cornerRadius = 20.dp)
            .clip(KaivoShapes.stepCard).background(colors.surfaceCard)
            .border(1.dp, colors.hairline, KaivoShapes.stepCard).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(c.title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f))
            // A check that turns OK draws its tick; every other state swaps through the badge crossfade.
            if (c.state == CheckState.Ok) {
                SuccessCheck(diameter = 18.dp)
                Spacer(Modifier.width(8.dp))
            }
            AnimatedStatusBadge(label, kind)
        }
        Spacer(Modifier.height(4.dp))
        Text(c.plain, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
        if (open) Text("Evidence: ${c.evidence}", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, modifier = Modifier.padding(top = 4.dp))
        if (c.fix != FixAction.None && c.state != CheckState.Ok) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(if (c.fix == FixAction.RestartEngine) "Restart engine" else "Fix", onClick = { vm.fix(context, c.fix) })
                if (c.state == CheckState.Unknown && c.fix == FixAction.OemAutostart) GhostButton("I did this", onClick = vm::attestOem)
            }
        }
    }
}

@Composable
private fun FlowStrip(h: FlowHealth) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(h.name, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f))
            h.onTimeRatio?.let { StatusBadge("${(it * 100).toInt()}% on time", if (it >= 0.95) BadgeKind.Success else BadgeKind.Warning) }
        }
        Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            h.strip.forEach { d ->
                androidx.compose.foundation.layout.Box(
                    Modifier.width(14.dp).height(14.dp).clip(KaivoShapes.chip).background(
                        when (d) {
                            DayOutcome.OnTime -> colors.statusSuccess
                            DayOutcome.Late -> colors.statusWarning
                            DayOutcome.Missed -> colors.statusError
                            DayOutcome.Idle -> colors.hairline
                        },
                    ),
                )
            }
        }
        val line = when {
            h.state == LifecycleState.Error -> FailureText.plain(h.errorCode) + " " + FailureText.retryText(h.retryAt, System.currentTimeMillis())
            h.nextRunAt != null -> "Next run ${fmtTime(h.nextRunAt)}"
            else -> "No scheduled run"
        }
        Text(line, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
    }
}

@Composable
private fun EventsTab(events: List<ReliabilityEventEntity>, vm: ReliabilityViewModel) {
    val colors = KaivoTheme.colors
    var onlyUnread by remember { mutableStateOf(false) }
    val shown = events.filter { !onlyUnread || !it.acknowledged }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GhostButton(if (onlyUnread) "Show all" else "Only new", onClick = { onlyUnread = !onlyUnread })
        GhostButton("Mark all read", onClick = vm::acknowledgeAll)
    }
    Spacer(Modifier.height(8.dp))
    if (shown.isEmpty()) Text("Nothing to report.", color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)
    shown.forEach { e ->
        Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(KaivoShapes.stepCard).background(colors.surfaceCard).border(1.dp, colors.hairline, KaivoShapes.stepCard).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(e.kind.lowercase().replace('_', ' '), when (e.severity.lowercase()) { "error", "critical" -> BadgeKind.Error; "warning", "warn" -> BadgeKind.Warning; else -> BadgeKind.Neutral })
                Spacer(Modifier.width(8.dp))
                Text(fmtTime(e.at), style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
            }
            e.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

/** Run health: how each Flow's Runs are going, failing ones first, with the last error and a way in. */
@Composable
private fun RunHealthTab(report: com.kaivoflow.core.engine.reliability.RunHealthReport?, onOpenFlow: (String) -> Unit) {
    val colors = KaivoTheme.colors
    if (report == null) {
        Text("Reading run history…", color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)
        return
    }
    val ringColor = when {
        report.score >= 95 -> colors.statusSuccess
        report.score >= 75 -> colors.statusWarning
        else -> colors.statusError
    }
    Column(Modifier.fillMaxWidth().clip(KaivoShapes.stepCard).background(colors.surfaceCard).border(1.dp, colors.hairline, KaivoShapes.stepCard).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HealthRing(score = report.score, color = ringColor) {
                AnimatedCounter(value = report.score, style = MaterialTheme.typography.displayLarge, color = colors.royalGold)
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text("Run success, last 24 hours", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                Text(
                    "${report.runs24h} runs · ${report.failures24h} failed · ${report.activeFlows} live Flows",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
                if (report.failing > 0) {
                    Spacer(Modifier.height(6.dp))
                    StatusBadge(if (report.failing == 1) "1 Flow keeps failing" else "${report.failing} Flows keep failing", BadgeKind.Error)
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    SectionHeader("Flows", subtitle = "Failing first. Tap one to open it.")
    if (report.rows.isEmpty()) {
        Text("No Flows yet.", color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)
    }
    report.rows.forEach { row -> RunHealthCard(row, onOpenFlow) }
    Spacer(Modifier.height(12.dp))
    Text(
        "Tip: give important Flows an error Flow (Flow info › \"If an automatic run fails\") and turn on Retry in a Step's Settings for flaky network calls.",
        style = MaterialTheme.typography.bodySmall,
        color = colors.inkMuted,
    )
}

@Composable
private fun RunHealthCard(row: com.kaivoflow.core.engine.reliability.RunHealthRow, onOpenFlow: (String) -> Unit) {
    val colors = KaivoTheme.colors
    val kind = when (row.state) {
        com.kaivoflow.core.engine.reliability.RunHealthState.Failing -> BadgeKind.Error
        com.kaivoflow.core.engine.reliability.RunHealthState.Degraded -> BadgeKind.Warning
        com.kaivoflow.core.engine.reliability.RunHealthState.Healthy -> BadgeKind.Success
        else -> BadgeKind.Neutral
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(KaivoShapes.stepCard)
            .background(colors.surfaceCard)
            .border(1.dp, if (kind == BadgeKind.Error) colors.statusError.copy(alpha = 0.5f) else colors.hairline, KaivoShapes.stepCard)
            .clickable { onOpenFlow(row.flowId) }
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(row.name, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, maxLines = 1, modifier = Modifier.weight(1f))
            StatusBadge(row.state.label, kind)
        }
        Spacer(Modifier.height(4.dp))
        val facts = buildList {
            row.successRate?.let { add("${(it * 100).toInt()}% success") }
            add(if (row.runs24h == 1) "1 run in 24h" else "${row.runs24h} runs in 24h")
            if (row.failureStreak > 1) add("${row.failureStreak} failures in a row")
            row.avgDurationMs?.let { add("avg ${if (it < 1000) "${it}ms" else "${it / 1000}s"}") }
            row.lastRunAt?.let { add("last ${fmtTime(it)}") }
        }
        Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        val failingNow = row.state == com.kaivoflow.core.engine.reliability.RunHealthState.Failing ||
            row.state == com.kaivoflow.core.engine.reliability.RunHealthState.Degraded ||
            row.lastStatus == com.kaivoflow.core.model.RunStatus.Failed
        if (failingNow && !row.lastError.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(row.lastError!!, style = MaterialTheme.typography.bodySmall, color = colors.statusError, maxLines = 2)
        }
        if (failingNow && !row.hasErrorFlow) {
            Spacer(Modifier.height(4.dp))
            Text("No error Flow set: failures stay silent.", style = MaterialTheme.typography.labelSmall, color = colors.statusWarning)
        }
    }
}
