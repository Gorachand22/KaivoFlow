package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.Summary
import com.kaivoflow.core.rpa.data.CsvCodec
import com.kaivoflow.core.rpa.excel.Area
import com.kaivoflow.core.rpa.excel.Cell
import com.kaivoflow.core.rpa.excel.CellError
import com.kaivoflow.core.rpa.excel.CellRefs
import com.kaivoflow.core.rpa.excel.ExcelSessions
import com.kaivoflow.core.rpa.excel.Formula
import com.kaivoflow.core.rpa.excel.Sheet
import com.kaivoflow.core.rpa.excel.Workbook
import com.kaivoflow.core.rpa.excel.XlsxFile
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asNumberOrNull
import com.kaivoflow.core.rpa.model.asText
import java.io.File
import java.io.IOException
import java.time.format.DateTimeFormatter

/**
 * What every Excel action shares: the group's names, its errors, and the helpers that read a step's workbook,
 * cells and ranges. The Excel actions are split by what they work on (files, worksheets, rows and columns, cells,
 * find and sort); each part extends this.
 */
abstract class ExcelKit {
    val GROUP = "Excel"
    val SHEETS = "Worksheets"
    val ROWS = "Rows and columns"
    val CELLS = "Cells"
    val FIND = "Find, sort and filter"

    protected val KIND = "Excel workbook"

    val NOT_OPEN = ErrorSpec("ExcelInstanceError", "No open workbook", "The step's workbook isn't open (add Open Excel file first) or was closed.")
    val NOT_FOUND = ErrorSpec("DocumentNotFoundError", "File not found", "There is no workbook at that path, or no open workbook with that name.")
    val OPEN_FAILED = ErrorSpec("OpenDocumentError", "Couldn't open the file", "The file isn't a workbook, is damaged, is password-protected or in the old .xls format.")
    val SAVE_FAILED = ErrorSpec("SaveExcelError", "Couldn't save", "The file couldn't be written (no permission, storage full, or the workbook is read-only).")
    val NO_SHEET = ErrorSpec("WorksheetNotFoundError", "Worksheet not found", "No worksheet has that name or number.")
    val SHEET_EXISTS = ErrorSpec("WorksheetAlreadyExistsError", "Worksheet name taken", "Another worksheet already has that name.")
    val SHEET_FAILED = ErrorSpec("WorksheetError", "Worksheet change failed", "The worksheet couldn't be added, renamed, copied or deleted.")
    val READ_FAILED = ErrorSpec("ReadCellsError", "Couldn't read the cells", "The cells, named cells or table couldn't be read.")
    val WRITE_FAILED = ErrorSpec("WriteToExcelError", "Couldn't write the cells", "The value couldn't be written there.")
    val NO_NAME = ErrorSpec("NamedCellNotFoundError", "Named cells not found", "The workbook has no named cell, range or table with that name.")
    val NO_COLUMN = ErrorSpec("ColumnNotFoundError", "Column not found", "No column has that header or letter in the range.")
    val NO_CLIP = ErrorSpec("PasteCellsError", "Nothing copied", "Copy cells hasn't copied anything yet.")
    val LOOKUP_FAILED = ErrorSpec("LookupRangeError", "Lookup failed", "Nothing in the range fits the value (the values must be sorted from small to large).")

    // region Shared parameters and helpers

    protected fun instance() = ParamSpec("Instance", "Workbook", ParamType.General, "The open workbook, from Open Excel file", default = "%Workbook%")

    protected fun colParam(key: String, label: String, help: String = "A letter like C, or a number like 3", visible: Map<String, Set<String>> = emptyMap(), default: String? = null, optional: Boolean = false) =
        ParamSpec(key, label, ParamType.Text, help, default = default, visibleWhen = visible, optional = optional)

    protected fun rowParam(key: String, label: String, help: String = "Row number; the first row is 1", visible: Map<String, Set<String>> = emptyMap(), default: String? = null) =
        ParamSpec(key, label, ParamType.Number, help, default = default, visibleWhen = visible)

    protected fun rangeParams(visible: Map<String, Set<String>>, prefix: String = "") = listOf(
        colParam("${prefix}StartColumn", "Start column", visible = visible, default = "A"),
        rowParam("${prefix}StartRow", "Start row", visible = visible, default = "1"),
        colParam("${prefix}EndColumn", "End column", visible = visible),
        rowParam("${prefix}EndRow", "End row", visible = visible),
    )

    protected fun nameParam(key: String = "CellName", visible: Map<String, Set<String>>, label: String = "Name") =
        ParamSpec(key, label, ParamType.Text, "A named cell or range in the workbook, or a table's name", visibleWhen = visible)

