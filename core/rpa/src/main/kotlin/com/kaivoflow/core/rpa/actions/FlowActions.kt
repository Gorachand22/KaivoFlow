package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.formatNumber

/**
 * Phase 3: the **Flow control** group: labels and jumps, subflows, stopping, waiting, comments, regions, errors.
 * Jumps, waits, subflow calls and error blocks are carried out by the run ([com.kaivoflow.core.rpa.run.RpaRun]);
 * bodies here evaluate a step's values, which the run and the playground's "Test" share.
 */
object FlowActions {
    const val GROUP = ControlActions.FLOW_CONTROL

    /** Region colours (value = stored key, label = shown name). */
    val REGION_COLORS: List<Option> = listOf(
        "Default" to "Reset to default color", "DarkOrange" to "Dark orange", "Peach" to "Peach", "Brass" to "Brass", "Lime" to "Lime",
        "Seafoam" to "Seafoam", "RoyalBlue" to "Royal blue", "Lavender" to "Lavender", "DarkBrown" to "Dark brown", "Beige" to "Beige", "Silver" to "Silver",
    ).map { Option(it.first, it.second) }

    val ifSafeStop = action(ActionSpec(
        id = "Control.IfStopRequested", name = "If stop requested", group = GROUP, icon = "shield", block = BlockRole.SafeStop,
        description = "Runs its actions when someone presses Stop while the flow runs, so the flow can finish cleanly first.",
        params = listOf(ParamSpec("ShouldStop", "Stop the flow", ParamType.Bool,
            "End the flow after these actions. Turn off to keep going (then end it yourself with Stop flow).",
            default = "True")),
        summary = { s -> if (s.bool("ShouldStop")) "If stop is requested, finish these actions and stop" else "If stop is requested, run these actions and keep going" },
    )) { note("These actions run only after Stop is pressed while the flow runs.") }

    val throwCustomError = action(ActionSpec(
        id = "Control.ThrowCustomError", name = "Throw custom error", group = GROUP, icon = "warning",
        description = "Raises your own error, which an error block can catch by its name.",
        params = listOf(
            ParamSpec("CustomErrorCode", "Error name", ParamType.Text, "A name for the error; an error block can catch this name"),
            ParamSpec("CustomErrorMessage", "Error message", ParamType.Text, "What went wrong, in words", optional = true),
        ),
        summary = { s -> "Raise error ${s.p("CustomErrorCode")}: ${s.p("CustomErrorMessage")}" },
    )) { throw RpaError(text("CustomErrorCode").trim(), text("CustomErrorMessage")) }

    val comment = action(ActionSpec(
        id = "Control.Comment", name = "Comment", group = GROUP, icon = "note",
        description = "A note for people reading the flow; it does nothing when the flow runs.",
        params = listOf(ParamSpec("Comment", "Comment", ParamType.Text, "Your note", optional = true)),
        summary = { s -> s["Comment"].ifBlank { "Comment" } },
    )) { }

    val endRegion = action(ActionSpec(
        id = "Control.EndRegion", name = "End region", group = GROUP, icon = "stop", block = BlockRole.EndRegion,
        description = "Closes a region.",
        summary = { "End region" },
    )) { }

    val exitSubflow = action(ActionSpec(
        id = "Control.ExitSubflow", name = "Exit subflow", group = GROUP, icon = "back", block = BlockRole.ExitSubflow,
        description = "Leaves this subflow at once and goes back to the action after Run subflow.",
        summary = { "Exit subflow" },
    )) { }

    val getLastError = action(ActionSpec(
        id = "Control.GetLastError", name = "Get last error", group = GROUP, icon = "error",
        description = "Gives the last error the flow handled (where it happened and its message).",
        params = listOf(ParamSpec("Reset", "Clear error", ParamType.Bool,
            "Forget the error after reading it, so the next read starts empty", default = "False")),
        outputs = listOf(OutputSpec("Variable", "LastError", "Error", "Where the error happened and its message", fieldLabel = "Store into")),
        summary = { s -> if (s.bool("Reset")) "Save the last error as ${s.o("Variable")} and clear it"
            else "Save the last error as ${s.o("Variable")}" },
    )) {
        output("Variable", services?.lastError ?: emptyError())
        if (bool("Reset")) services?.clearLastError()
    }

    /** An Error value with nothing in it (what Get last error gives before any error). */
    fun emptyError(): RpaValue.Obj = errorValue("", -1, "", "", "")

    /** The Error value: Location (subflow, action number as the designer shows it, from 1), ActionName, Message, ErrorDetails. */
    fun errorValue(subflow: String, actionIndex: Int, actionName: String, message: String, details: String): RpaValue.Obj = RpaValue.Obj(
        linkedMapOf(
            "Location" to RpaValue.Obj(linkedMapOf("SubflowName" to RpaValue.Text(subflow), "ActionIndex" to if (actionIndex < 0) RpaValue.Blank else RpaValue.Num(actionIndex.toDouble()))),
            "ActionName" to RpaValue.Text(actionName),
            "Message" to RpaValue.Text(message),
            "ErrorDetails" to RpaValue.Text(details),
        ),
        kind = "Error",
    )

