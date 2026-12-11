package com.kaivoflow.core.rpa.excel

import java.io.File
import java.util.TreeMap

/** An error a cell shows, like #DIV/0! or #N/A. */
data class CellError(val code: String) { override fun toString() = code }

/**
 * One cell. [value] is null (empty), String, Double, Boolean or [CellError]; for a formula cell it is the last
 * result. [formula] has no leading "=". [style] indexes the workbook's cell formats. [rich] keeps the stored
 * formatted text of a cell as read from the file, until its text changes.
 */
class Cell(
    var value: Any? = null,
    var formula: String? = null,
    var style: Int = 0,
    var rich: String? = null,
    var formulaAttrs: String? = null,
) {
    fun copy() = Cell(value, formula, style, rich, formulaAttrs)
    val isEmpty get() = (value == null || value == "") && formula == null

    fun set(v: Any?) { value = v; formula = null; rich = null; formulaAttrs = null }
}

class RowInfo(var height: Double? = null, var hidden: Boolean = false, var style: Int? = null) {
    fun copy() = RowInfo(height, hidden, style)
    val isDefault get() = height == null && !hidden && style == null
}

/** One `<col>` entry: columns [min]..[max], an optional custom width, and its other attributes (style, hidden…). */
class ColSpec(var min: Int, var max: Int, var width: Double?, val attrs: MutableMap<String, String> = linkedMapOf()) {
    fun copy() = ColSpec(min, max, width, LinkedHashMap(attrs))
}

/** A filter on one column of an auto filter: listed values, or one or two conditions. */
class ColumnFilter(val values: List<String>? = null, val conditions: List<Pair<String, String>> = emptyList(), val and: Boolean = true)

/** The filter buttons of a sheet (or a table) and what each column is filtered by (column index from 0). */
class AutoFilter(var area: Area, val columns: MutableMap<Int, ColumnFilter> = sortedMapOf()) {
    /** The filter as stored in the file, kept until this changes it (so kinds of filter this doesn't edit survive). */
    var raw: String? = null
}

class Sheet(var name: String) {
    val rows = TreeMap<Int, TreeMap<Int, Cell>>()
    val rowInfo = TreeMap<Int, RowInfo>()
    val cols = mutableListOf<ColSpec>()
    val merges = mutableListOf<Area>()
    var autoFilter: AutoFilter? = null

    /** The sheet's file text around the cells: kept as it was, so formatting and settings survive a save. */
    var head = ""
    var tail = ""
    /** The namespace prefix the file uses for sheet elements ("" almost always). */
    var prefix = ""
    var part = ""
    var relId = ""
    var sheetId = 0
    var sheetAttrs = ""
    /** A chart sheet: kept as it is, holds no cells. */
    var chart = false

    var activeRow = 1
    var activeCol = 1
    var selection = Area.cell(1, 1)

    fun cell(r: Int, c: Int): Cell? = rows[r]?.get(c)
    fun cellOrNew(r: Int, c: Int): Cell = rows.getOrPut(r) { TreeMap() }.getOrPut(c) { Cell() }

    fun remove(r: Int, c: Int) {
        val row = rows[r] ?: return
        row.remove(c)
        if (row.isEmpty()) rows.remove(r)
    }

    /** Clears a cell's content, keeping its look. */
    fun clear(r: Int, c: Int) {
        val cell = cell(r, c) ?: return
        if (cell.style == 0) remove(r, c) else cell.set(null)
    }

    /** The smallest rectangle around every cell holding something; null for an empty sheet. */
    fun usedArea(): Area? {
        var r1 = Int.MAX_VALUE; var c1 = Int.MAX_VALUE; var r2 = 0; var c2 = 0
        for ((r, row) in rows) for ((c, cell) in row) {
            if (cell.isEmpty) continue
            if (r < r1) r1 = r; if (r > r2) r2 = r
            if (c < c1) c1 = c; if (c > c2) c2 = c
        }
        return if (r2 == 0) null else Area(r1, c1, r2, c2)
    }

    /** Column width set for [col], or null for the default. */
    fun width(col: Int): Double? = cols.firstOrNull { col in it.min..it.max }?.width

    /** Sets columns [c1]..[c2] to [width] (null = back to the default width), keeping other column settings. */
    fun setWidth(c1: Int, c2: Int, width: Double?) {
        val out = ArrayList<ColSpec>()
        for (s in cols) {
            if (s.max < c1 || s.min > c2) { out += s; continue }
            if (s.min < c1) out += s.copy().also { it.max = c1 - 1 }
            if (s.max > c2) out += s.copy().also { it.min = c2 + 1 }
        }
        // The columns in range keep their other attributes from the first spec that covered them.
        for (c in c1..c2) {
            val old = cols.firstOrNull { c in it.min..it.max }
            val attrs = old?.attrs?.let { LinkedHashMap(it) } ?: linkedMapOf()
            if (width == null && attrs.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && last.max == c - 1 && last.width == width && last.attrs == attrs && last.min >= c1) last.max = c
            else out += ColSpec(c, c, width, attrs)
        }
        cols.clear(); cols += out.sortedBy { it.min }
    }