    protected fun bookValue(id: String, wb: Workbook) = RpaValue.Obj(linkedMapOf(
        "Id" to RpaValue.Text(id),
        "Path" to RpaValue.Text(wb.file?.path.orEmpty()),
        "Name" to RpaValue.Text(wb.file?.name ?: "New workbook"),
        "Sheets" to RpaValue.Num(wb.sheets.size.toDouble()),
    ), KIND)

    /** The workbook a step names (its Workbook value or id). */
    protected fun book(ctx: ActionContext, key: String = "Instance"): Workbook {
        val v = try { ctx.value(key) } catch (e: RpaError) {
            if (e.code == "VariableNotFoundError") throw RpaError(NOT_OPEN.code, "Workbook: add Open Excel file before this step (it makes %Workbook%).") else throw e
        }
        val id = (v as? RpaValue.Obj)?.takeIf { it.kind == KIND }?.fields?.get("Id")?.asText() ?: v.asText().trim()
        if (id.isBlank()) throw RpaError(NOT_OPEN.code, "Workbook: add Open Excel file first (it makes %Workbook%).")
        return ExcelSessions.get(id) ?: throw RpaError(NOT_OPEN.code, "That workbook is closed. Open the file again.")
    }

    protected fun bookId(ctx: ActionContext, key: String = "Instance"): String {
        val v = ctx.value(key)
        return (v as? RpaValue.Obj)?.fields?.get("Id")?.asText() ?: v.asText().trim()
    }

    /** The worksheet a step works on: the workbook's active worksheet. */
    protected fun sheet(wb: Workbook): Sheet {
        val s = wb.activeSheet
        if (s.chart) throw RpaError(READ_FAILED.code, "The active sheet '${s.name}' is a chart, not a worksheet. Switch to a worksheet first.")
        return s
    }

    protected fun label(ctx: ActionContext, key: String) = ctx.spec.param(key)?.label ?: key

    protected fun col(ctx: ActionContext, key: String): Int {
        val v = ctx.value(key)
        val n = v.asNumberOrNull()
        val c = if (n != null) n.toInt().takeIf { n == Math.rint(n) } else CellRefs.colNumber(v.asText())
        if (c == null || c !in 1..CellRefs.MAX_COLS) throw RpaError.invalidInput("${label(ctx, key)}: '${v.asText()}' isn't a column. Use a letter like C or a number like 3.")
        return c
    }

    protected fun optCol(ctx: ActionContext, key: String): Int? = if (ctx.text(key).isBlank()) null else col(ctx, key)

    protected fun row(ctx: ActionContext, key: String): Int {
        val r = ctx.int(key)
        if (r !in 1..CellRefs.MAX_ROWS) throw RpaError.invalidInput("${label(ctx, key)}: rows are numbered from 1 (got $r).")
        return r
    }

    protected fun count(ctx: ActionContext, key: String): Int = ctx.int(key).also { if (it < 0) throw RpaError.invalidInput("${label(ctx, key)} can't be negative.") }

    protected fun range(ctx: ActionContext, prefix: String = ""): Area =
        Area.of(row(ctx, "${prefix}StartRow"), col(ctx, "${prefix}StartColumn"), row(ctx, "${prefix}EndRow"), col(ctx, "${prefix}EndColumn"))

    protected fun named(ctx: ActionContext, wb: Workbook, key: String = "CellName"): Pair<Sheet, Area> {
        val n = ctx.text(key).trim()
        if (n.isEmpty()) throw RpaError.invalidInput("${label(ctx, key)}: type the name of the cells.")
        return wb.named(n, wb.activeSheet) ?: throw RpaError(NO_NAME.code, "The workbook has no named cells or table called '$n'." +
            (wb.names.filter { !it.name.startsWith("_xlnm") }.map { it.name } + wb.tables.map { it.name }).takeIf { it.isNotEmpty() }?.let { " It has: ${it.take(8).joinToString(", ")}." }.orEmpty())
    }

    protected val DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    protected val DATE_ONLY = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /** A cell's content as a value: typed (numbers, true/false, dates as text), plain text, or text as shown. */
    protected fun cellValue(wb: Workbook, sheet: Sheet, r: Int, c: Int, mode: String): RpaValue {
        if (mode == "Text") return RpaValue.Text(XlsxFile.displayText(wb, sheet, r, c, formatted = false))
        if (mode == "Formatted") return RpaValue.Text(XlsxFile.displayText(wb, sheet, r, c, formatted = true))
        return when (val v = wb.valueOf(sheet, r, c)) {
            null -> RpaValue.Text("")
            is Double -> if (wb.styles.isDate(sheet.cell(r, c)?.style ?: 0)) {
                val d = Formula.dateOf(v)
                RpaValue.Text(if (d.toLocalTime().toSecondOfDay() == 0) d.format(DATE_ONLY) else d.format(DATE_TIME))
            } else RpaValue.Num(v)
            is Boolean -> RpaValue.Bool(v)
            is CellError -> RpaValue.Text(v.code)
            else -> RpaValue.Text(v.toString())
        }
    }

