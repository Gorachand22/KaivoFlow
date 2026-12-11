package com.kaivoflow.feature.canvas

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.data.CredentialRepository
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.data.RunRepository
import com.kaivoflow.core.data.WorkflowVariableRepository
import com.kaivoflow.core.engine.ExecutionMode
import com.kaivoflow.core.engine.FlowRunner
import com.kaivoflow.core.engine.ValidationReport
import com.kaivoflow.core.engine.stepdata.PinStore
import com.kaivoflow.core.engine.stepdata.StepDataStore
import com.kaivoflow.core.expressions.assist.KaivoExpressionAssist
import com.kaivoflow.core.model.ParamValue
import com.kaivoflow.core.model.ParamValueCodec
import com.kaivoflow.feature.canvas.inspector.host.InspectorSession
import com.kaivoflow.feature.canvas.inspector.host.InspectorSessions
import com.kaivoflow.feature.canvas.inspector.host.StepTestRunner
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.FlowGroup
import com.kaivoflow.core.model.LogLevel
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.RunEvent
import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.RunTrigger
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StepRunStatus
import com.kaivoflow.core.model.StickyNote
import com.kaivoflow.core.model.StreamEdge
import com.kaivoflow.core.nodes.NodeCatalog
import com.kaivoflow.core.nodes.TriggerSpecs
import com.kaivoflow.feature.canvas.layout.CanvasGeometry
import com.kaivoflow.feature.canvas.layout.LayoutMode
import com.kaivoflow.core.work.FlowEngine
import com.kaivoflow.core.work.FlowScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * Canvas state machine.
 *
 * Editing is optimistic (the canvas updates immediately) and persistence is debounced by the
 * repository, so dragging a card never waits on the disk.
 */
