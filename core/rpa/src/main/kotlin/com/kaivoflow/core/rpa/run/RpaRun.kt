package com.kaivoflow.core.rpa.run

import com.kaivoflow.core.rpa.actions.ActionContext
import com.kaivoflow.core.rpa.actions.ControlActions
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.FlowActions
import com.kaivoflow.core.rpa.actions.PollAgain
import com.kaivoflow.core.rpa.actions.SystemActions
import com.kaivoflow.core.rpa.actions.FlowLookup
import com.kaivoflow.core.rpa.actions.RunFlowActions
import com.kaivoflow.core.rpa.actions.FileActions
import com.kaivoflow.core.rpa.actions.FolderActions
import com.kaivoflow.core.rpa.actions.RunCancellation
import com.kaivoflow.core.rpa.actions.UiAutomationActions
import com.kaivoflow.core.rpa.actions.RunServices
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.ErrorHandler
import com.kaivoflow.core.rpa.model.ErrorRule
import com.kaivoflow.core.rpa.model.FlowVariables
import com.kaivoflow.core.rpa.model.RetryPolicy
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaValue
import kotlin.random.Random

/** debugger states, the ones the designer uses. */
enum class RunState { Ready, Running, Stepping, Paused, Stopping, Finished, Failed, Stopped }

/** What one executed step did: which variables it changed, how long it took, and its error if any. */
data class StepOutcome(
    val stepId: String,
    val index: Int,
    val changed: Set<String> = emptySet(),
    val error: RpaError? = null,
    val millis: Long = 0,
    /** Which try this was (0 = first). */
    val attempt: Int = 0,
    val skipped: Boolean = false,
    /** True when the step failed but On error (its own or an On block error) let the flow continue. */
    val continued: Boolean = false,
    /** Set when the step (or its On block error) will be tried again: wait this long before the next [RpaRun.executeNext]. */
    val retryInMs: Long? = null,
    /** Set by Wait: pause this long before the next [RpaRun.executeNext]. */
    val waitMs: Long? = null,
    /** Set while a step waits for the phone (an app to open…): call [RpaRun.executeNext] again after this long. */
    val pollInMs: Long? = null,
    /** Set by Run RPA flow without "Wait for flow to complete": the caller starts this flow alongside. */
    val background: BackgroundFlow? = null,
    val subflow: String = RpaFlow.MAIN,
)

/** A flow Run RPA flow started without waiting for it, with its input values. */
data class BackgroundFlow(val flowId: String, val inputs: Map<String, RpaValue>)

/**
 * One run of a flow, stepped one action at a time so the designer can pause, step, set breakpoints, run from a
 * step and show variables between steps. It follows blocks (If / Else if / Else, Switch / Case,
 * the three loops, If safe stop requested, On block error, regions) and Flow control's jumps (Go to, Run subflow,
 * Exit subflow, Stop flow, Wait), runs subflows on a call stack, and handles errors: the action's own
 * retry policy and On error first, then the enclosing On block error blocks from the inside out (also around the
 * Run subflow that led to the error). Waiting is left to the caller; this class only decides what happens.
 * Pure and unit-tested.
 */
