package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asBoolOrNull
import com.kaivoflow.core.rpa.model.asItemsOrNull
import com.kaivoflow.core.rpa.model.asNumberOrNull
import com.kaivoflow.core.rpa.model.asText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/** An action: its definition plus what it does. */
interface RpaAction {
    val spec: ActionSpec
    fun run(ctx: ActionContext)
}

/** What an action may ask of the run it is part of. Null in the playground unless the caller provides one. */
interface RunServices {
    /** The last error the flow handled, as the Error value; null when there is none. */
    val lastError: RpaValue.Obj?
    fun clearLastError()

    /** The phone (apps, ping, saved values); null where it isn't available. */
    val device: DevicePort? get() = null

    /** The id of the flow the step belongs to (saved values "for this flow" use it). */
    val flowId: String get() = ""

    /** When the current step started waiting (the run remembers it across [PollAgain] retries). */
    fun waitStartedAt(now: Long): Long = now

    /** False while the run calls a waiting step again after [PollAgain]. */
    val firstTry: Boolean get() = true

    /** Fires when the run is stopped, so a long step (a script, a shell command) can end early. */
    val cancellation: RunCancellation? get() = null

    /**
     * The longest a script or command may run when its step sets no limit. Null in a run (Stop ends it); the
     * playground sets one, since a test has no Stop button.
     */
    val defaultTimeLimitMs: Long? get() = null

    /** A UI element saved in the flow the step belongs to (UI automation actions name it by id). */
    fun uiElement(id: String): com.kaivoflow.core.rpa.ui.UiElement? = null

    /** An image saved in the flow the step belongs to (image actions name it by id). */
    fun image(id: String): com.kaivoflow.core.rpa.ui.RpaImage? = null
}

/**
 * Stop for long-running steps: the run calls [cancel] when the person presses Stop; a step that blocks (a script,
 * a shell command) registers what ends it with [onCancel]. Thread-safe: Stop arrives from another thread.
 */
class RunCancellation {
    @Volatile var isCancelled = false; private set
    private val hooks = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Runs [hook] on cancel (at once if already cancelled). Close the result when the step is done. */
    fun onCancel(hook: () -> Unit): AutoCloseable {
        hooks += hook
        if (isCancelled) runCatching(hook)
        return AutoCloseable { hooks -= hook }
    }

    fun cancel() {
        if (isCancelled) return
        isCancelled = true
        hooks.forEach { runCatching(it) }
    }
}

/** Builds an action from a spec and a body. */
fun action(spec: ActionSpec, body: ActionContext.() -> Unit): RpaAction = object : RpaAction {
    override val spec = spec
    override fun run(ctx: ActionContext) = ctx.body()
}

/**
 * What an action sees while it runs: its step's parameters (evaluated against the variables), and ways to change
 * variables and set its produced variables. Records which variables changed, for the Variables pane highlight.
 */
