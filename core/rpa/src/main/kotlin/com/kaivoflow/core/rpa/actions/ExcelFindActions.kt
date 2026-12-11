package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.excel.Area
import com.kaivoflow.core.rpa.excel.AutoFilter
import com.kaivoflow.core.rpa.excel.CellError
import com.kaivoflow.core.rpa.excel.CellRefs
import com.kaivoflow.core.rpa.excel.ColumnFilter
import com.kaivoflow.core.rpa.excel.Formula
import com.kaivoflow.core.rpa.excel.RowInfo
import com.kaivoflow.core.rpa.excel.Sheet
import com.kaivoflow.core.rpa.excel.TableDef
import com.kaivoflow.core.rpa.excel.Workbook
import com.kaivoflow.core.rpa.excel.XlsxFile
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asNumberOrNull
import com.kaivoflow.core.rpa.model.asText

/** Excel: find and replace, sort, filter and look values up. */
object ExcelFindActions : ExcelKit() {
    // region Find, sort and filter

    val findReplace = action(ActionSpec(
        id = "Excel.FindReplace", name = "Find and replace", group = GROUP, subgroup = FIND, icon = "search",
        description = "Finds cells containing some text on the active worksheet, and replaces it if you like: the first match or all of them.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Do", ParamType.Choice, "Only find, or find and replace", default = "Find", options = listOf(Option("Find", "Find"), Option("Replace", "Find and replace"))),
            ParamSpec("TextToFind", "Text to find", ParamType.Text, "What to look for"),
            ParamSpec("ReplaceWith", "Replace with", ParamType.Text, "The new text (can be empty)", optional = true, visibleWhen = mapOf("Mode" to setOf("Replace"))),
            ParamSpec("AllMatches", "All matches", ParamType.Bool, "On: every matching cell. Off: only the first.", default = "False"),
            ParamSpec("MatchCase", "Match case", ParamType.Bool, "On: capital and small letters must match", default = "False"),
            ParamSpec("EntireCell", "Match the entire cell", ParamType.Bool, "On: the cell must hold exactly this text", default = "False"),
            ParamSpec("SearchBy", "Search", ParamType.Choice, "The order to look in", default = "Rows", options = listOf(Option("Rows", "Row by row"), Option("Columns", "Column by column"))),
        ),
        outputs = listOf(
            OutputSpec("Column", "FoundColumnIndex", "Numeric value", "The first match's column (0 when nothing matched)", visibleWhen = mapOf("AllMatches" to setOf("False"))),
            OutputSpec("Row", "FoundRowIndex", "Numeric value", "The first match's row (0 when nothing matched)", visibleWhen = mapOf("AllMatches" to setOf("False"))),
            OutputSpec("Cells", "Cells", "Data table", "Every matching cell: its ColumnIndex and RowIndex", visibleWhen = mapOf("AllMatches" to setOf("True"))),
        ),
        errors = listOf(NOT_OPEN, WRITE_FAILED),
        summary = { s -> (if (s["Mode"] == "Replace") "Replace ${s.p("TextToFind")} with ${s.p("ReplaceWith")}" else "Find ${s.p("TextToFind")}") + (if (s.bool("AllMatches")) " everywhere" else " (first match)") + " in ${s.p("Instance")}" },
    )) {
        val wb = book(this); val s = sheet(wb)
        val find = text("TextToFind")
        if (find.isEmpty()) throw RpaError.invalidInput("Text to find: type what to look for.")
        val replace = raw("Mode") == "Replace"
        if (replace) checkWritable(wb)
        val with = text("ReplaceWith")
        val all = bool("AllMatches"); val ic = !bool("MatchCase"); val whole = bool("EntireCell")
        val used = s.usedArea()
        val order = if (used == null) emptySequence() else if (raw("SearchBy") == "Columns")
            (used.c1..used.c2).asSequence().flatMap { c -> (used.r1..used.r2).asSequence().map { it to c } }
            else (used.r1..used.r2).asSequence().flatMap { r -> (used.c1..used.c2).asSequence().map { r to it } }
        val hits = ArrayList<Pair<Int, Int>>()
        for ((r, c) in order) {
            if (s.cell(r, c) == null) continue
            val t = XlsxFile.displayText(wb, s, r, c, formatted = false)
            val match = if (whole) t.equals(find, ic) else t.contains(find, ic)
            if (!match) continue
            hits += r to c
            if (replace && s.cell(r, c)?.formula == null) {
                val nt = if (whole) with else t.replace(find, with, ic)
                putOne(s, r, c, RpaValue.Text(nt))
                wb.changed()
            }
            if (!all) break
        }
        if (all) output("Cells", RpaValue.Table(listOf("ColumnIndex", "RowIndex"), hits.map { listOf(RpaValue.Num(it.second.toDouble()), RpaValue.Num(it.first.toDouble())) }))
        else { output("Column", RpaValue.Num((hits.firstOrNull()?.second ?: 0).toDouble())); output("Row", RpaValue.Num((hits.firstOrNull()?.first ?: 0).toDouble())) }
    }

    private fun rangeModeParams(key: String, label: String) = listOf(
        ParamSpec(key, label, ParamType.Choice, "The whole worksheet's data, a table, or a range", default = "Sheet", options = listOf(Option("Sheet", "The active worksheet"), Option("Table", "A table"), Option("Range", "A range"))),
        ParamSpec("TableName", "Table name", ParamType.Text, "Like Table1", visibleWhen = mapOf(key to setOf("Table"))),
        ParamSpec("RangeMode", "Range by", ParamType.Choice, "Corners or a name", default = "Coordinates", options = listOf(Option("Coordinates", "Columns and rows"), Option("Named", "Named cells")), visibleWhen = mapOf(key to setOf("Range"))),
    ) + rangeParams(mapOf(key to setOf("Range"), "RangeMode" to setOf("Coordinates"))) + nameParam(visible = mapOf(key to setOf("Range"), "RangeMode" to setOf("Named")))

    private class Target(val sheet: Sheet, val area: Area, val table: TableDef?)

    private fun target(ctx: ActionContext, wb: Workbook, key: String): Target = when (ctx.raw(key)) {
        "Table" -> {
            val n = ctx.text("TableName").trim()
            val t = wb.tables.firstOrNull { it.name.equals(n, true) } ?: throw RpaError(NO_NAME.code, "There's no table called '$n'.")
            Target(t.sheet, t.area, t)
        }
        "Range" -> if (ctx.raw("RangeMode") == "Named") named(ctx, wb).let { (s, a) -> Target(s, a, null) } else Target(sheet(wb), range(ctx), null)
        else -> { val s = sheet(wb); Target(s, s.autoFilter?.area ?: s.usedArea()?.let { Area(1, 1, it.r2, it.c2) } ?: throw RpaError(READ_FAILED.code, "The worksheet is empty."), null) }
    }

    val sortCells = action(ActionSpec(
        id = "Excel.Sort", name = "Sort cells", group = GROUP, subgroup = FIND, icon = "sort",
        description = "Sorts the rows of the worksheet's data, a table or a range by one or more columns, small to large or large to small.",
        params = listOf(instance()) + rangeModeParams("SortMode", "Sort") + listOf(
            ParamSpec("SortBy", "Sort by", ParamType.Text, "Columns and order, like: Amount desc, Name asc. A column is its header, a letter or its position."),
            ParamSpec("FirstRowIsHeader", "First row has column names", ParamType.Bool, "On: the first row stays on top and names the columns", default = "True"),
        ),
        errors = listOf(NOT_OPEN, NO_NAME, NO_COLUMN, WRITE_FAILED),
        summary = { s -> "Sort " + when (s["SortMode"]) { "Table" -> "table ${s.p("TableName")}"; "Range" -> "the range"; else -> "the worksheet" } + " by ${s.p("SortBy")}" },
    )) {
        val wb = book(this); checkWritable(wb)
        val t = target(this, wb, "SortMode")
        val header = if (t.table != null) t.table.headerRows > 0 else bool("FirstRowIsHeader")
        val rules = text("SortBy").split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
            val m = Regex("""^(.*?)(?:\s+(asc|ascending|desc|descending|a-z|z-a))?$""", RegexOption.IGNORE_CASE).find(part)!!
            val desc = m.groupValues[2].lowercase().let { it.startsWith("desc") || it == "z-a" }
            columnIn(wb, t.sheet, t.area, m.groupValues[1].trim(), headerRow = header && CellRefs.colNumber(m.groupValues[1].trim()) == null && m.groupValues[1].trim().toIntOrNull() == null) to desc
        }
        if (rules.isEmpty()) throw RpaError.invalidInput("Sort by: name at least one column, like Amount desc.")
        val first = t.area.r1 + if (header) 1 else 0
        val last = t.area.r2 - (t.table?.totalsRows ?: 0)
        if (last <= first) return@action
        val s = t.sheet
        val rowsData = (first..last).map { r -> r to (t.area.c1..t.area.c2).map { c -> s.cell(r, c) } }
        val keys = rowsData.associate { (r, _) -> r to rules.map { (c, _) -> wb.valueOf(s, r, c) } }
        val sorted = rowsData.sortedWith { x, y ->
            for ((i, rule) in rules.withIndex()) {
                val a = keys[x.first]!![i]; val b = keys[y.first]!![i]
                val ea = a == null || a == ""; val eb = b == null || b == ""
                val c = when { ea && eb -> 0; ea -> 1; eb -> -1; else -> Formula.compare(a, b).let { if (rule.second) -it else it } }
                if (c != 0) return@sortedWith c
            }
            0
        }
        sorted.forEachIndexed { i, (oldRow, cells) ->
            val nr = first + i
            cells.forEachIndexed { j, cell ->
                val c = t.area.c1 + j
                if (cell == null) s.remove(nr, c) else {
                    cell.formula?.let { f -> cell.formula = Formula.shift(f, nr - oldRow, 0) }
                    s.rows.getOrPut(nr) { java.util.TreeMap() }[c] = cell
                }
            }
        }
        wb.changed()
    }

    private val FILTER_OPS = listOf(
        Option("Equal", "Is equal to"), Option("NotEqual", "Isn't equal to"), Option("GreaterThan", "Is greater than"), Option("GreaterThanOrEqual", "Is greater than or equal to"),
        Option("LessThan", "Is less than"), Option("LessThanOrEqual", "Is less than or equal to"), Option("Contains", "Contains"), Option("NotContains", "Doesn't contain"),
        Option("StartsWith", "Starts with"), Option("NotStartsWith", "Doesn't start with"), Option("EndsWith", "Ends with"), Option("NotEndsWith", "Doesn't end with"),
        Option("IsEmpty", "Is empty"), Option("IsNotEmpty", "Isn't empty"),
    )

    /** Hides the data rows of [f]'s area that don't pass every column filter, and shows the rest. */
    private fun applyFilter(wb: Workbook, s: Sheet, f: AutoFilter) {
        for (r in f.area.r1 + 1..f.area.r2) {
            val show = f.columns.all { (colId, cf) -> passes(wb, s, r, f.area.c1 + colId, cf) }
            if (show) { s.rowInfo[r]?.let { it.hidden = false; if (it.isDefault) s.rowInfo.remove(r) } }
            else s.rowInfo.getOrPut(r) { RowInfo() }.hidden = true
        }
        wb.changed()
    }

    private fun passes(wb: Workbook, s: Sheet, r: Int, c: Int, cf: ColumnFilter): Boolean {
        if (cf.values != null) {
            val t = XlsxFile.displayText(wb, s, r, c, formatted = true).trim()
            return cf.values.any { it.trim().equals(t, true) }
        }
        if (cf.conditions.isEmpty()) return true
        val cell = cellValue(wb, s, r, c, "Typed").let { if (it is RpaValue.Text && it.value.isEmpty()) RpaValue.Blank else it }
        val tests = cf.conditions.map { (op, v) -> FilterOperators.test(cell, opName(op, v).first, RpaValue.Text(opName(op, v).second).let { x -> x.value.toDoubleOrNull()?.let { RpaValue.Num(it) } ?: x }, matchCase = false) }
        return if (cf.and) tests.all { it } else tests.any { it }
    }

    /** Our filter operators are stored as file operators with wildcards; this turns them back. */
    private fun opName(fileOp: String, v: String): Pair<String, String> {
        val starts = v.startsWith("*"); val ends = v.endsWith("*") && v.length > 1
        val inner = v.removePrefix("*").removeSuffix("*")
        return when (fileOp) {
            "equal" -> when { v.isEmpty() -> "IsEmpty" to ""; starts && ends -> "Contains" to inner; ends -> "StartsWith" to inner; starts -> "EndsWith" to inner; else -> "Equal" to v }
            "notEqual" -> when { v.isEmpty() || v == " " -> "IsNotEmpty" to ""; starts && ends -> "NotContains" to inner; ends -> "NotStartsWith" to inner; starts -> "NotEndsWith" to inner; else -> "NotEqual" to v }
            "greaterThan" -> "GreaterThan" to v; "greaterThanOrEqual" -> "GreaterThanOrEqual" to v
            "lessThan" -> "LessThan" to v; "lessThanOrEqual" -> "LessThanOrEqual" to v
            else -> "Equal" to v
        }
    }

    private fun fileCondition(op: String, v: String): Pair<String, String> = when (op) {
        "Contains" -> "equal" to "*$v*"; "NotContains" -> "notEqual" to "*$v*"
        "StartsWith" -> "equal" to "$v*"; "NotStartsWith" -> "notEqual" to "$v*"
        "EndsWith" -> "equal" to "*$v"; "NotEndsWith" -> "notEqual" to "*$v"
        "IsEmpty" -> "equal" to ""; "IsNotEmpty" -> "notEqual" to ""
        else -> (XlsxFile.filterOperator(op) ?: "equal") to v
    }

    val filterCells = action(ActionSpec(
        id = "Excel.Filter", name = "Filter cells", group = GROUP, subgroup = FIND, icon = "filter",
        description = "Shows only the rows whose column matches: some listed values, or one or two conditions (like Amount greater than 500). Other rows are hidden, not deleted.",
        params = listOf(instance()) + rangeModeParams("FilterMode", "Filter") + listOf(
            ParamSpec("Column", "Column to filter", ParamType.Text, "Its header (first row), a letter, or its position in the range like 2"),
            ParamSpec("Advanced", "Use conditions", ParamType.Bool, "Off: keep rows with listed values. On: keep rows that meet conditions.", default = "False"),
            ParamSpec("Values", "Keep rows with", ParamType.General, "One value per line (or a list variable); empty line = empty cells", visibleWhen = mapOf("Advanced" to setOf("False"))),
            ParamSpec("FirstOperator", "Condition", ParamType.Choice, "The first condition", default = "Equal", options = FILTER_OPS, visibleWhen = mapOf("Advanced" to setOf("True"))),
            ParamSpec("FirstValue", "Value", ParamType.Text, "Compared with each cell", optional = true, visibleWhen = mapOf("Advanced" to setOf("True"), "FirstOperator" to FILTER_OPS.map { it.value }.toSet() - setOf("IsEmpty", "IsNotEmpty"))),
            ParamSpec("Combine", "And a second condition", ParamType.Choice, "Optional second condition", default = "None", options = listOf(Option("None", "No"), Option("And", "And (both must be true)"), Option("Or", "Or (either is enough)")), visibleWhen = mapOf("Advanced" to setOf("True"))),
            ParamSpec("SecondOperator", "Second condition", ParamType.Choice, "", default = "Equal", options = FILTER_OPS, visibleWhen = mapOf("Advanced" to setOf("True"), "Combine" to setOf("And", "Or"))),
            ParamSpec("SecondValue", "Second value", ParamType.Text, "", optional = true, visibleWhen = mapOf("Advanced" to setOf("True"), "Combine" to setOf("And", "Or"))),
        ),
        errors = listOf(NOT_OPEN, NO_NAME, NO_COLUMN, WRITE_FAILED),
        summary = { s -> "Filter column ${s.p("Column")} " + (if (s.bool("Advanced")) "where it ${s.label("FirstOperator").lowercase()} ${s.p("FirstValue")}" else "to ${s.p("Values")}") },
    )) {
        val wb = book(this)
        val t = target(this, wb, "FilterMode")
        val s = t.sheet
        val f = t.table?.let { tbl -> tbl.filter ?: AutoFilter(Area(tbl.area.r1, tbl.area.c1, tbl.area.r2 - tbl.totalsRows, tbl.area.c2)).also { tbl.filter = it } }
            ?: s.autoFilter?.takeIf { it.area == t.area || raw("FilterMode") == "Sheet" } ?: AutoFilter(t.area).also { s.autoFilter = it }
        val c = columnIn(wb, s, f.area, text("Column"), headerRow = CellRefs.colNumber(text("Column").trim()) == null && text("Column").trim().toIntOrNull() == null)
        val cf = if (bool("Advanced")) {
            val conds = mutableListOf(fileCondition(raw("FirstOperator"), text("FirstValue")))
            if (raw("Combine") in setOf("And", "Or")) conds += fileCondition(raw("SecondOperator"), text("SecondValue"))
            ColumnFilter(conditions = conds, and = raw("Combine") != "Or")
        } else {
            val v = value("Values")
            val list = (v as? RpaValue.ListV)?.items?.map { it.asText() } ?: v.asText().split('\n').map { it.trimEnd('\r') }
            ColumnFilter(values = list.ifEmpty { listOf("") })
        }
        f.columns[c - f.area.c1] = cf
        f.raw = null
        applyFilter(wb, s, f)
    }

    val clearFilters = action(ActionSpec(
        id = "Excel.ClearFilters", name = "Clear filters", group = GROUP, subgroup = FIND, icon = "filter_off",
        description = "Shows the rows filters hid again: every filter on the worksheet or a table, or only one column's.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Clear filters in", ParamType.Choice, "The worksheet or a table", default = "Sheet", options = listOf(Option("Sheet", "The active worksheet"), Option("Table", "A table"))),
            ParamSpec("TableName", "Table name", ParamType.Text, "Like Table1", visibleWhen = mapOf("Mode" to setOf("Table"))),
            ParamSpec("OneColumn", "Only one column", ParamType.Bool, "On: clear one column's filter and keep the others", default = "False"),
            ParamSpec("Column", "Column", ParamType.Text, "Its header, a letter, or its position", visibleWhen = mapOf("OneColumn" to setOf("True"))),
        ),
        errors = listOf(NOT_OPEN, NO_NAME, NO_COLUMN),
        summary = { s -> "Clear " + (if (s.bool("OneColumn")) "the filter on column ${s.p("Column")}" else "all filters") + " in " + (if (s["Mode"] == "Table") "table ${s.p("TableName")}" else "the worksheet") },
    )) {
        val wb = book(this)
        val (s, f) = if (raw("Mode") == "Table") {
            val n = text("TableName").trim()
            val t = wb.tables.firstOrNull { it.name.equals(n, true) } ?: throw RpaError(NO_NAME.code, "There's no table called '$n'.")
            t.sheet to t.filter
        } else sheet(wb).let { it to it.autoFilter }
        if (f == null) return@action
        if (bool("OneColumn")) {
            val c = columnIn(wb, s, f.area, text("Column"), headerRow = CellRefs.colNumber(text("Column").trim()) == null && text("Column").trim().toIntOrNull() == null)
            f.columns.remove(c - f.area.c1)
        } else f.columns.clear()
        f.raw = null
        applyFilter(wb, s, f)
    }

    val lookup = action(ActionSpec(
        id = "Excel.Lookup", name = "Look up a value", group = GROUP, subgroup = FIND, icon = "search",
        description = "Finds a value in a column (or row) sorted from small to large and gives what's next to it, like a price list: the largest entry not bigger than the value.",
        params = listOf(
            instance(),
            ParamSpec("LookupValue", "Look up", ParamType.General, "The value to find, like 450 or a name"),
            ParamSpec("Mode", "Say the cells by", ParamType.Choice, "Corners or names", default = "Ranges", options = listOf(Option("Ranges", "Columns and rows"), Option("Named", "Named cells"))),
            ParamSpec("ArrayForm", "One block (find in its first column, answer from its last)", ParamType.Bool, "On: one range; looks in its first column (or row) and answers from its last. Off: a range to look in and a range to answer from.", default = "False"),
        ) + rangeParams(mapOf("Mode" to setOf("Ranges"))) + nameParam(visible = mapOf("Mode" to setOf("Named")), label = "Cells to look in") + listOf(
            colParam("ResultStartColumn", "Answer from: start column", visible = mapOf("Mode" to setOf("Ranges"), "ArrayForm" to setOf("False")), default = "B"),
            rowParam("ResultStartRow", "Answer from: start row", visible = mapOf("Mode" to setOf("Ranges"), "ArrayForm" to setOf("False")), default = "1"),
            colParam("ResultEndColumn", "Answer from: end column", visible = mapOf("Mode" to setOf("Ranges"), "ArrayForm" to setOf("False"))),
            rowParam("ResultEndRow", "Answer from: end row", visible = mapOf("Mode" to setOf("Ranges"), "ArrayForm" to setOf("False"))),
            nameParam("ResultName", mapOf("Mode" to setOf("Named"), "ArrayForm" to setOf("False")), "Cells to answer from"),
        ),
        outputs = listOf(OutputSpec("Result", "LookupResult", "Value", "The value found next to the match")),
        errors = listOf(NOT_OPEN, NO_NAME, LOOKUP_FAILED),
        summary = { s -> "Look up ${s.p("LookupValue")} in ${s.p("Instance")}" + s.store("Result") },
    )) {
        val wb = book(this)
        val (s, look) = if (raw("Mode") == "Named") named(this, wb) else sheet(wb) to range(this)
        fun grid(sh: Sheet, a: Area) = (a.r1..a.r2).map { r -> (a.c1..a.c2).map { c -> wb.valueOf(sh, r, c) } }
        val result = if (bool("ArrayForm")) null else if (raw("Mode") == "Named") named(this, wb, "ResultName").let { (rs, ra) -> grid(rs, ra) } else grid(s, range(this, "Result"))
        val v = value("LookupValue").let { x -> x.asNumberOrNull()?.takeIf { x is RpaValue.Num || x.asText().trim().toDoubleOrNull() != null } ?: x.asText() }
        val found = Formula.lookup(v, grid(s, look), result) ?: throw RpaError(LOOKUP_FAILED.code, "Nothing in ${look.ref()} is small enough to match '${value("LookupValue").asText()}' (the values must be sorted from small to large).")
        output("Result", when (found) { is Double -> RpaValue.Num(found); is Boolean -> RpaValue.Bool(found); is CellError -> RpaValue.Text(found.code); else -> RpaValue.Text(found.toString()) })
    }

    // endregion

    val all: List<RpaAction> = listOf(
        findReplace, sortCells, filterCells, clearFilters, lookup,
    )
}