@HiltViewModel
class CanvasViewModel @Inject constructor(
    private val flowRepository: FlowRepository,
    private val flowEngine: FlowEngine,
    private val scheduler: FlowScheduler,
    private val credentials: CredentialRepository,
    private val variableRepository: WorkflowVariableRepository,
    private val runRepository: RunRepository,
    private val stepData: StepDataStore,
    private val pinStore: PinStore,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val flowId: String = savedStateHandle.get<String>("flowId").orEmpty()
    private val registry = NodeCatalog.registry()

    private val _state = MutableStateFlow(CanvasUiState())
    val state: StateFlow<CanvasUiState> = _state.asStateFlow()

    /** Saved credentials (id, type, label only; never the secret). Null until the first load. */
    private val _credentialRefs = MutableStateFlow<List<com.kaivoflow.core.model.CredentialRef>?>(null)
    val credentialRefs: StateFlow<List<com.kaivoflow.core.model.CredentialRef>?> = _credentialRefs.asStateFlow()

    private val assist = KaivoExpressionAssist()
    private val varEvaluator = com.kaivoflow.core.expressions.KaivoExpressionEvaluator()
    private var varsRaw: Any? = null
    private var varsResolved: kotlinx.collections.immutable.ImmutableMap<String, Any?> = kotlinx.collections.immutable.persistentMapOf()
    private val _inspectorSession = MutableStateFlow<InspectorSession?>(null)
    /** The open Step inspector (state holder, data source, expression scope); null when closed. */
    val inspectorSession: StateFlow<InspectorSession?> = _inspectorSession.asStateFlow()
    private var lastParamEdit: Pair<String, Long>? = null

    private val _promptEvents = Channel<String>(Channel.BUFFERED)

    private companion object {
        const val REPLAY_STEP_MS = 420L
        const val REPLAY_GAP_MS = 120L
    }
    private var flow: Flow = Flow(id = flowId, name = "Flow")

    /**
     * `$vars` as a Run will see it (spec P3): expression variables are evaluated once, here, with the same
     * [com.kaivoflow.core.engine.VariableResolution] the engine uses; a failed one is left out. Used only for what the
     * screen previews and tests with. [flow] keeps the stored values, so saving never writes a result over an expression.
     */
    private fun resolvedVars(): kotlinx.collections.immutable.ImmutableMap<String, Any?> {
        if (varsRaw !== flow.vars) {
            varsRaw = flow.vars
            varsResolved = com.kaivoflow.core.engine.VariableResolution
                .resolve(flow.vars, varEvaluator, flow.id, flow.name, flow.settings.timezone)
                .vars.toImmutableMap()
        }
        return varsResolved
    }

    /** The Flow as the inspector and Test Step see it: stored Steps, evaluated variables. */
    private fun previewFlow(): Flow = flow.copy(vars = resolvedVars())
    private var runJob: Job? = null
    private var pendingSave: Job? = null

    private data class CanvasSnapshot(
        val steps: ImmutableList<StepNode>,
        val streams: ImmutableList<StreamEdge>,
        val notes: ImmutableList<StickyNote>,
        val groups: ImmutableList<FlowGroup>,
    )

    private val undoStack = ArrayDeque<CanvasSnapshot>()
    private val redoStack = ArrayDeque<CanvasSnapshot>()

    init {
        viewModelScope.launch {
            credentials.observeRefs().collect { _credentialRefs.value = it }
        }
        viewModelScope.launch {
            flowRepository.observeFlow(flowId).collect { loaded ->
                if (loaded == null) return@collect
                val scopedVars = runCatching { variableRepository.resolveVariables(loaded.groupId) }.getOrNull().orEmpty()
                flow = if (scopedVars.isNotEmpty()) {
                    loaded.copy(vars = (scopedVars + loaded.vars).toImmutableMap())
                } else {
                    loaded
                }
                if (loaded.steps.any { it.x != 0f || it.y != 0f }) {
                    _state.update { it.copy(layoutMode = LayoutMode.Freeform) }
                }
                baseline = snapshot()
                refreshValidation()
                syncState()
                refreshPins()
            }
        }
        viewModelScope.launch {
            runRepository.observeForFlow(flowId).collect { runs ->
                _state.update { it.copy(flowRuns = runs.toImmutableList()) }
            }
        }
        viewModelScope.launch {
            variableRepository.observeAll().collect { list ->
                val resolved = list.associate { it.key to it.value }
                if (resolved.isNotEmpty()) {
                    flow = flow.copy(vars = (resolved + flow.vars).toImmutableMap())
                    _state.update { it.copy(vars = resolvedVars()) }
                }
            }
        }
    }

    override fun onCleared() {
        _inspectorSession.value?.close()
        super.onCleared()
    }

    // ------------------------------------------------------------------ editing

    fun addStep(type: String, preferredName: String? = null, atX: Float? = null, atY: Float? = null) {
        val spec = registry.spec(type) ?: return
        if (spec.kind == NodeKind.Trigger && flow.triggers.isNotEmpty()) {
            toast("Added another Spark. This Flow now has multiple triggers.", LogLevel.Info)
        }
        val insertAfter = _state.value.pickerInsertAfterStepId
        val insertPort = _state.value.pickerInsertAfterPort.coerceAtLeast(0)
        val defaultY = (flow.steps.maxOfOrNull { it.y } ?: 0f) + 140f
        val step = StepNode(
            id = UUID.randomUUID().toString(),
            type = type,
            name = preferredName ?: uniqueName(spec.title),
            params = spec.params.filter { it.default != null }
                .associate { it.key to it.default }
                .toImmutableMap(),
            x = atX ?: 0f,
            y = atY ?: defaultY,
        )
        flow = flow.plusStep(step)
        if (atX != null && _state.value.layoutMode == LayoutMode.GuidedPath) {
            _state.update { it.copy(layoutMode = LayoutMode.Freeform) }
        }
        if (insertAfter != null && spec.kind != NodeKind.Trigger) {
            flow = flow.plusStream(
                StreamEdge(UUID.randomUUID().toString(), insertAfter, step.id, fromPort = insertPort)
            )
            // Re-link the downstream Steps of the Step we inserted after, so the Flow still flows.
            flow.outgoing(insertAfter)
                .filter { it.toStepId != step.id }
                .forEach { existing ->
                    flow = flow.minusStream(existing.id)
                        .plusStream(existing.copy(id = UUID.randomUUID().toString(), fromStepId = step.id))
                }
        } else if (!spec.isTrigger) {
            val lastStep = flow.steps.lastOrNull { it.id != step.id && !it.isTrigger }
            if (lastStep != null) {
                flow = flow.plusStream(StreamEdge(UUID.randomUUID().toString(), lastStep.id, step.id))
            }
        }
        commit()
        _state.update {
            it.copy(
                isStepPickerOpen = false,
                pickerInsertAfterStepId = null,
                pickerInsertAfterPort = 0,
                selectedStepId = step.id,
            )
        }
        toast("Added \"${step.name}\" to canvas")
    }

    fun openStepPicker(afterStepId: String? = null, fromPort: Int = 0) {
        _state.update {
            it.copy(
                isStepPickerOpen = true,
                pickerInsertAfterStepId = afterStepId,
                pickerInsertAfterPort = fromPort.coerceAtLeast(0),
            )
        }
    }

    fun closeStepPicker() {
        _state.update {
            it.copy(
                isStepPickerOpen = false,
                pickerInsertAfterStepId = null,
                pickerInsertAfterPort = 0,
            )
        }
    }

    fun selectStep(stepId: String?) {
        _state.update { it.copy(selectedStepId = stepId) }
    }

    /** Opens the Step inspector. With [replayRunId] it shows that past Run read-only. */
    fun openInspector(stepId: String, replayRunId: String? = null) {
        val step = flow.step(stepId) ?: return
        _inspectorSession.value?.close()
        val session = InspectorSessions.open(
            flowId = flowId,
            stepId = stepId,
            replayRunId = replayRunId,
            scope = viewModelScope,
            currentFlow = { previewFlow() },
            spec = registry.spec(step.type),
            registrySpec = { registry.spec(it) },
            stepData = stepData,
            pins = pinStore,
            tester = StepTestRunner { f, id, input, upstream -> flowEngine.testStep(f, id, input, upstream).also(::applyTestResult) },
            assist = assist,
            credentialRefs = credentialRefs,
            onParam = { key, value -> setParam(stepId, key, value) },
        ) ?: return
        _inspectorSession.value = session
        _state.update { it.copy(selectedStepId = stepId, inspector = InspectorUiState(step.id, step)) }
    }

    /**
     * "Test from here" in the executions sheet: opens the Step and tests only that Step on the automatic input (pinned, else
     * last stored upstream output, else last test, else the manual sample); no earlier Step runs. Missing in the engine: starting a Run at an arbitrary Step with the chosen Run's upstream data
     * replayed as pins (RunTrigger.startAtStepId only selects a Spark), and a per-Run input override for Test Step.
     */
    fun testFromHere(stepId: String) {
        closeExecutions()
        openInspector(stepId)
        _inspectorSession.value?.holder?.dispatch(
            com.kaivoflow.feature.canvas.inspector.state.InspectorIntent.TestStepRequested(
                com.kaivoflow.feature.canvas.inspector.state.ParentPolicy.OnlyThis,
            ),
        )
    }

    fun closeInspector() {
        _inspectorSession.value?.close()
        _inspectorSession.value = null
        _state.update { it.copy(inspector = null) }
        // The inspector can pin or unpin; keep the cards' Pinned badges true.
        viewModelScope.launch { refreshPins() }
    }

    /** Sets one parameter from the inspector; `null` removes it. Typing in one field is one undo step (800 ms window). */
    fun setParam(stepId: String, key: String, value: ParamValue?) {
        val step = flow.step(stepId) ?: return
        val raw = ParamValueCodec.encode(value)
        val params = if (value == null) step.params - key else step.params + (key to raw)
        flow = flow.withStep(step.copy(params = params.toImmutableMap()))
        commitCoalesced("param:$stepId:$key")
    }

    /** Applies a pure edit of the Step document (Behaviour tab, rename). */
    fun editStep(stepId: String, kind: String, transform: (StepNode) -> StepNode) {
        val step = flow.step(stepId) ?: return
        val next = transform(step)
        if (next == step) return
        flow = flow.withStep(next)
        commitCoalesced("step:$stepId:$kind")
    }

    /** Keeps the Step card's status line in step with a Test Step; the data itself is in the StepDataStore. */
    private fun applyTestResult(stepRun: com.kaivoflow.core.model.StepRun) {
        if (stepRun.status == StepRunStatus.Skipped) return
        _state.update { current ->
            current.copy(
                steps = current.steps.map { s ->
                    if (s.id == stepRun.stepId) {
                        s.copy(
                            status = if (stepRun.status == StepRunStatus.Failed) StepRunStatus.Failed else StepRunStatus.Succeeded,
                            itemCount = stepRun.itemsOut,
                            latencyMs = stepRun.durationMs,
                            errorMessage = stepRun.error.takeIf { stepRun.status == StepRunStatus.Failed },
                        )
                    } else s
                }.toImmutableList(),
            )
        }
    }

    private fun commitCoalesced(token: String) {
        val now = System.currentTimeMillis()
        val last = lastParamEdit
        val same = last != null && last.first == token && now - last.second < 800
        lastParamEdit = token to now
        commit(pushUndo = !same)
    }

    fun toggleStepDisabled(stepId: String) {
        val step = flow.step(stepId) ?: return
        flow = flow.withStep(step.copy(disabled = !step.disabled))
        commit()
    }

    fun deleteStep(stepId: String) {
        flow = flow.minusStep(stepId)
        commit()
        closeInspector()
        _state.update { it.copy(selectedStepId = null) }
    }

    /** The person's other saved Flows, for the "Run another Flow" picker. */
    val otherFlows: kotlinx.coroutines.flow.StateFlow<List<com.kaivoflow.core.model.ParamOption>> =
        flowRepository.observeSummaries()
            .let { src ->
                kotlinx.coroutines.flow.flow {
                    src.collect { list -> emit(list.filter { it.id != flowId }.map { com.kaivoflow.core.model.ParamOption(it.id, it.name.ifBlank { "Untitled Flow" }) }) }
                }
            }
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Moves one Step into a new Flow of its own and calls it from here (n8n's "Convert node to sub-workflow"). The new Flow
     * starts with "When called by another Flow", runs the Step, and its result comes back through "Run another Flow", which
     * takes the Step's place with the same connections in and out.
     */
    fun convertToSubflow(stepId: String) {
        val step = flow.step(stepId) ?: return
        if (step.isTrigger) { toast("A trigger cannot become a sub-workflow.", LogLevel.Warn); return }
        val childId = UUID.randomUUID().toString()
        val triggerId = "step_" + UUID.randomUUID().toString().take(6)
        val now = System.currentTimeMillis()
        val child = com.kaivoflow.core.model.Flow(
            id = childId,
            name = "${step.name} (sub-workflow)",
            steps = kotlinx.collections.immutable.persistentListOf(
                com.kaivoflow.core.model.StepNode(id = triggerId, type = "spark.subflow", name = "When called by another Flow", x = step.x, y = 0f),
                step.copy(x = step.x, y = 180f),
            ),
            streams = kotlinx.collections.immutable.persistentListOf(
                com.kaivoflow.core.model.StreamEdge(id = "stream_" + UUID.randomUUID().toString().take(6), fromStepId = triggerId, toStepId = step.id),
            ),
            createdAt = now,
            updatedAt = now,
        )
        val caller = step.copy(
            type = "flow.subflow",
            name = uniqueName("Run ${step.name}"),
            params = kotlinx.collections.immutable.persistentMapOf<String, Any?>("flowId" to childId, "mode" to "all", "includeInput" to true),
        )
        viewModelScope.launch {
            flowRepository.save(child)
            flow = flow.withStep(caller)
            commit()
            toast("\"${step.name}\" now lives in its own Flow and is called from here.", LogLevel.Info)
        }
    }

    fun duplicateStep(stepId: String) {
        val step = flow.step(stepId) ?: return
        val copy = step.copy(id = UUID.randomUUID().toString(), name = uniqueName(step.name), y = step.y + 120f)
        flow = flow.plusStep(copy)
        commit()
    }

    /** Returns true only when a Stream was actually added, so the canvas can celebrate success. */
    fun connectStream(fromStepId: String, fromPort: Int, toStepId: String): Boolean {
        if (fromStepId == toStepId) {
            toast("Cannot connect a step to itself.", LogLevel.Warn)
            return false
        }
        val targetStep = flow.step(toStepId)
        val targetSpec = targetStep?.let { registry.spec(it.type) }
        if (targetSpec?.kind == NodeKind.Trigger) {
            toast("Triggers (Sparks) cannot receive input from other steps. They start the flow.", LogLevel.Warn)
            return false
        }
        val alreadyConnected = flow.streams.any { it.fromStepId == fromStepId && it.toStepId == toStepId && it.fromPort == fromPort }
        if (alreadyConnected) {
            toast("These steps are already connected.", LogLevel.Info)
            return false
        }
        // Reject cycles before they exist: a user dragging a loop gets a clear message.
        val candidate = flow.plusStream(
            StreamEdge(UUID.randomUUID().toString(), fromStepId, toStepId, fromPort = fromPort)
        )
        val cycle = com.kaivoflow.core.engine.FlowValidator(registry).detectCycle(candidate)
        if (cycle != null) {
            toast("That would create a loop. Use the Loop Step instead.", LogLevel.Warn)
            return false
        }
        flow = candidate
        commit()
        return true
    }

    fun openStepRename(stepId: String) {
        val step = flow.step(stepId) ?: return
        _state.update { it.copy(stepRenaming = step.id to step.name) }
    }

    fun closeStepRename() {
        _state.update { it.copy(stepRenaming = null) }
    }

    fun renameStep(stepId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val step = flow.step(stepId) ?: return
        flow = flow.withStep(step.copy(name = trimmed))
        closeStepRename()
        commit()
    }

    fun requestDisconnectStream(stream: StreamEdgeUiModel) {
        _state.update { it.copy(streamDisconnectTarget = stream) }
    }

    fun dismissDisconnectStream() {
        _state.update { it.copy(streamDisconnectTarget = null) }
    }

    fun confirmDisconnectStream() {
        val target = _state.value.streamDisconnectTarget ?: return
        disconnectStream(target.id)
        dismissDisconnectStream()
    }

    fun disconnectStream(streamId: String) {
        flow = flow.minusStream(streamId)
        commit()
    }

    fun moveStep(stepId: String, x: Float, y: Float) {
        val step = flow.step(stepId) ?: return
        if (_state.value.layoutMode == LayoutMode.GuidedPath) {
            val declaredPorts = flow.steps.associate { s ->
                s.id to (registry.spec(s.type)?.outputs ?: 1)
            }
            val currentLayouts = CanvasGeometry.guidedLayout(flow, outputPortCounts = declaredPorts)
            flow = flow.copy(
                steps = flow.steps.map { s ->
                    if (s.id == stepId) {
                        s.copy(x = x, y = y)
                    } else {
                        val l = currentLayouts[s.id]
                        if (l != null) s.copy(x = l.topLeft.x, y = l.topLeft.y) else s
                    }
                }.toImmutableList()
            )
            _state.update { it.copy(layoutMode = LayoutMode.Freeform) }
        } else {
            flow = flow.withStep(step.copy(x = x, y = y))
        }
        recordUndo()
        scheduleSave()
        syncState()
    }

    fun toggleLayoutMode() {
        val next = if (_state.value.layoutMode == LayoutMode.GuidedPath) LayoutMode.Freeform else LayoutMode.GuidedPath
        if (next == LayoutMode.Freeform) {
            // Seed freeform positions from the guided layout so switching modes does not scatter cards.
            val declaredPorts = flow.steps.associate { step ->
                step.id to (registry.spec(step.type)?.outputs ?: 1)
            }
            val layouts = CanvasGeometry.guidedLayout(flow, outputPortCounts = declaredPorts)
            flow = flow.copy(steps = flow.steps.map { step ->
                val layout = layouts[step.id] ?: return@map step
                step.copy(x = layout.topLeft.x, y = layout.topLeft.y)
            }.toImmutableList())
            commit()
        }
        _state.update { it.copy(layoutMode = next) }
    }

    fun setFlowName(name: String) {
        flow = flow.copy(name = name)
        commit()
    }

    fun setVar(key: String, value: Any?) {
        flow = flow.copy(vars = (flow.vars + (key to value)).toImmutableMap())
        commit()
    }

    // ------------------------------------------------------------------ running

    fun run() {
        if (runJob?.isActive == true) return
        stopReplay(resetCards = true)
        val report = refreshValidation()
        if (!report.isValid) {
            toast(report.blocking.first().message, LogLevel.Error)
            return
        }
        runJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    run = RunUiState(
                        isRunning = true,
                        status = RunStatus.Running,
                        startedAt = System.currentTimeMillis(),
                        totalSteps = flow.steps.size,
                    )
                )
            }
            val record = flowEngine.run(
                flow = flow,
                trigger = RunTrigger(kind = "manual"),
                mode = ExecutionMode.Manual,
            ) { event -> handleRunEvent(event) }
            _state.update { current ->
                current.copy(
                    run = current.run.copy(
                        isRunning = false,
                        status = record.status,
                        finishedAt = record.finishedAt,
                        errorMessage = record.error,
                    )
                )
            }
        }
    }

    fun cancelRun() {
        flowEngine.cancel(flow.id)
        runJob?.cancel(null)
        _state.update { it.copy(run = it.run.copy(isRunning = false, status = RunStatus.Canceled)) }
    }

    private fun handleRunEvent(event: RunEvent) {
        when (event) {
            is RunEvent.RunStarted -> _state.update {
                it.copy(run = it.run.copy(runId = event.runId, isRunning = true, totalSteps = event.totalSteps))
            }
            is RunEvent.StepStarted -> {
                _state.update { current ->
                    current.copy(
                        run = current.run.copy(currentStepId = event.stepId),
                        steps = current.steps.map { step ->
                            if (step.id == event.stepId) step.copy(status = StepRunStatus.Running, errorMessage = null) else step
                        }.toImmutableList(),
                    )
                }
                // Light the Streams feeding this Step: this is the Golden Current trigger.
                val feeding = flow.incoming(event.stepId).map { it.id }.toImmutableList()
                _state.update { it.copy(run = it.run.copy(activeStreamIds = feeding)) }
            }
            is RunEvent.StepFinished -> {
                _state.update { current ->
                    val completed = current.run.completedSteps + 1
                    current.copy(
                        run = current.run.copy(
                            completedSteps = completed,
                            activeStreamIds = persistentListOf(),
                            completedStreamIds = (current.run.completedStreamIds + flow.outgoing(event.stepId).map { s -> s.id })
                                .toImmutableList(),
                        ),
                        steps = current.steps.map { step ->
                            if (step.id == event.stepId) {
                                step.copy(
                                    status = if (event.frozen) StepRunStatus.Frozen else StepRunStatus.Succeeded,
                                    itemCount = event.itemsOut,
                                    latencyMs = event.durationMs,
                                    isFrozen = event.frozen,
                                )
                            } else step
                        }.toImmutableList(),
                    )
                }
            }
            is RunEvent.StepFailed -> {
                _state.update { current ->
                    current.copy(
                        run = current.run.copy(failedStepId = event.stepId),
                        steps = current.steps.map { step ->
                            if (step.id == event.stepId) step.copy(status = StepRunStatus.Failed, errorMessage = event.message) else step
                        }.toImmutableList(),
                    )
                }
            }
            is RunEvent.StepSkipped -> _state.update { current ->
                current.copy(
                    steps = current.steps.map { step ->
                        if (step.id == event.stepId && step.status == StepRunStatus.Pending) {
                            step.copy(status = StepRunStatus.Skipped)
                        } else step
                    }.toImmutableList(),
                )
            }
            is RunEvent.Log -> if (event.level == LogLevel.Error || event.level == LogLevel.Warn) {
                toast(event.message, event.level)
            }
            is RunEvent.RunFinished -> _state.update { current ->
                current.copy(
                    run = current.run.copy(
                        isRunning = false,
                        status = event.status,
                        finishedAt = System.currentTimeMillis(),
                        errorMessage = event.error,
                        activeStreamIds = persistentListOf(),
                    )
                )
            }
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ past Runs on the canvas, pins, error Flow, AI fix

    private var pinnedIds: Set<String> = emptySet()
    private var replayJob: Job? = null

    private suspend fun refreshPins() {
        pinnedIds = runCatching { pinStore.pinsOf(flowId).keys }.getOrDefault(emptySet())
        syncState()
    }

    /**
     * Shows a stored Run on the canvas (n8n's "debug in editor"): every card gets that Run's status, item count, time and error.
     * With [animate] the Steps light up one by one in the order they ran, so the person can watch where the items went.
     */
    fun showRunOnCanvas(run: RunRecord, animate: Boolean) {
        if (runJob?.isActive == true) return
        replayJob?.cancel()
        closeExecutions()
        // The last execution of each Step is what its card shows (loops run a Step more than once).
        val ordered = run.stepRuns.sortedBy { it.startedAt }
        val last = ordered.associateBy { it.stepId }
        fun cards(upTo: Set<String>?, runningId: String?) = _state.value.steps.map { card ->
            val sr = last[card.id]
            when {
                card.id == runningId -> card.copy(status = StepRunStatus.Running, errorMessage = null)
                sr == null || (upTo != null && card.id !in upTo) ->
                    card.copy(status = StepRunStatus.Pending, itemCount = null, latencyMs = null, errorMessage = null)
                else -> card.copy(
                    status = sr.status,
                    itemCount = sr.itemsOut,
                    latencyMs = sr.durationMs,
                    attempts = sr.attempts,
                    errorMessage = sr.error.takeIf { sr.status == StepRunStatus.Failed },
                )
            }
        }.toImmutableList()
        fun streamsInto(ids: Set<String>) =
            flow.streams.filter { it.toStepId in ids && it.fromStepId in ids }.map { it.id }.toImmutableList()
        val finalRun = RunUiState(
            runId = run.id,
            status = run.status,
            startedAt = run.startedAt,
            finishedAt = run.finishedAt,
            totalSteps = flow.steps.size,
            completedSteps = last.values.count { it.status == StepRunStatus.Succeeded || it.status == StepRunStatus.Frozen },
            failedStepId = ordered.lastOrNull { it.status == StepRunStatus.Failed }?.stepId,
            errorMessage = run.error,
            completedStreamIds = streamsInto(last.keys),
        )
        if (!animate) {
            _state.update { it.copy(steps = cards(null, null), run = finalRun, replayingRun = run, isReplayAnimating = false) }
            return
        }
        replayJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    steps = cards(emptySet(), null),
                    run = RunUiState(runId = run.id, status = RunStatus.Running, startedAt = run.startedAt, totalSteps = flow.steps.size),
                    replayingRun = run,
                    isReplayAnimating = true,
                )
            }
            val done = LinkedHashSet<String>()
            for (sr in ordered) {
                if (sr.stepId in done) continue
                val feeding = flow.incoming(sr.stepId).map { s -> s.id }.toImmutableList()
                _state.update {
                    it.copy(
                        steps = cards(done, sr.stepId),
                        run = it.run.copy(currentStepId = sr.stepId, activeStreamIds = feeding, completedStreamIds = streamsInto(done)),
                    )
                }
                kotlinx.coroutines.delay(REPLAY_STEP_MS)
                done += sr.stepId
                _state.update {
                    it.copy(steps = cards(done, null), run = it.run.copy(completedSteps = done.size, activeStreamIds = persistentListOf()))
                }
                kotlinx.coroutines.delay(REPLAY_GAP_MS)
            }
            _state.update { it.copy(steps = cards(null, null), run = finalRun, isReplayAnimating = false) }
        }
    }

    /** Leaves the past-Run view; with [resetCards] the cards go back to their idle look. */
    fun stopReplay(resetCards: Boolean = true) {
        replayJob?.cancel()
        replayJob = null
        if (_state.value.replayingRun == null) return
        _state.update { current ->
            current.copy(
                replayingRun = null,
                isReplayAnimating = false,
                run = if (resetCards) RunUiState() else current.run,
                steps = if (resetCards) {
                    current.steps.map {
                        it.copy(status = StepRunStatus.Pending, itemCount = null, latencyMs = null, errorMessage = null, attempts = 1)
                    }.toImmutableList()
                } else current.steps,
            )
        }
    }

    /**
     * n8n's "debug in editor": pins the trigger output of a past Run, so the next manual Run replays exactly that event while
     * every other Step runs live on the current setup.
     */
    fun pinTriggerDataFromRun(run: RunRecord) {
        val triggerRuns = run.stepRuns.filter { sr -> flow.step(sr.stepId)?.isTrigger == true && sr.status == StepRunStatus.Succeeded }
        if (triggerRuns.isEmpty()) {
            toast("That Run has no trigger data to pin.", LogLevel.Warn)
            return
        }
        viewModelScope.launch { pinFromRun(run.id, triggerRuns, "the trigger data") }
    }

    /** Pins one Step's output from a past Run. */
    fun pinStepFromRun(runId: String, stepRun: com.kaivoflow.core.model.StepRun) {
        viewModelScope.launch { pinFromRun(runId, listOf(stepRun), "the output of \"${stepRun.stepName}\"") }
    }

    private suspend fun pinFromRun(runId: String, stepRuns: List<com.kaivoflow.core.model.StepRun>, what: String) {
        var pinned = 0
        var problem: String? = null
        for (sr in stepRuns) {
            val port = sr.portCounts.entries.filter { it.value > 0 }.minByOrNull { it.key }?.key ?: 0
            val key = com.kaivoflow.core.engine.stepdata.StepExecutionKey(runId, sr.stepId, sr.runIndex)
            when (val r = pinStore.pinFromExecution(flowId, key, port)) {
                is com.kaivoflow.core.engine.stepdata.PinResult.Ok -> pinned++
                is com.kaivoflow.core.engine.stepdata.PinResult.Truncated -> problem = "That Run kept only part of its data, so it cannot be pinned safely."
                is com.kaivoflow.core.engine.stepdata.PinResult.TooLarge -> problem = "That data is too large to pin."
                is com.kaivoflow.core.engine.stepdata.PinResult.Invalid -> problem = r.message
            }
        }
        refreshPins()
        if (pinned > 0) toast("Pinned $what. Manual Runs reuse it until you unpin.")
        else toast(problem ?: "Nothing was pinned.", LogLevel.Warn)
    }

    /** Removes every pin of this Flow. */
    fun unpinAll() {
        viewModelScope.launch {
            pinnedIds.forEach { runCatching { pinStore.unpin(flowId, it) } }
            refreshPins()
            toast("All pins removed. Manual Runs use live data again.")
        }
    }

    /** Chooses (or clears) the Flow that runs when an automatic Run of this Flow fails. */
    fun setErrorFlow(errorFlowId: String?) {
        if (errorFlowId == flow.id) return
        flow = flow.copy(settings = flow.settings.copy(errorFlowId = errorFlowId))
        commit(pushUndo = false)
    }

    /**
     * The request "Fix with AI" sends: the failing Step, its type, its error and the rule to change only what is broken.
     * Ask AI already reads the Flow and its last Run, so the prompt stays short and specific.
     */
    fun fixWithAiPrompt(stepId: String): String? {
        val step = flow.step(stepId) ?: return null
        val error = _state.value.steps.firstOrNull { it.id == stepId }?.errorMessage ?: "it failed in the last Run"
        return buildString {
            append("The Step \"").append(step.name).append("\" (").append(step.type).append(") failed: ")
            append(error.take(600).trimEnd('.')).append(". ")
            append("Find the real cause from the last Run's data, fix only this Step or its input, test it, and tell me what you changed.")
        }
    }

    // ------------------------------------------------------------------ persistence

    /** The canvas as of the last commit (or load): the state an undo goes back to. */
    private var baseline: CanvasSnapshot? = null

    private fun snapshot() = CanvasSnapshot(flow.steps, flow.streams, flow.notes, flow.groups)

    /**
     * Records the state BEFORE the edit just made as one undo step. Saving the state after the edit (as this used to do)
     * made Undo restore what was already on screen, so every undo lagged one edit behind.
     */
    private fun recordUndo() {
        val before = baseline
        val now = snapshot()
        if (before != null && before != now) {
            if (undoStack.size >= 30) undoStack.removeFirst()
            undoStack.addLast(before)
            redoStack.clear()
            _state.update { it.copy(canUndo = true, canRedo = false) }
        }
        baseline = now
    }

    private fun commit(pushUndo: Boolean = true) {
        if (pushUndo) recordUndo() else baseline = snapshot()
        refreshValidation()
        syncState()
        scheduleSave()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val currentSnapshot = CanvasSnapshot(flow.steps, flow.streams, flow.notes, flow.groups)
        redoStack.addLast(currentSnapshot)
        val previous = undoStack.removeLast()
        flow = flow.copy(
            steps = previous.steps,
            streams = previous.streams,
            notes = previous.notes,
            groups = previous.groups,
            updatedAt = System.currentTimeMillis(),
        )
        _state.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty()) }
        commit(pushUndo = false)
        toast("Undo")
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val currentSnapshot = CanvasSnapshot(flow.steps, flow.streams, flow.notes, flow.groups)
        undoStack.addLast(currentSnapshot)
        val next = redoStack.removeLast()
        flow = flow.copy(
            steps = next.steps,
            streams = next.streams,
            notes = next.notes,
            groups = next.groups,
            updatedAt = System.currentTimeMillis(),
        )
        _state.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty()) }
        commit(pushUndo = false)
        toast("Redo")
    }

    fun openExecutions() {
        _state.update { it.copy(isExecutionsOpen = true) }
    }

    fun closeExecutions() {
        _state.update { it.copy(isExecutionsOpen = false, selectedRunDetails = null) }
    }

    fun selectRunDetails(run: RunRecord?) {
        _state.update { it.copy(selectedRunDetails = run) }
    }

    private fun scheduleSave() {
        pendingSave?.cancel(null)
        _state.update { it.copy(isSaving = true) }
        pendingSave = viewModelScope.launch {
            kotlinx.coroutines.delay(450)
            flowRepository.save(flow)
            if (flow.isActive) {
                runCatching { scheduler.schedule(flow) }
            } else {
                runCatching { scheduler.cancel(flow.id) }
            }
            _state.update { it.copy(lastSavedAt = System.currentTimeMillis(), isSaving = false) }
        }
    }

    /**
     * The activate toggle. A live Flow is switched off here; otherwise the publish sheet opens (checklist, Spark
     * registration results). The draft is written first because the sheet reads the stored Flow.
     */
    fun requestActivateToggle() {
        if (flow.isActive) {
            toggleFlowActive()
            return
        }
        viewModelScope.launch {
            pendingSave?.cancel(null)
            runCatching { flowRepository.save(flow) }
            _state.update { it.copy(publishFlowId = flowId) }
        }
    }

    fun dismissPublish() {
        _state.update { it.copy(publishFlowId = null) }
    }

    fun toggleFlowActive() {
        val next = !flow.isActive
        flow = flow.copy(isActive = next)
        commit()
        toast(if (next) "Flow activated for 24/7 background execution" else "Flow deactivated")
    }

    fun openRenameDialog() {
        _state.update { it.copy(showRenameDialog = true) }
    }

    fun dismissRenameDialog() {
        _state.update { it.copy(showRenameDialog = false) }
    }

    fun openInfoDialog() {
        _state.update { it.copy(showInfoDialog = true) }
    }

    fun dismissInfoDialog() {
        _state.update { it.copy(showInfoDialog = false) }
    }

    fun openCreateGroupDialog() {
        _state.update { it.copy(showCreateGroupDialog = true) }
    }

    fun dismissCreateGroupDialog() {
        _state.update { it.copy(showCreateGroupDialog = false) }
    }

    fun editNote(note: StickyNote?) {
        _state.update { it.copy(editingNote = note) }
    }

    fun editGroup(group: FlowGroup?) {
        _state.update { it.copy(editingGroup = group) }
    }

    fun addStickyNote(x: Float = 60f, y: Float = 60f) {
        val note = StickyNote(
            id = UUID.randomUUID().toString(),
            title = "Note",
            content = "Tap to add workflow notes or documentation…",
            x = x,
            y = y,
            color = "gold",
        )
        flow = flow.plusNote(note)
        commit()
        editNote(note)
    }

    fun saveStickyNote(note: StickyNote) {
        flow = flow.withNote(note)
        editNote(null)
        commit()
    }

    fun deleteStickyNote(noteId: String) {
        flow = flow.minusNote(noteId)
        editNote(null)
        commit()
        toast("Note deleted")
    }

    fun moveStickyNote(noteId: String, x: Float, y: Float) {
        val note = flow.notes.firstOrNull { it.id == noteId } ?: return
        flow = flow.withNote(note.copy(x = x, y = y))
        recordUndo()
        scheduleSave()
        syncState()
    }

    fun createGroup(name: String, color: String = "amber", stepIds: List<String> = emptyList()) {
        val finalStepIds = if (stepIds.isNotEmpty()) {
            stepIds
        } else if (_state.value.selectedStepId != null) {
            listOf(_state.value.selectedStepId!!)
        } else {
            flow.steps.map { it.id }.take(2)
        }
        val group = FlowGroup(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { "Group" },
            color = color,
            stepIds = finalStepIds.toImmutableList(),
        )
        flow = flow.plusGroup(group)
        dismissCreateGroupDialog()
        commit()
        toast("Group \"${group.name}\" created")
    }

    fun saveGroup(group: FlowGroup) {
        flow = flow.withGroup(group)
        editGroup(null)
        commit()
    }

    fun deleteGroup(groupId: String) {
        flow = flow.minusGroup(groupId)
        editGroup(null)
        commit()
        toast("Group removed (steps preserved)")
    }

    fun moveGroup(groupId: String, deltaX: Float, deltaY: Float) {
        val group = flow.groups.firstOrNull { it.id == groupId } ?: return
        if (group.stepIds.isEmpty()) return
        val dx = CanvasGeometry.snap(deltaX)
        val dy = CanvasGeometry.snap(deltaY)
        flow = flow.copy(
            steps = flow.steps.map { step ->
                if (step.id in group.stepIds) {
                    step.copy(x = step.x + dx, y = step.y + dy)
                } else {
                    step
                }
            }.toImmutableList(),
            updatedAt = System.currentTimeMillis(),
        )
        scheduleSave()
        syncState()
    }

    private fun refreshValidation(): ValidationReport {
        val report = flowEngine.validate(flow)
        _state.update { it.copy(validation = report) }
        return report
    }

    private fun syncState() {
        val issuesByStep = _state.value.validation.issues.groupBy { it.stepId }
        val steps = flow.steps.map { step ->
            val spec = registry.spec(step.type)
            val stepIssues = issuesByStep[step.id].orEmpty()
            val previous = _state.value.steps.firstOrNull { it.id == step.id }
            StepNodeUiModel(
                id = step.id,
                type = step.type,
                name = step.name,
                subtitle = spec?.subtitle ?: "Unavailable Step",
                category = spec?.category ?: com.kaivoflow.core.model.StepCategory.Transform,
                iconKey = spec?.iconKey ?: "bolt",
                status = previous?.status ?: StepRunStatus.Pending,
                isTrigger = step.isTrigger,
                isDisabled = step.disabled,
                isFrozen = step.frozenOutput != null,
                hasError = stepIssues.any { it.severity == com.kaivoflow.core.engine.IssueSeverity.Blocking },
                hasWarning = stepIssues.any {
                    it.severity == com.kaivoflow.core.engine.IssueSeverity.Warning &&
                    it.code != "unconnected_step" && it.code != "unreachable_step"
                },
                itemCount = previous?.itemCount,
                latencyMs = previous?.latencyMs,
                paramSummary = StepSummaries.summarize(spec, step.params),
                branchLabels = spec?.outputLabels ?: persistentListOf(),
                outputPorts = spec?.outputs ?: 1,
                errorMessage = previous?.errorMessage,
                isPinned = step.id in pinnedIds,
            )
        }.toImmutableList()

        val streams = flow.streams.map { stream ->
            val sourceCategory = registry.spec(flow.step(stream.fromStepId)?.type ?: "")?.category
            val targetCategory = registry.spec(flow.step(stream.toStepId)?.type ?: "")?.category
            StreamEdgeUiModel(
                id = stream.id,
                fromStepId = stream.fromStepId,
                toStepId = stream.toStepId,
                fromPort = stream.fromPort,
                sourceColorArgb = categoryColorArgb(sourceCategory),
                targetColorArgb = categoryColorArgb(targetCategory),
                label = stream.label,
            )
        }.toImmutableList()

        _state.update {
            it.copy(
                flowId = flow.id,
                flowName = flow.name,
                steps = steps,
                streams = streams,
                groups = flow.groups,
                notes = flow.notes,
                isActive = flow.isActive,
                errorFlowId = flow.settings.errorFlowId,
                vars = resolvedVars(),
                inspector = it.inspector?.let { ins -> flow.step(ins.stepId)?.let { n -> ins.copy(node = n) } },
                positions = flow.steps.associate { it.id to (it.x to it.y) }.toImmutableMap(),
            )
        }
    }

    private fun categoryColorArgb(category: com.kaivoflow.core.model.StepCategory?): Long = when (category) {
        com.kaivoflow.core.model.StepCategory.Trigger -> 0xFFFFB454
        com.kaivoflow.core.model.StepCategory.Ai -> 0xFFF272B6
        com.kaivoflow.core.model.StepCategory.Saas -> 0xFF5CA8FF
        com.kaivoflow.core.model.StepCategory.Logic -> 0xFF3DD6A3
        com.kaivoflow.core.model.StepCategory.Transform -> 0xFFA97DFF
        com.kaivoflow.core.model.StepCategory.Device -> 0xFF45D9D2
        null -> 0xFFF3C677
    }

    private fun uniqueName(base: String): String {
        if (flow.steps.none { it.name.equals(base, true) }) return base
        var index = 2
        while (flow.steps.any { it.name.equals("$base $index", true) }) index++
        return "$base $index"
    }

    private fun toast(text: String, level: LogLevel = LogLevel.Info) {
        _state.update {
            it.copy(toasts = (it.toasts + ToastMessage(System.currentTimeMillis(), text, level)).toImmutableList())
        }
    }

    fun consumeToast(id: Long) {
        _state.update { it.copy(toasts = it.toasts.filterNot { toast -> toast.id == id }.toImmutableList()) }
    }
}

