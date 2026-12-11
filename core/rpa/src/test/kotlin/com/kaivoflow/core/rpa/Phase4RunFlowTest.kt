package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.model.ActionIds

import com.kaivoflow.core.rpa.actions.FlowLookup
import com.kaivoflow.core.rpa.model.ErrorHandler
import com.kaivoflow.core.rpa.model.ErrorRule
import com.kaivoflow.core.rpa.model.FlowVariable
import com.kaivoflow.core.rpa.model.FlowVariable.DataType
import com.kaivoflow.core.rpa.model.FlowVariable.Direction
import com.kaivoflow.core.rpa.model.FlowVariables
import com.kaivoflow.core.rpa.model.OnErrorPolicy
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Phase 4: Run flow — input/output variables, type conversion, Run RPA flow and its errors. */
class Phase4RunFlowTest {

    // region helpers

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap(), outputsOff: Set<String> = emptySet(), onError: OnErrorPolicy = OnErrorPolicy()) =
        RpaStep("s${n++}", ActionIds.canonical(if ('.' in action) action else "LanguageConstructs.$action"), params.toMap(), outputs, outputsOff, onError = onError)

    private fun set(name: String, value: String) = step("Assign", "Value" to value, outputs = mapOf("Variable" to name))
    private fun input(name: String, type: DataType = DataType.Text, default: String = "", optional: Boolean = false) = FlowVariable(name, Direction.Input, type, default, optional = optional)
    private fun output(name: String, type: DataType = DataType.Text) = FlowVariable(name, Direction.Output, type)

    private fun flow(id: String, vararg steps: RpaStep, variables: List<FlowVariable> = emptyList()) =
        RpaFlow(id, name = id.replaceFirstChar { it.uppercase() }, subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList())), variables = variables)

    private fun runFlow(child: RpaFlow, vararg inputs: Pair<String, String>, wait: Boolean = true, outputs: Map<String, String> = emptyMap(), outputsOff: Set<String> = emptySet(), onError: OnErrorPolicy = OnErrorPolicy()) =
        step("RunFlow", "FlowId" to child.id, "FlowName" to child.name, "WaitToComplete" to wait.toString(),
            *inputs.map { "Input.${it.first}" to it.second }.toTypedArray(), outputs = outputs, outputsOff = outputsOff, onError = onError)

    /** A flow that adds its two numeric inputs into its output Sum. */
    private val adder = flow("adder", set("Sum", "%A + B%"), variables = listOf(input("A", DataType.Number), input("B", DataType.Number, default = "10"), output("Sum", DataType.Number)))

    private fun run(main: RpaFlow, vararg others: RpaFlow): RpaRun {
        val r = RpaRun(main, flows = FlowLookup.of(listOf(main) + others))
        r.start()
        var guard = 0
        while (!r.isDone && guard++ < 10_000) r.executeNext()
        return r
    }

    // endregion

    // region Type conversion

    @Test fun inputsConvertToTheirDataType() {
        assertEquals(Num(12.0), FlowVariables.convert(Text("12"), DataType.Number, "A"))
        assertEquals(RpaValue.Bool(true), FlowVariables.convert(Text("True"), DataType.Boolean, "B"))
        assertEquals(Text("3"), FlowVariables.convert(Num(3.0), DataType.Text, "C"))
        assertEquals(3, (FlowVariables.convert(Text("[1, 2, 3]"), DataType.List, "D") as RpaValue.ListV).items.size)
        assertEquals(Text("Ann"), (FlowVariables.convert(Text("{\"name\": \"Ann\"}"), DataType.CustomObject, "E") as RpaValue.Obj).fields["name"])
        try { FlowVariables.convert(Text("abc"), DataType.Number, "Age"); fail() } catch (e: RpaError) { assertEquals("Variable 'Age': a Text value can't be used as Number.", e.message) }
    }

    @Test fun aFlowRunOnItsOwnStartsWithItsDefaults() {
        val r = run(flow("solo", set("Twice", "%Count * 2%"), variables = listOf(input("Count", DataType.Number, default = "21"), output("Result"))))
        assertEquals(RunState.Finished, r.state)
        assertEquals(Num(42.0), r.variables["Twice"])
        assertEquals(Text(""), r.variables["Result"])
    }

    // endregion

    // region Run RPA flow

    @Test fun inputsGoInAndOutputsComeBack() {
        val main = flow("main", set("X", "5"), runFlow(adder, "A" to "%X%", outputs = mapOf("Output.Sum" to "Total")), set("After", "%Total%"))
        val r = run(main, adder)
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        assertEquals(Num(15.0), r.variables["Total"])
        assertFalse("the called flow's own variables stay inside it", "A" in r.variables || "Sum" in r.variables)
    }

    @Test fun switchedOffOutputsAreNotReturned() {
        val r = run(flow("main", runFlow(adder, "A" to "1", outputsOff = setOf("Output.Sum"))), adder)
        assertEquals(RunState.Finished, r.state)
        assertFalse("Sum" in r.variables)
    }

    @Test fun badInputValueFailsTheAction() {
        val r = run(flow("main", runFlow(adder, "A" to "abc")), adder)
        assertEquals(RunState.Failed, r.state)
        assertEquals("Variable 'A': a Text value can't be used as Number.", r.lastError!!.message)
    }

    @Test fun anErrorInTheCalledFlowFailsTheAction() {
        val broken = flow("broken", step("Variables.IncreaseVariable", "Value" to "%Missing%", "IncrementValue" to "1"))
        val r = run(flow("main", runFlow(broken)), broken)
        assertEquals(RunState.Failed, r.state)
        assertEquals("RunFlowError", r.lastError!!.code)
        assertTrue(r.lastError!!.message.startsWith("The called flow failed: "))
        val handled = OnErrorPolicy(handlers = listOf(ErrorHandler("RunFlowError", listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Note", "child failed")), ErrorHandler.Outcome.GoToNextAction)))
        val ok = run(flow("main", runFlow(broken, onError = handled), set("After", "yes")), broken)
        assertEquals(RunState.Finished, ok.state)
        assertEquals(Text("child failed"), ok.variables["Note"])
    }

    @Test fun stopFlowInTheCalledFlowEndsOnlyThatFlow() {
        val stopper = flow("stopper", set("Out", "early"), step("Exit", "EndFlow" to "Successfully"), set("Out", "late"), variables = listOf(output("Out")))
        val r = run(flow("main", runFlow(stopper), set("After", "%Out%")), stopper)
        assertEquals(RunState.Finished, r.state)
        assertEquals(Text("early"), r.variables["After"])
        val failing = flow("failing", step("Exit", "EndFlow" to "WithError", "ErrorMessage" to "bad input"))
        val bad = run(flow("main", runFlow(failing)), failing)
        assertEquals("The called flow failed: bad input", bad.lastError!!.message)
    }

    @Test fun waitsInTheCalledFlowReachTheCaller() {
        val sleeper = flow("sleeper", step("Wait", "Duration" to "2"))
        val r = RpaRun(flow("main", runFlow(sleeper)), flows = FlowLookup.of(listOf(sleeper)))
        r.start()
        r.executeNext()
        assertEquals("sleeper", r.currentFlowId)
        assertEquals(2000L, r.executeNext()!!.waitMs)
    }

    @Test fun notWaitingStartsTheFlowAlongside() {
        val r = RpaRun(flow("main", runFlow(adder, "A" to "1", wait = false), set("After", "x")), flows = FlowLookup.of(listOf(adder)))
        r.start()
        val started = r.executeNext()!!.background
        assertNotNull(started)
        assertEquals("adder", started!!.flowId)
        assertEquals(Num(1.0), started.inputs["A"])
        while (!r.isDone) r.executeNext()
        assertFalse("outputs are ignored", "Sum" in r.variables)
    }

    @Test fun recursionMissingFlowsAndRequiredInputs() {
        val a = flow("a", step("RunFlow", "FlowId" to "b", "FlowName" to "B"))
        val b = flow("b", step("RunFlow", "FlowId" to "a", "FlowName" to "A"))
        val lookup = FlowLookup.of(listOf(a, b, adder))
        assertTrue(RpaValidator.check(a, flows = lookup).any { it.message == RpaRun.RECURSION_MESSAGE })
        assertEquals(RpaRun.RECURSION_MESSAGE, run(a, b).lastError!!.message)
        val ghost = flow("m", step("RunFlow", "FlowId" to "gone", "FlowName" to "Gone"))
        assertTrue(RpaValidator.check(ghost, flows = lookup).any { it.message.contains("doesn't exist anymore") })
        val missingInput = flow("m", runFlow(adder))
        assertTrue(RpaValidator.check(missingInput, flows = lookup).any { it.message == "Parameter 'A': Fill this in." })
    }

    @Test fun outputsAreKnownToTheValidator() {
        val main = flow("main", runFlow(adder, "A" to "1", outputs = mapOf("Output.Sum" to "Total")), set("Y", "%Total%"))
        assertTrue(RpaValidator.check(main, flows = FlowLookup.of(listOf(adder))).none { !it.warning })
    }

    @Test fun flowsSavedWithOldIdsAreMigratedOnLoad() {
        val old = """{"id":"x","subflows":[{"name":"Main","steps":[{"id":"a","action":"LanguageConstructs.Assign","params":{"Value":"1"},"outputs":{"Variable":"A"}},{"id":"b","action":"If.FlowControl.IfSafeStop"}]}]}"""
        val f = RpaFlow.decode(old)
        assertEquals(listOf("Variables.SetVariable", "Control.IfStopRequested"), f.main.steps.map { it.action })
    }

    @Test fun summaryReadsWell() {
        assertEquals("Run the flow Adder", StepSummary.plain(runFlow(adder)))
    }

    // endregion
}
