package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.excel.CellRefs
import com.kaivoflow.core.rpa.excel.Sheet
import com.kaivoflow.core.rpa.excel.Workbook
import com.kaivoflow.core.rpa.excel.XlsxFile
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue

/** Excel: worksheets (pick, add, list, rename, delete, copy) and where the free cells start. */
object ExcelSheetActions : ExcelKit() {
    // region Worksheets (main group: set active, add)

    val setActiveSheet = action(ActionSpec(
        id = "Excel.SetActiveSheet", name = "Set active worksheet", group = GROUP, icon = "tab",
        description = "Switches to another worksheet; the other Excel steps work on the active worksheet.",
        params = listOf(instance()) + sheetParams(verb = "Find"),
        errors = listOf(NOT_OPEN, NO_SHEET),
        summary = { s -> "Switch ${s.p("Instance")} to worksheet ${sheetWords(s)}" },
    )) {
        val wb = book(this)
        val s = findSheet(this, wb, "FindBy", "Name", "Index")
        wb.active = wb.indexOf(s)
    }

    val addSheet = action(ActionSpec(
        id = "Excel.AddSheet", name = "Add new worksheet", group = GROUP, icon = "add",
        description = "Adds an empty worksheet as the first or the last one, and makes it the active worksheet.",
        params = listOf(
            instance(),
            ParamSpec("Name", "New worksheet name", ParamType.Text, "Empty = Sheet2, Sheet3…", optional = true),
            ParamSpec("Position", "Add it as", ParamType.Choice, "Where the new worksheet goes", default = "Last", options = listOf(Option("First", "The first worksheet"), Option("Last", "The last worksheet"))),
        ),
        errors = listOf(NOT_OPEN, SHEET_EXISTS, SHEET_FAILED),
        summary = { s -> "Add worksheet ${s.p("Name")} to ${s.p("Instance")} as the ${if (s["Position"] == "First") "first" else "last"} one" },
    )) {
        val wb = book(this)
        val name = text("Name").trim().ifEmpty { var i = wb.sheets.size + 1; while (wb.sheet("Sheet$i") != null) i++; "Sheet$i" }
        checkNewName(wb, name)
        val idx = if (raw("Position") == "First") 0 else wb.sheets.size
        wb.addSheet(XlsxFile.newSheet(name), idx)
        wb.active = idx
    }

    val firstFree = action(ActionSpec(
        id = "Excel.GetFirstFree", name = "Get first free column and row", group = GROUP, icon = "grid",
        description = "Finds the first empty column and row after the data on the active worksheet, so new data can go below or beside it.",
        params = listOf(instance()),
        outputs = listOf(
            OutputSpec("FirstFreeColumn", "FirstFreeColumn", "Numeric value", "The first column after the data, as a number (column F = 6)"),
            OutputSpec("FirstFreeRow", "FirstFreeRow", "Numeric value", "The first row after the data"),
        ),
        errors = listOf(NOT_OPEN),
        summary = { s -> "Get the first free column and row of ${s.p("Instance")}" + s.store("FirstFreeColumn", " as ") + s.store("FirstFreeRow", " and ") },
    )) {
        val s = sheet(book(this))
        val used = s.usedArea()
        output("FirstFreeColumn", RpaValue.Num(((used?.c2 ?: 0) + 1).toDouble()))
        output("FirstFreeRow", RpaValue.Num(((used?.r2 ?: 0) + 1).toDouble()))
    }

    val columnName = action(ActionSpec(
        id = "Excel.GetColumnName", name = "Get column name", group = GROUP, icon = "text",
        description = "Turns a column number into its letters: 1 is A, 28 is AB.",
        params = listOf(ParamSpec("ColumnNumber", "Column number", ParamType.Number, "Like 3", default = "1")),
        outputs = listOf(OutputSpec("ColumnName", "ColumnName", "Text value", "The column's letters")),
        summary = { s -> "Get the letters of column ${s.p("ColumnNumber")}" + s.store("ColumnName") },
    )) {
        val n = int("ColumnNumber")
        if (n !in 1..CellRefs.MAX_COLS) throw RpaError.invalidInput("Column number: columns go from 1 to ${CellRefs.MAX_COLS} (got $n).")
        output("ColumnName", RpaValue.Text(CellRefs.colName(n)))
    }

    // endregion

    // region Worksheets subgroup

    val activeSheet = action(ActionSpec(
        id = "Excel.GetActiveSheet", name = "Get active worksheet", group = GROUP, subgroup = SHEETS, icon = "tab",
        description = "Gives the name and number of the worksheet the steps are working on.",
        params = listOf(instance()),
        outputs = listOf(
            OutputSpec("SheetName", "SheetName", "Text value", "The worksheet's name"),
            OutputSpec("SheetIndex", "SheetIndex", "Numeric value", "Its position (1 = first)"),
        ),
        errors = listOf(NOT_OPEN),
        summary = { s -> "Get the active worksheet of ${s.p("Instance")}" + s.store("SheetName", " as ") },
    )) {
        val wb = book(this)
        output("SheetName", RpaValue.Text(wb.activeSheet.name))
        output("SheetIndex", RpaValue.Num((wb.active + 1).toDouble()))
    }

