package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.script.JavaScript
import com.kaivoflow.core.rpa.script.ScriptFailure

/**
 * Phase 7: the **Scripting** group, for what a phone can really run: JavaScript in the app's own sandboxed engine,
 * and commands in Android's built-in shell. (Desktop script languages — batch files, VBScript, PowerShell, Python,
 * .NET — have no interpreter on a phone, so they are not offered.)
 */
object ScriptingActions {
    const val GROUP = "Scripting"

    val SCRIPT_FAILED = ErrorSpec("ScriptError", "The script failed", "The script has a mistake, or threw an error.")
    val TIMED_OUT = ErrorSpec("ScriptTimeoutError", "Took too long", "The script or command didn't finish in the time allowed.")
    val COMMAND_FAILED = ErrorSpec("CommandError", "Couldn't run the command", "The shell couldn't start the command, or the folder doesn't exist.")
    val EXIT_CODE = ErrorSpec("CommandExitCodeError", "The command reported a failure", "The command ended with an exit code other than 0.")

    /** "Give up after a while" + "Seconds to wait", as Wait for app has them. */
    private fun timeoutParams(what: String) = listOf(
        ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop $what and fail if it runs too long", default = "False"),
        ParamSpec("Timeout", "Seconds to allow", ParamType.Number, "How long $what may run", default = "30", visibleWhen = mapOf("FailAfter" to setOf("True"))),
    )

    /** The step's time limit in ms: its own when set, else the run's default (none in a run; the playground has one). */
    private fun timeLimitMs(ctx: ActionContext): Long? {
        if (!ctx.bool("FailAfter")) return ctx.services?.defaultTimeLimitMs
        val sec = ctx.number("Timeout")
        if (sec <= 0) throw RpaError.invalidInput("Seconds to allow must be more than 0.")
        return (sec * 1000).toLong()
    }

    private const val CODE_HELP = "Read flow variables as vars.Name, set one with setVar('Name', value), and show text with print(…). " +
        "The result is what the script returns, or the value of its last line."

    val runJavaScript = action(ActionSpec(
        id = "Scripting.RunJavaScript", name = "Run JavaScript", group = GROUP, icon = "code",
        description = "Runs JavaScript on the phone, in a safe sandbox: work with numbers, text, lists and JSON in ways the other actions don't cover.",
        params = listOf(
            ParamSpec("Code", "JavaScript to run", ParamType.Code, CODE_HELP, default = "// Flow variables are in vars, e.g. vars.Total\nconst items = [3, 1, 2];\nreturn items.sort().join(', ');"),
            ParamSpec("OnFailure", "If the script fails", ParamType.Choice, "Stop with an error, or keep the message and go on", default = "Fail", options = listOf(
                Option("Fail", "Stop with an error (handle it in On error)"), Option("Keep", "Save the message in a variable and go on"),
            )),
        ) + timeoutParams("the script"),
        outputs = listOf(
            OutputSpec("ScriptResult", "ScriptResult", "General value", "What the script returned (a number, text, list, custom object…)"),
            OutputSpec("ScriptOutput", "ScriptOutput", "Text value", "Everything the script printed, one line per print"),
            OutputSpec("ScriptError", "ScriptError", "Text value", "The error message, or empty when the script ran fine", visibleWhen = mapOf("OnFailure" to setOf("Keep"))),
        ),
        errors = listOf(SCRIPT_FAILED, TIMED_OUT),
        summary = { s -> "Run JavaScript" + codePreview(s["Code"]) + s.store("ScriptResult", " and save the result as ") },
    )) {
        val code = raw("Code")
        if (code.isBlank()) throw RpaError.invalidInput("JavaScript to run: write some code.")
        val keep = raw("OnFailure") == "Keep"
        try {
            val out = JavaScript.run(code, variables(), timeLimitMs(this), services?.cancellation)
            out.setVariables.forEach { (name, v) -> write(name, v) }
            output("ScriptResult", out.result)
            output("ScriptOutput", RpaValue.Text(out.printed))
            if (keep) output("ScriptError", RpaValue.Text(""))
        } catch (f: ScriptFailure) {
            val error = when (f.kind) {
                ScriptFailure.Kind.Timeout -> RpaError(TIMED_OUT.code, f.message.orEmpty())
                ScriptFailure.Kind.Stopped -> RpaError("RunStoppedError", f.message.orEmpty())
                ScriptFailure.Kind.Error -> RpaError(SCRIPT_FAILED.code, f.message.orEmpty())
            }
            // A timeout or a Stop always ends the step; only the script's own mistakes can be kept.
            if (!keep || f.kind != ScriptFailure.Kind.Error) throw error
            output("ScriptResult", RpaValue.Blank)
            output("ScriptOutput", RpaValue.Text(""))
            output("ScriptError", RpaValue.Text(f.message.orEmpty()))
            note("The script failed; its message is in the error variable.")
        }
    }

    val runCommand = action(ActionSpec(
        id = "Scripting.RunCommand", name = "Run shell command", group = GROUP, icon = "terminal",
        description = "Runs a command in Android's built-in shell (like date, ls, cat or getprop) and captures what it prints. " +
            "Commands run with KaivoFlow's own permissions, inside its own folder unless you choose another.",
        params = listOf(
            ParamSpec("Command", "Command", ParamType.Text, "The command and its arguments, e.g. getprop ro.product.model. Write %% for a % sign."),
            ParamSpec("Folder", "Run in folder", ParamType.Text, "The folder the command starts in; KaivoFlow's own folder when empty", optional = true),
        ) + timeoutParams("the command") + listOf(
            ParamSpec("FailOnExitCode", "Fail when the command reports a failure", ParamType.Bool, "Stop with an error when the exit code isn't 0", default = "False", advanced = true),
        ),
        outputs = listOf(
            OutputSpec("CommandOutput", "CommandOutput", "Text value", "What the command printed"),
            OutputSpec("CommandErrorOutput", "CommandErrorOutput", "Text value", "The error messages it printed"),
            OutputSpec("CommandExitCode", "CommandExitCode", "Numeric value", "0 when it succeeded; another number when it failed"),
        ),
        errors = listOf(COMMAND_FAILED, TIMED_OUT, EXIT_CODE),
        summary = { s -> "Run ${s.p("Command")} in the shell" + s.store("CommandOutput", " and save what it prints as ") },
    )) {
        val command = text("Command").trim()
        if (command.isEmpty()) throw RpaError.invalidInput("Command: write a command to run.")
        val folder = text("Folder").trim().ifEmpty { null }
        val result = device().runCommand(command, folder, timeLimitMs(this), services?.cancellation)
        output("CommandOutput", RpaValue.Text(result.output))
        output("CommandErrorOutput", RpaValue.Text(result.errorOutput))
        output("CommandExitCode", RpaValue.Num(result.exitCode.toDouble()))
        if (result.exitCode != 0) {
            val why = result.errorOutput.lineSequence().firstOrNull { it.isNotBlank() }?.let { ": $it" }.orEmpty()
            if (bool("FailOnExitCode")) throw RpaError(EXIT_CODE.code, "The command ended with exit code ${result.exitCode}$why")
            note("The command ended with exit code ${result.exitCode}$why")
        }
    }

    /** " (const items = …)" — the first line of code that isn't a comment, shortened. */
    private fun codePreview(code: String): String {
        val line = code.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("//") } ?: return ""
        return " (" + (if (line.length > 40) line.take(39).trimEnd() + "…" else line) + ")"
    }

    val all: List<RpaAction> = listOf(runJavaScript, runCommand)
}
