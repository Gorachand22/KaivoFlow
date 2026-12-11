package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.excel.Area
import com.kaivoflow.core.rpa.excel.Cell
import com.kaivoflow.core.rpa.excel.CellRefs
import com.kaivoflow.core.rpa.excel.ExcelSessions
import com.kaivoflow.core.rpa.excel.Formula
import com.kaivoflow.core.rpa.excel.Sheet
import com.kaivoflow.core.rpa.excel.Workbook
import com.kaivoflow.core.rpa.excel.XlsxFile
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue

/** Excel: work with cells (select, copy, paste, clear, colour, fill, formulas). */
object ExcelCellActions : ExcelKit() {
    // region Cells

    private val DIRECTIONS = listOf(Option("Left", "Left"), Option("Right", "Right"), Option("Above", "Above"), Option("Below", "Below"))

    val activateCell = action(ActionSpec(
        id = "Excel.ActivateCell", name = "Activate cell", group = GROUP, subgroup = CELLS, icon = "center",
        description = "Moves the active cell (the cursor): to a cell, a number of cells away from where it is, or to named cells.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Go to", ParamType.Choice, "How to say which cell", default = "Absolute", options = listOf(
                Option("Absolute", "This cell"), Option("Relative", "Cells away from the active cell"), Option("Named", "Named cells"),
            )),
            colParam("Column", "Column", visible = mapOf("Mode" to setOf("Absolute")), default = "A"),
            rowParam("Row", "Row", visible = mapOf("Mode" to setOf("Absolute")), default = "1"),
            ParamSpec("Direction", "Direction", ParamType.Choice, "Which way from the active cell", default = "Below", options = DIRECTIONS, visibleWhen = mapOf("Mode" to setOf("Relative"))),
            ParamSpec("Offset", "How many cells", ParamType.Number, "0 = stay on the active cell", default = "1", visibleWhen = mapOf("Mode" to setOf("Relative"))),
            nameParam(visible = mapOf("Mode" to setOf("Named"))),
        ),
        errors = listOf(NOT_OPEN, NO_NAME),
        summary = { s -> when (s["Mode"]) {
            "Relative" -> "Move the active cell ${s.p("Offset")} cells ${s.label("Direction").lowercase()}"
            "Named" -> "Make the cells named ${s.p("CellName")} active"
            else -> "Make cell ${s.p("Column")}${s.p("Row")} active"
        } },
    )) {
        val wb = book(this); var s = sheet(wb)
        val (r, c) = when (raw("Mode")) {
            "Relative" -> {
                val n = count(this, "Offset")
                when (raw("Direction")) { "Left" -> s.activeRow to s.activeCol - n; "Right" -> s.activeRow to s.activeCol + n; "Above" -> s.activeRow - n to s.activeCol; else -> s.activeRow + n to s.activeCol }
            }
            "Named" -> { val (ns, a) = named(this, wb); if (ns !== s) { wb.active = wb.indexOf(ns); s = ns }; a.r1 to a.c1 }
            else -> row(this, "Row") to col(this, "Column")
        }
        if (r !in 1..CellRefs.MAX_ROWS || c !in 1..CellRefs.MAX_COLS) throw RpaError.invalidInput("That would move the active cell off the worksheet.")
        s.activeRow = r; s.activeCol = c; s.selection = Area.cell(r, c)
    }

    val getActiveCell = action(ActionSpec(
        id = "Excel.GetActiveCell", name = "Get active cell", group = GROUP, subgroup = CELLS, icon = "center",
        description = "Gives the column and row of the active cell (the cursor).",
        params = listOf(instance()),
        outputs = listOf(
            OutputSpec("Column", "ActiveCellColumnIndex", "Numeric value", "The active cell's column, as a number"),
            OutputSpec("Row", "ActiveCellRowIndex", "Numeric value", "The active cell's row"),
        ),
        errors = listOf(NOT_OPEN),
        summary = { s -> "Get the active cell of ${s.p("Instance")}" },
    )) {
        val s = sheet(book(this))
        output("Column", RpaValue.Num(s.activeCol.toDouble())); output("Row", RpaValue.Num(s.activeRow.toDouble()))
    }

    val selectCells = action(ActionSpec(
        id = "Excel.SelectCells", name = "Select cells", group = GROUP, subgroup = CELLS, icon = "select",
        description = "Selects a range of cells (for Read, Copy and Get selected range): by its corners, from the active cell, or by name.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Select", ParamType.Choice, "How to say which cells", default = "Absolute", options = listOf(
                Option("Absolute", "These cells"), Option("Relative", "Cells around the active cell"), Option("Named", "Named cells"),
            )),
        ) + rangeParams(mapOf("Mode" to setOf("Absolute"))) + listOf(
            ParamSpec("XDirection", "Sideways", ParamType.Choice, "Grow the selection left or right of the active cell", default = "Right", options = listOf(Option("Left", "Left"), Option("Right", "Right")), visibleWhen = mapOf("Mode" to setOf("Relative"))),
            ParamSpec("XOffset", "Columns", ParamType.Number, "How many columns beyond the active cell", default = "0", visibleWhen = mapOf("Mode" to setOf("Relative"))),
            ParamSpec("YDirection", "Up or down", ParamType.Choice, "Grow the selection above or below the active cell", default = "Below", options = listOf(Option("Above", "Above"), Option("Below", "Below")), visibleWhen = mapOf("Mode" to setOf("Relative"))),
            ParamSpec("YOffset", "Rows", ParamType.Number, "How many rows beyond the active cell", default = "0", visibleWhen = mapOf("Mode" to setOf("Relative"))),
            nameParam(visible = mapOf("Mode" to setOf("Named"))),
        ),
        errors = listOf(NOT_OPEN, NO_NAME),
        summary = { s -> when (s["Mode"]) {
            "Relative" -> "Select from the active cell ${s.p("XOffset")} columns ${s.label("XDirection").lowercase()} and ${s.p("YOffset")} rows ${s.label("YDirection").lowercase()}"
            "Named" -> "Select the cells named ${s.p("CellName")}"
            else -> "Select cells ${s.p("StartColumn")}${s.p("StartRow")} to ${s.p("EndColumn")}${s.p("EndRow")}"
        } },
    )) {
        val wb = book(this); var s = sheet(wb)
        val a = when (raw("Mode")) {
            "Relative" -> {
                val dx = count(this, "XOffset").let { if (raw("XDirection") == "Left") -it else it }
                val dy = count(this, "YOffset").let { if (raw("YDirection") == "Above") -it else it }
                val r2 = s.activeRow + dy; val c2 = s.activeCol + dx
                if (r2 < 1 || c2 < 1) throw RpaError.invalidInput("That selection would go off the worksheet.")
                Area.of(s.activeRow, s.activeCol, r2, c2)
            }
            "Named" -> { val (ns, na) = named(this, wb); if (ns !== s) { wb.active = wb.indexOf(ns); s = ns }; na }
            else -> range(this)
        }
        s.selection = a; s.activeRow = a.r1; s.activeCol = a.c1
    }

    val getSelection = action(ActionSpec(
        id = "Excel.GetSelectedRange", name = "Get selected range", group = GROUP, subgroup = CELLS, icon = "select",
        description = "Gives the first and last column and row of the selected cells.",
        params = listOf(instance()),
        outputs = listOf(
            OutputSpec("FirstColumn", "FirstColumnIndex", "Numeric value", "The first column, as a number"),
            OutputSpec("FirstRow", "FirstRowIndex", "Numeric value", "The first row"),
            OutputSpec("LastColumn", "LastColumnIndex", "Numeric value", "The last column, as a number"),
            OutputSpec("LastRow", "LastRowIndex", "Numeric value", "The last row"),
        ),
        errors = listOf(NOT_OPEN),
        summary = { s -> "Get the selected range of ${s.p("Instance")}" },
    )) {
        val a = sheet(book(this)).selection
        output("FirstColumn", RpaValue.Num(a.c1.toDouble())); output("FirstRow", RpaValue.Num(a.r1.toDouble()))
        output("LastColumn", RpaValue.Num(a.c2.toDouble())); output("LastRow", RpaValue.Num(a.r2.toDouble()))
    }

    private fun clip(wb: Workbook, s: Sheet, a: Area) {
        val rows = (a.r1..a.r2).filter { s.rowInfo[it]?.hidden != true }.map { r -> (a.c1..a.c2).map { c -> s.cell(r, c)?.copy()?.also { cell -> if (cell.formula != null) cell.value = wb.valueOf(s, r, c) } } }
        // Formulas move relative to the first copied cell; rows hidden by a filter are left out.
        ExcelSessions.clipboard = ExcelSessions.Clip(rows, a.r1, a.c1)
    }

    val copyCells = action(ActionSpec(
        id = "Excel.CopyCells", name = "Copy cells", group = GROUP, subgroup = CELLS, icon = "copy",
        description = "Copies cells (values, formulas and look) so Paste cells or Append cells can put them somewhere else, even in another workbook. Rows hidden by a filter aren't copied.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Copy", ParamType.Choice, "Which cells", default = "Range", options = listOf(
                Option("Cell", "One cell"), Option("Range", "A range of cells"), Option("Selection", "The selected cells"), Option("All", "Everything on the worksheet"), Option("Named", "Named cells"),
            )),
            colParam("Column", "Column", visible = mapOf("Mode" to setOf("Cell")), default = "A"),
            rowParam("Row", "Row", visible = mapOf("Mode" to setOf("Cell")), default = "1"),
        ) + rangeParams(mapOf("Mode" to setOf("Range"))) + nameParam(visible = mapOf("Mode" to setOf("Named"))),
        errors = listOf(NOT_OPEN, READ_FAILED, NO_NAME),
        summary = { s -> "Copy " + when (s["Mode"]) {
            "Cell" -> "cell ${s.p("Column")}${s.p("Row")}"; "Selection" -> "the selected cells"; "All" -> "the whole worksheet"; "Named" -> "the cells named ${s.p("CellName")}"
            else -> "cells ${s.p("StartColumn")}${s.p("StartRow")} to ${s.p("EndColumn")}${s.p("EndRow")}"
        } + " of ${s.p("Instance")}" },
    )) {
        val wb = book(this); var s = sheet(wb)
        val a = when (raw("Mode")) {
            "Cell" -> Area.cell(row(this, "Row"), col(this, "Column"))
            "Selection" -> s.selection
            "All" -> s.usedArea()?.let { Area(1, 1, it.r2, it.c2) } ?: Area.cell(1, 1)
            "Named" -> named(this, wb).let { (ns, na) -> s = ns; na }
            else -> range(this)
        }
        clip(wb, s, a)
    }

    private fun paste(wb: Workbook, s: Sheet, r: Int, c: Int): Area {
        val clip = ExcelSessions.clipboard ?: throw RpaError(NO_CLIP.code, "Nothing has been copied yet; add Copy cells before this step.")
        clip.rows.forEachIndexed { i, row ->
            row.forEachIndexed { j, cell ->
                if (cell == null) { s.clear(r + i, c + j); return@forEachIndexed }
                val n = cell.copy()
                n.formula?.let { f -> n.formula = Formula.shift(f, r - clip.fromRow, c - clip.fromCol) }
                s.rows.getOrPut(r + i) { java.util.TreeMap() }[c + j] = n
            }
        }
        wb.changed()
        return Area(r, c, r + clip.rows.size - 1, c + (clip.rows.firstOrNull()?.size ?: 1) - 1)
    }

    val pasteCells = action(ActionSpec(
        id = "Excel.PasteCells", name = "Paste cells", group = GROUP, subgroup = CELLS, icon = "paste",
        description = "Pastes the cells Copy cells copied, starting at a cell. Formulas adjust to their new place.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Paste at", ParamType.Choice, "Where the top-left copied cell goes", default = "Cell", options = listOf(
                Option("Cell", "This cell"), Option("Active", "The active cell"), Option("Named", "Named cells"),
            )),
            colParam("Column", "Column", visible = mapOf("Mode" to setOf("Cell")), default = "A"),
            rowParam("Row", "Row", visible = mapOf("Mode" to setOf("Cell")), default = "1"),
            nameParam(visible = mapOf("Mode" to setOf("Named"))),
        ),
        errors = listOf(NOT_OPEN, NO_CLIP, NO_NAME, WRITE_FAILED),
        summary = { s -> "Paste the copied cells " + when (s["Mode"]) { "Active" -> "at the active cell"; "Named" -> "at the cells named ${s.p("CellName")}"; else -> "at cell ${s.p("Column")}${s.p("Row")}" } + " of ${s.p("Instance")}" },
    )) {
        val wb = book(this); checkWritable(wb); val s = sheet(wb)
        when (raw("Mode")) {
            "Active" -> paste(wb, s, s.activeRow, s.activeCol)
            "Named" -> { val (ns, a) = named(this, wb); paste(wb, ns, a.r1, a.c1) }
            else -> paste(wb, s, row(this, "Row"), col(this, "Column"))
        }
    }

    val appendCells = action(ActionSpec(
        id = "Excel.AppendCells", name = "Append cells", group = GROUP, subgroup = CELLS, icon = "playlist_add",
        description = "Pastes the copied cells below the last filled row of the worksheet (or of named cells): an easy way to add rows to a list.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Append to", ParamType.Choice, "Below the worksheet's data, or below named cells", default = "Sheet", options = listOf(Option("Sheet", "The active worksheet"), Option("Named", "Named cells"))),
            nameParam(visible = mapOf("Mode" to setOf("Named"))),
            ParamSpec("HasHeaders", "First row has column names", ParamType.Bool, "On: say where to start by a column's header", default = "False"),
            ParamSpec("HeaderName", "Start under the column", ParamType.Text, "The header of the first column to fill (empty = the first column)", optional = true, visibleWhen = mapOf("HasHeaders" to setOf("True"))),
            colParam("ColumnName", "Start at column", "A letter or number (empty = the first column)", visible = mapOf("HasHeaders" to setOf("False")), optional = true),
        ),
        errors = listOf(NOT_OPEN, NO_CLIP, NO_NAME, NO_COLUMN, WRITE_FAILED),
        summary = { s -> "Append the copied cells to " + (if (s["Mode"] == "Named") "the cells named ${s.p("CellName")}" else "the worksheet") + " of ${s.p("Instance")}" },
    )) {
        val wb = book(this); checkWritable(wb)
        val (s, area) = if (raw("Mode") == "Named") named(this, wb) else sheet(wb).let { sh -> sh to (sh.usedArea()?.let { Area(1, 1, it.r2, it.c2) } ?: Area(1, 1, 0, 1)) }
        val startCol = if (bool("HasHeaders")) text("HeaderName").takeIf { it.isNotBlank() }?.let { columnIn(wb, s, area, it, headerRow = true) } ?: area.c1
            else optCol(this, "ColumnName") ?: area.c1
        // The first empty row below the data in the target columns.
        val lastFilled = (area.r2 downTo area.r1).firstOrNull { r -> (area.c1..maxOf(area.c2, startCol)).any { !isBlank(wb, s, r, it) } } ?: (area.r1 - 1)
        paste(wb, s, maxOf(lastFilled + 1, 1), startCol)
    }

    private fun clearArea(wb: Workbook, s: Sheet, a: Area) {
        for (r in a.r1..a.r2) for (c in (s.rows[r]?.subMap(a.c1, true, a.c2, true)?.keys?.toList() ?: emptyList())) s.clear(r, c)
        wb.changed()
    }

    val clearCells = action(ActionSpec(
        id = "Excel.ClearCells", name = "Clear cells", group = GROUP, subgroup = CELLS, icon = "clear",
        description = "Empties cells (their values and formulas); their look stays.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Clear", ParamType.Choice, "Which cells", default = "Range", options = listOf(
                Option("Range", "A range of cells"), Option("Relative", "Cells around the active cell"), Option("Named", "Named cells"), Option("Cell", "One cell"),
            )),
        ) + rangeParams(mapOf("Mode" to setOf("Range"))) + listOf(
            ParamSpec("XDirection", "Sideways", ParamType.Choice, "Left or right of the active cell", default = "Right", options = listOf(Option("Left", "Left"), Option("Right", "Right")), visibleWhen = mapOf("Mode" to setOf("Relative"))),
            ParamSpec("XOffset", "Columns", ParamType.Number, "How many columns beyond the active cell", default = "0", visibleWhen = mapOf("Mode" to setOf("Relative"))),
            ParamSpec("YDirection", "Up or down", ParamType.Choice, "Above or below the active cell", default = "Below", options = listOf(Option("Above", "Above"), Option("Below", "Below")), visibleWhen = mapOf("Mode" to setOf("Relative"))),
            ParamSpec("YOffset", "Rows", ParamType.Number, "How many rows beyond the active cell", default = "0", visibleWhen = mapOf("Mode" to setOf("Relative"))),
            nameParam(visible = mapOf("Mode" to setOf("Named"))),
            colParam("Column", "Column", visible = mapOf("Mode" to setOf("Cell")), default = "A"),
            rowParam("Row", "Row", visible = mapOf("Mode" to setOf("Cell")), default = "1"),
        ),
        errors = listOf(NOT_OPEN, NO_NAME, WRITE_FAILED),
        summary = { s -> "Clear " + when (s["Mode"]) {
            "Relative" -> "the cells around the active cell"; "Named" -> "the cells named ${s.p("CellName")}"; "Cell" -> "cell ${s.p("Column")}${s.p("Row")}"
            else -> "cells ${s.p("StartColumn")}${s.p("StartRow")} to ${s.p("EndColumn")}${s.p("EndRow")}"
        } + " of ${s.p("Instance")}" },
    )) {
        val wb = book(this); checkWritable(wb); val s = sheet(wb)
        when (raw("Mode")) {
            "Relative" -> {
                val dx = count(this, "XOffset").let { if (raw("XDirection") == "Left") -it else it }
                val dy = count(this, "YOffset").let { if (raw("YDirection") == "Above") -it else it }
                clearArea(wb, s, Area.of(s.activeRow, s.activeCol, (s.activeRow + dy).coerceAtLeast(1), (s.activeCol + dx).coerceAtLeast(1)))
            }
            "Named" -> named(this, wb).let { (ns, a) -> clearArea(wb, ns, a) }
            "Cell" -> clearArea(wb, s, Area.cell(row(this, "Row"), col(this, "Column")))
            else -> clearArea(wb, s, range(this))
        }
    }

    val deleteCells = action(ActionSpec(
        id = "Excel.DeleteCells", name = "Delete cells", group = GROUP, subgroup = CELLS, icon = "delete",
        description = "Removes cells and closes the gap: the cells below move up, or the cells on the right move left.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Delete", ParamType.Choice, "One cell or a range", default = "Cell", options = listOf(Option("Cell", "One cell"), Option("Range", "A range of cells"))),
            colParam("StartColumn", "Column", visible = mapOf("Mode" to setOf("Cell", "Range")), default = "A"),
            rowParam("StartRow", "Row", visible = mapOf("Mode" to setOf("Cell", "Range")), default = "1"),
            colParam("EndColumn", "End column", visible = mapOf("Mode" to setOf("Range"))),
            rowParam("EndRow", "End row", visible = mapOf("Mode" to setOf("Range"))),
            ParamSpec("Shift", "Then move", ParamType.Choice, "How to close the gap", default = "Up", options = listOf(Option("Up", "The cells below up"), Option("Left", "The cells on the right left"))),
        ),
        errors = listOf(NOT_OPEN, WRITE_FAILED),
        summary = { s -> "Delete " + (if (s["Mode"] == "Range") "cells ${s.p("StartColumn")}${s.p("StartRow")} to ${s.p("EndColumn")}${s.p("EndRow")}" else "cell ${s.p("StartColumn")}${s.p("StartRow")}") + " and move the others ${if (s["Shift"] == "Left") "left" else "up"}" },
    )) {
        val wb = book(this); checkWritable(wb); val s = sheet(wb)
        val a = if (raw("Mode") == "Range") range(this) else Area.cell(row(this, "StartRow"), col(this, "StartColumn"))
        val up = raw("Shift") != "Left"
        val moved = java.util.TreeMap<Int, java.util.TreeMap<Int, Cell>>()
        for ((r, row) in s.rows) for ((c, cell) in row) {
            val inBand = if (up) c in a.c1..a.c2 else r in a.r1..a.r2
            val (nr, nc) = when {
                !inBand -> r to c
                a.contains(r, c) -> continue
                up && r > a.r2 -> r - a.rows to c
                !up && c > a.c2 -> r to c - a.cols
                else -> r to c
            }
            moved.getOrPut(nr) { java.util.TreeMap() }[nc] = cell
        }
        s.rows.clear(); s.rows.putAll(moved)
        wb.changed()
    }

    val readFormula = action(ActionSpec(
        id = "Excel.ReadFormula", name = "Read formula", group = GROUP, subgroup = CELLS, icon = "function",
        description = "Gives the formula in a cell (like =SUM(B2:B9)). A cell without a formula gives its value as text.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Read the formula of", ParamType.Choice, "Which cell", default = "Cell", options = listOf(Option("Cell", "This cell"), Option("Named", "Named cells (the first cell)"))),
            colParam("Column", "Column", visible = mapOf("Mode" to setOf("Cell")), default = "A"),
            rowParam("Row", "Row", visible = mapOf("Mode" to setOf("Cell")), default = "1"),
            nameParam(visible = mapOf("Mode" to setOf("Named"))),
        ),
        outputs = listOf(OutputSpec("Formula", "CellFormula", "Text value", "The formula, starting with =")),
        errors = listOf(NOT_OPEN, READ_FAILED, NO_NAME),
        summary = { s -> "Read the formula of " + (if (s["Mode"] == "Named") "the cells named ${s.p("CellName")}" else "cell ${s.p("Column")}${s.p("Row")}") + s.store("Formula") },
    )) {
        val wb = book(this)
        val (s, r, c) = if (raw("Mode") == "Named") named(this, wb).let { (ns, a) -> Triple(ns, a.r1, a.c1) } else Triple(sheet(wb), row(this, "Row"), col(this, "Column"))
        val cell = s.cell(r, c)
        output("Formula", RpaValue.Text(cell?.formula?.let { "=$it" } ?: XlsxFile.displayText(wb, s, r, c, formatted = false)))
    }

    private val COLORS = linkedMapOf(
        "Red" to "FF0000", "Green" to "00B050", "Blue" to "0070C0", "Yellow" to "FFFF00", "Orange" to "FFC000", "Purple" to "7030A0",
        "Pink" to "FF99CC", "Light green" to "C6EFCE", "Light red" to "FFC7CE", "Light yellow" to "FFEB9C", "Light blue" to "BDD7EE",
        "Light gray" to "D9D9D9", "Gray" to "808080", "Black" to "000000", "White" to "FFFFFF", "None" to "",
    )

    val setColor = action(ActionSpec(
        id = "Excel.SetColor", name = "Set cell colour", group = GROUP, subgroup = CELLS, icon = "palette",
        description = "Fills the background of cells with a colour, like green for paid and red for pending.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Colour", ParamType.Choice, "Which cells", default = "Cell", options = listOf(Option("Cell", "One cell"), Option("Range", "A range of cells"), Option("Named", "Named cells"))),
            colParam("StartColumn", "Column", visible = mapOf("Mode" to setOf("Cell", "Range")), default = "A"),
            rowParam("StartRow", "Row", visible = mapOf("Mode" to setOf("Cell", "Range")), default = "1"),
            colParam("EndColumn", "End column", visible = mapOf("Mode" to setOf("Range"))),
            rowParam("EndRow", "End row", visible = mapOf("Mode" to setOf("Range"))),
            nameParam(visible = mapOf("Mode" to setOf("Named"))),
            ParamSpec("ColorMode", "Choose the colour by", ParamType.Choice, "From the list, or a hex code", default = "Name", options = listOf(Option("Name", "Name"), Option("Hex", "Hex code"))),
            ParamSpec("ColorName", "Colour", ParamType.Choice, "None removes the fill", default = "Yellow", options = COLORS.keys.map { Option(it, it) }, visibleWhen = mapOf("ColorMode" to setOf("Name"))),
            ParamSpec("Hex", "Hex code", ParamType.Text, "Like #34A853", default = "#FFFF00", visibleWhen = mapOf("ColorMode" to setOf("Hex"))),
        ),
        errors = listOf(NOT_OPEN, NO_NAME, WRITE_FAILED),
        summary = { s ->
            val cells = when (s["Mode"]) { "Range" -> "cells ${s.p("StartColumn")}${s.p("StartRow")} to ${s.p("EndColumn")}${s.p("EndRow")}"; "Named" -> "the cells named ${s.p("CellName")}"; else -> "cell ${s.p("StartColumn")}${s.p("StartRow")}" }
            "Colour $cells " + if (s["ColorMode"] == "Hex") s.p("Hex") else s.p("ColorName")
        },
    )) {
        val wb = book(this); checkWritable(wb)
        val rgb = if (raw("ColorMode") == "Hex") {
            val h = text("Hex").trim().removePrefix("#").uppercase()
            if (!Regex("[0-9A-F]{6}").matches(h)) throw RpaError.invalidInput("Hex code: write 6 hex digits like #34A853.")
            h
        } else COLORS[raw("ColorName")] ?: throw RpaError.invalidInput("Colour: choose one from the list.")
        val (s, a) = when (raw("Mode")) { "Range" -> sheet(wb) to range(this); "Named" -> named(this, wb); else -> sheet(wb) to Area.cell(row(this, "StartRow"), col(this, "StartColumn")) }
        if (a.rows.toLong() * a.cols > 2_000_000) throw RpaError.invalidInput("That's too many cells to colour at once.")
        for (r in a.r1..a.r2) for (c in a.c1..a.c2) {
            val cell = s.cellOrNew(r, c)
            cell.style = wb.styles.withFill(cell.style, rgb.ifEmpty { null })
            if (cell.isEmpty && cell.style == 0) s.remove(r, c)
        }
        wb.changed()
    }

    val autoFill = action(ActionSpec(
        id = "Excel.AutoFill", name = "Auto fill cells", group = GROUP, subgroup = CELLS, icon = "auto",
        description = "Continues a pattern into more cells, like dragging the fill handle: 1, 2 → 3, 4, 5; Jan → Feb, Mar; formulas adjust to each row.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Say the cells by", ParamType.Choice, "Corners or names", default = "Ranges", options = listOf(Option("Ranges", "Columns and rows"), Option("Named", "Named cells"))),
            colParam("StartColumn", "Start column", "First column of the pattern (and of the cells to fill)", visible = mapOf("Mode" to setOf("Ranges")), default = "A"),
            rowParam("StartRow", "Start row", "First row of the pattern (and of the cells to fill)", visible = mapOf("Mode" to setOf("Ranges")), default = "1"),
            colParam("EndColumn", "Pattern's last column", visible = mapOf("Mode" to setOf("Ranges"))),
            rowParam("EndRow", "Pattern's last row", visible = mapOf("Mode" to setOf("Ranges"))),
            colParam("DestColumn", "Fill up to column", visible = mapOf("Mode" to setOf("Ranges"))),
            rowParam("DestRow", "Fill up to row", visible = mapOf("Mode" to setOf("Ranges"))),
            nameParam("SourceName", mapOf("Mode" to setOf("Named")), "Named cells with the pattern"),
            nameParam("DestName", mapOf("Mode" to setOf("Named")), "Named cells to fill (they include the pattern)"),
        ),
        errors = listOf(NOT_OPEN, NO_NAME, WRITE_FAILED),
        summary = { s -> if (s["Mode"] == "Named") "Continue the pattern in ${s.p("SourceName")} through ${s.p("DestName")}"
            else "Continue the pattern in ${s.p("StartColumn")}${s.p("StartRow")}:${s.p("EndColumn")}${s.p("EndRow")} up to ${s.p("DestColumn")}${s.p("DestRow")}" },
    )) {
        val wb = book(this); checkWritable(wb)
        val (s, src, dest) = if (raw("Mode") == "Named") {
            val (s1, a1) = named(this, wb, "SourceName"); val (_, a2) = named(this, wb, "DestName")
            Triple(s1, a1, a2)
        } else {
            val src = range(this)
            Triple(sheet(wb), src, Area.of(src.r1, src.c1, row(this, "DestRow"), col(this, "DestColumn")))
        }
        if (dest.r1 != src.r1 || dest.c1 != src.c1 || dest.r2 < src.r2 || dest.c2 < src.c2) throw RpaError(WRITE_FAILED.code, "The cells to fill must start where the pattern starts and include it (pattern ${src.ref()}, fill ${dest.ref()}).")
        guard(WRITE_FAILED.code, "Couldn't fill") { ExcelFill.fill(wb, s, src, dest) }
    }

    val tableRange = action(ActionSpec(
        id = "Excel.GetTableRange", name = "Get table range", group = GROUP, subgroup = CELLS, icon = "table",
        description = "Finds where a table (a formatted, named range) sits: its first and last column and row.",
        params = listOf(instance(), ParamSpec("TableName", "Table name", ParamType.Text, "Like Table1")),
        outputs = listOf(
            OutputSpec("FirstColumn", "FirstColumnIndex", "Numeric value", "The table's first column, as a number"),
            OutputSpec("FirstRow", "FirstRowIndex", "Numeric value", "The table's first row (its header)"),
            OutputSpec("LastColumn", "LastColumnIndex", "Numeric value", "The table's last column"),
            OutputSpec("LastRow", "LastRowIndex", "Numeric value", "The table's last row"),
            OutputSpec("IsPivot", "IsPivot", "Boolean value", "Whether it's a summary (pivot) table"),
        ),
        errors = listOf(NOT_OPEN, NO_NAME),
        summary = { s -> "Get the range of table ${s.p("TableName")}" },
    )) {
        val wb = book(this)
        val n = text("TableName").trim()
        val t = wb.tables.firstOrNull { it.name.equals(n, true) } ?: throw RpaError(NO_NAME.code, "There's no table called '$n'." + wb.tables.takeIf { it.isNotEmpty() }?.let { " Tables: ${it.joinToString(", ") { t -> t.name }}." }.orEmpty())
        output("FirstColumn", RpaValue.Num(t.area.c1.toDouble())); output("FirstRow", RpaValue.Num(t.area.r1.toDouble()))
        output("LastColumn", RpaValue.Num(t.area.c2.toDouble())); output("LastRow", RpaValue.Num(t.area.r2.toDouble()))
        output("IsPivot", RpaValue.Bool(false))
    }

    val emptyCells = action(ActionSpec(
        id = "Excel.GetEmptyCell", name = "Get empty cells", group = GROUP, subgroup = CELLS, icon = "grid",
        description = "Finds the first empty cell in a range (or in one column or row of it), or lists every empty cell.",
        params = listOf(
            instance(),
            ParamSpec("RangeMode", "Look in", ParamType.Choice, "Which cells to search", default = "Range", options = listOf(Option("Range", "These cells"), Option("Named", "Named cells"))),
        ) + rangeParams(mapOf("RangeMode" to setOf("Range"))) + listOf(
            nameParam(visible = mapOf("RangeMode" to setOf("Named"))),
            ParamSpec("Operation", "Find", ParamType.Choice, "What to find", default = "First", options = listOf(
                Option("First", "The first empty cell"), Option("InColumn", "The first empty cell in a column"), Option("InRow", "The first empty cell in a row"), Option("All", "Every empty cell"),
            )),
            ParamSpec("Direction", "Search", ParamType.Choice, "Row by row, or column by column", default = "Rows", options = listOf(Option("Rows", "Row by row"), Option("Columns", "Column by column")), visibleWhen = mapOf("Operation" to setOf("First"))),
            colParam("SearchColumn", "Column", visible = mapOf("Operation" to setOf("InColumn")), default = "A"),
            rowParam("SearchRow", "Row", visible = mapOf("Operation" to setOf("InRow")), default = "1"),
        ),
        outputs = listOf(
            OutputSpec("Column", "EmptyCellColumnIndex", "Numeric value", "The empty cell's column (0 when there's none)", visibleWhen = mapOf("Operation" to setOf("First", "InColumn", "InRow"))),
            OutputSpec("Row", "EmptyCellRowIndex", "Numeric value", "The empty cell's row (0 when there's none)", visibleWhen = mapOf("Operation" to setOf("First", "InColumn", "InRow"))),
            OutputSpec("Cells", "EmptyCells", "Data table", "Every empty cell: its ColumnIndex and RowIndex", visibleWhen = mapOf("Operation" to setOf("All"))),
        ),
        errors = listOf(NOT_OPEN, NO_NAME),
        summary = { s -> when (s["Operation"]) { "All" -> "List every empty cell"; "InColumn" -> "Find the first empty cell in column ${s.p("SearchColumn")}"; "InRow" -> "Find the first empty cell in row ${s.p("SearchRow")}"; else -> "Find the first empty cell" } +
            (if (s["RangeMode"] == "Named") " of ${s.p("CellName")}" else " in ${s.p("StartColumn")}${s.p("StartRow")}:${s.p("EndColumn")}${s.p("EndRow")}") },
    )) {
        val wb = book(this)
        val (s, a) = if (raw("RangeMode") == "Named") named(this, wb) else sheet(wb) to range(this)
        if (a.rows.toLong() * a.cols > 5_000_000) throw RpaError.invalidInput("That range is too big to search; make it smaller.")
        fun found(r: Int, c: Int) { output("Column", RpaValue.Num(c.toDouble())); output("Row", RpaValue.Num(r.toDouble())) }
        when (raw("Operation")) {
            "All" -> {
                val rows = ArrayList<List<RpaValue>>()
                for (r in a.r1..a.r2) for (c in a.c1..a.c2) if (isBlank(wb, s, r, c)) rows += listOf(RpaValue.Num(c.toDouble()), RpaValue.Num(r.toDouble()))
                output("Cells", RpaValue.Table(listOf("ColumnIndex", "RowIndex"), rows))
            }
            "InColumn" -> { val c = col(this, "SearchColumn"); if (c !in a.c1..a.c2) throw RpaError(NO_COLUMN.code, "Column ${CellRefs.colName(c)} isn't in ${a.ref()}.")
                (a.r1..a.r2).firstOrNull { isBlank(wb, s, it, c) }?.let { found(it, c) } ?: found(0, 0) }
            "InRow" -> { val r = row(this, "SearchRow"); if (r !in a.r1..a.r2) throw RpaError.invalidInput("Row $r isn't in ${a.ref()}.")
                (a.c1..a.c2).firstOrNull { isBlank(wb, s, r, it) }?.let { found(r, it) } ?: found(0, 0) }
            else -> {
                val hit = if (raw("Direction") == "Columns") (a.c1..a.c2).asSequence().flatMap { c -> (a.r1..a.r2).asSequence().map { it to c } }.firstOrNull { (r, c) -> isBlank(wb, s, r, c) }
                    else (a.r1..a.r2).asSequence().flatMap { r -> (a.c1..a.c2).asSequence().map { r to it } }.firstOrNull { (r, c) -> isBlank(wb, s, r, c) }
                if (hit != null) found(hit.first, hit.second) else found(0, 0)
            }
        }
    }

    // endregion

    val all: List<RpaAction> = listOf(
        activateCell, getActiveCell, selectCells, getSelection, copyCells, pasteCells, appendCells, clearCells, deleteCells, readFormula, setColor, autoFill, tableRange, emptyCells,
    )
}
