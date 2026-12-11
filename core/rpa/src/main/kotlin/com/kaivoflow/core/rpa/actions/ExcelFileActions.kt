package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.excel.Area
import com.kaivoflow.core.rpa.excel.Cell
import com.kaivoflow.core.rpa.excel.ExcelSessions
import com.kaivoflow.core.rpa.excel.Workbook
import com.kaivoflow.core.rpa.excel.XlsxFile
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import java.io.File
import java.io.IOException

/** Excel: open, save and close workbooks, and read and write cells. */
object ExcelFileActions : ExcelKit() {
    // region Open, save, close

    val open = action(ActionSpec(
        id = "Excel.Open", name = "Open Excel file", group = GROUP, icon = "sheets",
        description = "Opens a spreadsheet (.xlsx, .xlsm or .csv) so later steps can read and change it, or starts a new empty workbook.",
        params = listOf(
            ParamSpec("Mode", "Open", ParamType.Choice, "A new empty workbook, or a file on the phone", default = "File", options = listOf(
                Option("New", "A new empty workbook"), Option("File", "This file"),
            )),
            ParamSpec("Path", "File", ParamType.FilePath, "Like Download/sales.xlsx", visibleWhen = mapOf("Mode" to setOf("File"))),
            ParamSpec("ReadOnly", "Open read-only", ParamType.Bool, "On: Save is blocked so the file can't be changed by mistake (Save as still works)", default = "False", advanced = true, visibleWhen = mapOf("Mode" to setOf("File"))),
        ),
        outputs = listOf(OutputSpec("Instance", "Workbook", "Excel workbook", "The open workbook; give it to the other Excel steps")),
        errors = listOf(NOT_FOUND, OPEN_FAILED, FileErrors.ACCESS),
        summary = { s -> (if (s["Mode"] == "New") "Start a new workbook" else "Open ${s.p("Path")}" + if (s.bool("ReadOnly")) " read-only" else "") + s.store("Instance") },
    )) {
        val wb = if (raw("Mode") == "New") XlsxFile.blank() else {
            val f = Files.one(this, "Path", "File")
            if (!f.isFile) throw RpaError(NOT_FOUND.code, "There is no file '${f.path}'.")
            try { XlsxFile.open(f) } catch (e: XlsxFile.FormatError) { throw RpaError(OPEN_FAILED.code, "Couldn't open '${f.name}': ${e.message}") }
            catch (e: IOException) { throw RpaError(OPEN_FAILED.code, "Couldn't open '${f.name}': ${e.message}") }
            catch (e: RuntimeException) { throw RpaError(OPEN_FAILED.code, "'${f.name}' couldn't be read; it may be damaged (${e.message}).") }
        }
        wb.readOnly = raw("Mode") != "New" && bool("ReadOnly")
        output("Instance", bookValue(ExcelSessions.add(wb), wb))
    }

    val attach = action(ActionSpec(
        id = "Excel.Attach", name = "Use open Excel file", group = GROUP, icon = "link",
        description = "Picks up a workbook that's already open (by this flow or a flow that ran this one), by its file name.",
        params = listOf(ParamSpec("DocumentName", "File name or path", ParamType.Text, "Like sales.xlsx or Download/sales.xlsx")),
        outputs = listOf(OutputSpec("Instance", "Workbook", "Excel workbook", "The open workbook")),
        errors = listOf(NOT_FOUND),
        summary = { s -> "Use the open workbook ${s.p("DocumentName")}" + s.store("Instance") },
    )) {
        val n = text("DocumentName")
        val (id, wb) = ExcelSessions.find(n) ?: throw RpaError(NOT_FOUND.code, "No workbook called '$n' is open. Open it with Open Excel file first.")
        output("Instance", bookValue(id, wb))
    }

