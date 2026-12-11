package com.kaivoflow.core.rpa.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * An RPA flow: a Main subflow plus optional subflows, each a numbered
 * list of action steps. Plain data, saved as JSON, so a flow can be diffed, shared or written by the AI.
 */
@Serializable
data class RpaFlow(
    val id: String,
    val name: String = "Untitled RPA flow",
    val subflows: List<RpaSubflow> = listOf(RpaSubflow(MAIN)),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /** Milliseconds the designer waits after each action ("Run delay"). */
    val runDelayMs: Int = 100,
    val description: String = "",
    /** Input and output variables (Run RPA flow passes inputs in and receives outputs). */
    val variables: List<FlowVariable> = emptyList(),
    /** Elements picked on other apps' screens (the UI elements pane), used by UI automation actions. */
    val uiElements: List<com.kaivoflow.core.rpa.ui.UiElement> = emptyList(),
    /** Pictures captured from screens (the Images pane), used by If image, Wait for image and Tap image. */
    val images: List<com.kaivoflow.core.rpa.ui.RpaImage> = emptyList(),
    /** "Start by itself when …" triggers (the Triggers pane). */
    val triggers: List<com.kaivoflow.core.rpa.trigger.RpaTrigger> = emptyList(),
) {
    fun image(id: String): com.kaivoflow.core.rpa.ui.RpaImage? = images.firstOrNull { it.id == id }
    fun uiElement(id: String): com.kaivoflow.core.rpa.ui.UiElement? = uiElements.firstOrNull { it.id == id }

    val inputs: List<FlowVariable> get() = variables.filter { it.direction == FlowVariable.Direction.Input }
    val outputs: List<FlowVariable> get() = variables.filter { it.direction == FlowVariable.Direction.Output }

    val main: RpaSubflow get() = subflows.first { it.name == MAIN }
    fun subflow(name: String): RpaSubflow? = subflows.firstOrNull { it.name == name }
    val stepCount: Int get() = subflows.sumOf { it.steps.size }

    fun updateSubflow(name: String, change: (RpaSubflow) -> RpaSubflow): RpaFlow =
        copy(subflows = subflows.map { if (it.name == name) change(it) else it })

    /** Why [name] can't be a new subflow's name (null when it can): letters, digits and _, not taken. */
    fun subflowNameProblem(name: String, except: String? = null): String? {
        val n = name.trim()
        return when {
            n.isEmpty() -> "Type a name."
            !SUBFLOW_NAME.matches(n) -> "Use letters, digits and _ only, starting with a letter (no spaces)."
            subflows.any { it.name.equals(n, ignoreCase = true) && !it.name.equals(except, ignoreCase = true) } -> "There's already a subflow called '${subflows.first { it.name.equals(n, true) }.name}'."
            else -> null
        }
    }

    /** Steps that call subflow [name]: Run subflow steps and On error "Run subflow" rules, as (subflow, step index). */
    fun subflowCalls(name: String): List<Pair<String, Int>> = subflows.flatMap { sf ->
        sf.steps.mapIndexedNotNull { i, s -> if (callsSubflow(s, name)) sf.name to i else null }
    }

    /** Renames subflow [from] to [to], and every Run subflow step and On error rule that calls it. */
    fun renameSubflow(from: String, to: String): RpaFlow {
        if (from == MAIN || subflow(from) == null) return this
        val n = to.trim()
        fun step(s: RpaStep): RpaStep {
            var out = s
            if (s.action == RUN_SUBFLOW && s.params["Function"] == from && s.params["InputAsExpression"] != "True") out = out.copy(params = out.params + ("Function" to n))
            if (s.onError.handlers.any { h -> h.rules.any { it.kind == ErrorRule.Kind.RunSubflow && it.target == from } }) {
                out = out.copy(onError = out.onError.copy(handlers = out.onError.handlers.map { h ->
                    h.copy(rules = h.rules.map { if (it.kind == ErrorRule.Kind.RunSubflow && it.target == from) it.copy(target = n) else it })
                }))
            }
            return out
        }
        return copy(subflows = subflows.map { sf -> sf.copy(name = if (sf.name == from) n else sf.name, steps = sf.steps.map(::step)) })
    }

    /** A copy of subflow [name] (new step ids) named [newName], placed right after it. */
    fun duplicateSubflow(name: String, newName: String, newId: () -> String): RpaFlow {
        val sf = subflow(name) ?: return this
        val at = subflows.indexOf(sf)
        val copy = RpaSubflow(newName.trim(), sf.steps.map { it.copy(id = newId()) })
        return copy(subflows = subflows.toMutableList().apply { add(at + 1, copy) })
    }

    /** A free name for a copy of [name]: name_copy, name_copy2… */
    fun copyName(name: String): String {
        val base = (if (name == MAIN) "Main" else name) + "_copy"
        return if (subflow(base) == null) base else (2..999).map { "$base$it" }.first { subflow(it) == null }
    }

    companion object {
        const val MAIN = "Main"
        private const val RUN_SUBFLOW = "Control.RunSubflow"
        private val SUBFLOW_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
        private fun callsSubflow(s: RpaStep, name: String) =
            (s.action == RUN_SUBFLOW && s.params["InputAsExpression"] != "True" && s.params["Function"] == name) ||
                s.onError.handlers.any { h -> h.rules.any { it.kind == ErrorRule.Kind.RunSubflow && it.target == name } }
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = true }
        /** Reads a saved flow, bringing ids from earlier builds up to date ([ActionIds]). */
        fun decode(text: String): RpaFlow = ActionIds.migrate(json.decodeFromString(serializer(), text))
    }
}