/**
 * Prompt-to-Flow without a network round-trip.
 *
 * A deterministic phrase matcher covers the common asks ("every morning … weather … telegram"),
 * which means the feature works offline, costs nothing, and never sends the user's words to a
 * server. Anything it cannot match returns null and the UI suggests a phrasing instead of
 * inventing a wrong Flow.
 */
object PromptToFlow {

    fun draft(prompt: String, registry: com.kaivoflow.core.engine.NodeRegistry): Flow? {
        val text = prompt.lowercase()
        val steps = mutableListOf<StepNode>()
        var y = 0f

        fun add(type: String, name: String, params: Map<String, Any?> = emptyMap()): StepNode? {
            val spec = registry.spec(type) ?: return null
            val step = StepNode(
                id = UUID.randomUUID().toString(),
                type = type,
                name = name,
                params = params.toImmutableMap(),
                y = y,
            )
            y += 140f
            steps += step
            return step
        }

        // 1. Trigger
        when {
            text.contains("every morning") || text.contains("every day") || text.contains("daily") -> {
                val hour = when {
                    text.contains("8") || text.contains("eight") -> "08:00"
                    text.contains("7") -> "07:00"
                    text.contains("9") -> "09:00"
                    text.contains("evening") -> "18:00"
                    else -> "08:00"
                }
                add(TriggerSpecs.SCHEDULE, "Every morning", mapOf("frequency" to "daily", "time" to hour))
            }
            text.contains("notification") || text.contains("sms") || text.contains("bank") ->
                add(TriggerSpecs.NOTIFICATION, "When a notification arrives", mapOf("textContains" to "debited"))
            text.contains("share") || text.contains("link") ->
                add(TriggerSpecs.SHARE, "When I share something")
            text.contains("webhook") ->
                add(TriggerSpecs.WEBHOOK, "Incoming webhook", mapOf("path" to "my-flow"))
            else -> add(TriggerSpecs.MANUAL, "When I tap Run")
        }

        // 2. Data + processing
        when {
            text.contains("weather") -> add("net.http", "Weather", mapOf("url" to "https://api.open-meteo.com/v1/forecast", "query" to mapOf("latitude" to "20.2961", "longitude" to "85.8245", "current" to "temperature_2m,weather_code", "daily" to "temperature_2m_max,temperature_2m_min", "forecast_days" to "1", "timezone" to "auto")))
            text.contains("sheet") && !text.contains("summarise") -> add("app.google_sheets", "Google Sheets", mapOf("action" to "read"))
        }
        if (text.contains("summar") || text.contains("summarise") || text.contains("summarize") || text.contains("extract")) {
            add(
                "ai.basic_chain",
                if (text.contains("extract")) "Extract fields" else "Summarise",
                mapOf(
                    "provider" to "openai",
                    "model" to "gpt-4o-mini",
                    "prompt" to if (text.contains("sms") || text.contains("bank")) {
                        "Summarise this SMS alert in one line, keeping the merchant, amount and date: {{ \$json.text }}"
                    } else {
                        "Summarise this in one line: {{ \$json.text }}"
                    },
                ),
            )
        }

        // 3. Destination
        when {
            text.contains("telegram") -> add("app.telegram", "Send to Telegram", mapOf("chatId" to "@my_channel", "text" to "{{ \$json.answer }}"))
            text.contains("sheet") && text.contains("log") -> add("app.google_sheets", "Log to Sheets", mapOf("action" to "append"))
            text.contains("notion") -> add("app.notion", "Save to Notion")
            text.contains("slack") -> add("app.slack", "Send to Slack")
            text.contains("copy") || text.contains("clipboard") -> add("device.clipboard", "Copy to clipboard", mapOf("text" to "{{ \$json.answer }}"))
            text.contains("file") || text.contains("save") -> add("device.file", "Save to a file", mapOf("fileName" to "notes.txt"))
            else -> add("device.notify", "Tell me", mapOf("title" to "KaivoFlow", "body" to "{{ \$json.answer }}"))
        }

        if (steps.size < 2) return null

        val streams = steps.zipWithNext { from, to ->
            StreamEdge(UUID.randomUUID().toString(), from.id, to.id)
        }
        return Flow(
            id = UUID.randomUUID().toString(),
            name = prompt.take(48).replaceFirstChar { it.uppercase() }.ifBlank { "New Flow" },
            steps = steps.toImmutableList(),
            streams = streams.toImmutableList(),
        )
    }
}
