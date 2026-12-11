@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.kaivoflow.feature.rpa.designer

import com.kaivoflow.feature.rpa.panels.UiElementsPanel
import com.kaivoflow.feature.rpa.panels.ImagesPanel
import com.kaivoflow.feature.rpa.panels.TriggersPanel
import com.kaivoflow.core.rpa.actions.DeviceNeed
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.run.BlockStructure
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.feature.rpa.RpaDesignerViewModel
import com.kaivoflow.feature.rpa.editor.ActionEditorDialog
import com.kaivoflow.feature.rpa.panels.ActionsPanel
import com.kaivoflow.feature.rpa.panels.ErrorsPanel
import com.kaivoflow.feature.rpa.panels.TestResultSheet
import com.kaivoflow.feature.rpa.panels.VariablesPanel
import com.kaivoflow.feature.rpa.ui.IconBadge
import com.kaivoflow.feature.rpa.ui.RoundIconButton
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The bottom dock's panes: side panels, as a sheet on a phone. */
enum class Pane(val label: String, val icon: ImageVector) {
    Actions("Actions", Icons.Rounded.Widgets),
    Variables("Variables", Icons.Rounded.Layers),
    Triggers("Triggers", Icons.Rounded.Bolt),
    UiElements("Elements", Icons.Rounded.TouchApp),
    Images("Images", Icons.Rounded.Image),
    Errors("Errors", Icons.Rounded.BugReport),
}
/** Editing state for the action dialog: a new step (not yet in the flow) at [insertAt], or an existing one. */
private data class Editing(val step: RpaStep, val insertAt: Int?, val index: Int)
/**
 * The RPA designer, flow designer for a phone: run toolbar, subflow tabs, the numbered action
 * list (drag actions in, long-press to reorder, tap a number for a breakpoint), a status bar, and a dock with
 * the Actions, Variables, UI elements, Images and Errors panes.
 */
