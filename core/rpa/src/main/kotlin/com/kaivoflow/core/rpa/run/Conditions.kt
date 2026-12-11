package com.kaivoflow.core.rpa.run

import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asNumberOrNull
import com.kaivoflow.core.rpa.model.asText

/**
 * The comparison operators of If, Else if, Case and Loop condition, with their exact labels
 * . [value] is what a step stores.
 */
enum class ConditionOperator(val value: String, val label: String, val symbol: String, val needsRight: Boolean = true, val textOnly: Boolean = false) {
    Equal("Equal", "Equal to (=)", "="),
    NotEqual("NotEqual", "Not equal to (<>)", "<>"),
    GreaterThan("GreaterThan", "Greater than (>)", ">"),
    GreaterThanOrEqual("GreaterThanOrEqual", "Greater than or equal to (>=)", ">="),
    LessThan("LessThan", "Less than (<)", "<"),
    LessThanOrEqual("LessThanOrEqual", "Less than or equal to (<=)", "<="),
    Contains("Contains", "Contains", "contains", textOnly = true),
    NotContains("NotContains", "Does not contain", "does not contain", textOnly = true),
    IsEmpty("IsEmpty", "Is empty", "is empty", needsRight = false),
    IsNotEmpty("IsNotEmpty", "Is not empty", "is not empty", needsRight = false),
    StartsWith("StartsWith", "Starts with", "starts with", textOnly = true),
    NotStartsWith("NotStartsWith", "Does not start with", "does not start with", textOnly = true),
    EndsWith("EndsWith", "Ends with", "ends with", textOnly = true),
    NotEndsWith("NotEndsWith", "Does not end with", "does not end with", textOnly = true),
    IsBlank("IsBlank", "Is blank", "is blank", needsRight = false),
    IsNotBlank("IsNotBlank", "Is not blank", "is not blank", needsRight = false);

    companion object {
        /** If, Else if and Case offer all sixteen, in order. */
        val conditional: List<ConditionOperator> = entries.toList()
        /** Loop condition offers only the six relational operators. */
        val relational: List<ConditionOperator> = listOf(Equal, NotEqual, GreaterThan, GreaterThanOrEqual, LessThan, LessThanOrEqual)

        fun of(value: String): ConditionOperator = entries.firstOrNull { it.value == value } ?: throw RpaError.invalidInput("Unknown operator '$value'.")
        fun options(list: List<ConditionOperator>) = list.map { Option(it.value, it.label) }
        /** Operators that show "Ignore case" switch. */
        val ignoreCaseOperators: Set<String> = entries.filter { it.textOnly }.map { it.value }.toSet()
        val withRightOperand: Set<String> = entries.filter { it.needsRight }.map { it.value }.toSet()
    }
}

/**
 * Evaluates conditions the way the reference engine does:
 * - an operand typed without %…% is a literal: a number becomes a Numeric value, True/False a Boolean value,
 *   anything else Text value;
 * - numbers compare numerically, also against text that reads as a number;
 * - two texts compare as text (so '10' < '9' — convert to a number first to compare numerically);
 * - = and <> on unrelated kinds are simply not equal; <, >, <=, >= on them raise the
 *   "Can't compare a Numeric value with a Text value using '>'." error.
 * Pure and unit-tested.
 */
object Conditions {

    private val NUMBER_LITERAL = Regex("-?[0-9]+(\\.[0-9]+)?")

    /** The value of an operand field: a literal (typed) or a %expression% (evaluated). */
    fun operand(raw: String, scope: RpaExpressions.Scope): RpaValue {
        if (raw.contains('%')) return RpaExpressions.evaluate(raw, scope)
        val t = raw.trim()
        return when {
            t.isEmpty() -> RpaValue.Text(raw)
            NUMBER_LITERAL.matches(t) -> RpaValue.Num(t.toDouble())
            t.equals("true", true) -> RpaValue.Bool(true)
            t.equals("false", true) -> RpaValue.Bool(false)
            else -> RpaValue.Text(raw)
        }
    }

