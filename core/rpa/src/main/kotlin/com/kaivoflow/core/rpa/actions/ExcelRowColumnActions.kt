package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.excel.RowInfo
import com.kaivoflow.core.rpa.excel.XlsxFile
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue

/** Excel: insert and delete rows and columns, and resize them. */
object ExcelRowColumnActions : ExcelKit() {
    // region Rows and columns

    val insertRow = action(ActionSpec(
        id = "Excel.InsertRow", name = "Insert row", group = GROUP, subgroup = ROWS, icon = "add",
        description = "Adds an empty row above the row you name; the rows below move down and formulas follow.",
        params = listOf(instance(), rowParam("Row", "Insert above row", default = "1"), ParamSpec("Count", "How many rows", ParamType.Number, "Usually 1", default = "1", advanced = true)),
        errors = listOf(NOT_OPEN, WRITE_FAILED),
        summary = { s -> "Insert a row above row ${s.p("Row")} in ${s.p("Instance")}" },
    )) {
        val wb = book(this); checkWritable(wb)
        wb.insertRows(sheet(wb), row(this, "Row"), count(this, "Count").coerceAtLeast(1))
    }

    val deleteRow = action(ActionSpec(
        id = "Excel.DeleteRow", name = "Delete row", group = GROUP, subgroup = ROWS, icon = "delete",
        description = "Removes a row; the rows below move up and formulas follow.",
        params = listOf(instance(), rowParam("Row", "Delete row", default = "1"), ParamSpec("Count", "How many rows", ParamType.Number, "Usually 1", default = "1", advanced = true)),
        errors = listOf(NOT_OPEN, WRITE_FAILED),
        summary = { s -> "Delete row ${s.p("Row")} from ${s.p("Instance")}" },
    )) {
        val wb = book(this); checkWritable(wb)
        wb.deleteRows(sheet(wb), row(this, "Row"), count(this, "Count").coerceAtLeast(1))
    }

    val insertColumn = action(ActionSpec(
        id = "Excel.InsertColumn", name = "Insert column", group = GROUP, subgroup = ROWS, icon = "add",
        description = "Adds an empty column to the left of the column you name; columns on the right move over and formulas follow.",
        params = listOf(instance(), colParam("Column", "Insert left of column", default = "A"), ParamSpec("Count", "How many columns", ParamType.Number, "Usually 1", default = "1", advanced = true)),
        errors = listOf(NOT_OPEN, WRITE_FAILED),
        summary = { s -> "Insert a column left of column ${s.p("Column")} in ${s.p("Instance")}" },
    )) {
        val wb = book(this); checkWritable(wb)
        wb.insertCols(sheet(wb), col(this, "Column"), count(this, "Count").coerceAtLeast(1))
    }

    val deleteColumn = action(ActionSpec(
        id = "Excel.DeleteColumn", name = "Delete column", group = GROUP, subgroup = ROWS, icon = "delete",
        description = "Removes a column; the columns on the right move left and formulas follow.",
        params = listOf(instance(), colParam("Column", "Delete column", default = "A"), ParamSpec("Count", "How many columns", ParamType.Number, "Usually 1", default = "1", advanced = true)),
        errors = listOf(NOT_OPEN, WRITE_FAILED),
        summary = { s -> "Delete column ${s.p("Column")} from ${s.p("Instance")}" },
    )) {
        val wb = book(this); checkWritable(wb)
        wb.deleteCols(sheet(wb), col(this, "Column"), count(this, "Count").coerceAtLeast(1))
    }

    val firstFreeRowOnColumn = action(ActionSpec(
        id = "Excel.GetFirstFreeRowOnColumn", name = "Get first free row in a column", group = GROUP, subgroup = ROWS, icon = "grid",
        description = "Finds the first empty row after the last filled cell of one column.",
        params = listOf(instance(), colParam("Column", "Column", default = "A")),
        outputs = listOf(OutputSpec("FirstFreeRow", "FirstFreeRowOnColumn", "Numeric value", "The row after the column's last filled cell")),
        errors = listOf(NOT_OPEN),
        summary = { s -> "Get the first free row in column ${s.p("Column")} of ${s.p("Instance")}" + s.store("FirstFreeRow") },
    )) {
        val wb = book(this); val s = sheet(wb); val c = col(this, "Column")
        val last = s.rows.descendingMap().entries.firstOrNull { (_, row) -> row[c]?.isEmpty == false }?.key ?: 0
        output("FirstFreeRow", RpaValue.Num((last + 1).toDouble()))
    }

