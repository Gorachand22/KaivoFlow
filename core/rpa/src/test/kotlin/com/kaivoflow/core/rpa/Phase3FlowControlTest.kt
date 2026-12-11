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
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.run.BlockStructure
import com.kaivoflow.core.rpa.run.ConditionOperator
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 3: Flow control — labels, subflows, stop, wait, last error, custom errors, On block error, safe stop, regions. */
class Phase3FlowControlTest {

    // region helpers

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap(), onError: OnErrorPolicy = OnErrorPolicy()) =
        RpaStep("s${n++}", ActionIds.canonical(if ('.' in action) action else "LanguageConstructs.$action"), params.toMap(), outputs, onError = onError)

    private fun set(name: String, value: String) = step("Assign", "Value" to value, outputs = mapOf("Variable" to name))
    private fun inc(name: String) = step("Variables.IncreaseVariable", "Value" to "%$name%", "IncrementValue" to "1")
    private fun ifCond(a: String, op: ConditionOperator, b: String) = step("If", "FirstOperand" to a, "Operator" to op.value, "SecondOperand" to b)
    private fun label(name: String) = step("Label", "LabelName" to name)
    private fun goTo(name: String) = step("GoTo", "Label" to name)
    private fun call(name: String) = step("CallFunction", "Function" to name, "InputAsExpression" to "False")
    private fun end() = step("End")
    private fun block(name: String, policy: OnErrorPolicy) = step("Block", "Name" to name, onError = policy)
    private fun throwError(code: String, message: String = "boom") = step("Control.ThrowCustomError", "CustomErrorCode" to code, "CustomErrorMessage" to message)
    /** Fails: the variable doesn't exist (an ordinary action error, IncompatibleType / VariableNotFound). */
    private fun failing() = step("Variables.RemoveItemFromList", "Mode" to "Index", "ItemIndex" to "9", "List" to "%L%")

    private fun flow(main: List<RpaStep>, vararg subflows: RpaSubflow) = RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, main)) + subflows)

    private fun run(main: List<RpaStep>, vararg subflows: RpaSubflow, safeStopAfter: Int = -1): RpaRun {
        val r = RpaRun(flow(main, *subflows))
        r.start()
        var steps = 0
        while (!r.isDone && steps < 10_000) { r.executeNext(); if (++steps == safeStopAfter) r.requestSafeStop() }
        return r
    }

    private fun finished(main: List<RpaStep>, vararg subflows: RpaSubflow): Map<String, RpaValue> {
        val r = run(main, *subflows)
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        return r.variables
    }

    private val list = step("Variables.CreateNewList", outputs = mapOf("List" to "L"))

    // endregion

    // region Label and Go to

    @Test fun goToJumpsToItsLabel() {
        val v = finished(listOf(set("I", "0"), label("Again"), inc("I"), ifCond("%I%", ConditionOperator.LessThan, "3"), goTo("Again"), end(), set("Done", "yes")))
        assertEquals(Num(3.0), v["I"]); assertEquals(Text("yes"), v["Done"])
    }

    @Test fun goToLeavesALoop() {
        val v = finished(listOf(
            step("Loop", "StartFrom" to "1", "EndTo" to "100", "IncrementBy" to "1"),
            ifCond("%LoopIndex%", ConditionOperator.Equal, "4"), goTo("Out"), end(),
            end(),
            label("Out"), set("At", "%LoopIndex%"),
        ))
        assertEquals(Num(4.0), v["At"])
    }

    @Test fun labelRulesUsePadsMessages() {
        val issues = RpaValidator.check(flow(listOf(label("A"), label("a"), goTo("Missing")))).map { it.message }
        assertTrue(issues.contains("Another label is already called 'a'."))
        assertTrue(issues.contains("Label 'Missing' doesn't exist in this subflow."))
        assertEquals("Label 'Nope' doesn't exist in this subflow.", run(listOf(goTo("Nope"))).lastError!!.message)
    }

    // endregion

    // region Subflows

    @Test fun runSubflowSharesVariablesAndExitSubflowReturnsEarly() {
        val greet = RpaSubflow("Greet", listOf(set("Hello", "hi %Name%"), step("ExitFunction"), set("Never", "x")))
        val v = finished(listOf(set("Name", "Ann"), call("Greet"), set("After", "%Hello%")), greet)
        assertEquals(Text("hi Ann"), v["After"])
        assertFalse("Never" in v)
    }

    @Test fun recursionAndMissingSubflowsAreRejected() {
        val a = RpaSubflow("A", listOf(call("B")))
        val b = RpaSubflow("B", listOf(call("A")))
        val f = flow(listOf(call("A"), call("Ghost")), a, b)
        assertTrue(RpaValidator.check(f, "A").any { it.message == "A subflow can't run itself, directly or through other subflows." })
        assertTrue(RpaValidator.check(f).any { it.message == "Subflow 'Ghost' doesn't exist." })
        val r = run(listOf(call("A")), a, b)
        assertEquals("A subflow can't run itself, directly or through other subflows.", r.lastError!!.message)
        assertTrue(RpaValidator.check(flow(listOf(step("ExitFunction")))).any { it.message == "Exit subflow only works inside a subflow, not in Main." })
    }

    // endregion

    // region Stop flow and Wait

    @Test fun stopFlowEndsTheRun() {
        val ok = run(listOf(set("A", "1"), step("Exit", "EndFlow" to "Successfully"), set("B", "2")))
        assertEquals(RunState.Finished, ok.state); assertFalse("B" in ok.variables)
        val bad = run(listOf(step("Exit", "EndFlow" to "WithError", "ErrorMessage" to "No input file"), set("B", "2")))
        assertEquals(RunState.Failed, bad.state); assertEquals("No input file", bad.lastError!!.message)
    }

    @Test fun stopFlowWithErrorIsNotCaughtByOnBlockError() {
        val catchAll = OnErrorPolicy(handlers = listOf(ErrorHandler(outcome = ErrorHandler.Outcome.GoToEndOfBlock)), handleTerminatingErrors = true)
        val r = run(listOf(block("Guard", catchAll), step("Exit", "EndFlow" to "WithError", "ErrorMessage" to "stop"), end()))
        assertEquals(RunState.Failed, r.state)
    }

    @Test fun waitAsksTheCallerToPause() {
        val r = RpaRun(flow(listOf(step("Wait", "Duration" to "1.5"))))
        r.start()
        assertEquals(1500L, r.executeNext()!!.waitMs)
        assertEquals(RunState.Failed, run(listOf(step("Wait", "Duration" to "-1"))).state)
    }

    @Test fun commentsDoNothing() {
        val v = finished(listOf(step("Comment", "Comment" to "Explains the next step"), set("A", "1")))
        assertEquals(Num(1.0), v["A"])
    }

    // endregion

    // region Errors

    @Test fun getLastErrorReadsTheHandledErrorAndCanClearIt() {
        val next = OnErrorPolicy(handlers = listOf(ErrorHandler(outcome = ErrorHandler.Outcome.GoToNextAction)))
        val v = finished(listOf(
            step("GetLastError", "Reset" to "False", outputs = mapOf("Variable" to "Before")),
            list, failing().copy(onError = next),
            step("GetLastError", "Reset" to "True", outputs = mapOf("Variable" to "Err")),
            step("GetLastError", "Reset" to "False", outputs = mapOf("Variable" to "Cleared")),
        ))
        val err = v["Err"] as RpaValue.Obj
        assertEquals("Error", err.typeName)
        assertEquals("Remove item from list", (err.fields["ActionName"] as Text).value)
        assertTrue((err.fields["Message"] as Text).value.isNotEmpty())
        assertEquals(Num(3.0), (err.fields["Location"] as RpaValue.Obj).fields["ActionIndex"])
        assertEquals(Text(""), (v["Before"] as RpaValue.Obj).fields["Message"])
        assertEquals(Text(""), (v["Cleared"] as RpaValue.Obj).fields["Message"])
    }

    @Test fun customErrorIsCaughtByItsOwnRow() {
        val policy = OnErrorPolicy(
            handlers = listOf(ErrorHandler("NoFile", listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Caught", "NoFile")), ErrorHandler.Outcome.GoToEndOfBlock)),
            customErrors = listOf("NoFile"),
        )
        val v = finished(listOf(block("Guard", policy), throwError("NoFile", "missing"), set("Skipped", "x"), end(), set("After", "ok")))
        assertEquals(Text("NoFile"), v["Caught"]); assertFalse("Skipped" in v); assertEquals(Text("ok"), v["After"])
        val uncaught = run(listOf(throwError("NoFile", "missing")))
        assertEquals("NoFile", uncaught.lastError!!.code); assertEquals("missing", uncaught.lastError!!.message)
    }

    @Test fun blockRetryRunsTheBlockAgain() {
        val policy = OnErrorPolicy(retry = RetryPolicy(RetryPolicy.Kind.Fixed, times = 2, interval = 1), handlers = listOf(ErrorHandler(outcome = ErrorHandler.Outcome.GoToEndOfBlock)))
        val r = RpaRun(flow(listOf(set("Tries", "0"), list, block("Guard", policy), inc("Tries"), failing(), end())))
        r.start()
        var retries = 0
        while (!r.isDone) { if (r.executeNext()?.retryInMs != null) retries++ }
        assertEquals(RunState.Finished, r.state)
        assertEquals(2, retries)
        assertEquals(Num(3.0), r.variables["Tries"])
    }

    @Test fun beginningOfBlockRepeatsUntilFixed() {
        val policy = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "L", "%[1, 2, 3, 4, 5, 6, 7, 8, 9, 10]%")), outcome = ErrorHandler.Outcome.GoToBeginningOfBlock)))
        val v = finished(listOf(list, block("Guard", policy), failing(), end()))
        assertEquals(9, (v["L"] as RpaValue.ListV).items.size)
    }

    @Test fun terminatingErrorsNeedTheSwitch() {
        val catchAll = OnErrorPolicy(handlers = listOf(ErrorHandler(outcome = ErrorHandler.Outcome.GoToEndOfBlock)))
        val badExpression = set("X", "%Missing + 1%")
        assertEquals(RunState.Failed, run(listOf(block("Guard", catchAll), badExpression, end())).state)
        assertEquals(RunState.Finished, run(listOf(block("Guard", catchAll.copy(handleTerminatingErrors = true)), badExpression, end())).state)
    }

    @Test fun errorInsideACalledSubflowIsCaughtAroundTheCall() {
        val worker = RpaSubflow("Worker", listOf(failing(), set("WorkerDone", "x")))
        val policy = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Caught", "yes")), outcome = ErrorHandler.Outcome.GoToEndOfBlock)))
        val v = finished(listOf(list, block("Guard", policy), call("Worker"), end(), set("After", "ok")), worker)
        assertEquals(Text("yes"), v["Caught"]); assertFalse("WorkerDone" in v); assertEquals(Text("ok"), v["After"])
    }

    @Test fun actionsOwnOnErrorComesBeforeTheBlock() {
        val own = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Who", "action")), outcome = ErrorHandler.Outcome.GoToNextAction)))
        val blockPolicy = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Who", "block")), outcome = ErrorHandler.Outcome.GoToEndOfBlock)))
        val v = finished(listOf(list, block("Guard", blockPolicy), failing().copy(onError = own), end()))
        assertEquals(Text("action"), v["Who"])
    }

    // endregion

    // region Safe stop

    @Test fun safeStopBlockRunsOnlyWhenRequested() {
        val steps = listOf(set("I", "0"), label("Tick"), inc("I"), step("Control.IfStopRequested", "ShouldStop" to "True"), set("Cleaned", "yes"), end(),
            ifCond("%I%", ConditionOperator.LessThan, "1000"), goTo("Tick"), end())
        val untouched = run(steps)
        assertEquals(RunState.Finished, untouched.state); assertFalse("Cleaned" in untouched.variables)
        val stopped = run(steps, safeStopAfter = 10)
        assertEquals(RunState.Stopped, stopped.state)
        assertEquals(Text("yes"), stopped.variables["Cleaned"])
        assertTrue(RpaRun(flow(steps)).handlesSafeStop)
    }

    @Test fun safeStopCanLetTheFlowContinue() {
        val r = RpaRun(flow(listOf(step("Control.IfStopRequested", "ShouldStop" to "False"), set("Inside", "1"), end(), set("After", "1"))))
        r.start(); r.requestSafeStop()
        while (!r.isDone) r.executeNext()
        assertEquals(RunState.Finished, r.state); assertEquals(Num(1.0), r.variables["After"])
    }

    // endregion

    // region Regions

    @Test fun regionStructureAndDisabledRegions() {
        fun issues(vararg s: RpaStep) = BlockStructure.of(s.toList()).issues.map { it.message }
        assertEquals(listOf("This region has no End region."), issues(step("Region", "Name" to "Setup")))
        assertEquals(listOf("This End region has no Region to close."), issues(step("EndRegion")))
        assertEquals(listOf("A region must start and end inside the same block."),
            issues(step("Region", "Name" to "R"), ifCond("1", ConditionOperator.Equal, "1"), step("EndRegion"), end()))
        val v = finished(listOf(step("Region", "Name" to "Skip").copy(disabled = true), set("Inside", "x"), step("EndRegion"), set("After", "1")))
        assertFalse("a disabled region skips its actions", "Inside" in v)
        assertEquals(listOf(0, 1, 2, 1, 0), BlockStructure.of(listOf(step("Region", "Name" to "R"), ifCond("1", ConditionOperator.Equal, "1"), set("A", "1"), end(), step("EndRegion"))).depth.toList())
    }

    // endregion

    @Test fun summariesReadWell() {
        assertEquals("Go to Again", StepSummary.plain(goTo("Again")))
        assertEquals("Label Again", StepSummary.plain(label("Again")))
        assertEquals("Run subflow Greet", StepSummary.plain(call("Greet")))
        assertEquals("Stop flow successfully", StepSummary.plain(step("Exit", "EndFlow" to "Successfully")))
        assertEquals("Stop flow with error message 'No input'", StepSummary.plain(step("Exit", "EndFlow" to "WithError", "ErrorMessage" to "No input")))
        assertEquals("Wait 5 seconds", StepSummary.plain(step("Wait", "Duration" to "5")))
        assertEquals("Save the last error as LastError", StepSummary.plain(step("GetLastError", "Reset" to "False")))
        assertEquals("Raise error 'NoFile': 'missing'", StepSummary.plain(throwError("NoFile", "missing")))
        assertEquals("On block error Guard", StepSummary.plain(block("Guard", OnErrorPolicy())))
    }

    @Test fun subflowsRenameWithTheirCallersAndCopyWithNewIds() {
        val rule = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.RunSubflow, "Login")), outcome = ErrorHandler.Outcome.GoToNextAction)))
        val f = RpaFlow("f", subflows = listOf(
            RpaSubflow(RpaFlow.MAIN, listOf(call("Login"), set("A", "1").copy(onError = rule), call("Other"))),
            RpaSubflow("Login", listOf(set("Done", "yes"))),
            RpaSubflow("Other"),
        ))
        assertEquals(listOf(RpaFlow.MAIN to 0, RpaFlow.MAIN to 1), f.subflowCalls("Login"))
        assertTrue(f.subflowNameProblem("login")!!.contains("already"))
        assertTrue(f.subflowNameProblem("Sign in")!!.contains("no spaces"))
        assertEquals(null, f.subflowNameProblem("Login", except = "Login"))

        val renamed = f.renameSubflow("Login", "SignIn")
        assertEquals(listOf(RpaFlow.MAIN, "SignIn", "Other"), renamed.subflows.map { it.name })
        assertEquals("SignIn", renamed.main.steps[0].params["Function"])
        assertEquals("SignIn", renamed.main.steps[1].onError.handlers[0].rules[0].target)
        assertEquals("Other", renamed.main.steps[2].params["Function"])
        assertTrue(renamed.subflowCalls("Login").isEmpty())
        val r = RpaRun(renamed).also { it.start() }
        while (!r.isDone) r.executeNext()
        assertEquals(RunState.Finished, r.state)
        assertEquals(Text("yes"), r.variables["Done"])

        var id = 0
        val copied = renamed.duplicateSubflow("SignIn", renamed.copyName("SignIn")) { "c${id++}" }
        assertEquals(listOf(RpaFlow.MAIN, "SignIn", "SignIn_copy", "Other"), copied.subflows.map { it.name })
        assertEquals("c0", copied.subflow("SignIn_copy")!!.steps.single().id)
        assertEquals("SignIn_copy2", copied.copyName("SignIn"))
    }
}
