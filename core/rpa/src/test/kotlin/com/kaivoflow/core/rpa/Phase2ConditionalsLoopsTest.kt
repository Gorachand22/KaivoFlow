package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.model.ActionIds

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
import com.kaivoflow.core.rpa.run.BlockStructure
import com.kaivoflow.core.rpa.run.ConditionOperator
import com.kaivoflow.core.rpa.run.Conditions
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2: Conditionals, Loops, blocks and On error, run end to end. */
class Phase2ConditionalsLoopsTest {

    // region helpers

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap(), onError: OnErrorPolicy = OnErrorPolicy(), disabled: Boolean = false) =
        RpaStep("s${n++}", ActionIds.canonical(if ('.' in action) action else "LanguageConstructs.$action"), params.toMap(), outputs, disabled = disabled, onError = onError)

    private fun set(name: String, value: String) = step("Assign", "Value" to value, outputs = mapOf("Variable" to name))
    private fun inc(name: String, by: String = "1") = step("Variables.IncreaseVariable", "Value" to "%$name%", "IncrementValue" to by)
    private fun cond(action: String, a: String, op: ConditionOperator, b: String = "", ignoreCase: Boolean = false) =
        step(action, "FirstOperand" to a, "Operator" to op.value, "SecondOperand" to b, "IgnoreCase" to ignoreCase.toString())
    private fun end() = step("End")

    private fun flow(vararg steps: RpaStep, subflows: List<RpaSubflow> = emptyList()) = RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList())) + subflows)

    private fun run(vararg steps: RpaStep, subflows: List<RpaSubflow> = emptyList(), vars: Map<String, RpaValue> = emptyMap()): RpaRun {
        val r = RpaRun(flow(*steps, subflows = subflows), initialVariables = vars)
        r.start()
        var guard = 0
        while (!r.isDone && guard++ < 10_000) r.executeNext()
        return r
    }

    private fun vars(vararg steps: RpaStep, subflows: List<RpaSubflow> = emptyList(), input: Map<String, RpaValue> = emptyMap()): Map<String, RpaValue> {
        val r = run(*steps, subflows = subflows, vars = input)
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        return r.variables
    }

    private fun test(a: RpaValue, op: ConditionOperator, b: RpaValue = RpaValue.Blank, ignoreCase: Boolean = false) = Conditions.test(a, op, b, ignoreCase)

    // endregion

    // region Conditions and type conversion

    @Test fun literalsAreTyped() {
        val none = com.kaivoflow.core.rpa.expr.RpaExpressions.Scope { null }
        assertEquals(Num(5.0), Conditions.operand("5", none))
        assertEquals(Num(-2.5), Conditions.operand(" -2.5 ", none))
        assertEquals(RpaValue.Bool(true), Conditions.operand("True", none))
        assertEquals(Text("abc"), Conditions.operand("abc", none))
        assertEquals(Text("5"), Conditions.operand("%'5'%", none))
    }

    @Test fun numbersCompareNumericallyAgainstNumericText() {
        assertTrue(test(Text("10"), ConditionOperator.GreaterThan, Num(9.0)))
        assertTrue(test(Num(5.0), ConditionOperator.Equal, Text("5.0")))
        assertTrue(test(Num(5.0), ConditionOperator.NotEqual, Text("five")))
        assertFalse(test(Num(5.0), ConditionOperator.Equal, Text("five")))
    }

    @Test fun twoTextsCompareAsText() {
        // Text compared with text goes alphabetically: '10' < '9' until converted to numbers.
        assertTrue(test(Text("10"), ConditionOperator.LessThan, Text("9")))
        assertTrue(test(Text("apple"), ConditionOperator.LessThan, Text("Banana")))
        assertFalse("= on text is case-sensitive", test(Text("Ann"), ConditionOperator.Equal, Text("ann")))
    }

    @Test fun orderingUnrelatedKindsIsPadsOperatorError() {
        val r = run(set("N", "5"), cond("If", "%N%", ConditionOperator.GreaterThan, "abc"), end())
        assertEquals(RunState.Failed, r.state)
        assertEquals("Can't compare a Numeric value with a Text value using '>'.", r.lastError!!.message)
    }

    @Test fun textOperatorsAndIgnoreCase() {
        assertTrue(test(Text("Hello World"), ConditionOperator.Contains, Text("world"), ignoreCase = true))
        assertFalse(test(Text("Hello World"), ConditionOperator.Contains, Text("world")))
        assertTrue(test(Text("Report.pdf"), ConditionOperator.EndsWith, Text(".PDF"), ignoreCase = true))
        assertTrue(test(Text("abc"), ConditionOperator.NotStartsWith, Text("b")))
        assertTrue("a list contains an equal item", test(ListV(listOf(Num(1.0), Num(2.0))), ConditionOperator.Contains, Num(2.0)))
    }

    @Test fun emptyAndBlank() {
        assertTrue(test(Text(""), ConditionOperator.IsEmpty))
        assertTrue(test(ListV(emptyList()), ConditionOperator.IsEmpty))
        assertTrue(test(RpaValue.Table(listOf("A"), emptyList()), ConditionOperator.IsEmpty))
        assertFalse(test(Num(0.0), ConditionOperator.IsEmpty))
        assertTrue(test(Text("   "), ConditionOperator.IsBlank))
        assertFalse(test(Text("   "), ConditionOperator.IsEmpty))
        assertTrue(test(RpaValue.Blank, ConditionOperator.IsBlank))
    }

    @Test fun booleansCompareWithTrueAndFalseLiterals() {
        val v = vars(set("Flag", "%1 = 1%"), cond("If", "%Flag%", ConditionOperator.Equal, "True"), set("Seen", "yes"), end())
        assertEquals(Text("yes"), v["Seen"])
    }

    // endregion

    // region If / Else if / Else

    private fun grade(score: String): String? {
        val v = vars(
            set("Score", score),
            cond("If", "%Score%", ConditionOperator.GreaterThanOrEqual, "90"), set("Grade", "A"),
            cond("ElseIf", "%Score%", ConditionOperator.GreaterThanOrEqual, "75"), set("Grade", "B"),
            step("Else"), set("Grade", "C"),
            end(),
            set("After", "ok"),
        )
        assertEquals(Text("ok"), v["After"])
        return (v["Grade"] as Text?)?.value
    }

    @Test fun ifElseIfElseRunsExactlyOneBranch() {
        assertEquals("A", grade("95"))
        assertEquals("B", grade("80"))
        assertEquals("C", grade("10"))
    }

    @Test fun nestedIfAndDisabledBlock() {
        val v = vars(
            set("X", "1"),
            cond("If", "%X%", ConditionOperator.Equal, "1"),
            cond("If", "%X%", ConditionOperator.Equal, "2"), set("Inner", "wrong"), end(),
            set("Outer", "ran"),
            end(),
            cond("If", "%X%", ConditionOperator.Equal, "1").copy(disabled = true), set("Skipped", "wrong"), end(),
        )
        assertEquals(Text("ran"), v["Outer"])
        assertFalse("Inner" in v)
        assertFalse("a disabled If skips its whole block" , "Skipped" in v)
    }

    // endregion

    // region Switch

    private fun dispatch(value: String): String? = (vars(
        set("Day", value),
        step("Switch", "ValueToCheck" to "%Day%"),
        step("Case", "Operator" to "Equal", "ValueToCompare" to "Sat"), set("Kind", "weekend"),
        step("Case", "Operator" to "StartsWith", "ValueToCompare" to "s", "IgnoreCase" to "True"), set("Kind", "s-day"),
        step("CaseDefault"), set("Kind", "weekday"),
        end(),
    )["Kind"] as Text?)?.value

    @Test fun switchRunsTheFirstMatchingCaseOnly() {
        assertEquals("weekend", dispatch("Sat"))
        assertEquals("s-day", dispatch("Sun"))
        assertEquals("weekday", dispatch("Mon"))
    }

    // endregion

    // region Loops

    @Test fun loopCountsUpDownAndSkipsEmptyRanges() {
        val up = vars(set("Sum", "0"), step("Loop", "StartFrom" to "1", "EndTo" to "5", "IncrementBy" to "1"), inc("Sum", "%LoopIndex%"), end())
        assertEquals(Num(15.0), up["Sum"]); assertEquals(Num(5.0), up["LoopIndex"])
        val down = vars(set("L", "%''%"), step("Loop", "StartFrom" to "10", "EndTo" to "1", "IncrementBy" to "-3"), set("L", "%L%%LoopIndex%,"), end())
        assertEquals(Text("10,7,4,1,"), down["L"])
        val none = vars(set("Hit", "0"), step("Loop", "StartFrom" to "5", "EndTo" to "1", "IncrementBy" to "1"), inc("Hit"), end())
        assertEquals(Num(0.0), none["Hit"])
    }

    @Test fun loopWithZeroIncrementFails() {
        val r = run(step("Loop", "StartFrom" to "1", "EndTo" to "3", "IncrementBy" to "0"), end())
        assertEquals(RunState.Failed, r.state)
    }

    @Test fun forEachWalksListsTableRowsAndRowCells() {
        val list = vars(set("Sum", "0"), step("Foreach", "ValueToIterate" to "%[1, 2, 3]%"), inc("Sum", "%CurrentItem%"), end())
        assertEquals(Num(6.0), list["Sum"])
        val table = RpaValue.Table(listOf("Name", "Age"), listOf(listOf(Text("Ann"), Num(30.0)), listOf(Text("Bo"), Num(40.0))))
        val rows = vars(set("Total", "0"), step("Foreach", "ValueToIterate" to "%T%"), inc("Total", "%CurrentItem['Age']%"), end(), input = mapOf("T" to table))
        assertEquals(Num(70.0), rows["Total"])
        assertTrue(rows["CurrentItem"] is RpaValue.Row)
        val cells = vars(set("Joined", "%''%"), step("Foreach", "ValueToIterate" to "%T[0]%"), set("Joined", "%Joined%%CurrentItem%;"), end(), input = mapOf("T" to table))
        assertEquals(Text("Ann;30;"), cells["Joined"])
    }

    @Test fun forEachOverTextIsPadsIteratorError() {
        val r = run(set("S", "abc"), step("Foreach", "ValueToIterate" to "%S%"), end())
        assertEquals(RunState.Failed, r.state)
        assertEquals("'S' isn't a list, data table or data row, so For each can't go through it.", r.lastError!!.message)
    }

    @Test fun loopConditionRepeatsWhileTrue() {
        val v = vars(set("I", "0"), cond("While", "%I%", ConditionOperator.LessThan, "4"), inc("I"), end())
        assertEquals(Num(4.0), v["I"])
    }

    @Test fun exitLoopAndNextLoopActOnTheInnermostLoop() {
        val v = vars(
            set("Odd", "0"), set("Pairs", "0"),
            step("Loop", "StartFrom" to "1", "EndTo" to "10", "IncrementBy" to "1"),
            cond("If", "%LoopIndex%", ConditionOperator.GreaterThan, "5"), step("Break"), end(),
            cond("If", "%LoopIndex mod 2%", ConditionOperator.Equal, "0"), step("Continue"), end(),
            inc("Odd"),
            step("Foreach", "ValueToIterate" to "%[1, 2, 3]%"),
            cond("If", "%CurrentItem%", ConditionOperator.Equal, "3"), step("Break"), end(),
            inc("Pairs"),
            end(),
            end(),
        )
        assertEquals("1, 3, 5", Num(3.0), v["Odd"])
        assertEquals("two inner items per odd index", Num(6.0), v["Pairs"])
    }

    // endregion

    // region Structure

    @Test fun structureErrorsUsePadsMessages() {
        fun issues(vararg s: RpaStep) = BlockStructure.of(s.toList()).issues.map { it.message }
        assertEquals(listOf("This block has no End."), issues(cond("If", "1", ConditionOperator.Equal, "1")))
        assertEquals(listOf("Else must be inside an If block."), issues(step("Else")))
        assertEquals(listOf("Case must be inside a Switch block."), issues(step("Case")))
        assertEquals(listOf("Inside a Switch, actions must sit under a Case or Default case."), issues(step("Switch", "ValueToCheck" to "1"), set("A", "1"), end()))
        assertEquals(listOf("Next loop must be inside a loop."), issues(step("Continue")))
        assertEquals(listOf("This End has no block to close."), issues(end()))
        assertEquals(listOf("Else if must come before Else."),
            issues(cond("If", "1", ConditionOperator.Equal, "1"), step("Else"), cond("ElseIf", "1", ConditionOperator.Equal, "1"), end()))
    }

    @Test fun brokenStructureStopsTheRunAndShowsInValidator() {
        val f = flow(cond("If", "1", ConditionOperator.Equal, "1"), set("A", "1"))
        assertTrue(RpaValidator.check(f).any { it.message == "This block has no End." })
        val r = RpaRun(f); r.start()
        assertEquals(RunState.Failed, r.state)
    }

    @Test fun depthIndentsBlocks() {
        val s = listOf(cond("If", "1", ConditionOperator.Equal, "1"), step("Loop", "StartFrom" to "1", "EndTo" to "2", "IncrementBy" to "1"), set("A", "1"), end(), step("Else"), set("B", "1"), end())
        assertEquals(listOf(0, 1, 2, 1, 0, 1, 0), BlockStructure.of(s).depth.toList())
    }

    // endregion

    // region On error

    @Test fun handlerForTheErrorKindWinsOverAllErrors() {
        val policy = OnErrorPolicy(handlers = listOf(
            ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Which", "all")), outcome = ErrorHandler.Outcome.GoToNextAction),
            ErrorHandler("IndexOutOfRangeError", listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Which", "index")), ErrorHandler.Outcome.GoToNextAction),
        ))
        val v = vars(step("Variables.CreateNewList", outputs = mapOf("List" to "L")), step("Variables.RemoveItemFromList", "Mode" to "Index", "ItemIndex" to "3", "List" to "%L%", onError = policy))
        assertEquals(Text("index"), v["Which"])
    }

    @Test fun throwErrorStillRunsItsRules() {
        val policy = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Note", "failed")))))
        val r = run(inc("Missing").copy(onError = policy))
        assertEquals(RunState.Failed, r.state)
        assertEquals(Text("failed"), r.variables["Note"])
    }

    @Test fun repeatActionTriesAgainAfterRulesFixTheCause() {
        val policy = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "X", "%41%")), outcome = ErrorHandler.Outcome.RepeatAction)))
        val v = vars(inc("X").copy(onError = policy))
        assertEquals(Num(42.0), v["X"])
    }

    @Test fun runSubflowRuleRunsBeforeTheFlowContinues() {
        val cleanup = RpaSubflow("Cleanup", listOf(set("Cleaned", "yes")))
        val policy = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.RunSubflow, "Cleanup")), outcome = ErrorHandler.Outcome.GoToNextAction)))
        val r = RpaRun(flow(inc("Missing").copy(onError = policy), set("After", "%Cleaned%"), subflows = listOf(cleanup)))
        r.start()
        r.executeNext()
        assertEquals("the subflow runs next", "Cleanup", r.currentSubflow)
        while (!r.isDone) r.executeNext()
        assertEquals(RunState.Finished, r.state)
        assertEquals(Text("yes"), r.variables["After"])
    }

    @Test fun exponentialRetryDelaysGrowAndCap() {
        val p = RetryPolicy(RetryPolicy.Kind.Exponential, times = 5, interval = 2, minimum = 2, maximum = 10)
        assertEquals(listOf(2, 4, 8, 10, 10), p.delays())
        assertEquals(listOf(2), RetryPolicy(RetryPolicy.Kind.Fixed).delays())
    }

    // endregion

    // region Designer support

    @Test fun summariesReadWell() {
        assertEquals("If Score >= 90 then", StepSummary.plain(cond("If", "%Score%", ConditionOperator.GreaterThanOrEqual, "90")))
        assertEquals("If Name contains 'Ann' then", StepSummary.plain(cond("If", "%Name%", ConditionOperator.Contains, "Ann")))
        assertEquals("Else if List is empty then", StepSummary.plain(cond("ElseIf", "%List%", ConditionOperator.IsEmpty)))
        assertEquals("Loop LoopIndex from 1 to 10 with step 1", StepSummary.plain(step("Loop", "StartFrom" to "1", "EndTo" to "10", "IncrementBy" to "1")))
        assertEquals("For each CurrentItem in Items", StepSummary.plain(step("Foreach", "ValueToIterate" to "%Items%")))
        assertEquals("While I < 4", StepSummary.plain(cond("While", "%I%", ConditionOperator.LessThan, "4")))
        assertEquals("Case = 'Sat'", StepSummary.plain(step("Case", "Operator" to "Equal", "ValueToCompare" to "Sat")))
    }

    @Test fun runUntilStopsAtAStepInsideALoop() {
        val target = inc("Sum", "%LoopIndex%")
        val r = RpaRun(flow(set("Sum", "0"), step("Loop", "StartFrom" to "1", "EndTo" to "3", "IncrementBy" to "1"), target, end()))
        r.runUntil(2)
        assertEquals(Num(1.0), r.variables["LoopIndex"])
        assertEquals(Num(0.0), r.variables["Sum"])
    }

    @Test fun loopVariablesAreKnownToTheValidator() {
        val f = flow(step("Foreach", "ValueToIterate" to "%[1]%"), set("X", "%CurrentItem%"), end())
        assertTrue(RpaValidator.check(f).none { !it.warning })
    }

    // endregion
}