    protected fun isBlank(wb: Workbook, sheet: Sheet, r: Int, c: Int): Boolean = wb.valueOf(sheet, r, c).let { it == null || it == "" }

    /** The cells of [area] as a data table: headers from the first row (or Column1, Column2…), empty edges trimmed. */
    protected fun tableOf(wb: Workbook, sheet: Sheet, area0: Area, mode: String, header: Boolean, trim: Boolean, skipHidden: Boolean): RpaValue.Table {
        var area = area0
        if (trim) {
            var r2 = area.r2; var c2 = area.c2
            while (r2 > area.r1 && (area.c1..c2).all { isBlank(wb, sheet, r2, it) }) r2--
            while (c2 > area.c1 && (area.r1..r2).all { isBlank(wb, sheet, it, c2) }) c2--
            area = Area(area.r1, area.c1, r2, c2)
        }
        val rows = (area.r1..area.r2).filter { r -> !skipHidden || r == area.r1 && header || sheet.rowInfo[r]?.hidden != true }
        val grid = rows.map { r -> (area.c1..area.c2).map { c -> cellValue(wb, sheet, r, c, mode) } }
        if (header && grid.isNotEmpty()) {
            val names = CsvCodec.uniqueNames(grid[0].mapIndexed { i, v -> v.asText().trim().ifEmpty { "Column${i + 1}" } })
            return RpaValue.Table(names, grid.drop(1))
        }
        return RpaValue.Table((1..area.cols).map { "Column$it" }, grid)
    }