    val allSheets = action(ActionSpec(
        id = "Excel.GetAllSheets", name = "Get all worksheets", group = GROUP, subgroup = SHEETS, icon = "list",
        description = "Lists the names of every worksheet in the workbook, in order.",
        params = listOf(instance()),
        outputs = listOf(OutputSpec("SheetNames", "SheetNames", "List of Text values", "The worksheet names")),
        errors = listOf(NOT_OPEN),
        summary = { s -> "Get every worksheet name of ${s.p("Instance")}" + s.store("SheetNames") },
    )) {
        output("SheetNames", RpaValue.ListV(book(this).sheets.map { RpaValue.Text(it.name) }))
    }

    val renameSheet = action(ActionSpec(
        id = "Excel.RenameSheet", name = "Rename worksheet", group = GROUP, subgroup = SHEETS, icon = "rename",
        description = "Gives a worksheet a new name. Formulas that point to it follow the new name.",
        params = listOf(instance()) + sheetParams(verb = "Find") + ParamSpec("NewName", "New name", ParamType.Text, "Up to 31 characters, none of : \\ / ? * [ ]"),
        errors = listOf(NOT_OPEN, NO_SHEET, SHEET_EXISTS, SHEET_FAILED),
        summary = { s -> "Rename worksheet ${sheetWords(s)} to ${s.p("NewName")}" },
    )) {
        val wb = book(this)
        val s = findSheet(this, wb, "FindBy", "Name", "Index")
        wb.renameSheet(s, checkNewName(wb, text("NewName"), except = s))
    }

    val deleteSheet = action(ActionSpec(
        id = "Excel.DeleteSheet", name = "Delete worksheet", group = GROUP, subgroup = SHEETS, icon = "delete",
        description = "Removes a worksheet and everything on it from the workbook (the file changes only when you save).",
        params = listOf(instance()) + sheetParams(verb = "Find"),
        errors = listOf(NOT_OPEN, NO_SHEET, SHEET_FAILED),
        summary = { s -> "Delete worksheet ${sheetWords(s)} from ${s.p("Instance")}" },
    )) {
        val wb = book(this)
        val s = findSheet(this, wb, "FindBy", "Name", "Index")
        if (wb.sheets.count { !it.chart && it.sheetAttrs.isBlank() } <= 1 && !s.chart && s.sheetAttrs.isBlank()) throw RpaError(SHEET_FAILED.code, "A workbook needs at least one visible worksheet; '${s.name}' is the last one.")
        wb.removeSheet(s)
    }

    val copySheet = action(ActionSpec(
        id = "Excel.CopySheet", name = "Copy worksheet", group = GROUP, subgroup = SHEETS, icon = "copy",
        description = "Copies a worksheet (values, formulas and formatting) into the same workbook or another open one.",
        params = listOf(instance()) + sheetParams(verb = "Find") + listOf(
            ParamSpec("Target", "Into workbook", ParamType.General, "The workbook to put the copy in (it can be the same one)", default = "%Workbook%"),
            ParamSpec("NewName", "Name of the copy", ParamType.Text, "Empty = the same name with (2)", optional = true),
            ParamSpec("Position", "Put the copy as", ParamType.Choice, "Where the copy goes", default = "Last", options = listOf(Option("First", "The first worksheet"), Option("Last", "The last worksheet"))),
        ),
        errors = listOf(NOT_OPEN, NO_SHEET, SHEET_EXISTS, SHEET_FAILED),
        summary = { s -> "Copy worksheet ${sheetWords(s)} into ${s.p("Target")}" + if (s["NewName"].isNotBlank()) " as ${s.p("NewName")}" else "" },
    )) {
        val wb = book(this)
        val src = findSheet(this, wb, "FindBy", "Name", "Index")
        if (src.chart) throw RpaError(SHEET_FAILED.code, "'${src.name}' is a chart sheet; only worksheets can be copied.")
        val target = book(this, "Target")
        val name = text("NewName").trim().let { if (it.isEmpty()) uniqueSheetName(target, src.name.take(27)) else checkNewName(target, it) }
        val copy = XlsxFile.copySheet(src, name)
        // Formulas copied into another workbook that point at their own sheet keep working; the rest stay as written.
        val idx = if (raw("Position") == "First") 0 else target.sheets.size
        target.addSheet(copy, idx)
        target.active = idx
    }

    // endregion

    val all: List<RpaAction> = listOf(
        setActiveSheet, addSheet, firstFree, columnName, activeSheet, allSheets, renameSheet, deleteSheet, copySheet,
    )
}