    val save = action(ActionSpec(
        id = "Excel.Save", name = "Save Excel file", group = GROUP, icon = "save",
        description = "Saves the workbook to its file, or to a new file (Save as) in .xlsx, .xlsm or .csv.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Save", ParamType.Choice, "Keep the same file, or save to another one", default = "Save", options = listOf(Option("Save", "Save"), Option("SaveAs", "Save as"))),
            ParamSpec("Format", "File type", ParamType.Choice, "What kind of file to write", default = "Default", options = FORMATS, visibleWhen = mapOf("Mode" to setOf("SaveAs"))),
            ParamSpec("Path", "Save as", ParamType.FilePath, "Like Download/report.xlsx; an existing file is replaced", visibleWhen = mapOf("Mode" to setOf("SaveAs"))),
        ),
        errors = listOf(NOT_OPEN, SAVE_FAILED, FileErrors.ACCESS),
        summary = { s -> if (s["Mode"] == "SaveAs") "Save workbook ${s.p("Instance")} as ${s.p("Path")}" else "Save workbook ${s.p("Instance")}" },
    )) {
        val wb = book(this)
        saveTo(this, wb, if (raw("Mode") == "SaveAs") "Path" else null, "Format")
    }

    val close = action(ActionSpec(
        id = "Excel.Close", name = "Close Excel file", group = GROUP, icon = "close",
        description = "Closes the workbook, saving it first if you like. Later steps can't use it until it's opened again.",
        params = listOf(
            instance(),
            ParamSpec("Mode", "Before closing", ParamType.Choice, "Whether to save first", default = "DoNotSave", options = listOf(
                Option("DoNotSave", "Don't save"), Option("Save", "Save"), Option("SaveAs", "Save as"),
            )),
            ParamSpec("Format", "File type", ParamType.Choice, "What kind of file to write", default = "Default", options = FORMATS, visibleWhen = mapOf("Mode" to setOf("SaveAs"))),
            ParamSpec("Path", "Save as", ParamType.FilePath, "Like Download/report.xlsx", visibleWhen = mapOf("Mode" to setOf("SaveAs"))),
        ),
        errors = listOf(NOT_OPEN, SAVE_FAILED, FileErrors.ACCESS),
        summary = { s -> when (s["Mode"]) { "Save" -> "Save and close workbook ${s.p("Instance")}"; "SaveAs" -> "Save workbook ${s.p("Instance")} as ${s.p("Path")} and close it"; else -> "Close workbook ${s.p("Instance")} without saving" } },
    )) {
        val wb = book(this)
        when (raw("Mode")) { "Save" -> saveTo(this, wb, null, "Format"); "SaveAs" -> saveTo(this, wb, "Path", "Format") }
        ExcelSessions.close(bookId(this))
    }

    // endregion

    // region Read and write

    private val READ_MODES = listOf(
        Option("Cell", "One cell"), Option("Range", "A range of cells"), Option("All", "Everything on the worksheet"),
        Option("Named", "Named cells or a table"), Option("Selection", "The selected cells"),
    )

    val read = action(ActionSpec(
        id = "Excel.Read", name = "Read from worksheet", group = GROUP, icon = "table",
        description = "Reads one cell, a range, named cells or the whole active worksheet. One cell gives its value; more give a data table.",
        params = listOf(
            instance(),
            ParamSpec("ReadMode", "Read", ParamType.Choice, "What to read", default = "Cell", options = READ_MODES),
            colParam("StartColumn", "Column", visible = mapOf("ReadMode" to setOf("Cell")), default = "A"),
            rowParam("StartRow", "Row", visible = mapOf("ReadMode" to setOf("Cell")), default = "1"),
            colParam("RangeStartColumn", "Start column", visible = mapOf("ReadMode" to setOf("Range")), default = "A"),
            rowParam("RangeStartRow", "Start row", visible = mapOf("ReadMode" to setOf("Range")), default = "1"),
            colParam("EndColumn", "End column", visible = mapOf("ReadMode" to setOf("Range"))),
            rowParam("EndRow", "End row", visible = mapOf("ReadMode" to setOf("Range"))),
            nameParam(visible = mapOf("ReadMode" to setOf("Named"))),
            ParamSpec("ContentMode", "Get the content as", ParamType.Choice, "Typed: numbers stay numbers. Plain text: everything as text. As shown: the text the cell displays (with ₹, %, dates as formatted).", default = "Typed", options = listOf(
                Option("Typed", "Typed values"), Option("Text", "Plain text"), Option("Formatted", "Text as shown"),
            ), advanced = true),
            ParamSpec("FirstLineIsHeader", "First row has column names", ParamType.Bool, "On: the first row names the table's columns and isn't read as data", default = "False", advanced = true, visibleWhen = mapOf("ReadMode" to setOf("Range", "All", "Named", "Selection"))),
            ParamSpec("TrimEmpty", "Leave out empty columns on the right and empty rows at the bottom", ParamType.Bool, "Handy when the range is bigger than the data", default = "True", advanced = true, visibleWhen = mapOf("ReadMode" to setOf("Range", "Named", "Selection"))),
            ParamSpec("SkipHidden", "Skip rows hidden by a filter", ParamType.Bool, "On: only the rows a filter shows are read", default = "False", advanced = true, visibleWhen = mapOf("ReadMode" to setOf("Range", "All", "Named", "Selection"))),
        ),
        outputs = listOf(OutputSpec("Data", "ExcelData", "Value or data table", "The cell's value, or the cells as a data table")),
        errors = listOf(NOT_OPEN, READ_FAILED, NO_NAME),
        summary = { s ->
            val what = when (s["ReadMode"]) {
                "Cell" -> "cell ${s.p("StartColumn")}${s.p("StartRow")}"
                "Range" -> "cells ${s.p("RangeStartColumn")}${s.p("RangeStartRow")} to ${s.p("EndColumn")}${s.p("EndRow")}"
                "All" -> "the whole worksheet"
                "Named" -> "the cells named ${s.p("CellName")}"
                else -> "the selected cells"
            }
            "Read $what from ${s.p("Instance")}" + s.store("Data")
        },
    )) {
        val wb = book(this)
        val mode = raw("ContentMode").ifBlank { "Typed" }
        val header = bool("FirstLineIsHeader"); val trim = bool("TrimEmpty"); val skip = bool("SkipHidden")
        guardRead {
            when (raw("ReadMode")) {
                "Cell" -> { val s = sheet(wb); output("Data", cellValue(wb, s, row(this, "StartRow"), col(this, "StartColumn"), mode)) }
                "Range" -> {
                    val s = sheet(wb)
                    val a = Area.of(row(this, "RangeStartRow"), col(this, "RangeStartColumn"), row(this, "EndRow"), col(this, "EndColumn"))
                    output("Data", tableOf(wb, s, a, mode, header, trim, skip))
                }
                "All" -> {
                    val s = sheet(wb)
                    val used = s.usedArea()
                    output("Data", if (used == null) RpaValue.Table(emptyList(), emptyList()) else tableOf(wb, s, Area(1, 1, used.r2, used.c2), mode, header, false, skip))
                }
                "Named" -> {
                    val (s, a) = named(this, wb)
                    output("Data", if (a.rows == 1 && a.cols == 1 && !header) cellValue(wb, s, a.r1, a.c1, mode) else tableOf(wb, s, a, mode, header, trim, skip))
                }
                else -> {
                    val s = sheet(wb); val a = s.selection
                    output("Data", if (a.rows == 1 && a.cols == 1 && !header) cellValue(wb, s, a.r1, a.c1, mode) else tableOf(wb, s, a, mode, header, trim, skip))
                }
            }
        }
    }

    private inline fun guardRead(body: () -> Unit) {
        try { body() } catch (e: RpaError) { throw e } catch (e: RuntimeException) { throw RpaError(READ_FAILED.code, "Couldn't read the cells: ${e.message ?: e.javaClass.simpleName}") }
    }

    val write = action(ActionSpec(
        id = "Excel.Write", name = "Write to worksheet", group = GROUP, icon = "edit",
        description = "Writes a value into a cell of the active worksheet. A data table fills cells to the right and down, a list fills cells down. Text starting with = becomes a formula.",
        params = listOf(
            instance(),
            ParamSpec("Value", "Value to write", ParamType.General, "Text, a number, =A1+B1, or a variable holding a list or data table"),
            ParamSpec("WriteMode", "Write into", ParamType.Choice, "Where to write", default = "Cell", options = listOf(
                Option("Cell", "This cell"), Option("Active", "The active cell"), Option("Named", "Named cells"),
            )),
            colParam("Column", "Column", visible = mapOf("WriteMode" to setOf("Cell")), default = "A"),
            rowParam("Row", "Row", visible = mapOf("WriteMode" to setOf("Cell")), default = "1"),
            nameParam(visible = mapOf("WriteMode" to setOf("Named"))),
            ParamSpec("FillRange", "Fill every named cell with the value", ParamType.Bool, "On: the same value goes into every cell of the named range. Off: it starts at the first cell.", default = "False", visibleWhen = mapOf("WriteMode" to setOf("Named"))),
        ),
        errors = listOf(NOT_OPEN, WRITE_FAILED, NO_NAME, SAVE_FAILED),
        summary = { s ->
            val where = when (s["WriteMode"]) { "Active" -> "the active cell"; "Named" -> "the cells named ${s.p("CellName")}"; else -> "cell ${s.p("Column")}${s.p("Row")}" }
            "Write ${s.p("Value")} into $where of ${s.p("Instance")}"
        },
    )) {
        val wb = book(this)
        checkWritable(wb)
        val v = value("Value")
        guard(WRITE_FAILED.code, "Couldn't write") {
            when (raw("WriteMode")) {
                "Active" -> { val s = sheet(wb); put(wb, s, s.activeRow, s.activeCol, v) }
                "Named" -> {
                    val (s, a) = named(this, wb)
                    if (bool("FillRange")) { for (r in a.r1..a.r2) for (c in a.c1..a.c2) putOne(s, r, c, v); wb.changed() } else put(wb, s, a.r1, a.c1, v)
                }
                else -> { val s = sheet(wb); put(wb, s, row(this, "Row"), col(this, "Column"), v) }
            }
        }
    }

    // endregion

    val all: List<RpaAction> = listOf(
        open, attach, save, close, read, write,
    )
}