@Composable
fun RpaDesignerScreen(onBack: () -> Unit, autoRun: Boolean = false, autoRecord: Boolean = false, viewModel: RpaDesignerViewModel = hiltViewModel()) {
    com.kaivoflow.feature.rpa.ui.RpaGlass { DesignerContent(onBack, autoRun, autoRecord, viewModel) }
}
@Composable
private fun DesignerContent(onBack: () -> Unit, autoRun: Boolean, autoRecord: Boolean, viewModel: RpaDesignerViewModel) {
    val c = KaivoTheme.colors
    val flow by viewModel.flow.collectAsState()
    val subflow by viewModel.subflow.collectAsState()
    val run by viewModel.run.collectAsState()
    val variables by viewModel.variables.collectAsState()
    val breakpoints by viewModel.breakpoints.collectAsState()
    val issues by viewModel.issues.collectAsState()
    val test by viewModel.test.collectAsState()
    val selected by viewModel.selected.collectAsState()
    val otherFlows by viewModel.otherFlows.collectAsState()
    val apps by viewModel.apps.collectAsState()
    val granted by viewModel.granted.collectAsState()
    val autoRuns by viewModel.autoRuns.collectAsState()
    var editingTrigger by remember { mutableStateOf<Pair<RpaStep, Boolean>?>(null) }
    // Coming back from Settings: check special access again.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { viewModel.refreshAccess(); onPauseOrDispose { } }
    val steps = flow.subflow(subflow)?.steps.orEmpty()
    val blocks = remember(steps) { BlockStructure.of(steps) }
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    /** Steps inside a collapsed Region (up to and including its End region) are hidden. */
    val hidden = remember(steps, collapsed) {
        val out = HashSet<Int>()
        steps.forEachIndexed { i, st -> if (st.id in collapsed) blocks.regionEnd(i)?.let { e -> (i + 1..e).forEach(out::add) } }
        out
    }
    val drag = remember { DragState() }
    var pane by remember { mutableStateOf<Pane?>(Pane.Actions.takeIf { steps.isEmpty() }) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var newSubflow by remember { mutableStateOf(false) }
    var subflowMenu by remember { mutableStateOf<String?>(null) }
    var renamingSubflow by remember { mutableStateOf<String?>(null) }
    var deletingSubflow by remember { mutableStateOf<String?>(null) }
    var showDelay by remember { mutableStateOf(false) }
    var recording by rememberSaveable { mutableStateOf(autoRecord) }
    val recordingNotes by viewModel.recordingNotes.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val running = run.state == RunState.Running || run.state == RunState.Stepping
    val paused = run.state == RunState.Paused
    val busy = running || paused

    LaunchedEffect(autoRun) { if (autoRun) { delay(300); viewModel.runFlow() } }
    // Follow the running step.
    LaunchedEffect(run.pc, run.state) { if (busy && run.subflow == subflow && run.pc in steps.indices) listState.animateScrollToItem(maxOf(0, run.pc - 2)) }
    // Auto-scroll while dragging near the workspace edges.
    LaunchedEffect(drag.active) {
        while (drag.active) {
            val w = drag.workspace
            if (w != null && drag.pointer.x in w.left..w.right) {
                when {
                    drag.pointer.y in (w.top - 40f)..(w.top + 90f) -> listState.scrollBy(-24f)
                    drag.pointer.y in (w.bottom - 90f)..(w.bottom + 20f) -> listState.scrollBy(24f)
                }
            }
            delay(16)
        }
    }

    fun openNew(spec: ActionSpec, at: Int) {
        pane = null
        val draft = viewModel.draftStep(spec)
        if (spec.params.isEmpty() && spec.outputs.isEmpty()) viewModel.insertStep(draft, at)
        else editing = Editing(draft, insertAt = at, index = at)
    }

    fun onDragEnd() {
        val (payload, idx) = drag.end(steps.map { it.id }) ?: return
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        when (payload) {
            is DragPayload.NewAction -> if (idx != null) openNew(payload.spec, idx)
            is DragPayload.Move -> if (idx != null) viewModel.moveStep(payload.fromIndex, idx)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // Title bar
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack, tint = c.inkPrimary)
                Column(Modifier.weight(1f)) {
                    var name by remember(flow.id) { mutableStateOf(flow.name) }
                    BasicTextField(
                        value = name, onValueChange = { name = it; viewModel.rename(it) }, singleLine = true,
                        textStyle = TextStyle(color = c.inkPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold),
                        cursorBrush = SolidColor(c.royalGold),
                    )
                    Text("RPA · ${flow.stepCount} action${if (flow.stepCount == 1) "" else "s"} · saved", color = c.inkMuted, fontSize = 11.sp)
                }
                Box {
                    var more by remember { mutableStateOf(false) }
                    RoundIconButton(Icons.Rounded.MoreVert, "More", { more = true })
                    DropdownMenu(more, { more = false }, modifier = Modifier.background(c.surfaceElevated)) {
                        DropdownMenuItem(text = { Text("Run delay: ${flow.runDelayMs} ms") }, leadingIcon = { Icon(Icons.Rounded.Timer, null) }, onClick = { more = false; showDelay = true })
                        DropdownMenuItem(text = { Text("Clear variables") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = { more = false; viewModel.clearVariables() })
                        if (subflow != com.kaivoflow.core.rpa.model.RpaFlow.MAIN) {
                            DropdownMenuItem(text = { Text("Rename subflow '$subflow'") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { more = false; renamingSubflow = subflow })
                        }
                        DropdownMenuItem(text = { Text("Copy subflow '$subflow'") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = { more = false; viewModel.duplicateSubflow(subflow) })
                        if (subflow != com.kaivoflow.core.rpa.model.RpaFlow.MAIN) DropdownMenuItem(text = { Text("Delete subflow '$subflow'") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = { more = false; deletingSubflow = subflow })
                    }
                }
            }

            // Run toolbar: Run / Pause, Stop, Run next action, Run delay
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolbarButton(
                    if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (running) "Pause" else if (paused) "Resume" else "Run",
                    primary = true, enabled = steps.isNotEmpty(),
                ) { if (running) viewModel.pauseRun() else viewModel.runFlow() }
                ToolbarButton(Icons.Rounded.SkipNext, "Next", enabled = steps.isNotEmpty() && !running) { viewModel.runNext() }
                ToolbarButton(Icons.Rounded.Stop, "Stop", enabled = busy, danger = true) { viewModel.requestStop() }
                ToolbarButton(Icons.Rounded.TouchApp, "Rec", danger = true, enabled = !busy) { recording = true }
                Spacer(Modifier.weight(1f))
                Row(Modifier.clip(RoundedCornerShape(50)).clickable { showDelay = true }.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Timer, "Run delay", tint = c.inkMuted, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("${flow.runDelayMs}", color = c.inkSecondary, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }

            // Subflow tabs
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                flow.subflows.forEach { sf ->
                    val on = sf.name == subflow
                    // Tap opens a subflow; tapping the open one (or holding any) shows Rename / Copy / Delete.
                    Box {
                        Column(
                            Modifier.clip(RoundedCornerShape(10.dp)).combinedClickable(
                                onClick = { if (on) subflowMenu = sf.name else viewModel.openSubflow(sf.name) },
                                onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); viewModel.openSubflow(sf.name); subflowMenu = sf.name },
                            ).padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(sf.name, color = if (on) c.inkPrimary else c.inkMuted, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, fontSize = 14.sp, maxLines = 1)
                                if (sf.steps.isNotEmpty()) Text("  ${sf.steps.size}", color = if (on) c.royalGold else c.inkMuted, fontSize = 12.sp)
                                if (on) Icon(Icons.Rounded.ArrowDropDown, "Subflow options", tint = c.inkMuted, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.height(2.dp).width(28.dp).clip(RoundedCornerShape(1.dp)).background(if (on) c.royalGold else Color.Transparent))
                        }
                        DropdownMenu(subflowMenu == sf.name, { subflowMenu = null }, modifier = Modifier.background(c.surfaceElevated)) {
                            val isMain = sf.name == com.kaivoflow.core.rpa.model.RpaFlow.MAIN
                            if (!isMain) DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { subflowMenu = null; renamingSubflow = sf.name })
                            DropdownMenuItem(text = { Text("Make a copy") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = { subflowMenu = null; viewModel.duplicateSubflow(sf.name) })
                            if (!isMain) DropdownMenuItem(text = { Text("Delete", color = c.velvetRose) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = c.velvetRose) }, onClick = { subflowMenu = null; deletingSubflow = sf.name })
                        }
                    }
                }
                Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { newSubflow = true }.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Add, null, tint = c.inkSecondary, modifier = Modifier.size(16.dp))
                    Text("Subflow", color = c.inkSecondary, fontSize = 13.sp)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))

            // Workspace
            Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { drag.workspace = it.boundsInRoot() }) {
                if (steps.isEmpty()) {
                    EmptyWorkspace(dragging = drag.active, onOpenActions = { pane = Pane.Actions })
                } else {
                    LazyColumn(state = listState, contentPadding = PaddingValues(top = 6.dp, bottom = 120.dp), modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(steps, key = { _, s -> s.id }) { i, step ->
                            val dropAt = if (drag.active) drag.dropIndex(steps.map { it.id }) else null
                            androidx.compose.runtime.DisposableEffect(step.id) { onDispose { drag.rows.remove(step.id) } }
                            if (i in hidden) return@itemsIndexed
                            Column(Modifier.animateItem()) {
                                if (dropAt == i) DropLine()
                                StepRow(
                                    index = i, step = step, depth = blocks.depth.getOrElse(i) { 0 },
                                    picture = step.params["Element"]?.let { id -> flow.uiElement(id)?.image }.orEmpty(),
                                    collapsed = if (BlockStructure.roleOf(step) == BlockRole.Region) step.id in collapsed else null,
                                    onToggleCollapse = { collapsed = if (step.id in collapsed) collapsed - step.id else collapsed + step.id },
                                    selected = selected == step.id,
                                    breakpoint = step.id in breakpoints,
                                    current = busy && (run.flowId.isEmpty() || run.flowId == flow.id) && run.subflow == subflow && run.pc == i,
                                    paused = paused,
                                    failed = run.state == RunState.Failed && run.subflow == subflow && run.errorIndex == i,
                                    issue = issues.firstOrNull { it.stepId == step.id && !it.warning }?.message ?: issues.firstOrNull { it.stepId == step.id }?.message,
                                    beingMoved = (drag.payload as? DragPayload.Move)?.stepId == step.id,
                                    menuOpen = menuFor == step.id,
                                    onClick = { viewModel.select(step.id) },
                                    onDoubleClick = { if (RpaCatalog.spec(step.action)?.let { it.params.isNotEmpty() || it.outputs.isNotEmpty() } == true) editing = Editing(step, null, i) },
                                    onToggleBreakpoint = { viewModel.toggleBreakpoint(step.id) },
                                    onMenu = { menuFor = step.id },
                                    onMenuDismiss = { menuFor = null },
                                    onEdit = { menuFor = null; editing = Editing(step, null, i) },
                                    onTest = { menuFor = null; viewModel.testStep(step, i) },
                                    onRunFromHere = { menuFor = null; viewModel.runFlow(fromIndex = i, keepVariables = true) },
                                    // Pick the step's element again (the app or page changed); every step using it follows.
                                    onRepair = step.params["Element"]?.let { id -> flow.uiElement(id) }?.let { el -> { menuFor = null; viewModel.repairUiElement(el) { } } },
                                    onToggleDisabled = { menuFor = null; viewModel.toggleDisabled(step.id) },
                                    onDuplicate = { menuFor = null; viewModel.duplicateStep(step.id) },
                                    onDelete = { menuFor = null; viewModel.deleteStep(step.id) },
                                    onBounds = { drag.rows[step.id] = it },
                                    onDragStart = { at -> haptics.performHapticFeedback(HapticFeedbackType.LongPress); drag.start(DragPayload.Move(step.id, i, RpaRun.summary(step)), at) },
                                    onDrag = drag::move,
                                    onDragEnd = ::onDragEnd,
                                    onDragCancel = drag::cancel,
                                )
                                if (dropAt == steps.size && i == steps.lastIndex) DropLine()
                            }
                        }
                    }
                }
                // A drop target hint while dragging over an empty area below the list.
                if (drag.active && drag.overWorkspace && steps.isEmpty()) Box(Modifier.align(Alignment.Center)) { DropLine() }
            }

            StatusBar(run, steps.size, issues.count { !it.warning }, onErrors = { pane = Pane.Errors })
            Dock(pane, variables.size, issues.size) { pane = if (pane == it) null else it }
        }

        // The open pane, over the lower part of the workspace. It stays composed while dragging (the drag
        // gesture lives in it) but slides down so the workspace is free to drop on.
        val dragFromPane = drag.payload is DragPayload.NewAction
        val slide by animateFloatAsState(if (dragFromPane) 1f else 0f, tween(180), label = "pane")
        AnimatedVisibility(
            visible = pane != null,
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 60.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().fillMaxHeight(0.55f)
                    .graphicsLayer { translationY = size.height * 0.82f * slide; alpha = 1f - 0.5f * slide }
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(c.surfaceAtelier)
                    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.07f), Color.Transparent), endY = 220f))
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.04f))), RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)),
            ) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(pane?.label ?: "", style = MaterialTheme.typography.titleMedium, color = c.inkPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        RoundIconButton(Icons.Rounded.Close, "Close pane", { pane = null })
                    }
                    when (pane) {
                        Pane.Actions -> ActionsPanel(
                            onAdd = { spec -> openNew(spec, steps.indexOfFirst { it.id == selected }.let { if (it >= 0) it + 1 else steps.size }) },
                            onDragStart = { spec, at -> drag.start(DragPayload.NewAction(spec), at) },
                            onDrag = drag::move,
                            onDragEnd = ::onDragEnd,
                            onDragCancel = drag::cancel,
                        )
                        Pane.Variables -> VariablesPanel(
                            variables, run.lastChanged, flowVariables = viewModel.knownVariables(), onClear = viewModel::clearVariables,
                            io = flow.variables, onSaveIo = viewModel::saveFlowVariable, onDeleteIo = viewModel::deleteFlowVariable,
                        )
                        Pane.Errors -> ErrorsPanel(issues, run.error, run.errorIndex, onOpen = { i -> steps.getOrNull(i)?.let { viewModel.select(it.id); pane = null } })
                        Pane.Triggers -> TriggersPanel(
                            triggers = flow.triggers, runs = autoRuns,
                            onAdd = { kind -> RpaCatalog.spec(kind)?.let { spec -> editingTrigger = spec.newStep("trg" + java.util.UUID.randomUUID().toString().take(8), emptySet()) to true } },
                            onEdit = { t -> editingTrigger = RpaStep(t.id, t.kind, t.params, note = t.note) to false },
                            onToggle = { t, on -> viewModel.setTriggerEnabled(t.id, on) },
                            onDelete = { t -> viewModel.deleteTrigger(t.id) },
                        )
                        Pane.UiElements -> UiElementsPanel(
                            elements = flow.uiElements, accessOn = DeviceNeed.ScreenAccess in granted,
                            onAdd = { viewModel.pickUiElement() }, onAllow = { viewModel.allow(DeviceNeed.ScreenAccess) },
                            onSave = viewModel::updateUiElement, onDelete = { viewModel.deleteUiElement(it.id) }, usesOf = viewModel::uiElementUses,
                            lastWebUrl = viewModel.lastWebUrl, onAddWeb = { url -> viewModel.pickWebElement(url) },
                            onTest = viewModel::testUiElement, onRepair = viewModel::repairUiElement,
                        )
                        Pane.Images -> ImagesPanel(
                            images = flow.images, accessOn = DeviceNeed.ScreenAccess in granted,
                            onCapture = { viewModel.captureImage() }, onAllow = { viewModel.allow(DeviceNeed.ScreenAccess) },
                            onRename = viewModel::updateImage, onDelete = { viewModel.deleteImage(it.id) }, usesOf = viewModel::imageUses,
                        )
                        null -> Unit
                    }
                }
            }
        }

        // The dragged item follows the finger.
        drag.payload?.let { p ->
            val density = LocalDensity.current
            val title = when (p) { is DragPayload.NewAction -> p.spec.name; is DragPayload.Move -> p.title }
            val icon = when (p) { is DragPayload.NewAction -> p.spec.icon; is DragPayload.Move -> RpaCatalog.spec(steps.firstOrNull { it.id == p.stepId }?.action ?: "")?.icon ?: "variable" }
            Row(
                Modifier.zIndex(20f)
                    .offset { IntOffset((drag.pointer.x - with(density) { 40.dp.toPx() }).roundToInt(), (drag.pointer.y - with(density) { 28.dp.toPx() }).roundToInt()) }
                    .widthIn(max = 280.dp)
                    .clip(RoundedCornerShape(16.dp)).background(c.surfaceElevated)
                    .border(1.5.dp, if (drag.overWorkspace) c.royalGold else c.hairline, RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(icon, c.royalGold, 28)
                Spacer(Modifier.width(10.dp))
                Text(title, color = c.inkPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    if (recording) RecordStartDialog(
        apps = apps, onNeedApps = viewModel::loadApps, lastUrl = viewModel.lastWebUrl, accessOn = DeviceNeed.ScreenAccess in granted,
        browsers = remember { viewModel.device.browserPackages() },
        // The recorded steps are what matters when it comes back: no pane over them.
        onApps = { app -> recording = false; pane = null; viewModel.record(app = app) },
        onWeb = { url -> recording = false; pane = null; viewModel.record(url = url) },
        onDismiss = { recording = false },
    )
    if (recordingNotes.isNotEmpty()) androidx.compose.material3.AlertDialog(
        onDismissRequest = viewModel::clearRecordingNotes,
        confirmButton = { androidx.compose.material3.TextButton(onClick = viewModel::clearRecordingNotes) { Text("OK", color = c.royalGold) } },
        title = { Text("Recorded steps added", color = c.inkPrimary) },
        text = { Text(recordingNotes.joinToString(" "), color = c.inkSecondary) },
        containerColor = c.surfaceCard,
    )

    editing?.let { e ->
        ActionEditorDialog(
            step = e.step,
            isNew = e.insertAt != null,
            variables = viewModel.knownVariables(e.index),
            liveValues = variables,
            subflows = flow.subflows.map { it.name }.filter { it != subflow && it != com.kaivoflow.core.rpa.model.RpaFlow.MAIN },
            labels = viewModel.labels(),
            flows = otherFlows,
            apps = apps,
            onNeedApps = viewModel::loadApps,
            granted = granted,
            onAllow = viewModel::allow,
            // Rebuilt when access changes, so an open picker notices access allowed in Settings.
            files = remember(granted) { viewModel.fileBrowsing() },
            uiElements = flow.uiElements,
            onPickElement = { done -> viewModel.pickUiElement(onAdded = done) },
            lastWebUrl = viewModel.lastWebUrl,
            onPickWebElement = { url, done -> if (!viewModel.pickWebElement(url, done)) done(null) },
            images = flow.images,
            onCaptureImage = { done -> viewModel.captureImage(onAdded = done) },
            onSaveElement = viewModel::updateUiElement,
            onTestElement = viewModel::testUiElement,
            onRepairElement = viewModel::repairUiElement,
            onTest = { s -> viewModel.testStep(s, e.index) },
            onSave = { s -> if (e.insertAt != null) viewModel.insertStep(s, e.insertAt) else viewModel.updateStep(s); editing = null },
            onCancel = { editing = null },
        )
    }

    editingTrigger?.let { (st, isNew) ->
        ActionEditorDialog(
            step = st, isNew = isNew, variables = emptyList(), liveValues = emptyMap(),
            apps = apps, onNeedApps = viewModel::loadApps, granted = granted, onAllow = viewModel::allow,
            onTest = { }, onSave = { s ->
                viewModel.saveTrigger(com.kaivoflow.core.rpa.trigger.RpaTrigger(s.id, s.action, s.params, flow.triggers.firstOrNull { it.id == s.id }?.enabled ?: true, s.note))
                editingTrigger = null
            },
            onCancel = { editingTrigger = null },
        )
    }

    test?.let { t -> TestResultSheet(t, onKeep = viewModel::keepTestResult, onDismiss = viewModel::dismissTest, onRunAbove = { viewModel.testInContext(t.step, t.index) }) }

    if (newSubflow) NameDialog("New subflow", "Subflow name", "", problem = { flow.subflowNameProblem(it) }, onDone = { n -> if (n == null || viewModel.addSubflow(n) == null) newSubflow = false })
    renamingSubflow?.let { old ->
        NameDialog("Rename subflow", "Subflow name", old, problem = { flow.subflowNameProblem(it, except = old) }, onDone = { n -> if (n == null || viewModel.renameSubflow(old, n) == null) renamingSubflow = null })
    }
    deletingSubflow?.let { name ->
        val calls = viewModel.subflowCalls(name)
        val count = flow.subflow(name)?.steps?.size ?: 0
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deletingSubflow = null },
            containerColor = c.surfaceElevated,
            title = { Text("Delete subflow '$name'?", color = c.inkPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    buildString {
                        append(if (count == 0) "It has no actions." else "Its $count action${if (count == 1) "" else "s"} will be deleted too.")
                        if (calls > 0) append(" $calls step${if (calls == 1) " calls" else "s call"} it and will show an error until you point ${if (calls == 1) "it" else "them"} at another subflow.")
                        append(" This can't be undone.")
                    },
                    color = c.inkSecondary,
                )
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { viewModel.deleteSubflow(name); deletingSubflow = null }) { Text("Delete", color = c.velvetRose, fontWeight = FontWeight.Bold) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { deletingSubflow = null }) { Text("Cancel", color = c.inkSecondary) } },
        )
    }
    if (showDelay) NameDialog("Run delay (ms)", "Wait after each action", flow.runDelayMs.toString(), numeric = true, onDone = { v -> v?.toIntOrNull()?.let(viewModel::setRunDelay); showDelay = false })
}
internal val RunState.isEnded get() = this == RunState.Finished || this == RunState.Failed || this == RunState.Stopped