    fun test(left: RpaValue, op: ConditionOperator, right: RpaValue, ignoreCase: Boolean = false): Boolean = when (op) {
        ConditionOperator.Equal -> equal(left, right)
        ConditionOperator.NotEqual -> !equal(left, right)
        ConditionOperator.GreaterThan -> order(left, right, op) > 0
        ConditionOperator.GreaterThanOrEqual -> order(left, right, op) >= 0
        ConditionOperator.LessThan -> order(left, right, op) < 0
        ConditionOperator.LessThanOrEqual -> order(left, right, op) <= 0
        ConditionOperator.Contains -> contains(left, right, ignoreCase)
        ConditionOperator.NotContains -> !contains(left, right, ignoreCase)
        ConditionOperator.StartsWith -> left.asText().startsWith(right.asText(), ignoreCase)
        ConditionOperator.NotStartsWith -> !left.asText().startsWith(right.asText(), ignoreCase)
        ConditionOperator.EndsWith -> left.asText().endsWith(right.asText(), ignoreCase)
        ConditionOperator.NotEndsWith -> !left.asText().endsWith(right.asText(), ignoreCase)
        ConditionOperator.IsEmpty -> isEmpty(left)
        ConditionOperator.IsNotEmpty -> !isEmpty(left)
        ConditionOperator.IsBlank -> isBlank(left)
        ConditionOperator.IsNotBlank -> !isBlank(left)
    }

    /** Numbers by value (text that reads as a number counts), text exactly, booleans by value, the rest structurally. */
    fun equal(a: RpaValue, b: RpaValue): Boolean {
        if (a is RpaValue.Num || b is RpaValue.Num) {
            val na = a.asNumberOrNull(); val nb = b.asNumberOrNull()
            return na != null && nb != null && na == nb
        }
        if (a is RpaValue.Bool || b is RpaValue.Bool) return a.asText().equals(b.asText(), ignoreCase = true)
        if (a is RpaValue.Blank || b is RpaValue.Blank) return a.asText().isEmpty() && b.asText().isEmpty()
        if (a is RpaValue.Text && b is RpaValue.Text) return a.value == b.value
        return a == b
    }

    private fun order(a: RpaValue, b: RpaValue, op: ConditionOperator): Int {
        if (a is RpaValue.Num || b is RpaValue.Num) {
            val na = a.asNumberOrNull(); val nb = b.asNumberOrNull()
            if (na != null && nb != null) return na.compareTo(nb)
        } else if (a is RpaValue.Text && b is RpaValue.Text) {
            val c = a.value.compareTo(b.value, ignoreCase = true)
            return if (c != 0) c else a.value.compareTo(b.value)
        }
        throw RpaError("InvalidOperatorError", "Can't compare a ${a.typeName} with a ${b.typeName} using '${op.symbol}'.")
    }

    /** Text contains text; a list contains an item equal to the value. */
    private fun contains(a: RpaValue, b: RpaValue, ignoreCase: Boolean): Boolean = when (a) {
        is RpaValue.ListV -> a.items.any { item -> if (ignoreCase && item is RpaValue.Text) item.value.equals(b.asText(), true) else equal(item, b) }
        else -> a.asText().contains(b.asText(), ignoreCase)
    }

    /** Empty text, an empty list, a table with no rows, an object with no properties, or no value. */
    fun isEmpty(v: RpaValue): Boolean = when (v) {
        RpaValue.Blank -> true
        is RpaValue.Text -> v.value.isEmpty()
        is RpaValue.ListV -> v.items.isEmpty()
        is RpaValue.Table -> v.rows.isEmpty()
        is RpaValue.Obj -> v.fields.isEmpty()
        is RpaValue.Row -> v.cells.isEmpty()
        is RpaValue.Num, is RpaValue.Bool -> false
    }

    /** No value, or text that is empty or only whitespace. */
    fun isBlank(v: RpaValue): Boolean = v is RpaValue.Blank || (v is RpaValue.Text && v.value.isBlank())
}
