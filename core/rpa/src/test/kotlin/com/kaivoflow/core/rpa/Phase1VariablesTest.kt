package com.kaivoflow.core.rpa


import com.kaivoflow.core.rpa.actions.ActionContext
import com.kaivoflow.core.rpa.actions.FilterRule
import com.kaivoflow.core.rpa.actions.JoinRule
import com.kaivoflow.core.rpa.actions.TableDefinition
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.data.CsvCodec
import com.kaivoflow.core.rpa.data.JsonCodec
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.ErrorHandler
import com.kaivoflow.core.rpa.model.ErrorRule
import com.kaivoflow.core.rpa.model.OnErrorPolicy
import com.kaivoflow.core.rpa.model.RetryPolicy
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.ListV
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.core.rpa.run.RunState
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class Phase1VariablesTest {

    // region helpers

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap(), onError: OnErrorPolicy = OnErrorPolicy()) =
        RpaStep("s${n++}", action, params.toMap(), outputs, onError = onError)

    private fun run(vararg steps: RpaStep, vars: Map<String, RpaValue> = emptyMap()): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), random = Random(7), initialVariables = vars)
        r.start()
        while (!r.isDone) r.executeNext()
        return r
    }

    private fun vars(vararg steps: RpaStep, input: Map<String, RpaValue> = emptyMap()): Map<String, RpaValue> {
        val r = run(*steps, vars = input)
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        return r.variables
    }

    private fun failure(vararg steps: RpaStep, input: Map<String, RpaValue> = emptyMap()): String {
        val r = run(*steps, vars = input)
        assertEquals(RunState.Failed, r.state)
        return r.lastError!!.code
    }

    private fun texts(vararg s: String) = ListV(s.map { Text(it) })
    private fun nums(vararg d: Int) = ListV(d.map { Num(it.toDouble()) })
    private val people = RpaValue.Table(listOf("Name", "Age", "City"), listOf(
        listOf(Text("Ravi"), Num(30.0), Text("Pune")),
        listOf(Text("Asha"), Num(25.0), Text("Delhi")),
        listOf(Text("Kiran"), Num(35.0), Text("Pune")),
    ))
    private fun rules(vararg r: FilterRule) = ActionContext.RULES_JSON.encodeToString(ListSerializer(FilterRule.serializer()), r.toList())

    // endregion

    // region Expressions

    @Test fun templatesAndTypes() {
        val scope = RpaExpressions.Scope { mapOf("Name" to Text("Ravi"), "Count" to Num(4.0), "L" to texts("a", "b", "c"), "T" to people)[it] }
        assertEquals(Text("Hello Ravi!"), RpaExpressions.evaluate("Hello %Name%!", scope))
        assertEquals(Num(5.0), RpaExpressions.evaluate("%Count + 1%", scope))
        assertEquals(Text("50%"), RpaExpressions.evaluate("50%%", scope))
        assertEquals(Text("b"), RpaExpressions.evaluate("%L[1]%", scope))
        assertEquals(Text("c"), RpaExpressions.evaluate("%L[-1]%", scope))
        assertEquals(texts("b", "c"), RpaExpressions.evaluate("%L[1:]%", scope))
        assertEquals(Num(3.0), RpaExpressions.evaluate("%L.Count%", scope))
        assertEquals(Text("Asha"), RpaExpressions.evaluate("%T[1]['Name']%", scope))
        assertEquals(Num(35.0), RpaExpressions.evaluate("%T[2][1]%", scope))
        assertEquals(Num(3.0), RpaExpressions.evaluate("%T.RowsCount%", scope))
        assertEquals(RpaValue.Bool(true), RpaExpressions.evaluate("%Count > 3 and Name = 'Ravi' and not (Name = 'ravi')%", scope))
        assertEquals(Text("RAVI"), RpaExpressions.evaluate("%Name.ToUpper%", scope))
        assertEquals(nums(1, 2, 3), RpaExpressions.evaluate("%[1, 2, 3]%", scope))
        assertEquals(Num(2.0), RpaExpressions.evaluate("%(1 + 3) / 2%", scope))
        assertEquals(Num(1.0), RpaExpressions.evaluate("%7 mod 3%", scope))
        val table = RpaExpressions.evaluate("%{^['A', 'B'], [1, 'x']}%", scope) as RpaValue.Table
        assertEquals(listOf("A", "B"), table.columns)
        assertEquals(setOf("Name", "Count"), RpaExpressions.referencedVariables("Hi %Name% %Count + 1% %Name.Length%"))
        assertEquals("Count", RpaExpressions.variableName(" %Count% "))
        assertNull(RpaExpressions.variableName("%Count + 1%"))
    }

    @Test fun expressionErrorsAreClear() {
        val scope = RpaExpressions.Scope { null }
        assertEquals("VariableNotFoundError", runCatching { RpaExpressions.evaluate("%Missing%", scope) }.exceptionOrNull()!!.let { (it as com.kaivoflow.core.rpa.model.RpaError).code })
        assertTrue(runCatching { RpaExpressions.evaluate("50% off", scope) }.isFailure)
    }

    // endregion

    // region Set / increase / decrease / truncate / random

    @Test fun setVariableInfersNumbersAndKeepsTypes() {
        val v = vars(
            step("Variables.SetVariable", "Value" to "5", outputs = mapOf("Variable" to "A")),
            step("Variables.SetVariable", "Value" to "hello", outputs = mapOf("Variable" to "B")),
            step("Variables.SetVariable", "Value" to "%[1, 2]%", outputs = mapOf("Variable" to "C")),
            step("Variables.SetVariable", "Value" to "%A * 2%", outputs = mapOf("Variable" to "D")),
            step("Variables.SetVariable", "Value" to "007", outputs = mapOf("Variable" to "E")),
        )
        assertEquals(Num(5.0), v["A"]); assertEquals(Text("hello"), v["B"]); assertEquals(nums(1, 2), v["C"]); assertEquals(Num(10.0), v["D"])
        assertEquals(Num(7.0), v["E"])
    }

    @Test fun increaseDecreaseAndTruncate() {
        val v = vars(
            step("Variables.SetVariable", "Value" to "10", outputs = mapOf("Variable" to "X")),
            step("Variables.IncreaseVariable", "Value" to "%X%", "IncrementValue" to "5"),
            step("Variables.DecreaseVariable", "Value" to "%X%", "DecrementValue" to "2.5"),
            step("Variables.TruncateNumber", "Number" to "12.345"),
            step("Variables.TruncateNumber", "Number" to "12.345", "Operation" to "GetDecimalPart", outputs = mapOf("Result" to "Dec")),
            step("Variables.TruncateNumber", "Number" to "2.345", "Operation" to "RoundAtNthDecimalDigits", "DecimalPlaces" to "2", outputs = mapOf("Result" to "R")),
            step("Variables.TruncateNumber", "Number" to "2.5", "Operation" to "RoundAtNthDecimalDigits", "DecimalPlaces" to "0", outputs = mapOf("Result" to "Even")),
        )
        assertEquals(Num(12.5), v["X"])
        assertEquals(Num(12.0), v["TruncatedValue"])
        assertEquals("0.345", v["Dec"]!!.asText())
        assertEquals(Num(2.34), v["R"]) // halves round to even, like .NET
        assertEquals(Num(2.0), v["Even"])
    }

    @Test fun randomNumbersRespectBoundsAndDuplicates() {
        val v = vars(
            step("Variables.GenerateRandomNumber", "MinimumValue" to "1", "MaximumValue" to "6"),
            step("Variables.GenerateRandomNumber", "MinimumValue" to "1", "MaximumValue" to "10", "GenerateMultipleNumbers" to "True", "NumbersCount" to "10"),
        )
        val one = (v["RandomNumber"] as Num).value
        assertTrue(one in 1.0..6.0)
        val many = (v["RandomNumbers"] as ListV).items.map { (it as Num).value.toInt() }
        assertEquals((1..10).toSet(), many.toSet())
        assertEquals("GenerateRandomNumberError", failure(step("Variables.GenerateRandomNumber", "MinimumValue" to "1", "MaximumValue" to "3", "GenerateMultipleNumbers" to "True", "NumbersCount" to "5")))
        assertEquals("GenerateRandomNumberError", failure(step("Variables.GenerateRandomNumber", "MinimumValue" to "9", "MaximumValue" to "3")))
    }

    // endregion

    // region Lists

    @Test fun listActions() {
        val v = vars(
            step("Variables.CreateNewList", outputs = mapOf("List" to "L")),
            step("Variables.AddItemToList", "Item" to "b", "List" to "%L%"),
            step("Variables.AddItemToList", "Item" to "%['a', 'c', 'b']%", "List" to "%L%"),
            step("Variables.SetVariable", "Value" to "%L%", outputs = mapOf("Variable" to "Copy")),
            step("Variables.RemoveDuplicateItemsFromList", "List" to "%L%"),
            step("Variables.SortList", "List" to "%L%"),
            step("Variables.ReverseList", "List" to "%Copy%"),
            step("Variables.RemoveItemFromList", "Mode" to "Value", "Item" to "b", "AllOccurrences" to "True", "List" to "%Copy%"),
            step("Variables.MergeLists", "FirstList" to "%L%", "SecondList" to "%['z']%"),
            step("Variables.FindCommonListItems", "FirstList" to "%L%", "SecondList" to "%['c', 'q']%"),
            step("Variables.SubtractLists", "FirstList" to "%L%", "SecondList" to "%['a']%"),
        )
        assertEquals(texts("a", "b", "c"), v["L"])
        assertEquals(texts("c", "a"), v["Copy"])
        assertEquals(texts("a", "b", "c", "z"), v["OutputList"])
        assertEquals(texts("c"), v["IntersectionList"])
        assertEquals(texts("b", "c"), v["ListDifference"])
    }

    @Test fun removeByIndexAndErrors() {
        val v = vars(step("Variables.RemoveItemFromList", "ItemIndex" to "0", "List" to "%L%"), input = mapOf("L" to texts("x", "y")))
        assertEquals(texts("y"), v["L"])
        assertEquals("IndexOutOfRangeError", failure(step("Variables.RemoveItemFromList", "ItemIndex" to "5", "List" to "%L%"), input = mapOf("L" to texts("x"))))
        assertEquals("ItemNotFoundError", failure(step("Variables.RemoveItemFromList", "Mode" to "Value", "Item" to "q", "List" to "%L%"), input = mapOf("L" to texts("x"))))
    }

    @Test fun sortByPropertyClearShuffleAndDistinctIgnoringCase() {
        val objs = ListV(listOf(
            RpaValue.Obj(mapOf("name" to Text("b"), "age" to Num(2.0))),
            RpaValue.Obj(mapOf("name" to Text("a"), "age" to Num(9.0))),
            RpaValue.Obj(mapOf("name" to Text("c"), "age" to Num(2.0))),
        ))
        val v = vars(
            step("Variables.SortList", "List" to "%O%", "SortByProperty" to "True", "Property1" to "age", "SortDirection1" to "Descending", "Property2" to "name"),
            step("Variables.RemoveDuplicateItemsFromList", "List" to "%T%", "IgnoreCase" to "True"),
            step("Variables.ShuffleList", "List" to "%N%"),
            step("Variables.ClearList", "List" to "%C%"),
            input = mapOf("O" to objs, "T" to texts("A", "a", "B"), "N" to nums(1, 2, 3, 4), "C" to nums(1)),
        )
        assertEquals(listOf("a", "b", "c"), (v["O"] as ListV).items.map { ((it as RpaValue.Obj).fields["name"] as Text).value })
        assertEquals(texts("A", "B"), v["T"])
        assertEquals(setOf(1, 2, 3, 4), (v["N"] as ListV).items.map { (it as Num).value.toInt() }.toSet())
        assertEquals(ListV(emptyList()), v["C"])
    }

    @Test fun filterListWithRules() {
        val v = vars(
            step("Variables.FilterList", "ListToFilter" to "%L%", "Filters" to rules(FilterRule(operator = "GreaterThan", value = "2"), FilterRule("Or", operator = "Equal", value = "1"))),
            input = mapOf("L" to nums(1, 2, 3, 4)),
        )
        assertEquals(nums(1, 3, 4), v["FilteredList"])
    }

    @Test fun jsonRoundTrip() {
        val v = vars(
            step("Variables.ConvertJsonToCustomObject", "Json" to """{"name":"Ravi","tags":["a","b"],"age":30,"ok":true}"""),
            step("Variables.SetVariable", "Value" to "%JsonAsCustomObject.tags[1]%", outputs = mapOf("Variable" to "Tag")),
            step("Variables.ConvertCustomObjectToJson", "CustomObject" to "%JsonAsCustomObject%"),
        )
        assertEquals(Text("b"), v["Tag"])
        assertTrue((v["CustomObjectAsJson"] as Text).value.contains("\"age\": 30"))
        assertEquals("ParseJsonError", failure(step("Variables.ConvertJsonToCustomObject", "Json" to "{oops")))
    }

    // endregion

    // region Data tables

    private fun tableJson(cols: List<String>, rows: List<List<String>>) = ActionContext.RULES_JSON.encodeToString(TableDefinition.serializer(), TableDefinition(cols, rows))

    @Test fun createInsertUpdateDelete() {
        val v = vars(
            step("Variables.CreateNewDatatable", "InputTable" to tableJson(listOf("Name", "Age"), listOf(listOf("Ravi", "30"), listOf("Asha", "25")))),
            step("Variables.AddRowToDataTable", "DataTable" to "%DataTable%", "RowToAdd" to "%['Kiran', 35]%"),
            step("Variables.AddRowToDataTable", "DataTable" to "%DataTable%", "PositionToAddRow" to "BeforeRowIndex", "RowIndex" to "0", "RowToAdd" to "%['First', 1]%"),
            step("Variables.ModifyDataTableItem", "DataTable" to "%DataTable%", "ColumnNameOrIndex" to "Age", "RowIndex" to "1", "Value" to "31"),
            step("Variables.DeleteRowFromDataTable", "DataTable" to "%DataTable%", "RowIndex" to "2"),
            step("Variables.AddColumnToDataTable", "DataTable" to "%DataTable%", "ColumnName" to "City"),
            step("Variables.RetrieveDataTableColumnIntoList", "DataTable" to "%DataTable%", "ColumnNameOrIndex" to "0"),
        )
        val t = v["DataTable"] as RpaValue.Table
        assertEquals(listOf("Name", "Age", "City"), t.columns)
        assertEquals(listOf("First", "Ravi", "Kiran"), t.rows.map { it[0].asText() })
        assertEquals("31", t.rows[1][1].asText())
        assertEquals(texts("First", "Ravi", "Kiran"), v["ColumnAsList"])
        assertEquals("InvalidInputError", failure(step("Variables.AddRowToDataTable", "DataTable" to "%T%", "RowToAdd" to "%['x']%"), input = mapOf("T" to people)))
        assertEquals("DuplicateColumnNameError", failure(step("Variables.AddColumnToDataTable", "DataTable" to "%T%", "ColumnName" to "name"), input = mapOf("T" to people)))
        assertEquals("ColumnNameNotFoundError", failure(step("Variables.ModifyDataTableItem", "DataTable" to "%T%", "ColumnNameOrIndex" to "Nope", "RowIndex" to "0", "Value" to "1"), input = mapOf("T" to people)))
    }

    @Test fun findReplaceSortFilterDedupe() {
        val v = vars(
            step("Variables.FindOrReplaceInDataTable", "DataTable" to "%T%", "SearchMode" to "FindAndReplace", "ValueToFind" to "pune", "TextToReplaceWith" to "Mumbai"),
            step("Variables.SortDataTable", "DataTable" to "%T%", "ColumnName" to "Age", "Order" to "Descending"),
            step("Variables.FilterDataTable", "DataTable" to "%T%", "Filters" to rules(FilterRule(column = "City", operator = "Equal", value = "Mumbai"), FilterRule("And", "Age", "LessThan", "33"))),
            input = mapOf("T" to people),
        )
        val t = v["T"] as RpaValue.Table
        assertEquals(listOf("Kiran", "Ravi", "Asha"), t.rows.map { it[0].asText() })
        assertEquals(2, (v["DataTableMatches"] as RpaValue.Table).rows.size)
        assertEquals(listOf("Ravi"), (v["FilteredDataTable"] as RpaValue.Table).rows.map { it[0].asText() })

        val dup = RpaValue.Table(listOf("A"), listOf(listOf(Num(1.0)), listOf(Num(1.0)), listOf(Text("")), listOf(Num(2.0))))
        val d = vars(
            step("Variables.DeleteEmptyRowsFromDataTable", "DataTable" to "%D%"),
            step("Variables.DeleteDuplicateRowsFromDataTable", "DataTable" to "%D%"),
            input = mapOf("D" to dup),
        )
        assertEquals(2, (d["D"] as RpaValue.Table).rows.size)
        val mixed = RpaValue.Table(listOf("A"), listOf(listOf(Num(1.0)), listOf(Text("x"))))
        assertEquals("ColumnTypeMismatchError", failure(step("Variables.SortDataTable", "DataTable" to "%D%", "ColumnName" to "A"), input = mapOf("D" to mixed)))
        assertEquals("InvalidRegexError", failure(step("Variables.FindOrReplaceInDataTable", "DataTable" to "%T%", "ValueToFind" to "(", "UseRegex" to "True"), input = mapOf("T" to people)))
    }

    @Test fun mergeAndJoin() {
        val other = RpaValue.Table(listOf("Name", "Pin"), listOf(listOf(Text("Zed"), Num(1.0))))
        val v = vars(
            step("Variables.MergeDataTables", "FirstDataTable" to "%A%", "SecondDataTable" to "%B%"),
            input = mapOf("A" to people, "B" to other),
        )
        val m = v["A"] as RpaValue.Table
        assertEquals(listOf("Name", "Age", "City", "Pin"), m.columns)
        assertEquals(4, m.rows.size)
        assertEquals("MissingSchemaError", failure(step("Variables.MergeDataTables", "FirstDataTable" to "%A%", "SecondDataTable" to "%B%", "MergeMode" to "ErrorOnExtraColumns"), input = mapOf("A" to people, "B" to other)))

        val cities = RpaValue.Table(listOf("City", "State"), listOf(listOf(Text("Pune"), Text("MH")), listOf(Text("Goa"), Text("GA"))))
        val joinRules = ActionContext.RULES_JSON.encodeToString(ListSerializer(JoinRule.serializer()), listOf(JoinRule("City", "Equal", "City")))
        val j = vars(
            step("Variables.JoinDataTable", "FirstDataTable" to "%P%", "SecondDataTable" to "%C%", "JoinRules" to joinRules),
            step("Variables.JoinDataTable", "FirstDataTable" to "%P%", "SecondDataTable" to "%C%", "JoinRules" to joinRules, "JoinOperation" to "Full", outputs = mapOf("JoinedDataTable" to "Full")),
            input = mapOf("P" to people, "C" to cities),
        )
        val inner = j["JoinedDataTable"] as RpaValue.Table
        assertEquals(listOf("Name", "Age", "City", "City (2)", "State"), inner.columns)
        assertEquals(2, inner.rows.size)
        assertEquals(4, (j["Full"] as RpaValue.Table).rows.size)
    }

    @Test fun csvReadWrite() {
        val csv = "Name,Note\nRavi,\"Hi, there\"\nAsha,\"say \"\"yes\"\"\"\n"
        val v = vars(
            step("Variables.GenerateDataTableFromCSV", "CSVText" to "%Csv%", "FirstLineContainsColumnNames" to "True"),
            step("Variables.ConvertDataTableToCSV", "DataTable" to "%CSVTable%", "IncludeColumnNames" to "True"),
            input = mapOf("Csv" to Text(csv)),
        )
        val t = v["CSVTable"] as RpaValue.Table
        assertEquals(listOf("Name", "Note"), t.columns)
        assertEquals("Hi, there", t.rows[0][1].asText())
        assertEquals("say \"yes\"", t.rows[1][1].asText())
        assertEquals("Name,Note\r\nRavi,\"Hi, there\"\r\nAsha,\"say \"\"yes\"\"\"", (v["CSVText"] as Text).value)
        val fixed = CsvCodec.read("AB12\nCD34", fixedWidths = listOf(2, 2))
        assertEquals(listOf("Column1", "Column2"), fixed.columns)
        assertEquals(Num(34.0), fixed.rows[1][1])
        assertEquals(Text("007"), CsvCodec.read("007").rows[0][0])
        assertNotNull(JsonCodec.parse("[1,2]") as? ListV)
    }

    // endregion

    // region Run, debug, errors, validation

    @Test fun steppingBreakpointsAndRunFromHere() {
        val a = step("Variables.SetVariable", "Value" to "1", outputs = mapOf("Variable" to "A"))
        val b = step("Variables.IncreaseVariable", "Value" to "%A%", "IncrementValue" to "1")
        val c = step("Variables.IncreaseVariable", "Value" to "%A%", "IncrementValue" to "10")
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, listOf(a, b, c)))))
        r.start()
        r.executeNext()
        assertTrue(r.atBreakpoint(setOf(b.id), resumedAt = -1))
        r.pause(); assertEquals(RunState.Paused, r.state)
        assertFalse("the step it resumed from doesn't stop it again", r.atBreakpoint(setOf(b.id), resumedAt = 1))
        r.resume(); r.executeNext()
        assertEquals(Num(2.0), r.variables["A"])
        r.executeNext()
        assertEquals(RunState.Finished, r.state)
        assertEquals(Num(12.0), r.variables["A"])

        val from = RpaRun(r.flow, initialVariables = mapOf("A" to Num(100.0)))
        from.start(fromIndex = 2)
        while (!from.isDone) from.executeNext()
        assertEquals(Num(110.0), from.variables["A"])
    }

    @Test fun onErrorRetryThenContinueWithRule() {
        val policy = OnErrorPolicy(
            retry = RetryPolicy(RetryPolicy.Kind.Fixed, times = 2, interval = 3),
            handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Err", "failed")), outcome = ErrorHandler.Outcome.GoToNextAction)),
        )
        val bad = step("Variables.IncreaseVariable", "Value" to "%Missing%", "IncrementValue" to "1", onError = policy)
        val after = step("Variables.SetVariable", "Value" to "done", outputs = mapOf("Variable" to "Z"))
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, listOf(bad, after)))))
        r.start()
        val first = r.executeNext()!!
        assertEquals(3000L, first.retryInMs); assertEquals(0, r.pc) // retry pending
        assertEquals(3000L, r.executeNext()!!.retryInMs); assertEquals(0, r.pc)
        val last = r.executeNext()!!
        assertNull(last.retryInMs)
        assertTrue(last.continued)
        r.executeNext()
        assertEquals(RunState.Finished, r.state)
        assertEquals(Text("failed"), r.variables["Err"])
        assertEquals(Text("done"), r.variables["Z"])
    }

    @Test fun failedStepLeavesVariablesUntouchedAndDisabledStepsSkip() {
        val vars = mutableMapOf<String, RpaValue>("L" to texts("a"))
        val res = RpaRun.execute(step("Variables.RemoveItemFromList", "ItemIndex" to "9", "List" to "%L%"), vars)
        assertNotNull(res.error)
        assertEquals(texts("a"), vars["L"])
        val off = step("Variables.SetVariable", "Value" to "x", outputs = mapOf("Variable" to "Q")).copy(disabled = true)
        assertNull(run(off).variables["Q"])
    }

    @Test fun validatorFindsProblems() {
        val flow = RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, listOf(
            step("Variables.AddItemToList", "Item" to "x", "List" to "%Nope%"),
            step("Variables.IncreaseVariable", "Value" to "plain", "IncrementValue" to ""),
            step("Variables.SetVariable", "Value" to "1", outputs = mapOf("Variable" to "9bad")),
        ))))
        val issues = RpaValidator.check(flow).map { it.message }
        assertTrue(issues.any { it.contains("Variable 'Nope' doesn't exist") })
        assertTrue(issues.any { it.contains("Pick a variable") })
        assertTrue(issues.any { it.contains("don't start with a digit") })
    }

    @Test fun catalogCoversTheWholeVariablesGroupWithSummaries() {
        val ids = RpaCatalog.inGroup("Variables").map { it.spec.id }
        assertEquals(36, ids.size)
        assertEquals(ids.size, ids.toSet().size)
        RpaCatalog.actions.forEach { a ->
            val s = a.spec.newStep("x", emptySet())
            assertTrue(a.spec.id, RpaRun.summary(s).isNotBlank())
            assertEquals(a.spec.outputs.size, s.outputs.size)
        }
        assertTrue(RpaCatalog.groups.first().ready)
        assertEquals("NewVar2", com.kaivoflow.core.rpa.catalog.ActionSpec.uniqueName("NewVar", setOf("NewVar")))
        assertEquals(RpaFlow("x", "y").copy(), RpaFlow.decode(RpaFlow.json.encodeToString(RpaFlow.serializer(), RpaFlow("x", "y"))))
    }

    // endregion

    @Test fun summariesReadWell() {
        val set = RpaStep("a", "Variables.SetVariable", mapOf("Value" to "Hello %Name% and %Count + 1% done"), mapOf("Variable" to "Greeting"))
        assertEquals("Set Greeting to 'Hello 'Name' and 'Count + 1' done'", com.kaivoflow.core.rpa.run.StepSummary.plain(set))
        val parts = com.kaivoflow.core.rpa.run.StepSummary.parts(set)
        assertEquals(listOf("Greeting", "Name", "Count"), parts.filterIsInstance<com.kaivoflow.core.rpa.run.StepSummary.Part.Variable>().map { it.text })
        val add = RpaStep("b", "Variables.AddItemToList", mapOf("Item" to "5", "List" to "%L%"))
        assertEquals("Add 5 to L", com.kaivoflow.core.rpa.run.StepSummary.plain(add))
        val rnd = RpaStep("c", "Variables.GenerateRandomNumber", outputsOff = setOf("RandomNumber"))
        assertEquals("Pick a random number from 0 to 100", com.kaivoflow.core.rpa.run.StepSummary.plain(rnd))
    }
}