    fun copyInto(target: Sheet) {
        for ((r, row) in rows) for ((c, cell) in row) target.rows.getOrPut(r) { TreeMap() }[c] = cell.copy()
        rowInfo.forEach { (r, i) -> target.rowInfo[r] = i.copy() }
        cols.forEach { target.cols += it.copy() }
        target.merges += merges
        target.autoFilter = autoFilter?.let { a -> AutoFilter(a.area, a.columns.toSortedMap()) }
        target.activeRow = activeRow; target.activeCol = activeCol; target.selection = selection
    }
}

class DefinedName(var name: String, var text: String, var localSheet: Int?, val attrs: String = "")

/** A table (a formatted range with a name and header row) as stored in its own part. */
class TableDef(var name: String, var sheet: Sheet, var area: Area, val part: String, var xml: String, val headerRows: Int, val totalsRows: Int) {
    var filter: AutoFilter? = null
    /** The data rows (no header, no totals). */
    val dataArea get() = Area(area.r1 + headerRows, area.c1, (area.r2 - totalsRows).coerceAtLeast(area.r1 + headerRows), area.c2)
}

/**
 * A whole workbook in memory: sheets with their cells, named cells, tables and formats, plus every other part of
 * the original file (pictures, charts, macros…) so saving keeps them. Not thread-safe; one run uses it at a time.
 */
class Workbook {
    var file: File? = null
    var readOnly = false
    val sheets = mutableListOf<Sheet>()
    var active = 0
    val names = mutableListOf<DefinedName>()
    val tables = mutableListOf<TableDef>()
    var styles = Styles(Styles.BLANK)
    /** Every file inside the original workbook, by its path. */
    val parts = LinkedHashMap<String, ByteArray>()
    var workbookPart = "xl/workbook.xml"
    /** Grows on every change; formula results are worked out again after one. */
    var version = 0
        private set
    internal val engine = FormulaEngine(this)

    fun changed() { version++ }

    val activeSheet: Sheet get() = sheets[active.coerceIn(0, sheets.lastIndex)]

    fun sheet(name: String): Sheet? = sheets.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
    fun indexOf(sheet: Sheet) = sheets.indexOf(sheet)

    /** What a cell shows: its value, or its formula's result. */
    fun valueOf(sheet: Sheet, r: Int, c: Int): Any? = engine.valueOf(sheet, r, c)

    /** A named cell or range ("Totals"), as its sheet and area. */
    fun named(name: String, from: Sheet? = null): Pair<Sheet, Area>? {
        val n = name.trim()
        val fromIdx = from?.let { indexOf(it) }
        val def = names.firstOrNull { it.name.equals(n, true) && it.localSheet != null && it.localSheet == fromIdx }
            ?: names.firstOrNull { it.name.equals(n, true) && it.localSheet == null }
            ?: names.firstOrNull { it.name.equals(n, true) }
        if (def != null) return refTarget(def.text, def.localSheet?.let { sheets.getOrNull(it) } ?: from ?: activeSheet)
        tables.firstOrNull { it.name.equals(n, true) }?.let { return it.sheet to it.area }
        return null
    }

    /** "Sheet1!$A$1:$B$2" or "'My sheet'!A1" (or a bare area on [default]) as a sheet and area. */
    fun refTarget(text: String, default: Sheet): Pair<Sheet, Area>? {
        val t = text.trim().removePrefix("=")
        val bang = t.lastIndexOf('!')
        val sheet = if (bang > 0) sheet(t.substring(0, bang).trim().removeSurrounding("'").replace("''", "'")) ?: return null else default
        val area = Area.parse(if (bang > 0) t.substring(bang + 1) else t) ?: return null
        return sheet to area
    }

    // region Rows and columns

    /** Inserts [n] empty rows above row [at] of [sheet]; everything below moves down and formulas follow. */
    fun insertRows(sheet: Sheet, at: Int, n: Int = 1) = shift(sheet, rows = true, at = at, n = n)
    fun deleteRows(sheet: Sheet, at: Int, n: Int = 1) = shift(sheet, rows = true, at = at, n = -n)
    fun insertCols(sheet: Sheet, at: Int, n: Int = 1) = shift(sheet, rows = false, at = at, n = n)
    fun deleteCols(sheet: Sheet, at: Int, n: Int = 1) = shift(sheet, rows = false, at = at, n = -n)