    val resize = action(ActionSpec(
        id = "Excel.Resize", name = "Resize columns or rows", group = GROUP, subgroup = ROWS, icon = "width",
        description = "Makes columns wider or narrower, or rows taller or shorter: fit to the content, or an exact size.",
        params = listOf(
            instance(),
            ParamSpec("Target", "Resize", ParamType.Choice, "Columns or rows", default = "Column", options = listOf(Option("Column", "Columns"), Option("Row", "Rows"))),
            ParamSpec("Selection", "Which", ParamType.Choice, "One, a range, or all that have data", default = "Single", options = listOf(Option("Single", "One"), Option("Range", "A range"), Option("All", "All with data"))),
            colParam("Column", "Column", visible = mapOf("Target" to setOf("Column"), "Selection" to setOf("Single")), default = "A"),
            colParam("StartColumn", "From column", visible = mapOf("Target" to setOf("Column"), "Selection" to setOf("Range")), default = "A"),
            colParam("EndColumn", "To column", visible = mapOf("Target" to setOf("Column"), "Selection" to setOf("Range"))),
            rowParam("Row", "Row", visible = mapOf("Target" to setOf("Row"), "Selection" to setOf("Single")), default = "1"),
            rowParam("StartRow", "From row", visible = mapOf("Target" to setOf("Row"), "Selection" to setOf("Range")), default = "1"),
            rowParam("EndRow", "To row", visible = mapOf("Target" to setOf("Row"), "Selection" to setOf("Range"))),
            ParamSpec("Type", "Size", ParamType.Choice, "Fit to what's in the cells, or a set size", default = "Autofit", options = listOf(Option("Autofit", "Fit to the content"), Option("Custom", "A set size"))),
            ParamSpec("Width", "Width (characters)", ParamType.Number, "About how many characters fit; the usual width is 8.43", default = "15", visibleWhen = mapOf("Type" to setOf("Custom"), "Target" to setOf("Column"))),
            ParamSpec("Height", "Height (points)", ParamType.Number, "The usual height is 15", default = "20", visibleWhen = mapOf("Type" to setOf("Custom"), "Target" to setOf("Row"))),
        ),
        errors = listOf(NOT_OPEN, WRITE_FAILED),
        summary = { s ->
            val cols = s["Target"] == "Column"
            val which = when (s["Selection"]) {
                "All" -> if (cols) "all columns" else "all rows"
                "Range" -> if (cols) "columns ${s.p("StartColumn")} to ${s.p("EndColumn")}" else "rows ${s.p("StartRow")} to ${s.p("EndRow")}"
                else -> if (cols) "column ${s.p("Column")}" else "row ${s.p("Row")}"
            }
            if (s["Type"] == "Autofit") "Fit $which to their content" else "Set $which to ${if (cols) s.p("Width") else s.p("Height")}"
        },
    )) {
        val wb = book(this); checkWritable(wb); val s = sheet(wb)
        val cols = raw("Target") == "Column"
        val used = s.usedArea()
        val (lo, hi) = when (raw("Selection")) {
            "All" -> if (used == null) return@action else if (cols) 1 to used.c2 else 1 to used.r2
            "Range" -> if (cols) col(this, "StartColumn").let { a -> col(this, "EndColumn").let { b -> minOf(a, b) to maxOf(a, b) } } else row(this, "StartRow").let { a -> row(this, "EndRow").let { b -> minOf(a, b) to maxOf(a, b) } }
            else -> if (cols) col(this, "Column").let { it to it } else row(this, "Row").let { it to it }
        }
        val custom = raw("Type") == "Custom"
        if (cols) {
            if (custom) {
                val w = number("Width"); if (w < 0 || w > 255) throw RpaError.invalidInput("Width: a column can be 0 to 255 characters wide.")
                s.setWidth(lo, hi, w)
            } else for (c in lo..hi) {
                val longest = s.rows.entries.maxOfOrNull { (r, row) -> if (row.containsKey(c)) XlsxFile.displayText(wb, s, r, c, formatted = true).lines().maxOf { it.length } else 0 } ?: 0
                s.setWidth(c, c, if (longest == 0) null else (longest * 1.15 + 2).coerceIn(4.0, 255.0))
            }
        } else for (r in lo..hi) {
            val info = s.rowInfo.getOrPut(r) { RowInfo() }
            if (custom) {
                val h = number("Height"); if (h < 0 || h > 409) throw RpaError.invalidInput("Height: a row can be 0 to 409 points tall.")
                info.height = h
            } else {
                val lines = s.rows[r]?.keys?.maxOfOrNull { c -> XlsxFile.displayText(wb, s, r, c, formatted = true).lines().size } ?: 1
                info.height = if (lines > 1) lines * 15.0 else null
            }
            if (info.isDefault) s.rowInfo.remove(r)
        }
        wb.changed()
    }

    // endregion

    val all: List<RpaAction> = listOf(
        insertRow, deleteRow, insertColumn, deleteColumn, firstFreeRowOnColumn, resize,
    )
}
