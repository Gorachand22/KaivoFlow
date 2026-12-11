package com.kaivoflow.core.rpa.excel

import com.kaivoflow.core.rpa.data.CsvCodec
import com.kaivoflow.core.rpa.model.formatNumber
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.util.TreeMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Reads and writes spreadsheet files: Excel workbooks (.xlsx, .xlsm) and CSV. Everything in a workbook this
 * doesn't edit (pictures, charts, macros, page setup, conditional formatting…) is written back unchanged.
 */
object XlsxFile {
    class FormatError(message: String) : IOException(message)

    private const val NS_MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val NS_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val REL_BASE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val CT_SHEET = "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"
    private const val CT_SST = "application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"
    private const val CT_STYLES = "application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"
    private const val CT_MAIN = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"
    private const val CT_MAIN_MACRO = "application/vnd.ms-excel.sheet.macroEnabled.main+xml"
    private const val MAX_BYTES = 200L * 1024 * 1024

    private fun isCsv(f: File) = f.extension.lowercase() in setOf("csv", "txt", "tsv")

    // region Blank workbook

    fun blank(sheetName: String = "Sheet1"): Workbook {
        val wb = Workbook()
        wb.parts["[Content_Types].xml"] = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="$CT_MAIN"/><Override PartName="/xl/styles.xml" ContentType="$CT_STYLES"/></Types>""".toByteArray()
        wb.parts["_rels/.rels"] = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$REL_BASE/officeDocument" Target="xl/workbook.xml"/></Relationships>""".toByteArray()
        wb.parts["xl/workbook.xml"] = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="$NS_MAIN" xmlns:r="$NS_REL"><bookViews><workbookView activeTab="0"/></bookViews><sheets></sheets><calcPr calcId="191029" fullCalcOnLoad="1"/></workbook>""".toByteArray()
        wb.parts["xl/_rels/workbook.xml.rels"] = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rIdStyles" Type="$REL_BASE/styles" Target="styles.xml"/></Relationships>""".toByteArray()
        wb.parts["xl/styles.xml"] = Styles.BLANK.toByteArray()
        wb.styles = Styles(Styles.BLANK)
        wb.sheets += newSheet(sheetName)
        return wb
    }

