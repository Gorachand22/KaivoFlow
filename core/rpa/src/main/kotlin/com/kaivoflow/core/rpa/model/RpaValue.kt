package com.kaivoflow.core.rpa.model

import java.math.BigDecimal

/**
 * A value an RPA flow works with: text, number, boolean, list,
 * data table, data row and custom object (plus blank). Values are immutable; actions that "change" a list or a
 * table write a new value back into the variable.
 */
sealed interface RpaValue {
    /** The type name shown in the Variables pane and in errors ("Text value", "List of Numeric values"…). */
    val typeName: String

    data object Blank : RpaValue { override val typeName = "Blank" }

    data class Text(val value: String) : RpaValue { override val typeName = "Text value" }

    data class Num(val value: Double) : RpaValue { override val typeName = "Numeric value" }

    data class Bool(val value: Boolean) : RpaValue { override val typeName = "Boolean value" }

    data class ListV(val items: List<RpaValue>) : RpaValue {
        override val typeName: String get() {
            val kinds = items.map { it.typeName }.distinct()
            return when {
                items.isEmpty() -> "List"
                kinds.size == 1 -> "List of ${kinds[0].removeSuffix(" value")} values"
                else -> "List of General values"
            }
        }
    }

    /** A data table: named columns and rows of cells. */
    data class Table(val columns: List<String>, val rows: List<List<RpaValue>>) : RpaValue {
        override val typeName = "Datatable"
        fun columnIndex(nameOrIndex: String): Int? {
            nameOrIndex.trim().toIntOrNull()?.let { i -> return i.takeIf { it in columns.indices } }
            return columns.indexOfFirst { it == nameOrIndex }.takeIf { it >= 0 }
                ?: columns.indexOfFirst { it.equals(nameOrIndex, ignoreCase = true) }.takeIf { it >= 0 }
        }
        fun row(i: Int) = Row(columns, rows[i])
    }

    /** One row of a data table (what `%Table[0]%` or a For each over a table gives). */
    data class Row(val columns: List<String>, val cells: List<RpaValue>) : RpaValue {
        override val typeName = "Datarow"
        operator fun get(name: String): RpaValue? = columns.indexOf(name).takeIf { it >= 0 }?.let { cells.getOrNull(it) }
    }

    /**
     * A custom object (from JSON): ordered named properties. [kind] names special objects shown with their own
     * type, such as "Error" from Get last error.
     */
    data class Obj(val fields: Map<String, RpaValue>, val kind: String = "Custom object") : RpaValue { override val typeName get() = kind }

    companion object {
        fun of(n: Number) = Num(n.toDouble())
        fun text(s: String) = Text(s)
        fun list(vararg v: RpaValue) = ListV(v.toList())
    }
}

/** Text form of a value, as the designer shows it when a value is put inside text. */
fun RpaValue.asText(): String = when (this) {
    RpaValue.Blank -> ""
    is RpaValue.Text -> value
    is RpaValue.Num -> formatNumber(value)
    is RpaValue.Bool -> if (value) "True" else "False"
    is RpaValue.ListV -> items.joinToString("\n") { it.asText() }
    is RpaValue.Row -> cells.joinToString(", ") { it.asText() }
    is RpaValue.Table -> rows.joinToString("\n") { r -> r.joinToString(", ") { it.asText() } }
    // A file or folder reads as its path, so "%File%" works wherever a path is typed.
    is RpaValue.Obj -> if (kind == FILE_KIND || kind == FOLDER_KIND) fields["FullName"]?.asText().orEmpty() else com.kaivoflow.core.rpa.data.JsonCodec.toJson(this, pretty = false)
}

/** Kinds of the objects File and Folder actions produce. */
const val FILE_KIND = "File"
const val FOLDER_KIND = "Folder"

/** Whole numbers without ".0"; others without float noise (0.1 + 0.2 shows 0.3). */
fun formatNumber(d: Double): String {
    if (d.isNaN() || d.isInfinite()) return d.toString()
    if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) return d.toLong().toString()
    return BigDecimal(d).round(java.math.MathContext(15)).stripTrailingZeros().toPlainString()
}

/** A number from a value: numbers as they are, text when it reads as a number. Null when it is not one. */
fun RpaValue.asNumberOrNull(): Double? = when (this) {
    is RpaValue.Num -> value
    is RpaValue.Text -> value.trim().replace(",", "").toDoubleOrNull()?.takeIf { value.isNotBlank() }
    is RpaValue.Bool -> null
    else -> null
}

/** True/False from a value (text "true"/"false" too). */
fun RpaValue.asBoolOrNull(): Boolean? = when (this) {
    is RpaValue.Bool -> value
    is RpaValue.Text -> when (value.trim().lowercase()) { "true" -> true; "false" -> false; else -> null }
    else -> null
}

/** The items of a list-like value (a table gives its rows). */
fun RpaValue.asItemsOrNull(): List<RpaValue>? = when (this) {
    is RpaValue.ListV -> items
    is RpaValue.Table -> rows.indices.map { row(it) }
    else -> null
}

/** Equality used for list items and cells: same kind and value; text optionally ignoring case. */
fun RpaValue.sameAs(other: RpaValue, ignoreCase: Boolean = false): Boolean = when {
    this is RpaValue.Text && other is RpaValue.Text -> value.equals(other.value, ignoreCase)
    this is RpaValue.Num && other is RpaValue.Num -> value == other.value
    else -> this == other
}

/** Ordering for sorting: numbers numerically, text alphabetically (case-insensitive, then exact). */
object RpaOrdering : Comparator<RpaValue> {
    override fun compare(a: RpaValue, b: RpaValue): Int {
        val na = (a as? RpaValue.Num)?.value
        val nb = (b as? RpaValue.Num)?.value
        if (na != null && nb != null) return na.compareTo(nb)
        if (a is RpaValue.Blank && b !is RpaValue.Blank) return -1
        if (b is RpaValue.Blank && a !is RpaValue.Blank) return 1
        if (a is RpaValue.Bool && b is RpaValue.Bool) return a.value.compareTo(b.value)
        val ta = a.asText(); val tb = b.asText()
        val c = ta.compareTo(tb, ignoreCase = true)
        return if (c != 0) c else ta.compareTo(tb)
    }
}
