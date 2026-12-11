package com.kaivoflow.core.rpa.excel

import kotlin.math.max
import kotlin.math.min

/** A1-style addresses: column letters to numbers and back, "B3" to (row 3, column 2) and back. */
object CellRefs {
    const val MAX_ROWS = 1_048_576
    const val MAX_COLS = 16_384

    /** "A" -> 1, "AB" -> 28; null when it isn't a column. */
    fun colNumber(letters: String): Int? {
        val l = letters.trim().uppercase()
        if (l.isEmpty() || l.length > 3 || l.any { it !in 'A'..'Z' }) return null
        var n = 0
        for (c in l) n = n * 26 + (c - 'A' + 1)
        return n.takeIf { it in 1..MAX_COLS }
    }

    /** 1 -> "A", 28 -> "AB". */
    fun colName(n: Int): String {
        require(n >= 1) { "column $n" }
        var x = n
        val sb = StringBuilder()
        while (x > 0) { val r = (x - 1) % 26; sb.append('A' + r); x = (x - 1) / 26 }
        return sb.reverse().toString()
    }

    private val CELL = Regex("""\$?([A-Za-z]{1,3})\$?([0-9]{1,7})""")

    /** "B3" or "$B$3" -> (3, 2); null when it isn't one cell. */
    fun parse(ref: String): Pair<Int, Int>? {
        val m = CELL.matchEntire(ref.trim()) ?: return null
        val c = colNumber(m.groupValues[1]) ?: return null
        val r = m.groupValues[2].toInt()
        return if (r in 1..MAX_ROWS) r to c else null
    }

    fun name(row: Int, col: Int) = colName(col) + row
}

/** A rectangle of cells, inclusive, 1-based. */
data class Area(val r1: Int, val c1: Int, val r2: Int, val c2: Int) {
    val rows get() = r2 - r1 + 1
    val cols get() = c2 - c1 + 1
    fun contains(r: Int, c: Int) = r in r1..r2 && c in c1..c2
    fun ref(): String = if (r1 == r2 && c1 == c2) CellRefs.name(r1, c1) else "${CellRefs.name(r1, c1)}:${CellRefs.name(r2, c2)}"
    fun absRef(): String = if (r1 == r2 && c1 == c2) "\$${CellRefs.colName(c1)}\$$r1" else "\$${CellRefs.colName(c1)}\$$r1:\$${CellRefs.colName(c2)}\$$r2"

    companion object {
        fun of(ra: Int, ca: Int, rb: Int, cb: Int) = Area(min(ra, rb), min(ca, cb), max(ra, rb), max(ca, cb))
        fun cell(r: Int, c: Int) = Area(r, c, r, c)

        /** "A1:B5", "B3", "$A$1:$B$5", whole columns "A:C" or whole rows "2:4"; null when it isn't one. */
        fun parse(text: String): Area? {
            val parts = text.trim().replace("$", "").split(':')
            if (parts.size == 1) { val (r, c) = CellRefs.parse(parts[0]) ?: return null; return cell(r, c) }
            if (parts.size != 2) return null
            val a = CellRefs.parse(parts[0]); val b = CellRefs.parse(parts[1])
            if (a != null && b != null) return of(a.first, a.second, b.first, b.second)
            val ca = CellRefs.colNumber(parts[0]); val cb = CellRefs.colNumber(parts[1])
            if (ca != null && cb != null) return of(1, ca, CellRefs.MAX_ROWS, cb)
            val ra = parts[0].toIntOrNull(); val rb = parts[1].toIntOrNull()
            if (ra != null && rb != null && ra in 1..CellRefs.MAX_ROWS && rb in 1..CellRefs.MAX_ROWS) return of(ra, 1, rb, CellRefs.MAX_COLS)
            return null
        }
    }
}