    private fun shift(sheet: Sheet, rows: Boolean, at: Int, n: Int) {
        val delEnd = if (n < 0) at - n - 1 else -1
        fun move(i: Int): Int? = when {
            i < at -> i
            n < 0 && i <= delEnd -> null
            else -> i + n
        }
        // Cells
        val old = TreeMap(sheet.rows); sheet.rows.clear()
        for ((r, row) in old) for ((c, cell) in row) {
            val nr = if (rows) move(r) ?: continue else r
            val nc = if (!rows) move(c) ?: continue else c
            sheet.rows.getOrPut(nr) { TreeMap() }[nc] = cell
        }
        if (rows) {
            val info = TreeMap(sheet.rowInfo); sheet.rowInfo.clear()
            info.forEach { (r, i) -> move(r)?.let { sheet.rowInfo[it] = i } }
        } else {
            val specs = sheet.cols.toList(); sheet.cols.clear()
            for (s in specs) {
                val lo = (s.min..s.max).mapNotNull { move(it) }
                if (lo.isNotEmpty()) sheet.cols += s.copy().also { it.min = lo.first(); it.max = lo.last() }
            }
        }
        fun moveArea(a: Area): Area? {
            val lo = if (rows) a.r1 else a.c1
            val hi = if (rows) a.r2 else a.c2
            val nlo = move(lo) ?: if (n < 0) at else return null
            val nhi = move(hi) ?: if (n < 0) at - 1 else return null
            if (nhi < nlo) return null
            return if (rows) Area(nlo, a.c1, nhi, a.c2) else Area(a.r1, nlo, a.r2, nhi)
        }
        sheet.merges.replaceAll { moveArea(it) ?: Area(0, 0, 0, 0) }
        sheet.merges.removeAll { it.r1 == 0 || (it.rows == 1 && it.cols == 1) }
        sheet.autoFilter?.let { f -> moveArea(f.area)?.let { f.area = it } ?: run { sheet.autoFilter = null } }
        tables.filter { it.sheet === sheet }.forEach { t -> moveArea(t.area)?.let { t.area = it } }
        // Formulas and names that point into this sheet
        val op = RefShift(sheet.name, rows, at, n)
        for (s in sheets) for (row in s.rows.values) for (cell in row.values) {
            cell.formula?.let { cell.formula = Formula.adjust(it, s.name, op) }
        }
        for (d in names) d.text = Formula.adjust(d.text, d.localSheet?.let { sheets.getOrNull(it)?.name } ?: "", op, namesOnlyQualified = true)
        changed()
    }

    // endregion

    /** Adds [sheet] at [index], keeping sheet-scoped names pointing at their sheets. */
    fun addSheet(sheet: Sheet, index: Int = sheets.size) {
        sheets.add(index, sheet)
        names.forEach { d -> d.localSheet?.let { if (it >= index) d.localSheet = it + 1 } }
        if (active >= index && sheets.size > 1) active++
        changed()
    }

    fun removeSheet(sheet: Sheet) {
        val i = indexOf(sheet)
        if (i < 0) return
        sheets.removeAt(i)
        val quoted = Formula.sheetPrefix(sheet.name)
        names.removeAll { it.localSheet == i || it.text.contains(quoted, ignoreCase = true) || it.text.startsWith(sheet.name + "!", ignoreCase = true) }
        names.forEach { d -> d.localSheet?.let { if (it > i) d.localSheet = it - 1 } }
        tables.removeAll { it.sheet === sheet }
        if (active >= sheets.size) active = sheets.lastIndex
        else if (active > i) active--
        changed()
    }

    fun renameSheet(sheet: Sheet, newName: String) {
        val old = sheet.name
        sheet.name = newName
        for (s in sheets) for (row in s.rows.values) for (cell in row.values) cell.formula?.let { cell.formula = Formula.renameSheet(it, old, newName) }
        names.forEach { it.text = Formula.renameSheet(it.text, old, newName) }
        changed()
    }

    companion object {
        /** Sheet names Excel accepts: 1–31 characters, none of : \ / ? * [ ], not starting or ending with '. */
        fun checkSheetName(name: String): String? = when {
            name.isBlank() -> "type a name"
            name.length > 31 -> "a worksheet name can be at most 31 characters"
            name.any { it in ":\\/?*[]" } -> "a worksheet name can't contain : \\ / ? * [ ]"
            name.startsWith("'") || name.endsWith("'") -> "a worksheet name can't start or end with '"
            name.equals("History", true) -> "'History' is reserved"
            else -> null
        }
    }
}

/** How a row/column insert or delete moves references: in sheet [sheet], rows or columns from [at] move by [n]. */
data class RefShift(val sheet: String, val rows: Boolean, val at: Int, val n: Int)