    /** A number when [s] is written like one (no leading zeros such as 007, no leading +), else null. */
    protected fun numberIn(s: String): Double? {
        val t = s.trim()
        if (t != s || t.isEmpty() || t.startsWith("+") || (t.length > 1 && t.startsWith("0") && !t.startsWith("0.")) || t.startsWith("-0") && t.length > 2 && !t.startsWith("-0.")) return null
        return t.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() && !t.endsWith(".") && !t.contains('e', true) }
    }

    /** Puts one value in a cell the way typing it would: numbers, TRUE/FALSE, =formulas, 'text kept as text. */
    protected fun putOne(sheet: Sheet, r: Int, c: Int, v: RpaValue) {
        val cell = sheet.cellOrNew(r, c)
        when (v) {
            is RpaValue.Num -> cell.set(v.value)
            is RpaValue.Bool -> cell.set(v.value)
            is RpaValue.Blank -> cell.set(null)
            is RpaValue.Text -> {
                val s = v.value
                when {
                    s.length > 1 && s.startsWith("=") -> { cell.set(null); cell.formula = s.substring(1) }
                    s.startsWith("'") -> cell.set(s.substring(1))
                    s.isEmpty() -> cell.set(null)
                    s.equals("TRUE", true) -> cell.set(true)
                    s.equals("FALSE", true) -> cell.set(false)
                    else -> cell.set(numberIn(s) ?: s)
                }
            }
            else -> cell.set(v.asText())
        }
        if (cell.isEmpty && cell.style == 0) sheet.remove(r, c)
    }

    /** Writes a value at (r, c): a table fills right and down, a list fills down, a row fills right. */
    protected fun put(wb: Workbook, sheet: Sheet, r: Int, c: Int, v: RpaValue) {
        when (v) {
            is RpaValue.Table -> v.rows.forEachIndexed { i, row -> row.forEachIndexed { j, x -> putOne(sheet, r + i, c + j, x) } }
            is RpaValue.ListV -> v.items.forEachIndexed { i, x ->
                when (x) {
                    is RpaValue.ListV -> x.items.forEachIndexed { j, y -> putOne(sheet, r + i, c + j, y) }
                    is RpaValue.Row -> x.cells.forEachIndexed { j, y -> putOne(sheet, r + i, c + j, y) }
                    else -> putOne(sheet, r + i, c, x)
                }
            }
            is RpaValue.Row -> v.cells.forEachIndexed { j, x -> putOne(sheet, r, c + j, x) }
            else -> putOne(sheet, r, c, v)
        }
        wb.changed()
    }

    protected fun guard(code: String, what: String, body: () -> Unit) {
        try { body() } catch (e: RpaError) { throw e } catch (e: IOException) { throw RpaError(code, "$what: ${e.message}") } catch (e: RuntimeException) { throw RpaError(code, "$what: ${e.message ?: e.javaClass.simpleName}") }
    }

    protected fun checkWritable(wb: Workbook) {
        if (wb.readOnly) throw RpaError(SAVE_FAILED.code, "This workbook was opened read-only. Use Save as to save a copy.")
    }

    protected val FORMATS = listOf(
        Option("Default", "From the file name (.xlsx, .xlsm or .csv)"), Option("Xlsx", "Excel workbook (.xlsx)"),
        Option("Xlsm", "Workbook with macros kept (.xlsm)"), Option("Csv", "CSV text, active sheet only (.csv)"),
    )

    protected fun saveTo(ctx: ActionContext, wb: Workbook, pathKey: String?, formatKey: String) {
        var file = if (pathKey == null) wb.file ?: throw RpaError(SAVE_FAILED.code, "This workbook is new and has no file yet. Choose Save as and give it a path like Download/report.xlsx.")
            else Files.one(ctx, pathKey, label(ctx, pathKey))
        if (pathKey == null) checkWritable(wb)
        val ext = when (ctx.raw(formatKey)) { "Xlsx" -> "xlsx"; "Xlsm" -> "xlsm"; "Csv" -> "csv"; else -> null }
        if (ext != null && !file.extension.equals(ext, true)) file = File(file.parentFile, file.nameWithoutExtension + "." + ext)
        if (file.extension.lowercase() !in setOf("xlsx", "xlsm", "csv", "tsv", "txt")) file = File(file.path + ".xlsx")
        if (file.isDirectory) throw RpaError(SAVE_FAILED.code, "'${file.name}' is a folder; add a file name like report.xlsx.")
        guard(SAVE_FAILED.code, "Couldn't save '${file.name}'") { XlsxFile.save(wb, file) }
        if (pathKey != null && !file.extension.equals("csv", true)) { wb.file = file; wb.readOnly = false }
        ctx.device().fileChanged(file.path)
    }

    protected fun findSheet(ctx: ActionContext, wb: Workbook, byKey: String, nameKey: String, indexKey: String): Sheet =
        if (ctx.raw(byKey) == "Index") {
            val i = ctx.int(indexKey)
            wb.sheets.getOrNull(i - 1) ?: throw RpaError(NO_SHEET.code, "There is no worksheet number $i (the workbook has ${wb.sheets.size}).")
        } else {
            val n = ctx.text(nameKey)
            wb.sheet(n) ?: throw RpaError(NO_SHEET.code, "There is no worksheet called '$n'. The workbook has: ${wb.sheets.joinToString(", ") { it.name }}.")
        }

    protected fun sheetParams(prefix: String = "", verb: String) = listOf(
        ParamSpec("${prefix}FindBy", "$verb worksheet by", ParamType.Choice, "Find the worksheet by its name or its position", default = "Name", options = listOf(Option("Name", "Name"), Option("Index", "Position (1 = first)"))),
        ParamSpec("${prefix}Name", "Worksheet name", ParamType.Text, "Like Sheet1", visibleWhen = mapOf("${prefix}FindBy" to setOf("Name"))),
        ParamSpec("${prefix}Index", "Worksheet number", ParamType.Number, "1 is the first worksheet, 2 the second…", default = "1", visibleWhen = mapOf("${prefix}FindBy" to setOf("Index"))),
    )

    protected fun sheetWords(s: Summary, prefix: String = "") = if (s["${prefix}FindBy"] == "Index") "number ${s.p("${prefix}Index")}" else s.p("${prefix}Name")

    protected fun uniqueSheetName(wb: Workbook, base: String): String {
        if (wb.sheet(base) == null) return base
        var i = 2
        while (wb.sheet("$base ($i)") != null) i++
        return "$base ($i)"
    }

    protected fun checkNewName(wb: Workbook, name: String, except: Sheet? = null): String {
        val n = name.trim()
        Workbook.checkSheetName(n)?.let { throw RpaError(SHEET_FAILED.code, "Worksheet name '$n': $it.") }
        wb.sheet(n)?.let { if (it !== except) throw RpaError(SHEET_EXISTS.code, "There's already a worksheet called '${it.name}'.") }
        return n
    }

    /** The column [ref] names inside [area]: a header in its first row, a letter, or a position (1 = first column). */
    protected fun columnIn(wb: Workbook, sheet: Sheet, area: Area, ref: String, headerRow: Boolean): Int {
        val t = ref.trim()
        if (t.isEmpty()) throw RpaError.invalidInput("Say which column (its header, a letter like B, or its position like 2).")
        if (headerRow || CellRefs.colNumber(t) == null && t.toIntOrNull() == null) {
            for (c in area.c1..area.c2) if (XlsxFile.displayText(wb, sheet, area.r1, c, formatted = true).trim().equals(t, true)) return c
            if (headerRow && CellRefs.colNumber(t) == null && t.toIntOrNull() == null) throw RpaError(NO_COLUMN.code, "No column has the header '$t'.")
        }
        t.toIntOrNull()?.let { p -> if (p in 1..area.cols) return area.c1 + p - 1 else throw RpaError(NO_COLUMN.code, "Column position $p is outside the range (it has ${area.cols} columns).") }
        val c = CellRefs.colNumber(t) ?: throw RpaError(NO_COLUMN.code, "No column has the header '$t'.")
        if (c !in area.c1..area.c2) throw RpaError(NO_COLUMN.code, "Column $t is outside the range ${area.ref()}.")
        return c
    }

    // endregion
}