@Serializable
data class RpaSubflow(val name: String, val steps: List<RpaStep> = emptyList()) {
    fun insert(at: Int, step: RpaStep) = copy(steps = steps.toMutableList().apply { add(at.coerceIn(0, size), step) })
    fun replace(step: RpaStep) = copy(steps = steps.map { if (it.id == step.id) step else it })
    fun remove(id: String) = copy(steps = steps.filterNot { it.id == id })
    fun move(from: Int, to: Int): RpaSubflow {
        if (from !in steps.indices || from == to) return this
        val l = steps.toMutableList(); val s = l.removeAt(from); l.add(to.coerceIn(0, l.size), s)
        return copy(steps = l)
    }
}

/**
 * One action in a flow. [params] hold the text the person typed (templates with %…%; rule editors store JSON).
 * [outputs] map an action's produced variable keys to the variable names chosen for them.
 */
@Serializable
data class RpaStep(
    val id: String,
    val action: String,
    val params: Map<String, String> = emptyMap(),
    val outputs: Map<String, String> = emptyMap(),
    /** Produced variables switched off (they can be unticked). */
    val outputsOff: Set<String> = emptySet(),
    val disabled: Boolean = false,
    val note: String = "",
    val onError: OnErrorPolicy = OnErrorPolicy(),
)

/**
 * "On error" for one action: a retry policy, then error handling per error kind. Each
 * [ErrorHandler] targets one error code (or every error, [ErrorHandler.ALL]); its rules run first (Set variable,
 * Run subflow), then the flow either throws the error or continues (go to the next action, repeat the action,
 * or go to a label).
 */
@Serializable
data class OnErrorPolicy(
    val retry: RetryPolicy = RetryPolicy(),
    val handlers: List<ErrorHandler> = emptyList(),
    /** On block error only: error names thrown by Throw custom error that get their own row. */
    val customErrors: List<String> = emptyList(),
    /** On block error only: also catch errors that normally end the flow (bad expressions, wrong types). */
    val handleTerminatingErrors: Boolean = false,
) {
    /** The handler for an error code: its own row first, then "All errors (default)". */
    fun handlerFor(code: String): ErrorHandler? = handlers.firstOrNull { it.errorCode == code } ?: handlers.firstOrNull { it.errorCode == ErrorHandler.ALL }

    val isDefault: Boolean get() = retry.kind == RetryPolicy.Kind.None && handlers.all { it.isDefault } && customErrors.isEmpty() && !handleTerminatingErrors
}

/**
 * Retries before error handling. Fixed waits [interval] seconds between tries; Exponential spaces tries from
 * [minimum] seconds, growing by [interval] ("Multiplier"), capped at [maximum]. ranges and defaults.
 */
@Serializable
data class RetryPolicy(
    val kind: Kind = Kind.None,
    val times: Int = 1,
    val interval: Int = 2,
    val minimum: Int = 2,
    val maximum: Int = 360,
) {
    @Serializable
    enum class Kind { None, Fixed, Exponential }

    /** Seconds to wait before retry number [attempt] (1-based). */
    fun delaySeconds(attempt: Int): Int = when (kind) {
        Kind.None -> 0
        Kind.Fixed -> interval
        Kind.Exponential -> {
            var d = minimum.toDouble()
            repeat(attempt - 1) { d *= interval.coerceAtLeast(1) }
            d.coerceIn(minimum.toDouble(), maximum.toDouble()).toInt()
        }
    }

    /** The waits for every retry ("Intervals" preview). */
    fun delays(): List<Int> = if (kind == Kind.None) emptyList() else (1..times).map(::delaySeconds)

    companion object {
        val TIMES = 1..25
        val SECONDS = 1..360
    }
}

/** Error handling for one error kind. */
@Serializable
data class ErrorHandler(
    val errorCode: String = ALL,
    val rules: List<ErrorRule> = emptyList(),
    val outcome: Outcome = Outcome.ThrowError,
    /** The label to jump to when [outcome] is [Outcome.GoToLabel]. */
    val label: String = "",
) {
    /** "Throw error" and the "Continue flow run" modes (the last two only for On block error). */
    @Serializable
    enum class Outcome(val label: String, val blockOnly: Boolean = false) {
        ThrowError("Pass the error on"), GoToNextAction("Go to the next action"), RepeatAction("Try the action again"), GoToLabel("Go to a label"),
        GoToBeginningOfBlock("Restart the block", blockOnly = true), GoToEndOfBlock("Skip to the block's end", blockOnly = true);
        val continues: Boolean get() = this != ThrowError
    }

    val isDefault: Boolean get() = rules.isEmpty() && outcome == Outcome.ThrowError

    companion object {
        /** The "All errors (default)" row. */
        const val ALL = "*"
    }
}

/** A rule run when an error is handled ("New rule" menu). */
@Serializable
data class ErrorRule(
    val kind: Kind,
    /** Set variable: the variable name. Run subflow: the subflow name. */
    val target: String,
    /** Set variable: the value (a template with %…%). */
    val value: String = "",
) {
    @Serializable
    enum class Kind(val label: String) { SetVariable("Set variable"), RunSubflow("Run subflow") }
}
