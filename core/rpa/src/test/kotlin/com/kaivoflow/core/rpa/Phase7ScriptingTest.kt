package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.CommandResult
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.actions.RunCancellation
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 7: Scripting — JavaScript in the sandboxed engine, and shell commands. */
class Phase7ScriptingTest {

    /** A shell that answers a few commands the way Android's does. */
    private class FakeShell : DevicePort {
        val ran = mutableListOf<String>()
        override fun installedApps() = emptyList<AppInfo>()
        override fun isInstalled(packageName: String) = false
        override fun appOnScreen(): String? = null
        override fun openApp(packageName: String, link: String?) = Unit
        override fun closeApp(packageName: String) = true
        override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
        override val savedValues = MemorySavedValues()
        override fun now() = 0L
        override fun runCommand(command: String, folder: String?, timeoutMs: Long?, cancellation: RunCancellation?): CommandResult {
            ran += "$command @${folder ?: "app"} ${timeoutMs ?: "-"}"
            return when {
                command.startsWith("echo ") -> CommandResult(command.removePrefix("echo ") + "\n", "", 0)
                command.startsWith("ls /nope") -> CommandResult("", "ls: /nope: No such file or directory\n", 1)
                command == "sleep 99" -> throw RpaError("ScriptTimeoutError", "The command didn't finish in time.")
                else -> CommandResult("", "sh: $command: not found\n", 127)
            }
        }
    }

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)
    private fun js(code: String, vararg more: Pair<String, String>) = step("Scripting.RunJavaScript", "Code" to code, *more)

    private fun run(vararg steps: RpaStep, vars: Map<String, RpaValue> = emptyMap(), phone: DevicePort? = null): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), initialVariables = vars, device = phone)
        r.start(); while (!r.isDone) r.executeNext()
        return r
    }

    @Test fun returnedValuesKeepTheirType() {
        assertEquals(Num(42.0), run(js("return 6 * 7;")).variables["ScriptResult"])
        assertEquals(Text("a-b"), run(js("['a','b'].join('-')")).variables["ScriptResult"])
        assertEquals(RpaValue.Bool(true), run(js("1 < 2")).variables["ScriptResult"])
        assertEquals(RpaValue.ListV(listOf(Num(1.0), Num(2.0), Num(3.0))), run(js("[3,1,2].sort()")).variables["ScriptResult"])
        val obj = run(js("return { name: 'Ana', age: 30 };")).variables["ScriptResult"] as RpaValue.Obj
        assertEquals(Text("Ana"), obj.fields["name"]); assertEquals(Num(30.0), obj.fields["age"])
        assertEquals(RpaValue.Blank, run(js("let x = 1;")).variables["ScriptResult"])
    }

    @Test fun scriptsReadAndSetFlowVariables() {
        val table = RpaValue.Table(listOf("Item", "Price"), listOf(listOf(Text("Tea"), Num(2.5)), listOf(Text("Cake"), Num(4.0))))
        val r = run(
            js("const total = vars.Prices.reduce((a, r) => a + r.Price, 0);\nsetVar('Total', total);\nsetVar('Who', vars.Name.toUpperCase());\nprint('Total is', total);\nconsole.log({ ok: true });"),
            vars = mapOf("Prices" to table, "Name" to Text("ana")),
        )
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        assertEquals(Num(6.5), r.variables["Total"])
        assertEquals(Text("ANA"), r.variables["Who"])
        assertEquals(Text("Total is 6.5\n{\"ok\":true}"), r.variables["ScriptOutput"])
    }

    @Test fun mistakesStopTheFlowWithWhereTheyAre() {
        val r = run(js("const a = 1;\nreturn a + missing;"))
        assertEquals(RunState.Failed, r.state)
        assertEquals("ScriptError", r.lastError!!.code)
        assertTrue(r.lastError!!.message, r.lastError!!.message.contains("missing") && r.lastError!!.message.contains("line 2"))
        val syntax = run(js("let = ;"))
        assertEquals("ScriptError", syntax.lastError!!.code)
        assertTrue(syntax.lastError!!.message, syntax.lastError!!.message.contains("SyntaxError"))
    }

    @Test fun keepModeSavesTheErrorAndGoesOn() {
        val r = run(js("throw new Error('no stock')", "OnFailure" to "Keep"), step("Variables.SetVariable", "Value" to "after", outputs = mapOf("Variable" to "After")))
        assertEquals(RunState.Finished, r.state)
        assertTrue(r.variables["ScriptError"].toString(), (r.variables["ScriptError"] as Text).value.contains("no stock"))
        assertEquals(Text("after"), r.variables["After"])
        assertEquals(Text(""), run(js("1", "OnFailure" to "Keep")).variables["ScriptError"])
    }

    @Test fun endlessScriptsTimeOutAndStopEndsThem() {
        run(js("1")) // The engine's first start (loading it) is not part of the time limit.
        val t0 = System.currentTimeMillis()
        val r = run(js("while (true) {}", "FailAfter" to "True", "Timeout" to "0.5"))
        assertEquals("ScriptTimeoutError", r.lastError!!.code)
        assertTrue(System.currentTimeMillis() - t0 < 5000)
        // Stop from another thread ends a running script.
        val run = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, listOf(js("while (true) {}")))))).also { it.start() }
        Thread { Thread.sleep(300); run.stop() }.start()
        run.executeNext()
        assertEquals(RunState.Stopped, run.state)
    }

    @Test fun scriptsAreSandboxed() {
        val r = run(js("typeof require + ',' + typeof fetch + ',' + typeof process"))
        assertEquals(Text("undefined,undefined,undefined"), r.variables["ScriptResult"])
        assertEquals("InvalidInputError", run(js("  ")).lastError!!.code)
    }

    @Test fun shellCommandsCaptureTheirOutput() {
        val shell = FakeShell()
        val r = run(step("Scripting.RunCommand", "Command" to "echo %Name%"), vars = mapOf("Name" to Text("hi")), phone = shell)
        assertEquals(Text("hi\n"), r.variables["CommandOutput"])
        assertEquals(Num(0.0), r.variables["CommandExitCode"])
        assertEquals("echo hi @app -", shell.ran.single())
        // A failing command is a normal result unless asked to fail.
        val soft = run(step("Scripting.RunCommand", "Command" to "ls /nope"), phone = FakeShell())
        assertEquals(RunState.Finished, soft.state)
        assertEquals(Num(1.0), soft.variables["CommandExitCode"])
        val hard = run(step("Scripting.RunCommand", "Command" to "ls /nope", "FailOnExitCode" to "True"), phone = FakeShell())
        assertEquals("CommandExitCodeError", hard.lastError!!.code)
        assertTrue(hard.lastError!!.message.contains("No such file"))
        val timed = FakeShell()
        assertEquals("ScriptTimeoutError", run(step("Scripting.RunCommand", "Command" to "sleep 99", "FailAfter" to "True", "Timeout" to "2"), phone = timed).lastError!!.code)
        assertEquals("sleep 99 @app 2000", timed.ran.single())
    }

    @Test fun theDesignerKnowsWhatScriptsCreate() {
        val script = js("setVar('Total', vars.A % 7);\nsetVar(\"Label\", 'x');")
        val produced = com.kaivoflow.core.rpa.run.RpaValidator.producedVariables(script)
        assertTrue(produced.containsAll(listOf("Total", "Label", "ScriptResult", "ScriptOutput")))
        // % in code is JavaScript's own, never a missing variable.
        assertEquals(emptyList<Any>(), com.kaivoflow.core.rpa.run.RpaValidator.checkStep(script, 0, setOf("A")))
    }

    @Test fun everyListedActionHasPlainHelp() {
        val missing = com.kaivoflow.core.rpa.catalog.RpaCatalog.actions.map { it.spec }.filter { it.listed && com.kaivoflow.core.rpa.catalog.ActionGuides.of(it.id) == null }.map { it.id }
        assertEquals("Actions without (i) help: $missing", emptyList<String>(), missing)
        val unknown = com.kaivoflow.core.rpa.catalog.ActionGuides.ids - com.kaivoflow.core.rpa.catalog.RpaCatalog.actions.map { it.spec.id }.toSet()
        assertEquals("Help for actions that don't exist: $unknown", emptySet<String>(), unknown)
    }

    @Test fun summariesReadWell() {
        assertEquals("Run JavaScript (const items = [3, 1, 2];) and save the result as ScriptResult", StepSummary.plain(step("Scripting.RunJavaScript")))
        assertEquals("Run 'date' in the shell and save what it prints as CommandOutput", StepSummary.plain(step("Scripting.RunCommand", "Command" to "date")))
    }
}