/** Continuing a pattern into more cells, the way dragging a spreadsheet's fill handle does. */
internal object ExcelFill {
    private val LISTS: List<List<String>> = listOf(
        listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"),
        listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"),
        listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"),
        listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"),
    )
    private val TRAILING_NUMBER = Regex("""^(.*?)(\d+)$""")

    fun fill(wb: Workbook, s: Sheet, src: Area, dest: Area) {
        val down = dest.r2 > src.r2 || dest.c2 == src.c2
        val lines = if (down) (src.c1..src.c2).map { c -> (src.r1..src.r2).map { r -> r to c } } else (src.r1..src.r2).map { r -> (src.c1..src.c2).map { c -> r to c } }
        for (line in lines) {
            val cells = line.map { (r, c) -> s.cell(r, c) }
            val n = cells.size
            val total = if (down) dest.rows else dest.cols
            val numbers = cells.map { it?.takeIf { c -> c.formula == null }?.value as? Double }
            val step: Double? = when {
                numbers.all { it != null } && n >= 2 -> (numbers.last()!! - numbers.first()!!) / (n - 1)
                n == 1 && numbers[0] != null && wb.styles.isDate(cells[0]?.style ?: 0) -> 1.0
                else -> null
            }
            for (k in n until total) {
                val (r, c) = if (down) line[0].first + k to line[0].second else line[0].first to line[0].second + k
                val proto = cells[k % n]
                val target = s.cellOrNew(r, c)
                target.style = proto?.style ?: 0
                when {
                    step != null -> target.set(numbers.last()!! + step * (k - n + 1))
                    proto == null -> target.set(null)
                    proto.formula != null -> { val (pr, pc) = line[k % n]; target.set(null); target.formula = Formula.shift(proto.formula!!, r - pr, c - pc) }
                    proto.value is String -> target.set(next(cells, k, n) ?: proto.value)
                    else -> target.set(proto.value)
                }
                if (target.isEmpty && target.style == 0) s.remove(r, c)
            }
        }
        wb.changed()
    }

    /** The k-th item of a text pattern: day/month names continue, "Item 3" counts on; null = repeat the cell. */
    private fun next(cells: List<Cell?>, k: Int, n: Int): String? {
        val texts = cells.map { it?.value as? String }
        if (texts.any { it == null }) return null
        val last = texts.last()!!
        for (list in LISTS) {
            val idx = texts.map { t -> list.indexOfFirst { it.equals(t, true) } }
            if (idx.all { it >= 0 }) {
                val stepI = if (n >= 2) idx[n - 1] - idx[n - 2] else 1
                val v = list[Math.floorMod(idx.last() + stepI * (k - n + 1), list.size)]
                return when { last.all { it.isUpperCase() } -> v.uppercase(); last.first().isLowerCase() -> v.lowercase(); else -> v }
            }
        }
        val ms = texts.map { TRAILING_NUMBER.find(it!!) }
        if (ms.all { it != null } && ms.map { it!!.groupValues[1] }.distinct().size == 1) {
            val nums = ms.map { it!!.groupValues[2].toLong() }
            val stepN = if (n >= 2) nums[n - 1] - nums[n - 2] else 1
            val width = ms.last()!!.groupValues[2].length
            val v = nums.last() + stepN * (k - n + 1)
            val digits = if (ms.last()!!.groupValues[2].startsWith("0")) v.toString().padStart(width, '0') else v.toString()
            return ms.last()!!.groupValues[1] + digits
        }
        return null
    }
}
