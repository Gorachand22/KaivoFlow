package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.ExcelActions
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PhoneFolder
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.catalog.ActionGuides
import com.kaivoflow.core.rpa.excel.Area
import com.kaivoflow.core.rpa.excel.ExcelSessions
import com.kaivoflow.core.rpa.excel.Formula
import com.kaivoflow.core.rpa.excel.NumberFormat
import com.kaivoflow.core.rpa.excel.XlsxFile
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import java.nio.file.Files as NioFiles

/** Phase 14: Excel — opening, reading, writing, formulas, worksheets, rows, cells, sort, filter, lookup and saving. */
class Phase14ExcelTest {
    private val folder = NioFiles.createTempDirectory("rpa-excel").toFile()

    @Before fun reset() = ExcelSessions.clearForTests()
    @After fun clean() { folder.deleteRecursively() }

    private val phone = object : DevicePort {
        override fun installedApps() = emptyList<AppInfo>()
        override fun isInstalled(packageName: String) = false
        override fun appOnScreen(): String? = null
        override fun openApp(packageName: String, link: String?) = Unit
        override fun closeApp(packageName: String) = true
        override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
        override val savedValues = MemorySavedValues()
        override fun now() = 0L
        override fun appFolder() = folder.path
        override fun phoneFolder(folder: PhoneFolder) = this@Phase14ExcelTest.folder.path
    }

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)
    private fun run(vararg steps: RpaStep, vars: Map<String, RpaValue> = emptyMap()): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), initialVariables = vars, device = phone)
        r.start(); var g = 0
        while (!r.isDone && g++ < 5000) r.executeNext()
        return r
    }
    private fun ok(r: RpaRun) = assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
    private fun fails(r: RpaRun, code: String) { assertEquals(RunState.Failed, r.state); assertEquals(code, r.lastError?.code) }

    private fun write(value: String, col: String, row: Int) = step("Excel.Write", "Value" to value, "Column" to col, "Row" to row.toString())
    private fun readCell(col: String, row: Int, out: String, mode: String = "Typed") = step("Excel.Read", "ReadMode" to "Cell", "StartColumn" to col, "StartRow" to row.toString(), "ContentMode" to mode, outputs = mapOf("Data" to out))

    /** Every XML part of a saved workbook must be well-formed. */
    private fun assertValidPackage(f: File) {
        ZipFile(f).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertTrue(names.contains("[Content_Types].xml")); assertTrue(names.contains("xl/workbook.xml"))
            val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            for (e in zip.entries()) if (e.name.endsWith(".xml") || e.name.endsWith(".rels")) {
                dbf.newDocumentBuilder().parse(ByteArrayInputStream(zip.getInputStream(e).readBytes()))
            }
        }
    }

    @Test fun createWriteSaveReopenAndRead() {
        val sales = RpaValue.Table(listOf("Item", "Qty", "Price"), listOf(
            listOf(Text("Tea"), Num(3.0), Num(20.0)), listOf(Text("Coffee"), Num(2.0), Num(45.5)), listOf(Text("Milk & bread <fresh>"), Num(1.0), Num(60.0)),
        ))
        val r = run(
            step("Excel.Open", "Mode" to "New"),
            write("Item", "A", 1), write("Qty", "B", 1), write("Price", "C", 1), write("Total", "D", 1),
            step("Excel.Write", "Value" to "%Sales%", "Column" to "A", "Row" to "2"),
            write("=B2*C2", "D", 2), write("=B3*C3", "D", 3), write("=B4*C4", "D", 4),
            write("=SUM(D2:D4)", "D", 5),
            write("007", "E", 2), write("'123", "E", 3), write("true", "E", 4),
            readCell("D", 5, "Total"),
            step("Excel.Save", "Mode" to "SaveAs", "Path" to "out/sales.xlsx"),
            step("Excel.Close"),
            step("Excel.Open", "Path" to "out/sales.xlsx", outputs = mapOf("Instance" to "Book2")),
            step("Excel.Read", "Instance" to "%Book2%", "ReadMode" to "All", "FirstLineIsHeader" to "True", outputs = mapOf("Data" to "Table")),
            step("Excel.Read", "Instance" to "%Book2%", "ReadMode" to "Cell", "StartColumn" to "D", "StartRow" to "5", outputs = mapOf("Data" to "Again")),
            step("Excel.GetFirstFree", "Instance" to "%Book2%"),
            vars = mapOf("Sales" to sales),
        )
        ok(r)
        assertEquals(Num(211.0), r.variables["Total"])
        assertEquals(Num(211.0), r.variables["Again"])
        val t = r.variables["Table"] as RpaValue.Table
        assertEquals(listOf("Item", "Qty", "Price", "Total", "Column5"), t.columns)
        assertEquals(Text("Milk & bread <fresh>"), t.rows[2][0])
        assertEquals(Text("007"), t.rows[0][4])
        assertEquals(Text("123"), t.rows[1][4])
        assertEquals(RpaValue.Bool(true), t.rows[2][4])
        assertEquals(Num(6.0), r.variables["FirstFreeRow"])
        assertEquals(Num(6.0), r.variables["FirstFreeColumn"])
        val file = File(folder, "out/sales.xlsx")
        assertValidPackage(file)
        // The saved file keeps formulas and their results, and asks the app to recalculate.
        ZipFile(file).use { z ->
            val sheet = z.getInputStream(z.getEntry("xl/worksheets/sheet1.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(sheet, sheet.contains("<f>SUM(D2:D4)</f><v>211</v>"))
            assertTrue(z.getInputStream(z.getEntry("xl/workbook.xml")).readBytes().toString(Charsets.UTF_8).contains("fullCalcOnLoad=\"1\""))
        }
    }

    @Test fun formulasWorkOutCommonFunctions() {
        val wb = XlsxFile.blank()
        val s = wb.sheets[0]
        fun set(ref: String, v: Any?) { val (r, c) = com.kaivoflow.core.rpa.excel.CellRefs.parse(ref)!!; s.cellOrNew(r, c).set(v); wb.changed() }
        fun f(ref: String, formula: String) { val (r, c) = com.kaivoflow.core.rpa.excel.CellRefs.parse(ref)!!; s.cellOrNew(r, c).formula = formula; wb.changed() }
        fun v(ref: String): Any? { val (r, c) = com.kaivoflow.core.rpa.excel.CellRefs.parse(ref)!!; return wb.valueOf(s, r, c) }
        set("A1", "Pune"); set("B1", 500.0); set("A2", "Delhi"); set("B2", 1500.0); set("A3", "Pune"); set("B3", 250.0)
        f("C1", "SUM(B1:B3)"); f("C2", "AVERAGE(B:B)"); f("C3", "IF(B2>1000,\"big\",\"small\")")
        f("C4", "SUMIF(A1:A3,\"Pune\",B1:B3)"); f("C5", "COUNTIF(B1:B3,\">=500\")"); f("C6", "VLOOKUP(\"Delhi\",A1:B3,2,FALSE)")
        f("C7", "CONCATENATE(A1,\" - \",TEXT(B2,\"#,##0.00\"))"); f("C8", "ROUND(10/3,2)"); f("C9", "UPPER(LEFT(A2,3))&LEN(A1)")
        f("C10", "IFERROR(1/0,\"none\")"); f("C11", "C12+1"); f("C12", "C11+1"); f("C13", "INDEX(B1:B3,MATCH(\"Delhi\",A1:A3,0))")
        f("C14", "MAX(B1:B3)-MIN(B1:B3)"); f("C15", "-2^2"); f("C16", "Sheet1!B1*2")
        assertEquals(2250.0, v("C1")); assertEquals(750.0, v("C2")); assertEquals("big", v("C3"))
        assertEquals(750.0, v("C4")); assertEquals(2.0, v("C5")); assertEquals(1500.0, v("C6"))
        assertEquals("Pune - 1,500.00", v("C7")); assertEquals(3.33, v("C8")); assertEquals("DEL4", v("C9"))
        assertEquals("none", v("C10")); assertEquals("#REF!", v("C11").toString()); assertEquals(1500.0, v("C13"))
        assertEquals(1250.0, v("C14")); assertEquals(4.0, v("C15")); assertEquals(1000.0, v("C16"))
        // Changing a cell changes the results.
        set("B2", 100.0)
        assertEquals("small", v("C3")); assertEquals(850.0, v("C1"))
        // An unknown function keeps the saved result.
        s.cellOrNew(20, 1).apply { formula = "WEBSERVICE(\"x\")"; value = "cached" }
        assertEquals("cached", wb.valueOf(s, 20, 1))
    }

    @Test fun rowsAndColumnsMoveFormulasAlong() {
        val r = run(
            step("Excel.Open", "Mode" to "New"),
            write("10", "A", 1), write("20", "A", 2), write("=SUM(A1:A2)", "A", 3), write("=A3*2", "B", 3),
            step("Excel.InsertRow", "Row" to "2"),
            write("5", "A", 2),
            readCell("A", 4, "Sum"),
            step("Excel.ReadFormula", "Column" to "A", "Row" to "4", outputs = mapOf("Formula" to "F1")),
            step("Excel.ReadFormula", "Column" to "B", "Row" to "4", outputs = mapOf("Formula" to "F2")),
            step("Excel.InsertColumn", "Column" to "A"),
            step("Excel.ReadFormula", "Column" to "C", "Row" to "4", outputs = mapOf("Formula" to "F3")),
            step("Excel.DeleteColumn", "Column" to "A"),
            step("Excel.DeleteRow", "Row" to "1"),
            step("Excel.ReadFormula", "Column" to "A", "Row" to "3", outputs = mapOf("Formula" to "F4")),
            readCell("A", 3, "Sum2"),
            step("Excel.GetFirstFreeRowOnColumn", "Column" to "B"),
        )
        ok(r)
        assertEquals(Num(35.0), r.variables["Sum"])
        assertEquals(Text("=SUM(A1:A3)"), r.variables["F1"])
        assertEquals(Text("=A4*2"), r.variables["F2"])
        assertEquals(Text("=B4*2"), r.variables["F3"])
        assertEquals(Text("=SUM(A1:A2)"), r.variables["F4"])
        assertEquals(Num(25.0), r.variables["Sum2"])
        assertEquals(Num(4.0), r.variables["FirstFreeRowOnColumn"])
    }

    @Test fun worksheets() {
        val r = run(
            step("Excel.Open", "Mode" to "New"),
            write("42", "A", 1),
            step("Excel.AddSheet", "Name" to "Summary"),
            write("=Sheet1!A1+1", "A", 1),
            step("Excel.RenameSheet", "Name" to "Sheet1", "NewName" to "Data"),
            step("Excel.ReadFormula", "Column" to "A", "Row" to "1", outputs = mapOf("Formula" to "F")),
            readCell("A", 1, "V"),
            step("Excel.CopySheet", "Name" to "Data", "NewName" to "Data copy", "Position" to "First"),
            step("Excel.GetAllSheets"),
            step("Excel.GetActiveSheet"),
            step("Excel.SetActiveSheet", "FindBy" to "Index", "Index" to "2"),
            readCell("A", 1, "FromData"),
            step("Excel.DeleteSheet", "Name" to "Data copy"),
            step("Excel.GetAllSheets", outputs = mapOf("SheetNames" to "After")),
            step("Excel.Save", "Mode" to "SaveAs", "Path" to "sheets.xlsx"),
        )
        ok(r)
        assertEquals(Text("=Data!A1+1"), r.variables["F"])
        assertEquals(Num(43.0), r.variables["V"])
        assertEquals(listOf("Data copy", "Data", "Summary"), (r.variables["SheetNames"] as RpaValue.ListV).items.map { it.asText() })
        assertEquals(Text("Data copy"), r.variables["SheetName"])
        assertEquals(Num(42.0), r.variables["FromData"])
        assertEquals(listOf("Data", "Summary"), (r.variables["After"] as RpaValue.ListV).items.map { it.asText() })
        assertValidPackage(File(folder, "sheets.xlsx"))
        val back = XlsxFile.open(File(folder, "sheets.xlsx"))
        assertEquals(listOf("Data", "Summary"), back.sheets.map { it.name })
        assertEquals(43.0, back.valueOf(back.sheets[1], 1, 1))
        // Errors
        fails(run(step("Excel.Open", "Mode" to "New"), step("Excel.AddSheet", "Name" to "Sheet1")), "WorksheetAlreadyExistsError")
        fails(run(step("Excel.Open", "Mode" to "New"), step("Excel.SetActiveSheet", "Name" to "Nope")), "WorksheetNotFoundError")
        fails(run(step("Excel.Open", "Mode" to "New"), step("Excel.DeleteSheet", "Name" to "Sheet1")), "WorksheetError")
        fails(run(step("Excel.Read", "ReadMode" to "Cell")), "ExcelInstanceError")
    }

    private val people = RpaValue.Table(listOf("Name", "City", "Amount"), listOf(
        listOf(Text("Name"), Text("City"), Text("Amount")),
        listOf(Text("Ravi"), Text("Pune"), Num(700.0)), listOf(Text("Asha"), Text("Delhi"), Num(250.0)),
        listOf(Text("Meena"), Text("Pune"), Num(1200.0)), listOf(Text("Arun"), Text("Mumbai"), Num(90.0)),
    ))

    @Test fun findSortFilterCopyAppend() {
        val r = run(
            step("Excel.Open", "Mode" to "New"),
            step("Excel.Write", "Value" to "%People%", "Column" to "A", "Row" to "1"),
            step("Excel.FindReplace", "TextToFind" to "Pune", "AllMatches" to "True"),
            step("Excel.FindReplace", "Mode" to "Replace", "TextToFind" to "mumbai", "ReplaceWith" to "Mumbai City", outputs = mapOf("Row" to "RepRow")),
            step("Excel.Sort", "SortBy" to "Amount desc"),
            readCell("A", 2, "Top"),
            step("Excel.Filter", "Column" to "City", "Values" to "Pune"),
            step("Excel.Read", "ReadMode" to "All", "FirstLineIsHeader" to "True", "SkipHidden" to "True", outputs = mapOf("Data" to "Visible")),
            step("Excel.CopyCells", "Mode" to "All"),
            step("Excel.AddSheet", "Name" to "Pune only"),
            step("Excel.PasteCells", "Column" to "A", "Row" to "1"),
            step("Excel.AppendCells"),
            step("Excel.Read", "ReadMode" to "All", outputs = mapOf("Data" to "Pasted")),
            step("Excel.SetActiveSheet", "Name" to "Sheet1"),
            step("Excel.ClearFilters", "OneColumn" to "True", "Column" to "City"),
            step("Excel.Filter", "Column" to "Amount", "Advanced" to "True", "FirstOperator" to "GreaterThan", "FirstValue" to "100", "Combine" to "And", "SecondOperator" to "LessThan", "SecondValue" to "1000"),
            step("Excel.Read", "ReadMode" to "All", "FirstLineIsHeader" to "True", "SkipHidden" to "True", outputs = mapOf("Data" to "Mid")),
            step("Excel.ClearFilters"),
            step("Excel.Read", "ReadMode" to "All", "FirstLineIsHeader" to "True", "SkipHidden" to "True", outputs = mapOf("Data" to "Everyone")),
            step("Excel.Save", "Mode" to "SaveAs", "Path" to "people.xlsx"),
            vars = mapOf("People" to people),
        )
        ok(r)
        val cells = r.variables["Cells"] as RpaValue.Table
        assertEquals(listOf(listOf(Num(2.0), Num(2.0)), listOf(Num(2.0), Num(4.0))), cells.rows)
        assertEquals(Num(5.0), r.variables["RepRow"])
        assertEquals(Text("Meena"), r.variables["Top"])
        val visible = r.variables["Visible"] as RpaValue.Table
        assertEquals(listOf("Meena", "Ravi"), visible.rows.map { it[0].asText() })
        val pasted = r.variables["Pasted"] as RpaValue.Table
        assertEquals(listOf("Name", "Meena", "Ravi", "Name", "Meena", "Ravi"), pasted.rows.map { it[0].asText() })
        assertEquals(listOf("Ravi", "Asha"), (r.variables["Mid"] as RpaValue.Table).rows.map { it[0].asText() })
        assertEquals(4, (r.variables["Everyone"] as RpaValue.Table).rows.size)
        assertValidPackage(File(folder, "people.xlsx"))
    }

    @Test fun autofillLookupColorsAndEmptyCells() {
        val r = run(
            step("Excel.Open", "Mode" to "New"),
            write("1", "A", 1), write("2", "A", 2),
            write("Jan", "B", 1),
            write("Item 1", "C", 1),
            write("=A1*10", "D", 1),
            step("Excel.AutoFill", "StartColumn" to "A", "StartRow" to "1", "EndColumn" to "A", "EndRow" to "2", "DestColumn" to "A", "DestRow" to "5"),
            step("Excel.AutoFill", "StartColumn" to "B", "StartRow" to "1", "EndColumn" to "D", "EndRow" to "1", "DestColumn" to "D", "DestRow" to "4"),
            step("Excel.Read", "ReadMode" to "Range", "RangeStartColumn" to "A", "RangeStartRow" to "1", "EndColumn" to "D", "EndRow" to "5", outputs = mapOf("Data" to "Filled")),
            write("0", "F", 1), write("500", "F", 2), write("1000", "F", 3), write("5000", "F", 4),
            write("0%%", "G", 1), write("5%%", "G", 2), write("10%%", "G", 3), write("15%%", "G", 4),
            step("Excel.Lookup", "LookupValue" to "1200", "StartColumn" to "F", "StartRow" to "1", "EndColumn" to "F", "EndRow" to "4",
                "ResultStartColumn" to "G", "ResultStartRow" to "1", "ResultEndColumn" to "G", "ResultEndRow" to "4"),
            step("Excel.Lookup", "LookupValue" to "700", "ArrayForm" to "True", "StartColumn" to "F", "StartRow" to "1", "EndColumn" to "G", "EndRow" to "4", outputs = mapOf("Result" to "Rate2")),
            step("Excel.SetColor", "Mode" to "Range", "StartColumn" to "A", "StartRow" to "1", "EndColumn" to "B", "EndRow" to "2", "ColorName" to "Light green"),
            step("Excel.SetColor", "StartColumn" to "H", "StartRow" to "9", "ColorMode" to "Hex", "Hex" to "#34A853"),
            step("Excel.GetEmptyCell", "StartColumn" to "A", "StartRow" to "1", "EndColumn" to "E", "EndRow" to "6"),
            step("Excel.GetEmptyCell", "StartColumn" to "A", "StartRow" to "1", "EndColumn" to "B", "EndRow" to "6", "Operation" to "All", outputs = mapOf("Cells" to "Blanks")),
            step("Excel.GetColumnName", "ColumnNumber" to "28"),
            step("Excel.Resize", "Selection" to "All"),
            step("Excel.Save", "Mode" to "SaveAs", "Path" to "fill.xlsx"),
        )
        ok(r)
        val t = (r.variables["Filled"] as RpaValue.Table).rows
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0), t.map { (it[0] as Num).value })
        assertEquals(listOf("Jan", "Feb", "Mar", "Apr"), t.take(4).map { it[1].asText() })
        assertEquals(listOf("Item 1", "Item 2", "Item 3", "Item 4"), t.take(4).map { it[2].asText() })
        assertEquals(listOf(10.0, 20.0, 30.0, 40.0), t.take(4).map { (it[3] as Num).value })
        assertEquals(Text("10%"), r.variables["LookupResult"])
        assertEquals(Text("5%"), r.variables["Rate2"])
        assertEquals(Num(5.0), r.variables["EmptyCellColumnIndex"]); assertEquals(Num(1.0), r.variables["EmptyCellRowIndex"])
        assertEquals(3, (r.variables["Blanks"] as RpaValue.Table).rows.size) // A6, B5, B6
        assertEquals(Text("AB"), r.variables["ColumnName"])
        val f = File(folder, "fill.xlsx")
        assertValidPackage(f)
        ZipFile(f).use { z -> assertTrue(z.getInputStream(z.getEntry("xl/styles.xml")).readBytes().toString(Charsets.UTF_8).contains("FF34A853")) }
        val back = XlsxFile.open(f)
        assertTrue(back.sheets[0].cell(1, 1)!!.style > 0)
        assertNotNull(back.sheets[0].width(1))
    }

    /** A workbook written the way spreadsheet apps write them: shared text, number formats, shared formulas, names, a table. */
    private fun excelStyleFile(): File {
        val f = File(folder, "made-elsewhere.xlsx")
        val parts = linkedMapOf(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/><Override PartName="/xl/tables/table1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.table+xml"/><Override PartName="/xl/calcChain.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.calcChain+xml"/><Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/></Relationships>""",
            "docProps/app.xml" to """<?xml version="1.0" encoding="UTF-8"?><Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"><Application>SomeApp</Application></Properties>""",
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><bookViews><workbookView activeTab="0"/></bookViews><sheets><sheet name="Orders" sheetId="1" r:id="rId1"/></sheets><definedNames><definedName name="Rates">Orders!${'$'}B${'$'}2:${'$'}B${'$'}4</definedName></definedNames><calcPr calcId="191029"/></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/><Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/calcChain" Target="calcChain.xml"/></Relationships>""",
            "xl/calcChain.xml" to """<?xml version="1.0" encoding="UTF-8"?><calcChain xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><c r="D2" i="1"/></calcChain>""",
            "xl/sharedStrings.xml" to """<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="6" uniqueCount="6"><si><t>Date</t></si><si><t>Amount</t></si><si><t>Qty</t></si><si><t>Total</t></si><si><r><rPr><b/></rPr><t>Bold</t></r><r><t xml:space="preserve"> part</t></r></si><si><t>a &amp; b</t></si></sst>""",
            "xl/styles.xml" to """<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="1"><numFmt numFmtId="164" formatCode="&quot;₹&quot;#,##0.00"/></numFmts><fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="14" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs></styleSheet>""",
            "xl/worksheets/sheet1.xml" to """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><dimension ref="A1:D4"/><sheetViews><sheetView tabSelected="1" workbookViewId="0"><selection activeCell="B3" sqref="B3"/></sheetView></sheetViews><sheetFormatPr defaultRowHeight="15"/><cols><col min="1" max="1" width="12.5" customWidth="1"/></cols><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c></row><row r="2"><c r="A2" s="1"><v>46357</v></c><c r="B2" s="2"><v>1250.5</v></c><c r="C2"><v>2</v></c><c r="D2"><f t="shared" ref="D2:D4" si="0">B2*C2</f><v>2501</v></c></row><row r="3"><c r="A3" s="1"><v>46358</v></c><c r="B3" s="2"><v>99</v></c><c r="C3"><v>3</v></c><c r="D3"><f t="shared" si="0"/><v>297</v></c><c r="E3" t="s"><v>4</v></c></row><row r="4" hidden="1"><c r="A4" t="inlineStr"><is><t>later</t></is></c><c r="B4" s="2"><v>10</v></c><c r="C4"><v>1</v></c><c r="D4"><f t="shared" si="0"/><v>10</v></c><c r="E4" t="s"><v>5</v></c></row></sheetData><mergeCells count="1"><mergeCell ref="F1:G1"/></mergeCells><pageMargins left="0.7" right="0.7" top="0.75" bottom="0.75" header="0.3" footer="0.3"/><tableParts count="1"><tablePart r:id="rId1"/></tableParts></worksheet>""",
            "xl/worksheets/_rels/sheet1.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/table" Target="../tables/table1.xml"/></Relationships>""",
            "xl/tables/table1.xml" to """<?xml version="1.0" encoding="UTF-8"?><table xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" id="1" name="Table1" displayName="OrdersTable" ref="A1:D4" totalsRowShown="0"><autoFilter ref="A1:D4"/><tableColumns count="4"><tableColumn id="1" name="Date"/><tableColumn id="2" name="Amount"/><tableColumn id="3" name="Qty"/><tableColumn id="4" name="Total"/></tableColumns><tableStyleInfo name="TableStyleMedium2" showFirstColumn="0" showLastColumn="0" showRowStripes="1" showColumnStripes="0"/></table>""",
        )
        ZipOutputStream(f.outputStream()).use { z -> parts.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
        return f
    }

    @Test fun readsFilesMadeByOtherApps() {
        excelStyleFile()
        val r = run(
            step("Excel.Open", "Path" to "made-elsewhere.xlsx"),
            readCell("A", 2, "Date"),
            readCell("B", 2, "AmountText", "Formatted"),
            readCell("D", 4, "SharedFormula"),
            step("Excel.ReadFormula", "Column" to "D", "Row" to "3", outputs = mapOf("Formula" to "F")),
            readCell("E", 3, "Rich"),
            readCell("E", 4, "Amp"),
            step("Excel.Read", "ReadMode" to "Named", "CellName" to "Rates", outputs = mapOf("Data" to "Rates")),
            step("Excel.Read", "ReadMode" to "Named", "CellName" to "OrdersTable", "FirstLineIsHeader" to "True", outputs = mapOf("Data" to "Orders")),
            step("Excel.GetTableRange", "TableName" to "OrdersTable"),
            step("Excel.GetActiveCell"),
            write("5", "C", 2),
            readCell("D", 2, "Recalc"),
            step("Excel.InsertRow", "Row" to "2"),
            step("Excel.Save"),
        )
        ok(r)
        assertEquals(Text("2026-12-01"), r.variables["Date"])
        assertEquals(Text("₹1,250.50"), r.variables["AmountText"])
        assertEquals(Num(10.0), r.variables["SharedFormula"])
        assertEquals(Text("=B3*C3"), r.variables["F"])
        assertEquals(Text("Bold part"), r.variables["Rich"])
        assertEquals(Text("a & b"), r.variables["Amp"])
        assertEquals(listOf(1250.5, 99.0, 10.0), (r.variables["Rates"] as RpaValue.Table).rows.map { (it[0] as Num).value })
        val orders = r.variables["Orders"] as RpaValue.Table
        assertEquals(listOf("Date", "Amount", "Qty", "Total"), orders.columns)
        assertEquals(3, orders.rows.size)
        assertEquals(Num(4.0), r.variables["LastRowIndex"])
        assertEquals(Num(3.0), r.variables["ActiveCellRowIndex"])
        assertEquals(Num(6252.5), r.variables["Recalc"])
        val f = File(folder, "made-elsewhere.xlsx")
        assertValidPackage(f)
        ZipFile(f).use { z ->
            assertEquals(null, z.getEntry("xl/calcChain.xml"))
            assertNotNull(z.getEntry("docProps/app.xml"))
            val sheet = z.getInputStream(z.getEntry("xl/worksheets/sheet1.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(sheet.contains("<mergeCell ref=\"F1:G1\"/>")); assertTrue(sheet.contains("<tablePart r:id=\"rId1\"/>")); assertTrue(sheet.contains("width=\"12.5\""))
            assertTrue(sheet.contains("<r><rPr><b/></rPr><t>Bold</t></r>") || z.getInputStream(z.getEntry("xl/sharedStrings.xml")).readBytes().toString(Charsets.UTF_8).contains("<b/>"))
            assertTrue(z.getInputStream(z.getEntry("xl/tables/table1.xml")).readBytes().toString(Charsets.UTF_8).contains("ref=\"A1:D5\""))
            assertTrue(z.getInputStream(z.getEntry("xl/workbook.xml")).readBytes().toString(Charsets.UTF_8).contains("Orders!\$B\$3:\$B\$5"))
            assertFalse(z.getInputStream(z.getEntry("[Content_Types].xml")).readBytes().toString(Charsets.UTF_8).contains("calcChain"))
        }
        val back = XlsxFile.open(f)
        assertEquals("=B3*C3".removePrefix("="), back.sheets[0].cell(3, 4)!!.formula)
        assertTrue(back.sheets[0].rowInfo[5]!!.hidden)
    }

    @Test fun csvFilesAndBadFiles() {
        File(folder, "list.csv").writeText("Name,Phone,Amount\nRavi,0981234567,100.5\nAsha,+91 99,20\n")
        val r = run(
            step("Excel.Open", "Path" to "list.csv"),
            step("Excel.Read", "ReadMode" to "All", "FirstLineIsHeader" to "True", outputs = mapOf("Data" to "T")),
            write("=C2+C3", "C", 4),
            step("Excel.Close", "Mode" to "SaveAs", "Path" to "list-out.csv"),
            step("Excel.Open", "Mode" to "New"),
            write("Hello", "A", 1),
            step("Excel.Save", "Mode" to "SaveAs", "Format" to "Csv", "Path" to "hello.xlsx"),
        )
        ok(r)
        val t = r.variables["T"] as RpaValue.Table
        assertEquals(Text("0981234567"), t.rows[0][1]); assertEquals(Num(100.5), t.rows[0][2]); assertEquals(Text("+91 99"), t.rows[1][1])
        assertTrue(File(folder, "list-out.csv").readText().contains("120.5"))
        assertEquals("Hello\r\n", File(folder, "hello.csv").readText())
        File(folder, "old.xls").writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0, 0, 0, 0))
        File(folder, "notes.xlsx").writeText("just text")
        fails(run(step("Excel.Open", "Path" to "old.xls")), "OpenDocumentError")
        fails(run(step("Excel.Open", "Path" to "notes.xlsx")), "OpenDocumentError")
        fails(run(step("Excel.Open", "Path" to "missing.xlsx")), "DocumentNotFoundError")
        fails(run(step("Excel.Open", "Mode" to "New"), step("Excel.Save")), "SaveExcelError")
        excelStyleFile()
        fails(run(step("Excel.Open", "Path" to "made-elsewhere.xlsx", "ReadOnly" to "True"), write("1", "A", 1)), "SaveExcelError")
    }

    @Test fun cellsSelectionActiveCellAndAttach() {
        val r = run(
            step("Excel.Open", "Mode" to "New"),
            step("Excel.ActivateCell", "Column" to "B", "Row" to "2"),
            step("Excel.Write", "Value" to "%List%", "WriteMode" to "Active"),
            step("Excel.ActivateCell", "Mode" to "Relative", "Direction" to "Right", "Offset" to "2"),
            step("Excel.GetActiveCell"),
            step("Excel.SelectCells", "StartColumn" to "B", "StartRow" to "2", "EndColumn" to "B", "EndRow" to "4"),
            step("Excel.GetSelectedRange"),
            step("Excel.Read", "ReadMode" to "Selection", outputs = mapOf("Data" to "Sel")),
            step("Excel.DeleteCells", "StartColumn" to "B", "StartRow" to "2"),
            readCell("B", 2, "AfterDelete"),
            step("Excel.ClearCells", "Mode" to "Cell", "Column" to "B", "Row" to "3"),
            readCell("B", 3, "Cleared"),
            step("Excel.Save", "Mode" to "SaveAs", "Path" to "shared.xlsx"),
            step("Excel.Attach", "DocumentName" to "shared", outputs = mapOf("Instance" to "Same")),
            step("Excel.Read", "Instance" to "%Same%", "ReadMode" to "Cell", "StartColumn" to "B", "StartRow" to "2", outputs = mapOf("Data" to "ViaAttach")),
            vars = mapOf("List" to RpaValue.ListV(listOf(Text("one"), Text("two"), Text("three")))),
        )
        ok(r)
        assertEquals(Num(4.0), r.variables["ActiveCellColumnIndex"]); assertEquals(Num(2.0), r.variables["ActiveCellRowIndex"])
        assertEquals(Num(4.0), r.variables["LastRowIndex"])
        assertEquals(listOf("one", "two", "three"), (r.variables["Sel"] as RpaValue.Table).rows.map { it[0].asText() })
        assertEquals(Text("two"), r.variables["AfterDelete"])
        assertEquals(Text(""), r.variables["Cleared"])
        assertEquals(Text("two"), r.variables["ViaAttach"])
    }

    /** A mixed flow: a loop over rows read from Excel, a condition, variables and a text file from the File group. */
    @Test fun mixedFlowWithLoopsConditionsAndFiles() {
        excelStyleFile()
        val r = run(
            step("Excel.Open", "Path" to "made-elsewhere.xlsx"),
            step("Excel.Read", "ReadMode" to "Range", "RangeStartColumn" to "A", "RangeStartRow" to "1", "EndColumn" to "D", "EndRow" to "4", "FirstLineIsHeader" to "True", outputs = mapOf("Data" to "Rows")),
            step("Variables.SetVariable", "Value" to "0", outputs = mapOf("Variable" to "Big")),
            step("Control.ForEach", "ValueToIterate" to "%Rows%", outputs = mapOf("CurrentItem" to "Row")),
            step("Control.If", "FirstOperand" to "%Row['Total']%", "Operator" to "GreaterThan", "SecondOperand" to "100"),
            step("Variables.IncreaseVariable", "Value" to "%Big%", "IncrementValue" to "1"),
            step("Control.End"),
            step("Control.End"),
            step("Excel.GetFirstFree"),
            step("Excel.Write", "Value" to "Big orders: %Big%", "Column" to "A", "Row" to "%FirstFreeRow%"),
            step("Excel.Read", "ReadMode" to "Cell", "StartColumn" to "A", "StartRow" to "%FirstFreeRow%", outputs = mapOf("Data" to "Note")),
            step("File.WriteText", "File" to "report.txt", "Text" to "%Note%", "NewLine" to "False"),
            step("Excel.Close", "Mode" to "SaveAs", "Path" to "report.xlsx"),
        )
        ok(r)
        assertEquals(Num(2.0), r.variables["Big"])
        assertEquals("Big orders: 2", File(folder, "report.txt").readText())
        assertValidPackage(File(folder, "report.xlsx"))
    }

    @Test fun numberFormatsAndReferences() {
        assertEquals("1,234.50", NumberFormat.format(1234.5, "#,##0.00"))
        assertEquals("12%", NumberFormat.format(0.12, "0%"))
        assertEquals("(1,000)", NumberFormat.format(-1000.0, "#,##0;(#,##0)"))
        assertEquals("01-12-2026", NumberFormat.format(46357.0, "dd-mm-yyyy"))
        assertEquals("14:30", NumberFormat.format(46357.0 + 14.5 / 24, "hh:mm"))
        assertEquals("1.23E+04", NumberFormat.format(12345.0, "0.00E+00"))
        assertEquals("=SUM(B3:B11)", "=" + Formula.shift("SUM(B2:B10)", 1, 0))
        assertEquals("'My Sheet'!A1+\$B\$2", Formula.renameSheet("Old!A1+\$B\$2", "Old", "My Sheet"))
        assertEquals(Area(1, 2, 5, 3), Area.parse("B1:C5"))
    }

    @Test fun everyExcelActionHasHelpAndASummary() {
        for (a in ExcelActions.all) {
            assertNotNull("help for ${a.spec.id}", ActionGuides.of(a.spec.id))
            val s = StepSummary.plain(a.spec.newStep("x", emptySet()))
            assertTrue("summary for ${a.spec.id}", s.isNotBlank())
        }
        assertEquals("Write '=A1+1' into cell 'B'3 of Workbook", StepSummary.plain(RpaStep("x", "Excel.Write", mapOf("Value" to "=A1+1", "Column" to "B", "Row" to "3", "Instance" to "%Workbook%"))))
    }
}
