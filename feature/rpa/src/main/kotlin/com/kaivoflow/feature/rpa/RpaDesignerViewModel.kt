package com.kaivoflow.feature.rpa

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.rpa.actions.ControlActions
import com.kaivoflow.core.rpa.actions.FlowActions
import com.kaivoflow.core.rpa.actions.FlowLookup
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.FlowVariable
import com.kaivoflow.core.rpa.run.BackgroundFlow
import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.run.BlockStructure
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepOutcome
import com.kaivoflow.feature.rpa.data.RpaFlowStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.core.rpa.ui.RpaImage
import com.kaivoflow.core.rpa.ui.UiFinder
import com.kaivoflow.core.rpa.actions.PhoneFolder
import com.kaivoflow.feature.rpa.ui.FileBrowsing
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.actions.RunServices
import com.kaivoflow.feature.rpa.device.AndroidDevicePort
import java.util.UUID
import javax.inject.Inject

/** What the designer shows about the current or last run. */
data class RunUi(
    val state: RunState = RunState.Ready,
    /** Index of the step that runs next (or is paused on). */
    val pc: Int = -1,
    val subflow: String = RpaFlow.MAIN,
    val errorIndex: Int = -1,
    val error: String? = null,
    val lastChanged: Set<String> = emptySet(),
    val finishedInMs: Long? = null,
    val executed: Int = 0,
    /** Set while a Wait action pauses the run. */
    val waitingMs: Long? = null,
    /** The flow whose step runs next (another flow while Run RPA flow runs it); empty before a run. */
    val flowId: String = "",
    /** True after the first Stop asked a flow with If safe stop requested to stop safely. */
    val safeStopRequested: Boolean = false,
)
/** The playground's answer to "Test this step". */
data class TestResult(
    val step: RpaStep,
    val ok: Boolean,
    val error: RpaError?,
    val changed: Map<String, RpaValue>,
    val millis: Long,
    val pending: Map<String, RpaValue>,
    val index: Int = -1,
    val ranAbove: Int = 0,
    /** What a block step decided ("The condition is true…"). */
    val notes: List<String> = emptyList(),
)
@HiltViewModel
class RpaDesignerViewModel @Inject constructor(
    private val store: RpaFlowStore,
    /** The phone, for System actions. */
    val device: AndroidDevicePort,
    private val triggerEngine: com.kaivoflow.feature.rpa.trigger.RpaTriggerEngine,
    private val prefs: com.kaivoflow.feature.rpa.data.RpaPrefs,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val flowId: String = checkNotNull(savedState.get<String>("flowId"))
    /** Opened by "Record a task", which makes a new flow just for the recording. */
    private val madeForRecording: Boolean = savedState.get<Boolean>("record") == true

    /** This flow's latest automatic runs (Triggers pane). */
    val autoRuns: StateFlow<List<com.kaivoflow.feature.rpa.trigger.RpaAutoRun>> = triggerEngine.history
        .map { all -> all.filter { it.flowId == flowId } }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Adds or replaces a trigger. */
    fun saveTrigger(t: com.kaivoflow.core.rpa.trigger.RpaTrigger) = change { f ->
        f.copy(triggers = if (f.triggers.any { it.id == t.id }) f.triggers.map { if (it.id == t.id) t else it } else f.triggers + t)
    }

    fun setTriggerEnabled(id: String, on: Boolean) = change { f -> f.copy(triggers = f.triggers.map { if (it.id == id) it.copy(enabled = on) else it }) }
    fun deleteTrigger(id: String) = change { f -> f.copy(triggers = f.triggers.filterNot { it.id == id }) }

    private val _flow = MutableStateFlow(store.get(flowId) ?: RpaFlow(flowId))
    val flow: StateFlow<RpaFlow> = _flow.asStateFlow()

    private val _subflow = MutableStateFlow(RpaFlow.MAIN)
    val subflow: StateFlow<String> = _subflow.asStateFlow()

    private val _breakpoints = MutableStateFlow<Set<String>>(emptySet())
    val breakpoints: StateFlow<Set<String>> = _breakpoints.asStateFlow()

    private val _run = MutableStateFlow(RunUi())
    val run: StateFlow<RunUi> = _run.asStateFlow()

    /** Variables of the last run / playground session (the Variables pane shows these). */
    private val _variables = MutableStateFlow<Map<String, RpaValue>>(emptyMap())
    val variables: StateFlow<Map<String, RpaValue>> = _variables.asStateFlow()

    private val _test = MutableStateFlow<TestResult?>(null)
    val test: StateFlow<TestResult?> = _test.asStateFlow()

    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    /** Finds the flows Run RPA flow calls (always the store's latest copy). */
    private val flowLookup = FlowLookup { id -> if (id == _flow.value.id) _flow.value else store.get(id) }

    /** The other RPA flows, for Run RPA flow's picker. */
    val otherFlows: StateFlow<List<RpaFlow>> = store.flows.map { all -> all.filter { it.id != flowId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val issues: StateFlow<List<RpaValidator.Issue>> = kotlinx.coroutines.flow.combine(_flow, _subflow, store.flows) { f, sf, _ -> RpaValidator.check(f, sf, flowLookup) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var session: RpaRun? = null
    private var job: Job? = null
    private val resume = MutableStateFlow(0)

    init {
        // The store loads from disk asynchronously; pick up the saved flow once it arrives.
        if (store.get(flowId) == null) viewModelScope.launch {
            store.flows.first { list -> list.any { it.id == flowId } }
            store.get(flowId)?.let { _flow.value = it }
        }
    }

    val steps: List<RpaStep> get() = _flow.value.subflow(_subflow.value)?.steps.orEmpty()

    // region Editing

    private fun change(transform: (RpaFlow) -> RpaFlow) {
        _flow.update(transform)
        store.save(_flow.value)
    }

    fun rename(name: String) = change { it.copy(name = name.take(80)) }

    /** Adds or replaces (by [previousName]) an input/output variable. False when the name is invalid or taken. */
    fun saveFlowVariable(variable: FlowVariable, previousName: String?): Boolean {
        val name = variable.name.trim()
        if (!RpaExpressions.isValidName(name)) return false
        if (_flow.value.variables.any { it.name.equals(name, true) && !it.name.equals(previousName, true) }) return false
        val clean = variable.copy(name = name)
        change { f ->
            val list = f.variables.toMutableList()
            val at = list.indexOfFirst { it.name == previousName }
            if (at >= 0) list[at] = clean else list += clean
            f.copy(variables = list)
        }
        return true
    }

    fun deleteFlowVariable(name: String) = change { f -> f.copy(variables = f.variables.filterNot { it.name == name }) }
    fun setRunDelay(ms: Int) = change { it.copy(runDelayMs = ms.coerceIn(0, 5000)) }
    fun select(id: String?) { _selected.value = id }
    fun openSubflow(name: String) { _subflow.value = name; _selected.value = null }

    /** Adds a subflow and opens it; returns why the name can't be used (null when added). */
    fun addSubflow(name: String): String? {
        _flow.value.subflowNameProblem(name)?.let { return it }
        val n = name.trim()
        change { it.copy(subflows = it.subflows + RpaSubflow(n)) }
        _subflow.value = n
        _selected.value = null
        return null
    }

    /** Renames a subflow and every step that calls it; returns why the name can't be used (null when done). */
    fun renameSubflow(from: String, to: String): String? {
        if (from == RpaFlow.MAIN) return "Main can't be renamed."
        if (to.trim() == from) return null
        _flow.value.subflowNameProblem(to, except = from)?.let { return it }
        change { it.renameSubflow(from, to) }
        if (_subflow.value == from) _subflow.value = to.trim()
        return null
    }

    /** Copies a subflow (with all its actions) and opens the copy. */
    fun duplicateSubflow(name: String) {
        val copy = _flow.value.copyName(name)
        change { it.duplicateSubflow(name, copy) { UUID.randomUUID().toString() } }
        _subflow.value = copy
        _selected.value = null
    }

    /** How many steps call a subflow (Run subflow steps and On error rules). */
    fun subflowCalls(name: String): Int = _flow.value.subflowCalls(name).size

    fun deleteSubflow(name: String) {
        if (name == RpaFlow.MAIN) return
        change { it.copy(subflows = it.subflows.filterNot { s -> s.name == name }) }
        if (_subflow.value == name) { _subflow.value = RpaFlow.MAIN; _selected.value = null }
    }

    /** Every variable name the flow can produce (for unique names and the {x} picker). */
    fun knownVariables(beforeIndex: Int = Int.MAX_VALUE): List<String> {
        val names = LinkedHashSet<String>()
        _flow.value.variables.forEach { names += it.name }
        if (_flow.value.triggers.isNotEmpty()) names += RpaValidator.TRIGGER_VARIABLE
        _flow.value.subflows.forEach { sf -> sf.steps.forEachIndexed { i, s -> if (sf.name != _subflow.value || i < beforeIndex) names += RpaValidator.producedVariables(s, flowLookup) } }
        names += _variables.value.keys
        return names.toList()
    }

    /** A new step for [spec] (not yet in the flow): defaults and unique produced-variable names. */
    fun draftStep(spec: ActionSpec): RpaStep = spec.newStep(UUID.randomUUID().toString(), knownVariables().toSet())

    /** Inserts a step; a block opener (If, Switch, a loop) comes with its End. */
    fun insertStep(step: RpaStep, at: Int) {
        val block = RpaCatalog.spec(step.action)?.block
        val closer = when {
            block?.opensBlock == true -> ControlActions.end.spec.id
            block == BlockRole.Region -> FlowActions.endRegion.spec.id
            else -> null
        }
        val added = if (closer != null) listOf(step, RpaStep(UUID.randomUUID().toString(), closer)) else listOf(step)
        change { f -> f.updateSubflow(_subflow.value) { sf -> sf.copy(steps = sf.steps.toMutableList().apply { addAll(at.coerceIn(0, size), added) }) } }
        _selected.value = step.id
    }

    fun updateStep(step: RpaStep) = change { f -> f.updateSubflow(_subflow.value) { it.replace(step) } }

    /** The steps a row stands for: an opener or its End stands for the whole block, a Region for its group. */
    private fun unitRange(index: Int): IntRange {
        val blocks = BlockStructure.of(steps)
        val role = BlockStructure.roleOf(steps[index])
        if (role == BlockRole.Region) return index..(blocks.regionEnd(index) ?: index)
        if (role == BlockRole.EndRegion) {
            val start = (index - 1 downTo 0).firstOrNull { BlockStructure.roleOf(steps[it]) == BlockRole.Region && blocks.regionEnd(it) == index }
            return (start ?: index)..index
        }
        val opener = when {
            role.opensBlock -> index
            role == BlockRole.End -> blocks.openerOf(index)
            else -> null
        } ?: return index..index
        return blocks.blockRange(opener)
    }

    /** Labels of the open subflow, for Go to and On error's "Go to label". */
    fun labels(): List<String> = steps.filter { it.action == RpaRun.LABEL_ACTION }.mapNotNull { it.params["LabelName"]?.trim()?.takeIf(String::isNotEmpty) }.distinct()

    fun deleteStep(id: String) {
        val i = steps.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val ids = steps.slice(unitRange(i)).map { it.id }.toSet()
        change { f -> f.updateSubflow(_subflow.value) { sf -> sf.copy(steps = sf.steps.filterNot { it.id in ids }) } }
        _breakpoints.update { it - ids }
    }

    /** Moves a step (or a whole block) so it lands before the step now at [to] (to == size: at the end). */
    fun moveStep(from: Int, to: Int) {
        val range = unitRange(from)
        if (to in range.first..range.last + 1) return
        change { f ->
            f.updateSubflow(_subflow.value) { sf ->
                val list = sf.steps.toMutableList()
                val moving = list.subList(range.first, range.last + 1).toList()
                repeat(moving.size) { list.removeAt(range.first) }
                val target = if (to > range.last) to - moving.size else to
                list.addAll(target.coerceIn(0, list.size), moving)
                sf.copy(steps = list)
            }
        }
    }

    fun toggleDisabled(id: String) {
        val i = steps.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val disable = !steps[i].disabled
        val ids = steps.slice(unitRange(i)).map { it.id }.toSet()
        change { f -> f.updateSubflow(_subflow.value) { sf -> sf.copy(steps = sf.steps.map { if (it.id in ids) it.copy(disabled = disable) else it }) } }
    }

    fun duplicateStep(id: String) {
        val i = steps.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val range = unitRange(i)
        val copies = steps.slice(range).map { it.copy(id = UUID.randomUUID().toString()) }
        change { f -> f.updateSubflow(_subflow.value) { sf -> sf.copy(steps = sf.steps.toMutableList().apply { addAll(range.last + 1, copies) }) } }
        _selected.value = copies.first().id
    }

    fun toggleBreakpoint(id: String) = _breakpoints.update { if (id in it) it - id else it + id }

    // endregion

    // region Run / debug

    fun runFlow(fromIndex: Int = 0, keepVariables: Boolean = false) {
        val s = _run.value.state
        if (s == RunState.Paused && session != null && fromIndex == 0 && !keepVariables) { resumeRun(); return }
        stopRun()
        _run.update { it.copy(safeStopRequested = false, waitingMs = null) }
        val r = RpaRun(_flow.value, _subflow.value, initialVariables = if (keepVariables) _variables.value else emptyMap(), flows = flowLookup, device = device)
        session = r
        r.start(fromIndex)
        if (!keepVariables) _variables.value = emptyMap()
        loop(r, stepOnce = false)
    }

    /** Run next action (F10): run one step and pause; starts a run when none is going. */
    fun runNext() {
        val r = session?.takeIf { !it.isDone } ?: RpaRun(_flow.value, _subflow.value, flows = flowLookup, device = device).also { session = it; it.start(); _variables.value = emptyMap(); it.pause(); loop(it, stepOnce = true) }
        r.stepMode()
        resume.update { it + 1 }
    }

    fun pauseRun() { session?.pause(); publish() }
    fun resumeRun() { session?.resume(); resume.update { it + 1 } }
    /**
     * Stop. When the flow has an If safe stop requested action, the first Stop asks for a safe stop (the flow
     * finishes its safe-stop block); a second Stop ends it at once.
     */
    fun requestStop() {
        val r = session
        if (r != null && !r.isDone && r.handlesSafeStop && !r.safeStopRequested) { r.requestSafeStop(); _run.update { it.copy(safeStopRequested = true) }; return }
        stopRun()
    }

    fun stopRun() {
        session?.stop()
        runCatching { device.keepScreenOn(false) }
        runCatching { device.blockTouches(false) }
        job?.cancel()
        job = null
        publish()
    }

    private fun loop(r: RpaRun, stepOnce: Boolean) {
        job?.cancel()
        val started = System.currentTimeMillis()
        job = viewModelScope.launch {
            var resumedAt = if (stepOnce) r.pc else -1
            publish()
            while (!r.isDone) {
                if (r.state == RunState.Paused) {
                    publish()
                    val seen = resume.value
                    resume.first { it != seen }
                    resumedAt = r.pc
                    continue
                }
                if (r.state != RunState.Stepping && r.atBreakpoint(_breakpoints.value, resumedAt)) { r.pause(); continue }
                publish()
                val stepping = r.state == RunState.Stepping
                // Steps may touch the phone (ping, apps), so they run off the main thread.
                var outcome: StepOutcome? = withContext(Dispatchers.Default) { r.executeNext() }
                // A failed step with retries left, or a step waiting for the phone: wait, then call it again.
                while (!r.isDone && r.state != RunState.Stopped) {
                    val wait = outcome?.retryInMs ?: outcome?.pollInMs ?: break
                    publish()
                    delay(wait)
                    outcome = withContext(Dispatchers.Default) { r.executeNext() }
                }
                outcome?.background?.let(::runAlongside)
                // Wait: pause for its duration, showing it in the status bar.
                outcome?.waitMs?.takeIf { it > 0 && !r.isDone }?.let { ms ->
                    _run.update { it.copy(waitingMs = ms) }
                    delay(ms)
                    _run.update { it.copy(waitingMs = null) }
                }
                _variables.value = LinkedHashMap(r.variables)
                _run.update { it.copy(lastChanged = outcome?.changed.orEmpty(), executed = it.executed + 1) }
                resumedAt = -1
                if (stepping && !r.isDone) r.pause()
                publish()
                if (!r.isDone && !stepping) delay(_flow.value.runDelayMs.toLong())
            }
            // A run never leaves the screen held awake, or touches blocked, after it ends.
            runCatching { device.keepScreenOn(false) }
            runCatching { device.blockTouches(false) }
            _run.update { it.copy(finishedInMs = System.currentTimeMillis() - started) }
            publish()
        }
    }

    /**
     * Run RPA flow without "Wait for flow to complete": the called flow runs on its own, alongside this one;
     * its outputs are ignored.
     */
    private fun runAlongside(start: BackgroundFlow) {
        val called = flowLookup.find(start.flowId) ?: return
        viewModelScope.launch {
            val r = RpaRun(called, initialVariables = start.inputs, flows = flowLookup, device = device)
            r.start()
            while (!r.isDone) {
                val o = withContext(Dispatchers.Default) { r.executeNext() }
                (o?.retryInMs ?: o?.pollInMs ?: o?.waitMs)?.let { delay(it) }
                delay(called.runDelayMs.toLong())
            }
        }
    }

    private fun publish() {
        val r = session ?: return
        _run.update {
            it.copy(
                state = r.state,
                pc = if (r.isDone) -1 else r.pc,
                flowId = r.currentFlowId,
                subflow = if (r.state == RunState.Failed) r.lastErrorSubflow else r.currentSubflow,
                errorIndex = r.lastErrorIndex,
                error = r.lastError?.let { e -> "${e.message}" },
                finishedInMs = if (r.isDone) it.finishedInMs else null,
            )
        }
    }

    // endregion

    // region Playground

    /** Runs one step against the current variables without touching the flow; the person may keep the result. */
    fun testStep(step: RpaStep, index: Int = -1) = viewModelScope.launch {
        val vars = LinkedHashMap(_variables.value)
        val t0 = System.nanoTime()
        val res = withContext(Dispatchers.Default) { RpaRun.execute(step, vars, services = playgroundServices) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        val notes = if (res.pollAfterMs != null) res.notes + "It would now wait for the app; run the flow to see the wait." else res.notes
        _test.value = TestResult(step, res.error == null, res.error, res.changed.associateWith { vars.getValue(it) }, ms, vars, index, notes = notes)
    }

    /** What a step tested in the playground can use: the phone and this flow's saved values. */
    private val playgroundServices = object : RunServices {
        override val lastError: RpaValue.Obj? = null
        override fun clearLastError() = Unit
        override val device = this@RpaDesignerViewModel.device
        override val flowId: String get() = _flow.value.id
        // A test has no Stop button, so a script or command that never ends gives up after this.
        override val defaultTimeLimitMs: Long = 30_000
        override fun uiElement(id: String) = _flow.value.uiElement(id)
        override fun image(id: String) = _flow.value.image(id)
    }

    // region Phone

    private val _apps = MutableStateFlow<List<AppInfo>>(emptyList())
    /** Apps the app pickers offer (loaded on first use). */
    val apps: StateFlow<List<AppInfo>> = _apps.asStateFlow()

    fun loadApps() { if (_apps.value.isEmpty()) viewModelScope.launch { _apps.value = withContext(Dispatchers.IO) { device.installedApps() } } }

    private val _granted = MutableStateFlow(currentAccess())
    /** Special access KaivoFlow has (Usage access, Modify system settings). */
    val granted: StateFlow<Set<DeviceNeed>> = _granted.asStateFlow()

    private fun currentAccess(): Set<DeviceNeed> = buildSet {
        if (device.hasUsageAccess()) add(DeviceNeed.UsageAccess)
        if (device.canModifySettings()) add(DeviceNeed.ModifySettings)
        if (device.hasAllFilesAccess()) add(DeviceNeed.AllFiles)
        if (device.screenAccessOn()) add(DeviceNeed.ScreenAccess)
        if (device.notificationAccessOn()) add(DeviceNeed.NotificationAccess)
        if (device.smsAllowed()) add(DeviceNeed.Sms)
    }

    fun refreshAccess() { _granted.value = currentAccess() }

    /** What file and folder fields' Browse button can open: the usual phone folders first. */
    fun fileBrowsing(): FileBrowsing {
        val jumps = listOf(PhoneFolder.AppFolder to "KaivoFlow", PhoneFolder.Download to "Download", PhoneFolder.Documents to "Documents",
            PhoneFolder.Pictures to "Pictures", PhoneFolder.Camera to "Camera", PhoneFolder.Screenshots to "Screenshots", PhoneFolder.PhoneStorage to "Phone storage")
        return FileBrowsing(
            shortcuts = jumps.mapNotNull { (f, label) -> runCatching { label to device.phoneFolder(f) }.getOrNull() },
            start = if (device.hasAllFilesAccess()) device.phoneFolder(PhoneFolder.Download) else device.appFolder(),
            canUse = device::canUseFile,
            onAllow = device::openAllFilesSettings,
        )
    }

    /** Opens the settings screen where the user allows [need]. */
    fun allow(need: DeviceNeed) = when (need) {
        DeviceNeed.UsageAccess -> device.openUsageAccessSettings()
        DeviceNeed.ModifySettings -> device.openModifySettings()
        DeviceNeed.AllFiles -> device.openAllFilesSettings()
        DeviceNeed.ScreenAccess -> device.openAccessibilitySettings()
        DeviceNeed.NotificationAccess -> device.openNotificationAccessSettings()
        DeviceNeed.Sms -> device.openAppPermissions()
    }

    // region UI elements

    /**
     * Picks a new UI element on another app's screen (opening [app] first when given) and adds it to the flow;
     * [onAdded] gets it (null when cancelled or when accessibility is off).
     */
    fun pickUiElement(app: String? = null, onAdded: (UiElement?) -> Unit = {}) {
        if (!device.screenAccessOn()) { device.openAccessibilitySettings(); onAdded(null); return }
        val id = "el" + java.util.UUID.randomUUID().toString().take(8)
        val image = java.io.File(device.appFolder(), "rpa/images/${_flow.value.id}/$id.png").path
        device.pickElement(app, image) { result, picture ->
            val r = result ?: return@pickElement onAdded(null)
            // A second "Button 'Send'" becomes "Button 'Send' 2".
            val base = UiFinder.nameFor(r.node)
            val taken = _flow.value.uiElements.map { it.name }.toSet()
            val name = if (base !in taken) base else (2..999).map { "$base $it" }.first { it !in taken }
            val el = UiElement(id, name, r.screen.packageName, device.appLabel(r.screen.packageName), UiFinder.selectorsFor(r.screen.root, r.node), picture.orEmpty(), r.node.bounds)
            change { f -> f.copy(uiElements = f.uiElements + el) }
            onAdded(el)
        }
    }

    /**
     * Repair: picks the element again on its app's screen (or web page) and keeps its name, id and every step that
     * uses it; only how it's found and its picture change. [done] gets the repaired element (null when cancelled).
     */
    fun repairUiElement(el: UiElement, done: (UiElement?) -> Unit) {
        if (el.isWeb) {
            val u = webAddress(el.url) ?: return done(null)
            var fixed: UiElement? = null
            device.recordWeb(u, pickOnly = true,
                onEvent = { json ->
                    val o = runCatching { org.json.JSONObject(json) }.getOrNull()
                    if (o?.optString("kind") == "Pick" && fixed == null) {
                        com.kaivoflow.core.rpa.web.WebSelectors.fromCapture(o.optJSONObject("el")?.toString() ?: return@recordWeb, el.id, url = o.optString("url"))?.let { cap ->
                            fixed = el.copy(selectors = cap.selectors, pickedBounds = cap.pickedBounds, url = cap.url).also(::updateUiElement)
                        }
                    }
                },
                onEnd = { done(fixed) })
            return
        }
        if (!device.screenAccessOn()) { device.openAccessibilitySettings(); return done(null) }
        val image = java.io.File(device.appFolder(), "rpa/images/${_flow.value.id}/${el.id}-${System.currentTimeMillis() % 100000}.png").path
        device.pickElement(el.app.ifBlank { null }, image) { result, picture ->
            val r = result ?: return@pickElement done(null)
            val fixed = el.copy(selectors = UiFinder.selectorsFor(r.screen.root, r.node), image = picture ?: el.image, pickedBounds = r.node.bounds, app = r.screen.packageName)
            updateUiElement(fixed)
            done(fixed)
        }
    }

    /** Test: what each of an app element's selectors finds on its app's screen now (−1 = unticked; null = couldn't look). */
    fun testUiElement(el: UiElement, done: (List<Int>?) -> Unit) {
        if (!device.screenAccessOn()) { device.openAccessibilitySettings(); return done(null) }
        device.testElement(el, done)
    }

    fun updateUiElement(el: UiElement) = change { f -> f.copy(uiElements = f.uiElements.map { if (it.id == el.id) el else it }) }

    fun deleteUiElement(id: String) {
        _flow.value.uiElement(id)?.image?.takeIf { it.isNotBlank() }?.let { runCatching { java.io.File(it).delete() } }
        change { f -> f.copy(uiElements = f.uiElements.filterNot { it.id == id }) }
    }

    // Images

    /** Captures a new image from another app's screen (dragging a box) and adds it to the flow. */
    fun captureImage(app: String? = null, onAdded: (RpaImage?) -> Unit = {}) {
        if (!device.screenAccessOn()) { device.openAccessibilitySettings(); onAdded(null); return }
        val id = "img" + java.util.UUID.randomUUID().toString().take(8)
        val path = java.io.File(device.appFolder(), "rpa/images/${_flow.value.id}/$id.png").path
        device.captureImage(app, path) { box ->
            val b = box ?: return@captureImage onAdded(null)
            val taken = _flow.value.images.map { it.name }.toSet()
            val name = (1..999).map { "Image $it" }.first { it !in taken }
            val img = RpaImage(id, name, path, b.width, b.height)
            change { f -> f.copy(images = f.images + img) }
            onAdded(img)
        }
    }

    fun updateImage(img: RpaImage) = change { f -> f.copy(images = f.images.map { if (it.id == img.id) img else it }) }

    fun deleteImage(id: String) {
        _flow.value.image(id)?.file?.let { runCatching { java.io.File(it).delete() } }
        change { f -> f.copy(images = f.images.filterNot { it.id == id }) }
    }

    fun imageUses(id: String): Int = _flow.value.subflows.sumOf { sf -> sf.steps.count { it.params["Image"] == id } }

    /** How many steps use a UI element (shown before deleting it). */
    fun uiElementUses(id: String): Int = _flow.value.subflows.sumOf { sf -> sf.steps.count { st -> st.params.any { (k, v) -> v == id && (k == "Element" || k == "List" || k == "Target") } } }

    // region Recorder

    /** The last web address recorded or picked on, offered again next time. */
    var lastWebUrl: String = "https://"
        private set

    /** Notes about the last recording (a password that wasn't kept), shown once in the designer. */
    private val _recordingNotes = MutableStateFlow<List<String>>(emptyList())
    val recordingNotes: StateFlow<List<String>> = _recordingNotes.asStateFlow()

    fun clearRecordingNotes() { _recordingNotes.value = emptyList() }

    /**
     * Records the person doing the task once: starting in [app], on the website [url], or on the home screen. On
     * Done the steps go in after the selected step, inside a "Recorded steps" region, with the elements they use.
     */
    fun record(app: String? = null, url: String? = null) {
        if (!device.screenAccessOn()) { device.openAccessibilitySettings(); return }
        val web = url?.let(::webAddress)
        if (web != null) lastWebUrl = web
        val f = _flow.value
        val variables = f.variables.map { it.name }.toSet() + f.subflows.flatMap { sf -> sf.steps.flatMap { it.outputs.values } }
        val st = prefs.current
        device.record(f.uiElements, variables, app, web, pictures = st.recordPictures, haptics = st.recordHaptics) { result -> if (result != null) addRecorded(result) }
    }

    private fun addRecorded(r: com.kaivoflow.core.rpa.record.RecordingResult) {
        if (r.steps.isEmpty()) return
        val used = r.steps.flatMap { it.params.values }.toSet()
        val elements = r.elements.filter { it.id in used }
        val at = currentSteps().indexOfFirst { it.id == _selected.value }.let { if (it >= 0) (unitRange(it).last + 1) else currentSteps().size }
        change { f -> f.copy(uiElements = f.uiElements + elements).updateSubflow(_subflow.value) { sf -> sf.copy(steps = sf.steps.toMutableList().apply { addAll(at.coerceIn(0, size), r.steps) }) } }
        _selected.value = r.steps.last().id
        _recordingNotes.value = r.notes
    }

    /** Picks one element on a web page for the Elements pane (and the step being edited). */
    fun pickWebElement(url: String, onAdded: (com.kaivoflow.core.rpa.ui.UiElement?) -> Unit = {}): Boolean {
        val u = webAddress(url) ?: return false
        lastWebUrl = u
        var added: com.kaivoflow.core.rpa.ui.UiElement? = null
        return device.recordWeb(u, pickOnly = true,
            onEvent = { json ->
                val o = runCatching { org.json.JSONObject(json) }.getOrNull()
                if (o?.optString("kind") == "Pick" && added == null) {
                    val el = o.optJSONObject("el")?.toString()?.let { cap ->
                        com.kaivoflow.core.rpa.web.WebSelectors.fromCapture(cap, "el" + UUID.randomUUID().toString().take(8), _flow.value.uiElements.map { it.name }.toSet(), o.optString("url"))
                    }
                    if (el != null) { added = el; change { f -> f.copy(uiElements = f.uiElements + el) } }
                }
            },
            onEnd = { onAdded(added) })
    }

    private fun webAddress(url: String): String? {
        val u = url.trim()
        if (u.isEmpty() || u == "https://" || u == "http://") return null
        return if (u.startsWith("http://") || u.startsWith("https://")) u else "https://$u"
    }

    private fun currentSteps(): List<RpaStep> = _flow.value.subflow(_subflow.value)?.steps.orEmpty()

    // endregion

    // endregion

    // endregion

    /**
     * Playground: run the flow from the top (blocks and loops included) until [index] is next, then test [step]
     * on what that produced, so a step deep in the flow can be tried in context with one tap.
     */
    fun testInContext(step: RpaStep, index: Int) {
        val r = RpaRun(_flow.value, _subflow.value, flows = flowLookup, device = device)
        r.runUntil(index.coerceIn(0, steps.size))
        val err = r.lastError
        if (r.state == RunState.Failed && err != null) {
            val failed = _flow.value.subflow(r.lastErrorSubflow)?.steps?.getOrNull(r.lastErrorIndex)
            val name = failed?.let { RpaCatalog.spec(it.action)?.name } ?: "an action"
            _test.value = TestResult(step, false, RpaError(err.code, "Action ${r.lastErrorIndex + 1} ($name) failed first: ${err.message}"), emptyMap(), 0, LinkedHashMap(r.variables), index)
            return
        }
        val vars = LinkedHashMap(r.variables)
        val t0 = System.nanoTime()
        val res = RpaRun.execute(step, vars, services = playgroundServices)
        val ms = (System.nanoTime() - t0) / 1_000_000
        _test.value = TestResult(step, res.error == null, res.error, res.changed.associateWith { vars.getValue(it) }, ms, vars, index, ranAbove = r.history.count { !it.skipped }, notes = res.notes)
    }

    fun keepTestResult() { _test.value?.let { t -> if (t.ok) _variables.value = t.pending }; _test.value = null }
    fun dismissTest() { _test.value = null }
    fun clearVariables() { if (_run.value.state != RunState.Running) _variables.value = emptyMap() }

    // endregion

    override fun onCleared() {
        job?.cancel()
        // "Record a task" made this flow for a recording that was thrown away: nothing was ever added, so it doesn't
        // stay in My flows as an empty "RPA flow 7" (it goes to Recently deleted, like any deleted flow).
        val f = store.get(flowId)
        if (madeForRecording && f != null && f.stepCount == 0 && f.variables.isEmpty() && f.triggers.isEmpty() && f.uiElements.isEmpty() && f.images.isEmpty()) store.delete(flowId)
    }
}