class RpaRun(
    val flow: RpaFlow,
    /** The subflow the run starts in. */
    val subflow: String = RpaFlow.MAIN,
    val random: Random = Random.Default,
    initialVariables: Map<String, RpaValue> = emptyMap(),
    /** Finds the flows Run RPA flow calls. */
    val flows: FlowLookup = FlowLookup.None,
    /** The phone, for System actions (null where there is none). */
    val device: DevicePort? = null,
) {
    /** The started flow's variables: its input/output variables (defaults) plus [initialVariables]. */
    private val vars: MutableMap<String, RpaValue> = LinkedHashMap<String, RpaValue>().apply {
        flow.variables.forEach { v -> runCatching { FlowVariables.initialValue(v) }.getOrNull()?.let { put(v.name, it) } }
        putAll(initialVariables)
    }
    private val frames = ArrayDeque<Frame>()
    private var attempt = 0
    /** The last error On error handled (Get last error reads it). */
    private var handledError: RpaValue.Obj? = null
    private val services = object : RunServices {
        override val lastError: RpaValue.Obj? get() = handledError
        override fun clearLastError() { handledError = null }
        override val device: DevicePort? get() = this@RpaRun.device
        override val flowId: String get() = frames.lastOrNull()?.flow?.id ?: flow.id
        override fun waitStartedAt(now: Long): Long = frames.last().let { f -> f.waitStart ?: now.also { f.waitStart = it } }
        override val firstTry: Boolean get() = frames.lastOrNull()?.firstTry ?: true
        override val cancellation: RunCancellation get() = this@RpaRun.cancellation
        override fun uiElement(id: String) = (frames.lastOrNull()?.flow ?: flow).uiElement(id)
        override fun image(id: String) = (frames.lastOrNull()?.flow ?: flow).image(id)
    }

    /** Cancelled by [stop], so a running script or shell command ends at once. */
    val cancellation = RunCancellation()

    var state: RunState = RunState.Ready; private set
    var lastError: RpaError? = null; private set
    /** Index (in [lastErrorSubflow]) of the step that stopped the run. */
    var lastErrorIndex: Int = -1; private set
    var lastErrorSubflow: String = subflow; private set
    /** Set by [requestSafeStop]; If safe stop requested blocks run from then on. */
    var safeStopRequested: Boolean = false; private set
    val history = ArrayList<StepOutcome>()

    val variables: Map<String, RpaValue> get() = vars
    val isDone get() = state == RunState.Finished || state == RunState.Failed || state == RunState.Stopped

    /** The subflow whose step runs next (changes while a subflow is called). */
    val currentSubflow: String get() = frames.lastOrNull()?.name ?: subflow
    /** The flow whose step runs next (another flow while Run RPA flow runs it). */
    val currentFlowId: String get() = frames.lastOrNull()?.flow?.id ?: flow.id
    /** Index of the step that runs next, in [currentSubflow]. */
    val pc: Int get() = frames.lastOrNull()?.pc ?: 0
    val currentStep: RpaStep? get() = frames.lastOrNull()?.let { it.steps.getOrNull(it.pc) }

    fun start(fromIndex: Int = 0) {
        frames.clear(); attempt = 0
        val frame = newFrame(flow, subflow, callIndex = -1, scope = vars, isFlowRoot = true) ?: return
        frame.pc = fromIndex.coerceIn(0, frame.steps.size)
        frames.addLast(frame)
        state = RunState.Running
        settle()
    }

    fun pause() { if (state == RunState.Running || state == RunState.Stepping) state = RunState.Paused }
    fun resume() { if (state == RunState.Paused || state == RunState.Ready) state = RunState.Running }
    fun stepMode() { if (!isDone) state = RunState.Stepping }
    fun stop() { if (!isDone) state = RunState.Stopped; cancellation.cancel() }

    /** safe stop: the flow keeps running, and its If safe stop requested blocks now run. */
    fun requestSafeStop() { if (!isDone) safeStopRequested = true }

    /** True when the flow has an If safe stop requested action that could react to [requestSafeStop]. */
    val handlesSafeStop: Boolean get() = flow.subflows.any { sf -> sf.steps.any { !it.disabled && it.action == FlowActions.ifSafeStop.spec.id } }

    /** Should the run pause before the next step (a breakpoint on it, not the step it just resumed from)? */
    fun atBreakpoint(breakpoints: Set<String>, resumedAt: Int): Boolean = currentStep?.id in breakpoints && pc != resumedAt

    /**
     * Runs the step at [pc] once and moves on. A failed step whose retry policy has tries left comes back with
     * [StepOutcome.retryInMs] (wait, then call again); Wait comes back with [StepOutcome.waitMs]. Null when
     * nothing is left.
     */
    fun executeNext(): StepOutcome? {
        if (isDone) return null
        val frame = frames.lastOrNull() ?: run { state = RunState.Finished; return null }
        val step = frame.steps.getOrNull(frame.pc) ?: run { settle(); return null }
        val index = frame.pc
        val role = BlockStructure.roleOf(step)
        if (step.disabled) {
            frame.pc = when {
                role.opensBlock -> frame.blocks.blockRange(index).last + 1
                role == BlockRole.Region -> (frame.blocks.regionEnd(index) ?: index) + 1
                else -> index + 1
            }
            settle()
            return record(StepOutcome(step.id, index, skipped = true, subflow = frame.name))
        }
        val started = System.nanoTime()
        return if (role == BlockRole.None) runAction(frame, step, index, started) else runControl(frame, step, index, role, started)
    }

    /**
     * Playground helper: runs from the top until the step at [index] of the start subflow is next (or the run
     * ends). Retries and waits don't pause. Fails after [maxSteps] steps (an endless loop).
     */
    fun runUntil(index: Int, maxSteps: Int = 100_000) {
        start(0)
        var n = 0
        while (!isDone && !(frames.size == 1 && pc == index)) {
            executeNext()
            if (++n > maxSteps) { fail(RpaError("LoopLimitError", "The steps above didn't finish after $maxSteps actions (an endless loop?)."), currentSubflow, pc); return }
        }
    }

    // region Actions

    private fun runAction(frame: Frame, step: RpaStep, index: Int, started: Long): StepOutcome {
        frame.firstTry = frame.waitStart == null
        val result = execute(step, frame.scope, random, services)
        val ms = elapsed(started)
        // Stopped while the step ran (a script or command Stop ended): the run is over, not failed.
        if (state == RunState.Stopped) return record(StepOutcome(step.id, index, result.changed, null, ms, subflow = frame.name))
        // Waiting for something on the phone: keep the step and come back later.
        result.pollAfterMs?.let { return StepOutcome(step.id, index, emptySet(), null, ms, pollInMs = it, subflow = frame.name) }
        frame.waitStart = null
        val error = result.error ?: run {
            attempt = 0
            frame.pc = index + 1
            settle()
            return record(StepOutcome(step.id, index, result.changed, null, ms, subflow = frame.name))
        }
        val retry = step.onError.retry
        if (retry.kind != RetryPolicy.Kind.None && attempt < retry.times) {
            attempt++
            return StepOutcome(step.id, index, emptySet(), error, ms, attempt - 1, retryInMs = retry.delaySeconds(attempt) * 1000L, subflow = frame.name)
        }
        val tries = attempt
        attempt = 0
        return handleError(frame, step, index, error, fromBlockStep = false, ms, tries)
    }

    // endregion

    // region Error handling

    /** Errors that end a flow unless an On block error asks to "Handle flow terminating errors". */
    private fun isTerminating(error: RpaError, fromBlockStep: Boolean) = fromBlockStep || error.code in TERMINATING_CODES

    /**
     * order: the action's own On error, then each enclosing On block error from the inside out, in this
     * subflow and then around the Run subflow calls that led here. A handler that throws passes the error on.
     */
    private fun handleError(frame: Frame, step: RpaStep, index: Int, error: RpaError, fromBlockStep: Boolean, ms: Long, tries: Int): StepOutcome {
        fun outcome(changed: Set<String> = emptySet(), continued: Boolean = false, retryInMs: Long? = null) =
            record(StepOutcome(step.id, index, changed, error, ms, tries, continued = continued, retryInMs = retryInMs, subflow = frame.name))

        val changed = LinkedHashSet<String>()
        // Block steps with error kinds of their own (If app) have On error too.
        val ownErrors = RpaCatalog.spec(step.action)?.errors.orEmpty().map { it.code }
        if (!fromBlockStep || error.code in ownErrors) step.onError.handlerFor(error.code)?.let { handler ->
            when (val r = applyHandler(handler, frame, index, blockOpener = null, error, step, changed)) {
                Applied.Continued -> { settle(); return outcome(changed, continued = true) }
                Applied.Failed -> return outcome(changed)
                Applied.Thrown -> Unit
            }
        }
        // On block error, innermost first, walking out through the call stack.
        var level = frames.size - 1
        var at = index
        while (level >= 0) {
            val f = frames[level]
            var block = f.blocks.errorBlockAround(at)
            while (block != null) {
                val policy = f.steps[block].onError
                if (!isTerminating(error, fromBlockStep && error.code !in ownErrors) || policy.handleTerminatingErrors) {
                    while (frames.size - 1 > level) frames.removeLast()
                    val tried = f.blockAttempts[block] ?: 0
                    if (policy.retry.kind != RetryPolicy.Kind.None && tried < policy.retry.times) {
                        f.blockAttempts[block] = tried + 1
                        f.moveTo(block + 1)
                        return outcome(retryInMs = policy.retry.delaySeconds(tried + 1) * 1000L)
                    }
                    f.blockAttempts.remove(block)
                    val handler = policy.handlerFor(error.code) ?: ErrorHandler()
                    when (applyHandler(handler, f, at, block, error, step, changed)) {
                        Applied.Continued -> { settle(); return outcome(changed, continued = true) }
                        Applied.Failed -> return outcome(changed)
                        Applied.Thrown -> Unit
                    }
                }
                block = f.blocks.errorBlockAround(block)
            }
            if (f.isFlowRoot && level > 0) {
                while (frames.size > level) frames.removeLast()
                val caller = frames.last()
                val call = caller.steps[f.callIndex]
                val failed = asRunFlowFailure(error)
                return handleError(caller, call, f.callIndex, failed, fromBlockStep = false, ms, 0)
            }
            at = f.callIndex
            level--
        }
        fail(error, frame.name, index)
        return outcome(changed)
    }

    private enum class Applied { Continued, Thrown, Failed }

    /** Runs a handler's rules, then continues the flow as it says, or reports that it throws the error on. */
    private fun applyHandler(handler: ErrorHandler, frame: Frame, at: Int, blockOpener: Int?, error: RpaError, step: RpaStep, changed: MutableSet<String>): Applied {
        val failedFrame = frames.last()
        handledError = FlowActions.errorValue(failedFrame.name, failedFrame.pc + 1, RpaCatalog.spec(step.action)?.name ?: step.action, error.message, error.code)
        val subflows = ArrayList<String>()
        for (rule in handler.rules) when (rule.kind) {
            ErrorRule.Kind.SetVariable -> {
                val v = runCatching { evaluate(rule.value) }.getOrElse { e -> fail(e as? RpaError ?: RpaError.expression(e.message ?: "Invalid value"), frame.name, at); return Applied.Failed }
                frame.scope[rule.target] = v; changed += rule.target
            }
            ErrorRule.Kind.RunSubflow -> subflows += rule.target
        }
        if (handler.outcome == ErrorHandler.Outcome.ThrowError) {
            if (subflows.isEmpty()) return Applied.Thrown
            // Run the subflows, then throw: deferred until they return.
            frame.pendingError = PendingError(error, at)
        } else {
            val target = when (handler.outcome) {
                ErrorHandler.Outcome.GoToNextAction -> at + 1
                ErrorHandler.Outcome.RepeatAction -> at
                ErrorHandler.Outcome.GoToLabel -> labelIndex(frame, handler.label) ?: run {
                    fail(RpaError("UndefinedLabelError", "Label '${handler.label}' doesn't exist in this subflow."), frame.name, at); return Applied.Failed
                }
                ErrorHandler.Outcome.GoToBeginningOfBlock -> (blockOpener ?: at) + 1
                ErrorHandler.Outcome.GoToEndOfBlock -> blockOpener?.let { frame.blocks.endOf(it)?.plus(1) } ?: (at + 1)
                ErrorHandler.Outcome.ThrowError -> error("handled above")
            }
            while (frames.last() !== frame) frames.removeLast()
            frame.moveTo(target)
        }
        // Subflow rules run before the flow continues (pushed last-first so they run in order).
        for (name in subflows.asReversed()) frames.addLast(newFrame(frame.flow, name, callIndex = at, scope = frame.scope) ?: return Applied.Failed)
        return Applied.Continued
    }

    private fun labelIndex(frame: Frame, label: String): Int? =
        frame.steps.indexOfFirst { it.action == LABEL_ACTION && (it.params["LabelName"] ?: "").trim().equals(label.trim(), ignoreCase = true) }.takeIf { it >= 0 }

    private fun evaluate(template: String): RpaValue {
        val scope = frames.lastOrNull()?.scope ?: vars
        return if (template.isEmpty()) RpaValue.Text("") else RpaExpressions.evaluate(template) { scope[it] }
    }

    // endregion

    // region Blocks and Flow control

    private fun runControl(frame: Frame, step: RpaStep, index: Int, role: BlockRole, started: Long): StepOutcome {
        val spec = RpaCatalog.spec(step.action)!!
        val ctx = ActionContext(step, spec, frame.scope, random, services)
        val jumped = frame.jumpTarget == index
        frame.jumpTarget = -1
        val resumed = frame.resumeLoop == index
        frame.resumeLoop = -1
        var waitMs: Long? = null
        var background: BackgroundFlow? = null
        try {
            when (role) {
                BlockRole.If -> if (conditionOf(ctx)) frame.pc = index + 1 else frame.jumpTo(frame.blocks.nextBranch(index)!!)
                BlockRole.ElseIf -> when {
                    !jumped -> frame.pc = frame.endOfOpener(index) + 1
                    ControlActions.condition(ctx) -> frame.pc = index + 1
                    else -> frame.jumpTo(frame.blocks.nextBranch(index)!!)
                }
                BlockRole.Else, BlockRole.DefaultCase -> frame.pc = if (jumped) index + 1 else frame.endOfOpener(index) + 1
                BlockRole.Switch -> {
                    frame.switchValues[index] = Conditions.operand(ctx.raw("ValueToCheck"), ctx.scope)
                    frame.jumpTo(frame.blocks.nextBranch(index)!!)
                }
                BlockRole.Case -> when {
                    !jumped -> frame.pc = frame.endOfOpener(index) + 1
                    ControlActions.caseMatches(ctx, frame.switchValues[frame.blocks.openerOf(index)!!] ?: RpaValue.Blank) -> frame.pc = index + 1
                    else -> frame.jumpTo(frame.blocks.nextBranch(index)!!)
                }
                BlockRole.Loop -> runLoopHead(frame, ctx, index, resumed)
                BlockRole.SafeStop -> frame.pc = if (safeStopRequested) index + 1 else frame.blocks.endOf(index)!! + 1
                BlockRole.ErrorBlock -> { frame.blockAttempts.remove(index); frame.pc = index + 1 }
                BlockRole.End -> runEnd(frame, index)
                BlockRole.ExitLoop -> {
                    val loop = frame.blocks.loopAround(index)!!
                    frame.loops.remove(loop)
                    frame.pc = frame.blocks.endOf(loop)!! + 1
                }
                BlockRole.NextLoop -> {
                    val loop = frame.blocks.loopAround(index)!!
                    frame.pc = loop; frame.resumeLoop = loop
                }
                BlockRole.Region, BlockRole.EndRegion, BlockRole.Label -> frame.pc = index + 1
                BlockRole.GoTo -> {
                    val name = ctx.raw("Label")
                    frame.moveTo(labelIndex(frame, name) ?: throw RpaError("UndefinedLabelError", "Label '$name' doesn't exist in this subflow."))
                }
                BlockRole.RunSubflow -> {
                    val name = FlowActions.subflowName(ctx)
                    if (frame.flow.subflow(name) == null || name == RpaFlow.MAIN) throw RpaError("SubflowNotFoundError", "Subflow '$name' doesn't exist.")
                    if (frames.any { it.flow.id == frame.flow.id && it.name == name }) throw RpaError("RecursionError", "A subflow can't run itself, directly or through other subflows.")
                    frame.pc = index + 1
                    frames.addLast(newFrame(frame.flow, name, callIndex = index, scope = frame.scope) ?: return record(StepOutcome(step.id, index, subflow = frame.name)))
                }
                BlockRole.RunFlow -> {
                    val id = ctx.raw("FlowId")
                    val called = flows.find(id) ?: throw RpaError(RunFlowActions.FAILED.code, "The flow '${ctx.raw("FlowName").ifBlank { id }}' doesn't exist anymore.")
                    if (id == flow.id || frames.any { it.flow.id == id }) throw RpaError(RunFlowActions.FAILED.code, RECURSION_MESSAGE)
                    val inputs = RunFlowActions.inputValues(ctx, called)
                    frame.pc = index + 1
                    if (ctx.bool("WaitToComplete")) {
                        val scope = LinkedHashMap<String, RpaValue>()
                        called.variables.forEach { v -> scope[v.name] = FlowVariables.initialValue(v) }
                        scope.putAll(inputs)
                        frames.addLast(newFrame(called, RpaFlow.MAIN, callIndex = index, scope = scope, isFlowRoot = true) ?: return record(StepOutcome(step.id, index, subflow = frame.name)))
                    } else background = BackgroundFlow(called.id, inputs)
                }
                BlockRole.ExitSubflow -> {
                    if (frame.isFlowRoot) throw RpaError("ExitSubflowError", "Exit subflow only works inside a subflow, not in Main.")
                    frame.pc = frame.steps.size
                }
                BlockRole.StopFlow -> {
                    if (ctx.raw("EndFlow") == "WithError") throw StopWithError(RpaError("StopFlowError", ctx.text("ErrorMessage")))
                    // Ends the flow it is in: the whole run, or a flow Run RPA flow called (its caller goes on).
                    val root = frames.indexOfLast { it.isFlowRoot }
                    if (root <= 0) { frames.clear(); state = RunState.Finished }
                    else { while (frames.size > root + 1) frames.removeLast(); frames.last().pc = frames.last().steps.size }
                }
                BlockRole.Wait -> { waitMs = (FlowActions.waitSeconds(ctx) * 1000).toLong(); frame.pc = index + 1 }
                BlockRole.None -> error("not a block step")
            }
        } catch (e: StopWithError) {
            val root = frames.indexOfLast { it.isFlowRoot }
            if (root > 0) {
                // A called flow stopped with an error: its Run RPA flow step fails.
                val calledRoot = frames[root]
                while (frames.size > root) frames.removeLast()
                val caller = frames.last()
                val failed = asRunFlowFailure(e.error)
                return handleError(caller, caller.steps[calledRoot.callIndex], calledRoot.callIndex, failed, fromBlockStep = false, elapsed(started), 0)
            }
            fail(e.error, frame.name, index)
            return record(StepOutcome(step.id, index, ctx.changed, e.error, elapsed(started), subflow = frame.name))
        } catch (e: Exception) {
            val err = e as? RpaError ?: RpaError("UnexpectedError", e.message ?: e.javaClass.simpleName)
            return handleError(frame, step, index, err, fromBlockStep = true, elapsed(started), 0)
        }
        settle()
        return record(StepOutcome(step.id, index, ctx.changed, null, elapsed(started), waitMs = waitMs, background = background, subflow = frame.name))
    }

    /** An If-type step's condition: If compares values; If app, If file and If folder look at the phone. */
    private fun conditionOf(ctx: ActionContext): Boolean = when (ctx.step.action) {
        SystemActions.ifApp.spec.id -> SystemActions.appCondition(ctx)
        FileActions.ifFile.spec.id -> FileActions.fileCondition(ctx)
        FolderActions.ifFolder.spec.id -> FolderActions.folderCondition(ctx)
        UiAutomationActions.ifScreen.spec.id -> UiAutomationActions.contentCondition(ctx)
        UiAutomationActions.ifImage.spec.id -> UiAutomationActions.imageCondition(ctx)
        com.kaivoflow.core.rpa.actions.BrowserActions.ifPage.spec.id -> com.kaivoflow.core.rpa.actions.BrowserActions.contentCondition(ctx)
        else -> ControlActions.condition(ctx)
    }

    /** Stop flow "with error message": ends the run with that error; no On block error catches it. */
    private class StopWithError(val error: RpaError) : RuntimeException(error.message)

    private fun runEnd(frame: Frame, index: Int) {
        val opener = frame.blocks.openerOf(index)!!
        val openerStep = frame.steps[opener]
        frame.switchValues.remove(opener)
        when (BlockStructure.roleOf(openerStep)) {
            BlockRole.Loop -> if (opener in frame.loops) { frame.pc = opener; frame.resumeLoop = opener } else frame.pc = index + 1
            BlockRole.SafeStop -> if (openerStep.params["ShouldStop"]?.equals("false", true) != true) { frames.clear(); state = RunState.Stopped } else frame.pc = index + 1
            else -> frame.pc = index + 1
        }
    }

    /** Loop, For each and Loop condition: start or advance the loop, or leave it after its End. */
    private fun runLoopHead(frame: Frame, ctx: ActionContext, index: Int, resumed: Boolean) {
        val exit = frame.blocks.endOf(index)!! + 1
        val state = frame.loops[index].takeIf { resumed }
        when (ctx.step.action) {
            ControlActions.loop.spec.id -> {
                val counter = state as? LoopState.Counter
                val next = if (counter == null) ControlActions.loopRange(ctx).let { LoopState.Counter(it, it.start) } else counter.copy(current = counter.current + counter.range.step)
                if (next.range.includes(next.current)) { frame.loops[index] = next; ctx.output("LoopIndex", RpaValue.Num(next.current)); frame.pc = index + 1 }
                else { frame.loops.remove(index); frame.pc = exit }
            }
            ControlActions.forEach.spec.id -> {
                val items = state as? LoopState.Items
                val next = if (items == null) LoopState.Items(ControlActions.iterationItems(ctx), 0) else items.copy(position = items.position + 1)
                if (next.position < next.items.size) { frame.loops[index] = next; ctx.output("CurrentItem", next.items[next.position]); frame.pc = index + 1 }
                else { frame.loops.remove(index); frame.pc = exit }
            }
            else -> if (ControlActions.condition(ctx)) { frame.loops[index] = LoopState.Condition; frame.pc = index + 1 } else { frame.loops.remove(index); frame.pc = exit }
        }
    }

    private sealed interface LoopState {
        data class Counter(val range: ControlActions.LoopRange, val current: Double) : LoopState
        data class Items(val items: List<RpaValue>, val position: Int) : LoopState
        data object Condition : LoopState
    }

    // endregion

    // region Frames

    private class PendingError(val error: RpaError, val index: Int)

    /**
     * One subflow on the call stack. [callIndex] is the caller's step that started it (-1 for the first); [scope]
     * holds the variables it sees (shared by a flow's subflows); [isFlowRoot] marks a flow's Main.
     */
    private class Frame(val flow: RpaFlow, val name: String, val steps: List<RpaStep>, val callIndex: Int, val scope: MutableMap<String, RpaValue>, val isFlowRoot: Boolean) {
        val blocks = BlockStructure.of(steps)
        var pc = 0
        val loops = HashMap<Int, LoopState>()
        val switchValues = HashMap<Int, RpaValue>()
        /** Retries used per On block error. */
        val blockAttempts = HashMap<Int, Int>()
        /** The branch the run jumped to (Else if / Case evaluate only when reached by a jump, not by falling through). */
        var jumpTarget = -1
        /** The loop head an End or Next loop sent the run back to. */
        var resumeLoop = -1
        /** An error to throw once the subflows its handler called have finished. */
        var pendingError: PendingError? = null
        /** When the current step began waiting for the phone (null when it isn't waiting). */
        var waitStart: Long? = null
        /** True on a step's first try, false while it is called again to keep waiting. */
        var firstTry = true

        fun jumpTo(i: Int) { pc = i; jumpTarget = i }
        fun endOfOpener(branch: Int): Int = blocks.endOf(blocks.openerOf(branch)!!)!!

        /** Jumps to [target] (Go to, error handling), leaving the loops the target is outside of. */
        fun moveTo(target: Int) {
            loops.keys.removeAll { loop -> val end = blocks.endOf(loop) ?: loop; !(target in loop + 1..end) }
            pc = target
        }
    }

    /** A frame for [name] of [flow], or null (and the run fails) when the subflow is missing or its blocks are broken. */
    private fun newFrame(flow: RpaFlow, name: String, callIndex: Int, scope: MutableMap<String, RpaValue>, isFlowRoot: Boolean = false): Frame? {
        val sf = flow.subflow(name) ?: run { fail(RpaError("SubflowNotFoundError", "Subflow '$name' doesn't exist."), currentSubflow, pc); return null }
        val frame = Frame(flow, name, sf.steps, callIndex, scope, isFlowRoot)
        frame.blocks.issues.firstOrNull()?.let { issue ->
            fail(RpaError("FlowStructureError", "Subflow '$name', action ${issue.index + 1}: ${issue.message}"), name, issue.index)
            return null
        }
        return frame
    }

    /** Leaves finished subflows (throwing errors their callers deferred) and finishes the run at the end. */
    private fun settle() {
        while (!isDone) {
            val top = frames.lastOrNull() ?: run { state = RunState.Finished; return }
            if (top.pc < top.steps.size) return
            frames.removeLast()
            val caller = frames.lastOrNull() ?: run { state = RunState.Finished; return }
            if (top.isFlowRoot) returnOutputs(top, caller)
            caller.pendingError?.let { p -> caller.pendingError = null; fail(p.error, caller.name, p.index); return }
        }
    }

    /** An error leaving a called flow, as the caller's Run RPA flow sees it (wrapped once, however deep). */
    private fun asRunFlowFailure(error: RpaError): RpaError =
        if (error.code == RunFlowActions.FAILED.code) error else RpaError(RunFlowActions.FAILED.code, "The called flow failed: ${error.message}")

    /** Copies a finished called flow's output variables into the caller, under the names its step chose. */
    private fun returnOutputs(called: Frame, caller: Frame) {
        val step = caller.steps.getOrNull(called.callIndex) ?: return
        called.flow.outputs.forEach { v -> RunFlowActions.outputTarget(step, v)?.let { target -> caller.scope[target] = called.scope[v.name] ?: FlowVariables.empty(v.type) } }
    }

    private fun fail(error: RpaError, subflowName: String, index: Int) {
        lastError = error; lastErrorIndex = index; lastErrorSubflow = subflowName
        state = RunState.Failed
    }

    private fun record(o: StepOutcome): StepOutcome = o.also { history += it }
    private fun elapsed(started: Long) = (System.nanoTime() - started) / 1_000_000

    // endregion

    /** What running one step did; [pollAfterMs] is set when it has to wait and be called again. */
    data class ExecResult(val changed: Set<String>, val error: RpaError?, val notes: List<String> = emptyList(), val pollAfterMs: Long? = null)

    companion object {
        const val RECURSION_MESSAGE = "These flows run each other in a circle, so they would never finish."

        /** Flow control's Label action; Go to and On error's "Go to label" jump to it. */
        val LABEL_ACTION: String get() = FlowActions.label.spec.id

        /** Logical errors treated as flow-terminating (On block error catches them only when asked to). */
        private val TERMINATING_CODES = setOf("ExpressionError", "VariableNotFoundError", "InvalidOperatorError", "InvalidIteratorTypeError", "UnexpectedError", "LoopLimitError")

        /**
         * Runs one step against [vars] (changed in place on success; untouched on failure, so a failed step
         * never leaves half-changed variables). Used by the run and by the playground's "Test this step"
         * (block steps only evaluate their values there and explain the result in [ExecResult.notes]).
         */
        fun execute(step: RpaStep, vars: MutableMap<String, RpaValue>, random: Random = Random.Default, services: RunServices? = null): ExecResult {
            val action = RpaCatalog.action(step.action) ?: return ExecResult(emptySet(), RpaError("UnknownActionError", "This action isn't available in this version."))
            val scratch = LinkedHashMap(vars)
            val ctx = ActionContext(step, action.spec, scratch, random, services)
            return try {
                action.run(ctx)
                ctx.changed.forEach { vars[it] = scratch.getValue(it) }
                ExecResult(ctx.changed, null, ctx.notes)
            } catch (e: PollAgain) {
                ExecResult(emptySet(), null, ctx.notes, pollAfterMs = e.afterMs)
            } catch (e: RpaError) {
                ExecResult(emptySet(), e)
            } catch (e: Exception) {
                ExecResult(emptySet(), RpaError("UnexpectedError", e.message ?: e.javaClass.simpleName))
            }
        }

        /** One-line description of a step for its row in the designer. */
        fun summary(step: RpaStep): String = StepSummary.plain(step)
    }
}