    fun newSheet(name: String) = Sheet(name).apply {
        head = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="$NS_MAIN" xmlns:r="$NS_REL"><dimension ref="A1"/><sheetViews><sheetView workbookViewId="0"/></sheetViews><sheetFormatPr defaultRowHeight="15"/>"""
        tail = """<pageMargins left="0.7" right="0.7" top="0.75" bottom="0.75" header="0.3" footer="0.3"/></worksheet>"""
    }

    /** A copy of [src] named [name] for any workbook: links to pictures, comments and tables stay behind. */
    fun copySheet(src: Sheet, name: String): Sheet {
        val s = Sheet(name)
        src.copyInto(s)
        val strip = Regex("""<(?:\w+:)?(drawing|legacyDrawing|legacyDrawingHF|drawingHF|picture)\b[^>]*/>|<(?:\w+:)?(oleObjects|controls|tableParts|hyperlinks)\b.*?</(?:\w+:)?\2>|<(?:\w+:)?(tableParts|hyperlinks)\b[^>]*/>""", RegexOption.DOT_MATCHES_ALL)
        s.head = src.head.replace(Regex("""\stabSelected="[^"]*""""), "").replace(strip, "")
        s.tail = src.tail.replace(strip, "")
        s.prefix = src.prefix
        s.sheetAttrs = src.sheetAttrs.replace(Regex("""\sstate="[^"]*""""), "")
        return s
    }

    // endregion

    // region Reading

    fun open(file: File): Workbook {
        if (file.length() > MAX_BYTES) throw FormatError("The file is too big to open on the phone (over 200 MB).")
        val bytes = file.readBytes()
        val wb = if (isCsv(file)) readCsv(String(bytes, Charsets.UTF_8).removePrefix("﻿"), file.nameWithoutExtension) else read(bytes, file.extension.lowercase())
        wb.file = file
        return wb
    }

    private fun readCsv(text: String, name: String): Workbook {
        val firstLine = text.lineSequence().firstOrNull().orEmpty()
        val sep = listOf(",", ";", "\t").maxByOrNull { s -> firstLine.split(s).size } ?: ","
        val wb = blank(Workbook.checkSheetName(name)?.let { "Sheet1" } ?: name.take(31))
        val sheet = wb.sheets[0]
        CsvCodec.parse(text, sep).forEachIndexed { r, row ->
            row.forEachIndexed { c, v -> if (v.isNotEmpty()) sheet.cellOrNew(r + 1, c + 1).value = csvNumber(v) ?: v }
        }
        return wb
    }

    /** A CSV field as a number, unless it only looks like one (leading zeros like 007, a leading +). */
    private fun csvNumber(v: String): Double? {
        if (v != v.trim() || v.startsWith("+") || (v.length > 1 && v.startsWith("0") && !v.startsWith("0."))) return null
        return v.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
    }

    private class Rel(val id: String, val type: String, val target: String, val external: Boolean)

    private fun dirOf(part: String) = part.substringBeforeLast('/', "")
    private fun relsPathOf(part: String) = (if (dirOf(part).isEmpty()) "" else dirOf(part) + "/") + "_rels/" + part.substringAfterLast('/') + ".rels"

    private fun resolve(base: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = (if (base.isEmpty()) emptyList() else base.split('/')).toMutableList()
        for (p in target.split('/')) when (p) { ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex); ".", "" -> {}; else -> parts += p }
        return parts.joinToString("/")
    }

    private fun rels(parts: Map<String, ByteArray>, part: String): List<Rel> {
        val xml = parts[relsPathOf(part)]?.toString(Charsets.UTF_8) ?: return emptyList()
        return Regex("""<(?:\w+:)?Relationship\b[^>]*>""").findAll(xml).map { m ->
            val a = Xml.attrs(m.value)
            val ext = a["TargetMode"].equals("External", true)
            Rel(a["Id"].orEmpty(), a["Type"].orEmpty(), if (ext) a["Target"].orEmpty() else resolve(dirOf(part), a["Target"].orEmpty()), ext)
        }.toList()
    }

    private fun read(bytes: ByteArray, ext: String): Workbook {
        if (bytes.size >= 4 && bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() && bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte()) {
            throw FormatError(if (ext == "xls") "This is the old Excel 97–2003 (.xls) format. Save it as .xlsx in a spreadsheet app, then open that."
            else "The file is locked with a password. Open it in a spreadsheet app, remove the password, and save it again.")
        }
        if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) throw FormatError("This isn't an Excel workbook (.xlsx) or CSV file.")
        val wb = Workbook()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val data = zip.readBytes()
                total += data.size
                if (total > MAX_BYTES * 3) throw FormatError("The workbook is too big to open on the phone.")
                wb.parts[e.name.removePrefix("/")] = data
            }
        }
        val root = rels(wb.parts, "").firstOrNull { it.type.endsWith("/officeDocument") }?.target ?: "xl/workbook.xml"
        val wbXml = wb.parts[root]?.toString(Charsets.UTF_8) ?: throw FormatError("This file has no workbook inside; it may be damaged.")
        wb.workbookPart = root
        val wbRels = rels(wb.parts, root)
        val strings = wbRels.firstOrNull { it.type.endsWith("/sharedStrings") }?.let { readStrings(wb.parts[it.target]) } ?: emptyList()
        wbRels.firstOrNull { it.type.endsWith("/styles") }?.let { r -> wb.parts[r.target]?.let { wb.styles = Styles(it.toString(Charsets.UTF_8)) } }

        val sc = Xml.Scanner(wbXml)
        var activeTab = 0
        while (true) {
            val t = sc.next() ?: break
            if (t.kind != Xml.Tok.START) continue
            when (t.name) {
                "workbookView" -> activeTab = Xml.attrs(t.raw)["activeTab"]?.toIntOrNull() ?: 0
                "sheet" -> {
                    val a = Xml.attrs(t.raw)
                    val rel = wbRels.firstOrNull { it.id == (a["r:id"] ?: a["id"]) }
                    val name = a["name"].orEmpty()
                    val extra = Regex("""\s(state)="[^"]*"""").findAll(t.raw).joinToString("") { it.value }
                    val sheet = if (rel != null && rel.type.endsWith("/worksheet") && wb.parts[rel.target] != null) readSheet(wb, wb.parts[rel.target]!!.toString(Charsets.UTF_8), name, strings)
                    else Sheet(name).apply { chart = true }
                    sheet.part = rel?.target.orEmpty(); sheet.relId = rel?.id.orEmpty(); sheet.sheetId = a["sheetId"]?.toIntOrNull() ?: 0; sheet.sheetAttrs = extra
                    wb.sheets += sheet
                    if (rel != null && !sheet.chart) readTables(wb, sheet, rel.target)
                }
                "definedName" -> {
                    val a = Xml.attrs(t.raw)
                    val text = if (t.selfClosing) "" else sc.textUntilEnd("definedName")
                    val extra = Regex("""\s(hidden|comment|function|vbProcedure|xlm|functionGroupId|shortcutKey|publishToServer|workbookParameter)="[^"]*"""").findAll(t.raw).joinToString("") { it.value }
                    wb.names += DefinedName(a["name"].orEmpty(), text, a["localSheetId"]?.toIntOrNull(), extra)
                }
            }
        }
        if (wb.sheets.isEmpty()) throw FormatError("The workbook has no worksheets.")
        wb.active = activeTab.coerceIn(0, wb.sheets.lastIndex).let { i -> if (wb.sheets[i].chart) wb.sheets.indexOfFirst { !it.chart }.coerceAtLeast(0) else i }
        return wb
    }

    private fun readStrings(bytes: ByteArray?): List<Pair<String, String?>> {
        val xml = bytes?.toString(Charsets.UTF_8) ?: return emptyList()
        val out = ArrayList<Pair<String, String?>>()
        val sc = Xml.Scanner(xml)
        while (true) {
            val t = sc.next() ?: break
            if (t.kind == Xml.Tok.START && t.name == "si") {
                if (t.selfClosing) { out += "" to null; continue }
                val inner = sc.skipInner("si", t.raw)
                out += textOf(inner) to inner.takeIf { Regex("<(?:\\w+:)?r[ >]").containsMatchIn(it) }
            }
        }
        return out
    }

    /** The text of an `<si>` / `<is>` body: every `<t>` outside phonetic runs. */
    private fun textOf(inner: String): String {
        val sb = StringBuilder()
        val sc = Xml.Scanner(inner)
        var inPhonetic = 0
        while (true) {
            val t = sc.next() ?: break
            if (t.kind == Xml.Tok.START && t.name == "rPh" && !t.selfClosing) inPhonetic++
            else if (t.kind == Xml.Tok.END && t.name == "rPh") inPhonetic--
            else if (t.kind == Xml.Tok.START && t.name == "t" && !t.selfClosing) { val s = sc.textUntilEnd("t"); if (inPhonetic == 0) sb.append(s) }
        }
        return sb.toString()
    }

    private fun readSheet(wb: Workbook, xml: String, name: String, strings: List<Pair<String, String?>>): Sheet {
        val sheet = Sheet(name)
        val open = Regex("""<(\w+:)?sheetData\b[^>]*?(/?)>""").find(xml)
        if (open == null) {
            val close = xml.lastIndexOf("</")
            sheet.head = xml.substring(0, close); sheet.tail = xml.substring(close)
        } else {
            sheet.prefix = open.groupValues[1]
            val closeTag = "</${sheet.prefix}sheetData>"
            val innerEnd = if (open.groupValues[2] == "/") open.range.last + 1 else xml.indexOf(closeTag, open.range.last).takeIf { it >= 0 } ?: throw FormatError("A worksheet in the file is damaged.")
            sheet.head = xml.substring(0, open.range.first)
            sheet.tail = xml.substring(if (open.groupValues[2] == "/") innerEnd else innerEnd + closeTag.length)
            if (open.groupValues[2] != "/") readCells(wb, sheet, xml, open.range.last + 1, innerEnd, strings)
        }
        // Column widths
        Regex("""<(?:\w+:)?cols\b[^>]*?(?:/>|>.*?</(?:\w+:)?cols>)""", RegexOption.DOT_MATCHES_ALL).find(sheet.head)?.let { m ->
            Regex("""<(?:\w+:)?col\b[^>]*>""").findAll(m.value).forEach { c ->
                val a = Xml.attrs(c.value).toMutableMap()
                val min = a.remove("min")?.toIntOrNull() ?: return@forEach
                val max = a.remove("max")?.toIntOrNull() ?: min
                val width = a.remove("width")?.toDoubleOrNull()
                val custom = a.remove("customWidth")
                sheet.cols += ColSpec(min, max, width?.takeIf { custom == "1" || custom == "true" || a["bestFit"] == null }, LinkedHashMap(a))
            }
            sheet.head = sheet.head.replace(m.value, "")
        }
        // Where the cursor was
        Regex("""<(?:\w+:)?selection\b[^>]*>""").find(sheet.head)?.let { m ->
            val a = Xml.attrs(m.value)
            a["activeCell"]?.let { CellRefs.parse(it) }?.let { (r, c) -> sheet.activeRow = r; sheet.activeCol = c }
            a["sqref"]?.split(' ')?.firstOrNull()?.let { Area.parse(it) }?.let { sheet.selection = it }
        }
        // Merged cells
        Regex("""<(?:\w+:)?mergeCells\b.*?</(?:\w+:)?mergeCells>""", RegexOption.DOT_MATCHES_ALL).find(sheet.tail)?.let { m ->
            Regex("""<(?:\w+:)?mergeCell\b[^>]*>""").findAll(m.value).forEach { c -> Xml.attrs(c.value)["ref"]?.let { Area.parse(it) }?.let { sheet.merges += it } }
            sheet.tail = sheet.tail.replace(m.value, "")
        }
        // Filter buttons
        Regex("""<(?:\w+:)?autoFilter\b[^>]*?(?:/>|>.*?</(?:\w+:)?autoFilter>)""", RegexOption.DOT_MATCHES_ALL).find(sheet.tail)?.let { m ->
            sheet.autoFilter = parseFilter(m.value)
            sheet.tail = sheet.tail.replace(m.value, "")
        }
        return sheet
    }

    private fun parseFilter(xml: String): AutoFilter? {
        val area = Xml.attrs(xml.substringBefore('>'))["ref"]?.let { Area.parse(it) } ?: return null
        val f = AutoFilter(area)
        Regex("""<(?:\w+:)?filterColumn\b[^>]*>(.*?)</(?:\w+:)?filterColumn>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            val col = Xml.attrs(m.value.substringBefore('>'))["colId"]?.toIntOrNull() ?: return@forEach
            val body = m.groupValues[1]
            if (body.contains("filters")) {
                f.columns[col] = ColumnFilter(values = Regex("""<(?:\w+:)?filter\b[^>]*>""").findAll(body).mapNotNull { Xml.attrs(it.value)["val"] }.toList() +
                    (if (Regex("""blank="(1|true)"""").containsMatchIn(body)) listOf("") else emptyList()))
            } else if (body.contains("customFilter")) {
                val and = Regex("""<(?:\w+:)?customFilters\b[^>]*and="(1|true)"""").containsMatchIn(body)
                f.columns[col] = ColumnFilter(conditions = Regex("""<(?:\w+:)?customFilter\b[^>]*>""").findAll(body).map { val a = Xml.attrs(it.value); (a["operator"] ?: "equal") to a["val"].orEmpty() }.toList(), and = and)
            }
        }
        f.raw = xml
        return f
    }

    private fun readTables(wb: Workbook, sheet: Sheet, sheetPart: String) {
        for (rel in rels(wb.parts, sheetPart).filter { it.type.endsWith("/table") }) {
            val xml = wb.parts[rel.target]?.toString(Charsets.UTF_8) ?: continue
            val a = Xml.attrs(Regex("""<(?:\w+:)?table\b[^>]*>""").find(xml)?.value ?: continue)
            val area = a["ref"]?.let { Area.parse(it) } ?: continue
            val t = TableDef(a["displayName"] ?: a["name"] ?: "Table", sheet, area, rel.target, xml, a["headerRowCount"]?.toIntOrNull() ?: 1, a["totalsRowCount"]?.toIntOrNull() ?: 0)
            Regex("""<(?:\w+:)?autoFilter\b[^>]*?(?:/>|>.*?</(?:\w+:)?autoFilter>)""", RegexOption.DOT_MATCHES_ALL).find(xml)?.let { t.filter = parseFilter(it.value) }
            wb.tables += t
        }
    }

    private fun readCells(wb: Workbook, sheet: Sheet, xml: String, from: Int, to: Int, strings: List<Pair<String, String?>>) {
        val sc = Xml.Scanner(xml, from, to)
        var row = 0; var col = 0
        class Shared(val text: String, val r: Int, val c: Int)
        val masters = HashMap<String, Shared>()
        val followers = ArrayList<Triple<Int, Int, String>>()
        while (true) {
            val t = sc.next() ?: break
            if (t.kind != Xml.Tok.START) continue
            when (t.name) {
                "row" -> {
                    val a = Xml.attrs(t.raw)
                    row = a["r"]?.toIntOrNull() ?: (row + 1); col = 0
                    val info = RowInfo(
                        height = a["ht"]?.toDoubleOrNull()?.takeIf { a["customHeight"] == "1" || a["customHeight"] == "true" },
                        hidden = a["hidden"] == "1" || a["hidden"] == "true",
                        style = a["s"]?.toIntOrNull()?.takeIf { a["customFormat"] == "1" || a["customFormat"] == "true" },
                    )
                    if (!info.isDefault) sheet.rowInfo[row] = info
                }
                "c" -> {
                    val a = Xml.attrs(t.raw)
                    val rc = a["r"]?.let { CellRefs.parse(it) }
                    if (rc != null) { row = rc.first; col = rc.second } else col++
                    if (row == 0) row = 1
                    val cell = Cell(style = a["s"]?.toIntOrNull() ?: 0)
                    val type = a["t"] ?: "n"
                    var raw: String? = null
                    if (!t.selfClosing) {
                        while (true) {
                            val x = sc.next() ?: break
                            if (x.kind == Xml.Tok.END && x.name == "c") break
                            if (x.kind != Xml.Tok.START) continue
                            when (x.name) {
                                "v" -> raw = if (x.selfClosing) "" else sc.textUntilEnd("v")
                                "f" -> {
                                    val fa = Xml.attrs(x.raw)
                                    val text = if (x.selfClosing) "" else sc.textUntilEnd("f")
                                    when (fa["t"]) {
                                        "shared" -> {
                                            val si = fa["si"].orEmpty()
                                            if (text.isNotEmpty()) { masters[si] = Shared(text, row, col); cell.formula = text } else followers += Triple(row, col, si)
                                        }
                                        "array" -> { cell.formula = text; cell.formulaAttrs = """t="array" ref="${fa["ref"] ?: CellRefs.name(row, col)}"""" }
                                        "dataTable" -> {}
                                        else -> if (text.isNotEmpty()) cell.formula = text
                                    }
                                }
                                "is" -> if (!x.selfClosing) raw = textOf(sc.skipInner("is", x.raw))
                            }
                        }
                    }
                    cell.value = when (type) {
                        "s" -> raw?.trim()?.toIntOrNull()?.let { strings.getOrNull(it) }?.let { (txt, rich) -> cell.rich = rich; txt }
                        "b" -> raw?.let { it.trim() == "1" || it.trim().equals("true", true) }
                        "e" -> raw?.let { CellError(it) }
                        "str", "inlineStr" -> raw
                        "d" -> raw?.let { s -> runCatching { Formula.serial(LocalDateTime.parse(s.removeSuffix("Z").let { if (it.length == 10) it + "T00:00:00" else it })) }.getOrNull() ?: s }
                        else -> raw?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
                    }
                    if (cell.value != null || cell.formula != null || cell.style != 0 || followers.lastOrNull()?.let { it.first == row && it.second == col } == true)
                        sheet.rows.getOrPut(row) { TreeMap() }[col] = cell
                }
            }
        }
        for ((r, c, si) in followers) {
            val m = masters[si] ?: continue
            sheet.cellOrNew(r, c).formula = Formula.shift(m.text, r - m.r, c - m.c)
        }
    }

    // endregion

    // region Writing

    /** Saves [wb] to [file] (.xlsx / .xlsm, or .csv for the active sheet as text). Writes a temp file first. */
    fun save(wb: Workbook, file: File) {
        file.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
        val tmp = File(file.parentFile, ".${file.name}.saving")
        try {
            if (isCsv(file)) tmp.writeText(csvOf(wb, if (file.extension.equals("tsv", true)) "\t" else ","), Charsets.UTF_8)
            else tmp.writeBytes(zipOf(wb, macro = file.extension.equals("xlsm", true)))
            if (file.exists() && !file.delete()) throw IOException("The old file couldn't be replaced (is it open somewhere?).")
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
        } finally { if (tmp.exists()) tmp.delete() }
    }

    private fun csvOf(wb: Workbook, sep: String): String {
        val sheet = wb.activeSheet
        val used = sheet.usedArea() ?: return ""
        fun esc(s: String) = if (s.contains(sep) || s.contains('"') || s.contains('\n') || s.contains('\r')) "\"" + s.replace("\"", "\"\"") + "\"" else s
        return (1..used.r2).joinToString("\r\n") { r -> (1..used.c2).joinToString(sep) { c -> esc(displayText(wb, sheet, r, c, formatted = false)) } } + "\r\n"
    }

    /** What a cell shows as text: plain (numbers as numbers) or [formatted] by its number format. */
    fun displayText(wb: Workbook, sheet: Sheet, r: Int, c: Int, formatted: Boolean): String {
        val v = wb.valueOf(sheet, r, c)
        val style = sheet.cell(r, c)?.style ?: 0
        return when (v) {
            null -> ""
            is Double -> if (formatted || wb.styles.isDate(style)) NumberFormat.format(v, wb.styles.formatOf(style)) else formatNumber(v)
            is Boolean -> if (v) "TRUE" else "FALSE"
            else -> v.toString()
        }
    }

    private fun numText(d: Double): String = if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString()

    private class StringTable {
        val list = ArrayList<Pair<String, String?>>()
        val index = HashMap<String, Int>()
        fun add(text: String, rich: String?): Int { val key = rich ?: "\u0000$text"; return index.getOrPut(key) { list += text to rich; list.lastIndex } }
        var uses = 0
    }

    private fun sheetXml(wb: Workbook, sheet: Sheet, sst: StringTable, active: Boolean): String {
        val p = sheet.prefix
        val sb = StringBuilder(sheet.head.length + sheet.tail.length + 4096)
        var head = sheet.head.replace(Regex("""\stabSelected="[^"]*""""), "")
        if (active) head = head.replaceFirst(Regex("""<((?:\w+:)?sheetView)\b"""), "<$1 tabSelected=\"1\"")
        val dim = sheet.usedArea()
        head = head.replaceFirst(Regex("""<((?:\w+:)?dimension)\b[^>]*/>"""), "<$1 ref=\"${dim?.ref() ?: "A1"}\"/>")
        sb.append(head)
        if (sheet.cols.isNotEmpty()) {
            sb.append("<${p}cols>")
            for (c in sheet.cols.sortedBy { it.min }) {
                sb.append("<${p}col min=\"${c.min}\" max=\"${c.max}\"")
                if (c.width != null) sb.append(" width=\"${numText(c.width!!)}\" customWidth=\"1\"")
                else if (!c.attrs.containsKey("width")) sb.append(" width=\"9.140625\"")
                c.attrs.forEach { (k, v) -> sb.append(' ').append(k).append("=\"").append(Xml.esc(v)).append('"') }
                sb.append("/>")
            }
            sb.append("</${p}cols>")
        }
        sb.append("<${p}sheetData>")
        val rowNums = java.util.TreeSet<Int>().apply { addAll(sheet.rows.keys); addAll(sheet.rowInfo.keys) }
        for (r in rowNums) {
            val info = sheet.rowInfo[r]
            val cells = sheet.rows[r]
            sb.append("<${p}row r=\"$r\"")
            if (info != null) {
                info.style?.let { sb.append(" s=\"$it\" customFormat=\"1\"") }
                info.height?.let { sb.append(" ht=\"${numText(it)}\" customHeight=\"1\"") }
                if (info.hidden) sb.append(" hidden=\"1\"")
            }
            if (cells.isNullOrEmpty()) { sb.append("/>"); continue }
            sb.append('>')
            for ((c, cell) in cells) {
                val v = cell.value
                if (v == null && cell.formula == null && cell.style == 0) continue
                sb.append("<${p}c r=\"").append(CellRefs.name(r, c)).append('"')
                if (cell.style != 0) sb.append(" s=\"${cell.style}\"")
                val f = cell.formula?.let { "<${p}f${cell.formulaAttrs?.let { a -> " $a" } ?: ""}>${Xml.esc(it)}</${p}f>" } ?: ""
                when {
                    v is String && cell.formula == null -> { sb.append(" t=\"s\"><${p}v>").append(sst.add(v, cell.rich)).append("</${p}v></${p}c>"); sst.uses++ }
                    v is String -> sb.append(" t=\"str\">").append(f).append("<${p}v>").append(Xml.esc(v)).append("</${p}v></${p}c>")
                    v is Boolean -> sb.append(" t=\"b\">").append(f).append("<${p}v>").append(if (v) 1 else 0).append("</${p}v></${p}c>")
                    v is CellError -> sb.append(" t=\"e\">").append(f).append("<${p}v>").append(Xml.esc(v.code)).append("</${p}v></${p}c>")
                    v is Double -> sb.append('>').append(f).append("<${p}v>").append(numText(v)).append("</${p}v></${p}c>")
                    f.isNotEmpty() -> sb.append('>').append(f).append("</${p}c>")
                    else -> sb.append("/>")
                }
            }
            sb.append("</${p}row>")
        }
        sb.append("</${p}sheetData>")
        var tail = sheet.tail
        val afterFilter = listOf("sortState", "dataConsolidate", "customSheetViews", "phoneticPr", "conditionalFormatting", "dataValidations", "hyperlinks", "printOptions", "pageMargins", "pageSetup", "headerFooter", "rowBreaks", "colBreaks", "customProperties", "cellWatches", "ignoredErrors", "smartTags", "drawing", "legacyDrawing", "legacyDrawingHF", "drawingHF", "picture", "oleObjects", "controls", "webPublishItems", "tableParts", "extLst")
        sheet.autoFilter?.let { tail = insertBefore(tail, filterXml(it, p), afterFilter) }
        if (sheet.merges.isNotEmpty()) {
            val m = "<${p}mergeCells count=\"${sheet.merges.size}\">" + sheet.merges.joinToString("") { "<${p}mergeCell ref=\"${it.ref()}\"/>" } + "</${p}mergeCells>"
            tail = insertBefore(tail, m, afterFilter.drop(3))
        }
        sb.append(tail)
        return sb.toString()
    }

    private fun insertBefore(tail: String, xml: String, followers: List<String>): String {
        val idx = followers.mapNotNull { n -> Regex("""<(?:\w+:)?$n\b""").find(tail)?.range?.first }.minOrNull()
            ?: Regex("""</(?:\w+:)?worksheet>""").find(tail)?.range?.first ?: tail.length
        return tail.substring(0, idx) + xml + tail.substring(idx)
    }

    private val OPS = mapOf("Equal" to "equal", "NotEqual" to "notEqual", "GreaterThan" to "greaterThan", "GreaterThanOrEqual" to "greaterThanOrEqual", "LessThan" to "lessThan", "LessThanOrEqual" to "lessThanOrEqual")

    private fun filterXml(f: AutoFilter, p: String): String {
        f.raw?.let { return it }
        if (f.columns.isEmpty()) return "<${p}autoFilter ref=\"${f.area.ref()}\"/>"
        val sb = StringBuilder("<${p}autoFilter ref=\"${f.area.ref()}\">")
        for ((col, cf) in f.columns) {
            sb.append("<${p}filterColumn colId=\"$col\">")
            if (cf.values != null) {
                val blank = cf.values.any { it.isEmpty() }
                sb.append("<${p}filters").append(if (blank) " blank=\"1\"" else "").append('>')
                cf.values.filter { it.isNotEmpty() }.forEach { sb.append("<${p}filter val=\"${Xml.esc(it)}\"/>") }
                sb.append("</${p}filters>")
            } else {
                sb.append("<${p}customFilters").append(if (cf.and && cf.conditions.size > 1) " and=\"1\"" else "").append('>')
                cf.conditions.forEach { (op, v) -> sb.append("<${p}customFilter").append(if (op == "equal") "" else " operator=\"$op\"").append(" val=\"${Xml.esc(v)}\"/>") }
                sb.append("</${p}customFilters>")
            }
            sb.append("</${p}filterColumn>")
        }
        return sb.append("</${p}autoFilter>").toString()
    }

    /** The XML operator name for a filter operator ("GreaterThan" -> "greaterThan"). */
    fun filterOperator(op: String): String? = OPS[op]

    private fun zipOf(wb: Workbook, macro: Boolean): ByteArray {
        wb.engine.storeResults()
        val parts = LinkedHashMap(wb.parts)
        val wbPart = wb.workbookPart
        val wbDir = dirOf(wbPart)
        var wbRels = rels(parts, wbPart).toMutableList()
        val removed = HashSet<String>()

        // The calculation chain goes stale once cells change; the app rebuilds it.
        wbRels.filter { it.type.endsWith("/calcChain") }.forEach { removed += it.target; parts.remove(it.target) }
        wbRels.removeAll { it.type.endsWith("/calcChain") }
        if (!macro) {
            wbRels.filter { it.type.endsWith("/vbaProject") }.forEach { removed += it.target; parts.remove(it.target); parts.remove(relsPathOf(it.target)) }
            wbRels.removeAll { it.type.endsWith("/vbaProject") }
        }

        // Worksheets that were deleted
        val keptParts = wb.sheets.map { it.part }.toSet()
        wbRels.filter { (it.type.endsWith("/worksheet") || it.type.endsWith("/chartsheet") || it.type.endsWith("/dialogsheet") || it.type.endsWith("/macrosheet")) && it.target !in keptParts }.forEach {
            removed += it.target; parts.remove(it.target); parts.remove(relsPathOf(it.target))
        }
        wbRels.removeAll { (it.type.endsWith("/worksheet") || it.type.endsWith("/chartsheet")) && it.target !in keptParts }

        // New worksheets get a part and a relationship
        val usedIds = wbRels.map { it.id }.toMutableSet()
        fun newId(): String { var i = 1; while ("rId$i" in usedIds) i++; return "rId$i".also { usedIds += it } }
        var nextSheetId = (wb.sheets.maxOfOrNull { it.sheetId } ?: 0) + 1
        for (s in wb.sheets) {
            if (s.part.isEmpty()) {
                var i = 1
                while ("$wbDir/worksheets/sheet$i.xml".removePrefix("/") in parts || wb.sheets.any { it !== s && it.part == "$wbDir/worksheets/sheet$i.xml".removePrefix("/") }) i++
                s.part = "$wbDir/worksheets/sheet$i.xml".removePrefix("/")
            }
            if (s.relId.isEmpty() || wbRels.none { it.id == s.relId && it.target == s.part }) {
                if (s.relId.isEmpty() || s.relId in usedIds) s.relId = newId() else usedIds += s.relId
                wbRels.add(Rel(s.relId, "$REL_BASE/worksheet", s.part, false))
            }
            if (s.sheetId <= 0 || wb.sheets.any { it !== s && it.sheetId == s.sheetId }) s.sheetId = nextSheetId++
        }

        // Cells, shared text and formats
        val sst = StringTable()
        wb.sheets.forEachIndexed { i, s -> if (!s.chart) parts[s.part] = sheetXml(wb, s, sst, i == wb.active).toByteArray() }
        val sstRel = wbRels.firstOrNull { it.type.endsWith("/sharedStrings") }
        val sstPart = sstRel?.target ?: "$wbDir/sharedStrings.xml".removePrefix("/")
        if (sstRel == null) wbRels.add(Rel(newId(), "$REL_BASE/sharedStrings", sstPart, false))
        parts[sstPart] = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""").append('\n')
            append("<sst xmlns=\"$NS_MAIN\" count=\"${sst.uses}\" uniqueCount=\"${sst.list.size}\">")
            for ((text, rich) in sst.list) {
                if (rich != null) append("<si>").append(rich).append("</si>")
                else append("<si><t").append(if (text.isNotEmpty() && (text.first().isWhitespace() || text.last().isWhitespace() || text.contains('\n'))) " xml:space=\"preserve\"" else "").append('>').append(Xml.esc(text)).append("</t></si>")
            }
            append("</sst>")
        }.toByteArray()
        val stylesRel = wbRels.firstOrNull { it.type.endsWith("/styles") }
        val stylesPart = stylesRel?.target ?: "$wbDir/styles.xml".removePrefix("/")
        if (stylesRel == null) wbRels.add(Rel(newId(), "$REL_BASE/styles", stylesPart, false))
        if (wb.styles.modified || parts[stylesPart] == null) parts[stylesPart] = wb.styles.toXml().toByteArray()

        // Tables follow their ranges and header names
        for (t in wb.tables) parts[t.part] = tableXml(wb, t).toByteArray()

        // The workbook part
        parts[wbPart] = workbookXml(wb, parts[wbPart]!!.toString(Charsets.UTF_8)).toByteArray()
        parts[relsPathOf(wbPart)] = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""").append('\n')
            append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
            for (r in wbRels) {
                val target = if (r.external) r.target else relative(wbDir, r.target)
                append("<Relationship Id=\"${Xml.esc(r.id)}\" Type=\"${Xml.esc(r.type)}\" Target=\"${Xml.esc(target)}\"").append(if (r.external) " TargetMode=\"External\"" else "").append("/>")
            }
            append("</Relationships>")
        }.toByteArray()

        // Content types
        parts["[Content_Types].xml"] = contentTypes(parts["[Content_Types].xml"]?.toString(Charsets.UTF_8).orEmpty(), wb, removed, sstPart, stylesPart, macro).toByteArray()

        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val order = listOf("[Content_Types].xml") + parts.keys.filter { it != "[Content_Types].xml" }
            for (name in order) {
                val data = parts[name] ?: continue
                zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun relative(dir: String, target: String): String =
        if (dir.isNotEmpty() && target.startsWith("$dir/")) target.substring(dir.length + 1) else "/$target"

    private fun workbookXml(wb: Workbook, xml0: String): String {
        var xml = xml0
        val p = Regex("""<(\w+:)?workbook\b""").find(xml)?.groupValues?.get(1).orEmpty()
        val rPrefix = Regex("""xmlns:(\w+)="$NS_REL"""").find(xml)?.groupValues?.get(1)
        val idAttr = if (rPrefix != null) "$rPrefix:id" else "r:id"
        val ns = if (rPrefix == null) " xmlns:r=\"$NS_REL\"" else ""
        val sheets = "<${p}sheets>" + wb.sheets.joinToString("") { s ->
            "<${p}sheet name=\"${Xml.esc(s.name)}\" sheetId=\"${s.sheetId}\"${s.sheetAttrs} $idAttr=\"${s.relId}\"$ns/>"
        } + "</${p}sheets>"
        val sheetsRx = Regex("""<(?:\w+:)?sheets\b[^>]*?(?:/>|>.*?</(?:\w+:)?sheets>)""", RegexOption.DOT_MATCHES_ALL)
        xml = sheetsRx.replaceFirst(xml, Regex.escapeReplacement(sheets))
        val namesRx = Regex("""<(?:\w+:)?definedNames\b[^>]*?(?:/>|>.*?</(?:\w+:)?definedNames>)""", RegexOption.DOT_MATCHES_ALL)
        val names = if (wb.names.isEmpty()) "" else "<${p}definedNames>" + wb.names.joinToString("") { d ->
            "<${p}definedName name=\"${Xml.esc(d.name)}\"" + (d.localSheet?.let { " localSheetId=\"$it\"" } ?: "") + d.attrs + ">" + Xml.esc(d.text) + "</${p}definedName>"
        } + "</${p}definedNames>"
        xml = if (namesRx.containsMatchIn(xml)) namesRx.replaceFirst(xml, Regex.escapeReplacement(names))
        else { val at = afterTag(xml, listOf("externalReferences", "functionGroups", "sheets")); xml.substring(0, at) + names + xml.substring(at) }
        // Recalculate on open; formulas this couldn't work out keep their old results until then.
        val calc = Regex("""<(?:\w+:)?calcPr\b[^>]*>""").find(xml)
        xml = if (calc != null) {
            val tag = calc.value.replace(Regex("""\sfullCalcOnLoad="[^"]*""""), "").let { it.replaceFirst(Regex("""<((?:\w+:)?calcPr)\b"""), "<$1 fullCalcOnLoad=\"1\"") }
            xml.replaceRange(calc.range, tag)
        } else { val at = afterTag(xml, listOf("definedNames", "externalReferences", "functionGroups", "sheets")); xml.substring(0, at) + "<${p}calcPr fullCalcOnLoad=\"1\"/>" + xml.substring(at) }
        val view = Regex("""<(?:\w+:)?workbookView\b[^>]*>""").find(xml)
        if (view != null) {
            val tag = view.value.replace(Regex("""\s(activeTab|firstSheet)="[^"]*""""), "").replaceFirst(Regex("""<((?:\w+:)?workbookView)\b"""), "<$1 activeTab=\"${wb.active}\"")
            xml = xml.replaceRange(view.range, tag)
        }
        return xml
    }

    /** The position just after the first of [names] found (its end tag or self-closing tag). */
    private fun afterTag(xml: String, names: List<String>): Int {
        for (n in names) {
            Regex("""</(?:\w+:)?$n>""").find(xml)?.let { return it.range.last + 1 }
            Regex("""<(?:\w+:)?$n\b[^>]*/>""").find(xml)?.let { return it.range.last + 1 }
        }
        return Regex("""</(?:\w+:)?workbook>""").find(xml)?.range?.first ?: xml.length
    }

    private fun tableXml(wb: Workbook, t: TableDef): String {
        var xml = t.xml
        val tag = Regex("""<(?:\w+:)?table\b[^>]*>""").find(xml) ?: return xml
        xml = xml.replaceRange(tag.range, tag.value.replace(Regex("""\sref="[^"]*""""), " ref=\"${t.area.ref()}\""))
        if (t.headerRows > 0) {
            val filterArea = Area(t.area.r1, t.area.c1, t.area.r2 - t.totalsRows, t.area.c2)
            val p = Regex("""<(\w+:)?table\b""").find(xml)?.groupValues?.get(1).orEmpty()
            val f = t.filter?.also { it.area = filterArea } ?: AutoFilter(filterArea)
            val fx = filterXml(f, p).let { if (f.raw != null) it.replace(Regex("""(<(?:\w+:)?autoFilter\b[^>]*?)\sref="[^"]*""""), "$1 ref=\"${filterArea.ref()}\"") else it }
            val rx = Regex("""<(?:\w+:)?autoFilter\b[^>]*?(?:/>|>.*?</(?:\w+:)?autoFilter>)""", RegexOption.DOT_MATCHES_ALL)
            xml = if (rx.containsMatchIn(xml)) rx.replaceFirst(xml, Regex.escapeReplacement(fx)) else xml.replaceFirst(Regex("""(<(?:\w+:)?tableColumns\b)"""), Regex.escapeReplacement(fx) + "$1")
            // Column names must match the header cells.
            val headers = CsvCodec.uniqueNames((t.area.c1..t.area.c2).map { c -> displayText(wb, t.sheet, t.area.r1, c, formatted = true).ifBlank { "Column${c - t.area.c1 + 1}" } })
            val cols = Regex("""<(?:\w+:)?tableColumn\b[^>]*?(?:/>|>.*?</(?:\w+:)?tableColumn>)""", RegexOption.DOT_MATCHES_ALL).findAll(xml).toList()
            if (cols.size == headers.size) {
                var i = 0
                xml = Regex("""(<(?:\w+:)?tableColumn\b[^>]*?\sname=")([^"]*)(")""").replace(xml) { m -> m.groupValues[1] + Xml.esc(headers.getOrElse(i++) { m.groupValues[2] }) + m.groupValues[3] }
            } else {
                val block = "<${p}tableColumns count=\"${headers.size}\">" + headers.mapIndexed { i, h -> "<${p}tableColumn id=\"${i + 1}\" name=\"${Xml.esc(h)}\"/>" }.joinToString("") + "</${p}tableColumns>"
                xml = Regex("""<(?:\w+:)?tableColumns\b.*?</(?:\w+:)?tableColumns>""", RegexOption.DOT_MATCHES_ALL).replaceFirst(xml, Regex.escapeReplacement(block))
            }
        }
        return xml
    }

    private fun contentTypes(xml0: String, wb: Workbook, removed: Set<String>, sstPart: String, stylesPart: String, macro: Boolean): String {
        val defaults = LinkedHashMap<String, String>()
        val overrides = LinkedHashMap<String, String>()
        Regex("""<(?:\w+:)?Default\b[^>]*>""").findAll(xml0).forEach { val a = Xml.attrs(it.value); defaults[a["Extension"].orEmpty().lowercase()] = a["ContentType"].orEmpty() }
        Regex("""<(?:\w+:)?Override\b[^>]*>""").findAll(xml0).forEach { val a = Xml.attrs(it.value); overrides[a["PartName"].orEmpty().removePrefix("/")] = a["ContentType"].orEmpty() }
        defaults.putIfAbsent("rels", "application/vnd.openxmlformats-package.relationships+xml")
        defaults.putIfAbsent("xml", "application/xml")
        removed.forEach { overrides.remove(it) }
        overrides.keys.removeAll { it.endsWith("calcChain.xml") || (!macro && it.endsWith("vbaProject.bin")) }
        overrides.entries.removeAll { it.value == CT_SHEET && wb.sheets.none { s -> s.part == it.key } }
        wb.sheets.filter { !it.chart }.forEach { overrides[it.part] = CT_SHEET }
        overrides[sstPart] = CT_SST
        overrides[stylesPart] = CT_STYLES
        overrides[wb.workbookPart] = if (macro) CT_MAIN_MACRO else CT_MAIN
        return buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""").append('\n')
            append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
            defaults.forEach { (e, t) -> append("<Default Extension=\"${Xml.esc(e)}\" ContentType=\"${Xml.esc(t)}\"/>") }
            overrides.forEach { (p, t) -> append("<Override PartName=\"/${Xml.esc(p)}\" ContentType=\"${Xml.esc(t)}\"/>") }
            append("</Types>")
        }
    }

    // endregion
}