    val goTo = action(ActionSpec(
        id = "Control.GoTo", name = "Go to", group = GROUP, icon = "forward", block = BlockRole.GoTo,
        description = "Jumps to a Label in this subflow and goes on from there.",
        params = listOf(ParamSpec("Label", "Go to label", ParamType.LabelRef, "The label to jump to")),
        summary = { s -> "Go to ${s["Label"]}" },
    )) { }

    val label = action(ActionSpec(
        id = "Control.Label", name = "Label", group = GROUP, icon = "bookmark", block = BlockRole.Label,
        description = "Marks a place that Go to can jump to.",
        params = listOf(ParamSpec("LabelName", "Label name", ParamType.Text, "A name for this place")),
        summary = { s -> "Label ${s["LabelName"]}" },
    )) { }

    val onBlockError = action(ActionSpec(
        id = "Control.ErrorBlock", name = "On block error", group = GROUP, icon = "shield", block = BlockRole.ErrorBlock,
        description = "Catches errors from the actions inside it and handles them as you choose.",
        params = listOf(ParamSpec("Name", "Name", ParamType.Text, "A name to recognise the block by (it doesn't change how it works)")),
        summary = { s -> "On block error ${s["Name"]}" },
    )) { }

    val region = action(ActionSpec(
        id = "Control.Region", name = "Region", group = GROUP, icon = "group", block = BlockRole.Region,
        description = "Groups actions under a name and colour so long flows are easier to read; it can be folded away.",
        params = listOf(
            ParamSpec("Name", "Name", ParamType.Text, "A name for the group"),
            ParamSpec("Color", "Color", ParamType.Choice, default = "Default", options = REGION_COLORS),
        ),
        summary = { s -> s["Name"] },
    )) { }

    val runSubflow = action(ActionSpec(
        id = "Control.RunSubflow", name = "Run subflow", group = GROUP, icon = "play", block = BlockRole.RunSubflow,
        description = "Runs one of this flow's subflows, then goes on with the next action.",
        params = listOf(
            ParamSpec("Function", "Run subflow", ParamType.SubflowRef, "The subflow to run", visibleWhen = mapOf("InputAsExpression" to setOf("False"))),
            ParamSpec("InputAsExpression", "Input as expression", ParamType.Bool, "Type the subflow's name (or a %variable% holding it) instead of picking it", default = "False"),
            ParamSpec("ExpressionFunction", "Subflow name", ParamType.Text, "The subflow to run", visibleWhen = mapOf("InputAsExpression" to setOf("True"))),
        ),
        summary = { s -> if (s.bool("InputAsExpression")) "Run subflow ${s.p("ExpressionFunction")}" else "Run subflow ${s["Function"]}" },
    )) { note("Runs subflow '${subflowName(this)}'.") }

    /** The subflow a Run subflow step calls. */
    fun subflowName(ctx: ActionContext): String = (if (ctx.bool("InputAsExpression")) ctx.text("ExpressionFunction") else ctx.raw("Function")).trim()

    val stopFlow = action(ActionSpec(
        id = "Control.StopFlow", name = "Stop flow", group = GROUP, icon = "stop", block = BlockRole.StopFlow,
        description = "Ends the flow right here: nothing after it runs.",
        params = listOf(
            ParamSpec("EndFlow", "End flow", ParamType.Choice, "End the flow as finished, or as failed with a message", default = "Successfully",
                options = listOf(Option("Successfully", "Successfully"), Option("WithError", "With error message"))),
            ParamSpec("ErrorMessage", "Error message", ParamType.Text, "Why the flow stopped",
                visibleWhen = mapOf("EndFlow" to setOf("WithError"))),
        ),
        summary = { s -> if (s["EndFlow"] == "WithError") "Stop flow with error message ${s.p("ErrorMessage")}" else "Stop flow successfully" },
    )) { }

    val wait = action(ActionSpec(
        id = "Control.Wait", name = "Wait", group = GROUP, icon = "timer", block = BlockRole.Wait,
        description = "Pauses the flow for a number of seconds.",
        params = listOf(ParamSpec("Duration", "Duration", ParamType.Number, "How many seconds to wait")),
        summary = { s -> "Wait ${s.p("Duration")} seconds" },
    )) { note("Waits ${formatNumber(waitSeconds(this))} seconds.") }

    /** A Wait step's duration (a number, not negative). */
    fun waitSeconds(ctx: ActionContext): Double {
        val d = ctx.number("Duration")
        if (d < 0) throw RpaError.invalidInput("Duration: the time to wait can't be negative.")
        return d
    }

    /** In the Actions pane's order. */
    val all: List<RpaAction> = listOf(
        ifSafeStop, throwCustomError, comment, ControlActions.end, endRegion, exitSubflow, getLastError,
        goTo, label, onBlockError, region, runSubflow, stopFlow, wait,
    )
}