class ActionContext(
    val step: RpaStep,
    val spec: ActionSpec,
    private val vars: MutableMap<String, RpaValue>,
    val random: Random = Random.Default,
    val services: RunServices? = null,
) {
    val changed = LinkedHashSet<String>()
    /** Messages for the playground ("The condition is true…"); actions that only decide something use these. */
    val notes = ArrayList<String>()
    val scope = RpaExpressions.Scope { vars[it] }

    fun note(message: String) { notes += message }

    fun raw(key: String): String = step.params[key] ?: spec.param(key)?.default ?: ""
    fun isSet(key: String) = raw(key).isNotBlank()

    /** The parameter as a value (a lone %expr% keeps its type). */
    fun value(key: String): RpaValue {
        val r = raw(key)
        if (r.isEmpty()) return RpaValue.Text("")
        return RpaExpressions.evaluate(r, scope)
    }

    fun text(key: String): String = value(key).asText()

    fun number(key: String): Double {
        val v = value(key)
        return v.asNumberOrNull() ?: throw RpaError.invalidInput("${label(key)}: '${v.asText()}' is not a number.")
    }

    fun int(key: String): Int {
        val d = number(key)
        if (d != Math.rint(d)) throw RpaError.invalidInput("${label(key)}: ${d} is not a whole number.")
        return d.toInt()
    }

    fun bool(key: String): Boolean = raw(key).let { r ->
        if (r.isBlank()) false else (if (r.contains('%')) value(key).asBoolOrNull() else r.asBoolText()) ?: throw RpaError.invalidInput("${label(key)}: '$r' is not True or False.")
    }

    fun choice(key: String): String = raw(key)

    /** The variable a VariableRef parameter names (%Name%). */
    fun varName(key: String): String {
        val r = raw(key)
        return RpaExpressions.variableName(r) ?: throw RpaError.invalidInput("${label(key)}: write a variable like %MyList%.")
    }

    fun read(name: String): RpaValue = vars[name] ?: throw RpaError.variableNotFound(name)

    /** Every variable the step can see, by name (scripts receive them as `vars`). */
    fun variables(): Map<String, RpaValue> = vars

    fun write(name: String, v: RpaValue) { vars[name] = v; changed += name }

    /** The list a parameter holds (a single value becomes a one-item list where that is allowed). */
    fun list(key: String): List<RpaValue> = asList(value(key), key)

    fun listVar(key: String): Pair<String, List<RpaValue>> { val n = varName(key); return n to asList(read(n), key) }

    fun asList(v: RpaValue, key: String): List<RpaValue> =
        (v as? RpaValue.ListV)?.items ?: throw RpaError.incompatibleType("${label(key)}: expected a list but got ${v.typeName}.")

    fun table(key: String): RpaValue.Table =
        value(key) as? RpaValue.Table ?: throw RpaError.incompatibleType("${label(key)}: expected a data table but got ${value(key).typeName}.")

    fun tableVar(key: String): Pair<String, RpaValue.Table> {
        val n = varName(key)
        val t = read(n) as? RpaValue.Table ?: throw RpaError.incompatibleType("${label(key)}: %$n% is not a data table.")
        return n to t
    }

    /** Sets a produced variable (unless the person switched it off). */
    fun output(key: String, v: RpaValue) {
        if (key in step.outputsOff) return
        val name = step.outputs[key] ?: spec.outputs.firstOrNull { it.key == key }?.defaultName ?: return
        write(name, v)
    }

    fun <T> rules(key: String, serializer: kotlinx.serialization.KSerializer<List<T>>): List<T> {
        val r = raw(key)
        if (r.isBlank()) return emptyList()
        return runCatching { RULES_JSON.decodeFromString(serializer, r) }.getOrElse { throw RpaError.invalidInput("${label(key)} could not be read.") }
    }

    /** Evaluates a template (used for values inside rule editors). */
    fun eval(template: String): RpaValue = if (template.isEmpty()) RpaValue.Text("") else RpaExpressions.evaluate(template, scope)

    /** The phone, or an error explaining it isn't available here. */
    fun device(): DevicePort = services?.device ?: throw RpaError("DeviceUnavailableError", "This action needs the phone; run the flow to use it.")

    /**
     * Waits until [check] is true: returns at once when it is, otherwise asks the run to call again in [everyMs].
     * With [timeoutSec], fails with [timeoutError] once that much time has passed since the wait began.
     */
    fun pollUntil(timeoutSec: Double?, timeoutError: () -> RpaError, everyMs: Long = 500, check: () -> Boolean) {
        if (check()) return
        val device = device()
        val started = services?.waitStartedAt(device.now()) ?: device.now()
        if (timeoutSec != null && device.now() - started >= (timeoutSec * 1000).toLong()) throw timeoutError()
        throw PollAgain(everyMs)
    }

    private fun label(key: String) = spec.param(key)?.label ?: key
    private fun String.asBoolText(): Boolean? = when (trim().lowercase()) { "true" -> true; "false" -> false; else -> null }

    companion object {
        val RULES_JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

/** One filter rule (Filter data table / Filter list): `[And|Or] column operator value`. */
@Serializable
data class FilterRule(
    val logical: String = "And",
    val column: String = "",
    val operator: String = "Equal",
    val value: String = "",
)

/** One join rule: first table column, operator, second table column. */
@Serializable
data class JoinRule(val first: String = "", val operator: String = "Equal", val second: String = "")

/** The grid of "Create new data table". */
@Serializable
data class TableDefinition(val columns: List<String> = emptyList(), val rows: List<List<String>> = emptyList())

/** Filter operators, with their usual names. */
object FilterOperators {
    val all = listOf(
        "Equal" to "Equal to (=)", "NotEqual" to "Not equal to (<>)",
        "GreaterThan" to "Greater than (>)", "GreaterThanOrEqual" to "Greater than or equal to (>=)",
        "LessThan" to "Less than (<)", "LessThanOrEqual" to "Less than or equal to (<=)",
        "Contains" to "Contains", "NotContains" to "Does not contain",
        "StartsWith" to "Starts with", "NotStartsWith" to "Does not start with",
        "EndsWith" to "Ends with", "NotEndsWith" to "Does not end with",
        "IsEmpty" to "Is empty", "IsNotEmpty" to "Is not empty",
        "IsBlank" to "Is blank", "IsNotBlank" to "Is not blank",
    )
    val noValue = setOf("IsEmpty", "IsNotEmpty", "IsBlank", "IsNotBlank")
    fun label(op: String) = all.firstOrNull { it.first == op }?.second ?: op

    /** Does [cell] satisfy `operator value`? Numbers compare as numbers when both sides are numbers. */
    fun test(cell: RpaValue, operator: String, value: RpaValue, matchCase: Boolean): Boolean {
        val a = cell.asText(); val b = value.asText()
        val na = cell.asNumberOrNull(); val nb = value.asNumberOrNull()
        val numeric = na != null && nb != null && (cell is RpaValue.Num || value is RpaValue.Num || (a.isNotBlank() && b.isNotBlank()))
        val ic = !matchCase
        fun cmp(): Int = if (numeric) na!!.compareTo(nb!!) else a.compareTo(b, ignoreCase = ic)
        return when (operator) {
            "Equal" -> if (numeric) na == nb else a.equals(b, ic)
            "NotEqual" -> if (numeric) na != nb else !a.equals(b, ic)
            "GreaterThan" -> cmp() > 0
            "GreaterThanOrEqual" -> cmp() >= 0
            "LessThan" -> cmp() < 0
            "LessThanOrEqual" -> cmp() <= 0
            "Contains" -> a.contains(b, ic)
            "NotContains" -> !a.contains(b, ic)
            "StartsWith" -> a.startsWith(b, ic)
            "NotStartsWith" -> !a.startsWith(b, ic)
            "EndsWith" -> a.endsWith(b, ic)
            "NotEndsWith" -> !a.endsWith(b, ic)
            "IsEmpty" -> cell is RpaValue.Blank || a.isEmpty()
            "IsNotEmpty" -> !(cell is RpaValue.Blank || a.isEmpty())
            "IsBlank" -> cell is RpaValue.Blank
            "IsNotBlank" -> cell !is RpaValue.Blank
            else -> throw RpaError.invalidInput("Unknown filter operator '$operator'.")
        }
    }

    /** Rules joined by And/Or; And binds tighter than Or (as in row filter). */
    fun matches(rules: List<FilterRule>, check: (FilterRule) -> Boolean): Boolean {
        if (rules.isEmpty()) return true
        val groups = ArrayList<MutableList<FilterRule>>()
        rules.forEachIndexed { i, r -> if (i == 0 || r.logical.equals("Or", true)) groups += mutableListOf(r) else groups.last() += r }
        return groups.any { g -> g.all(check) }
    }
}

/** True when [v] counts as a list item value (lists of lists are flattened by "Add item to list"). */
internal fun RpaValue.itemsForAdd(): List<RpaValue> = asItemsOrNull()?.takeIf { this is RpaValue.ListV } ?: listOf(this)

internal val ParamType.isRuleEditor get() = this == ParamType.FilterRules || this == ParamType.JoinRules || this == ParamType.TableEditor
