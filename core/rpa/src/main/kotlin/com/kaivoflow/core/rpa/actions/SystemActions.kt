package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.Summary
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue

/** Error kinds System actions raise (their codes are what On error rows match). */
object SystemErrors {
    val USAGE_ACCESS = ErrorSpec("UsageAccessError", "Can't see the open app", "Usage access isn't allowed for KaivoFlow.")
    val NOT_INSTALLED = ErrorSpec("AppNotInstalledError", "App not installed", "The app isn't on this phone.")
    val OPEN_FAILED = ErrorSpec("OpenAppError", "Couldn't open the app", "Android didn't let the app open.")
    val CLOSE_FAILED = ErrorSpec("CloseAppError", "Couldn't close the app", "Android didn't let the app be stopped.")
    val TIMEOUT = ErrorSpec("TimeoutError", "Timed out", "The app didn't open or close in time.")
    val PING_FAILED = ErrorSpec("PingError", "Can't ping", "The host name couldn't be looked up or the network isn't available.")
    val SAVE_FAILED = ErrorSpec("SaveValueError", "Couldn't save the value", "The value couldn't be stored on the phone.")
    val NOT_SAVED = ErrorSpec("SavedValueNotFoundError", "No saved value", "Nothing is saved under that name.")

    fun usageAccess() = RpaError(USAGE_ACCESS.code, "Allow Usage access for KaivoFlow (Settings › Apps › Special access › Usage access) so the flow can see which app is open.")
    fun notInstalled(app: String) = RpaError(NOT_INSTALLED.code, "'$app' isn't installed on this phone.")
}

/**
 * Phase 5: the **System** group, designed for Android: check, wait for, open and close apps, ping a host, and keep
 * values on the phone between runs. Steps store an app by its package name ("App") and its name ("AppName", for
 * summaries). Everything that touches the phone goes through [DevicePort].
 */
object SystemActions {
    const val GROUP = "System"

    private fun appParam(help: String) = ParamSpec("App", "App", ParamType.AppRef, help)
    private fun appName(s: Summary) = s["AppName"].ifBlank { s["App"].ifBlank { "(no app chosen)" } }

    /** The package of the step's app, checked to be installed. */
    fun app(ctx: ActionContext): String {
        val pkg = ctx.text("App").trim()
        if (pkg.isEmpty()) throw RpaError.invalidInput("App: choose an app.")
        if (!ctx.device().isInstalled(pkg)) throw SystemErrors.notInstalled(ctx.raw("AppName").ifBlank { pkg })
        return pkg
    }

    private val SCOPES = listOf(Option("Flow", "This flow only"), Option("All", "All flows"))
    private fun scope(ctx: ActionContext) = if (ctx.raw("Scope") == "All") SavedScope.All else SavedScope.Flow
    private fun scopeWords(s: Summary) = if (s["Scope"] == "All") "for all flows" else "for this flow"

    // region Apps

    val ifApp = action(ActionSpec(
        id = "Control.IfApp", name = "If app", group = GROUP, icon = "apps", block = BlockRole.If,
        description = "Runs the actions inside it only when an app is (or isn't) on screen, or is (or isn't) installed.",
        params = listOf(
            ParamSpec("Condition", "If the app", ParamType.Choice, "What to check about the app", default = "OnScreen", options = listOf(
                Option("OnScreen", "is on screen"), Option("NotOnScreen", "isn't on screen"), Option("Installed", "is installed"), Option("NotInstalled", "isn't installed"),
            )),
            appParam("The app to check"),
        ),
        errors = listOf(SystemErrors.USAGE_ACCESS),
        summary = { s -> "If ${appName(s)} ${s.label("Condition")} then" },
    )) { note(if (appCondition(this)) "True: the actions inside run." else "False: the actions inside are skipped.") }

    /** Evaluates an If app step. */
    fun appCondition(ctx: ActionContext): Boolean {
        val device = ctx.device()
        val pkg = ctx.text("App").trim()
        if (pkg.isEmpty()) throw RpaError.invalidInput("App: choose an app.")
        return when (ctx.raw("Condition")) {
            "Installed" -> device.isInstalled(pkg)
            "NotInstalled" -> !device.isInstalled(pkg)
            "NotOnScreen" -> device.appOnScreen() != pkg
            else -> device.appOnScreen() == pkg
        }
    }

    val waitForApp = action(ActionSpec(
        id = "System.WaitForApp", name = "Wait for app", group = GROUP, icon = "timer",
        description = "Waits until an app opens (comes on screen) or closes (leaves the screen).",
        params = listOf(
            appParam("The app to wait for"),
            ParamSpec("WaitFor", "Wait until it", ParamType.Choice, "Opening or closing", default = "Open", options = listOf(Option("Open", "opens"), Option("Close", "closes"))),
            ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop waiting and fail if it takes too long", default = "False"),
            ParamSpec("Timeout", "Seconds to wait", ParamType.Number, "How long to wait before giving up", default = "10", visibleWhen = mapOf("FailAfter" to setOf("True"))),
        ),
        errors = listOf(SystemErrors.USAGE_ACCESS, SystemErrors.NOT_INSTALLED, SystemErrors.TIMEOUT),
        summary = { s -> "Wait until ${appName(s)} ${if (s["WaitFor"] == "Close") "closes" else "opens"}" + if (s.bool("FailAfter")) " (at most ${s.p("Timeout")} seconds)" else "" },
    )) {
        val pkg = app(this)
        val closing = raw("WaitFor") == "Close"
        val name = raw("AppName").ifBlank { pkg }
        pollUntil(timeoutSec(this), { RpaError(SystemErrors.TIMEOUT.code, "'$name' didn't ${if (closing) "close" else "open"} in time.") }) {
            (device().appOnScreen() == pkg) != closing
        }
    }

    private fun timeoutSec(ctx: ActionContext): Double? = if (ctx.bool("FailAfter")) ctx.number("Timeout").also { if (it < 0) throw RpaError.invalidInput("Seconds to wait can't be negative.") } else null

    val openApp = action(ActionSpec(
        id = "System.OpenApp", name = "Open app", group = GROUP, icon = "external",
        description = "Opens an app, optionally on a link it understands (a web page, a chat, a place on a map).",
        params = listOf(
            appParam("The app to open"),
            ParamSpec("Link", "Open on link", ParamType.Text, "A web address or app link for the app to open, like https://… or geo:…", optional = true),
            ParamSpec("Start", "Start on", ParamType.Choice, "Where the app opens: as you left it, or on its first screen like a new start", default = "Left", options = listOf(
                Option("Left", "Where it was left"), Option("Fresh", "Its first screen"),
            )),
            ParamSpec("After", "After opening", ParamType.Choice, "Go on right away, or wait for the app", default = "Continue", options = listOf(
                Option("Continue", "Go on right away"), Option("OnScreen", "Wait until it's on screen"), Option("Closed", "Wait until it's closed"),
            )),
        ),
        errors = listOf(SystemErrors.NOT_INSTALLED, SystemErrors.OPEN_FAILED, SystemErrors.USAGE_ACCESS),
        summary = { s -> "Open ${appName(s)}" + (if (s["Link"].isNotBlank()) " on ${s.p("Link")}" else "") + (if (s["Start"] == "Fresh") " from its first screen" else "") + when (s["After"]) { "OnScreen" -> " and wait until it's on screen"; "Closed" -> " and wait until it's closed"; else -> "" } },
    )) {
        val pkg = app(this)
        // While waiting for it, the app is already open: open it only on the first try.
        if (services?.firstTry != false) device().openApp(pkg, text("Link").ifBlank { null }, fresh = raw("Start") == "Fresh")
        when (raw("After")) {
            "OnScreen" -> pollUntil(null, { RpaError(SystemErrors.TIMEOUT.code, "Timed out") }) { device().appOnScreen() == pkg }
            "Closed" -> pollUntil(null, { RpaError(SystemErrors.TIMEOUT.code, "Timed out") }) { device().appOnScreen() != pkg }
        }
    }

    val closeApp = action(ActionSpec(
        id = "System.CloseApp", name = "Close app", group = GROUP, icon = "close",
        description = "Goes to the home screen and stops the app in the background.",
        params = listOf(appParam("The app to close")),
        errors = listOf(SystemErrors.NOT_INSTALLED, SystemErrors.CLOSE_FAILED),
        summary = { s -> "Close ${appName(s)}" },
    )) {
        val pkg = app(this)
        if (!device().closeApp(pkg)) throw RpaError(SystemErrors.CLOSE_FAILED.code, "Android didn't let '${raw("AppName").ifBlank { pkg }}' be closed.")
    }

    // endregion

    val ping = action(ActionSpec(
        id = "System.Ping", name = "Ping", group = GROUP, icon = "wifi",
        description = "Checks whether a computer or website answers over the network, and how fast.",
        params = listOf(
            ParamSpec("Host", "Host name", ParamType.Text, "A web address or IP address, like example.com or 8.8.8.8"),
            ParamSpec("Timeout", "Timeout", ParamType.Number, "How many milliseconds to wait for the answer", default = "5000"),
        ),
        outputs = listOf(
            OutputSpec("PingResult", "PingResult", "Boolean value", "True when the host answered"),
            OutputSpec("RoundTripTime", "RoundTripTime", "Numeric value", "How long the answer took, in milliseconds"),
        ),
        errors = listOf(SystemErrors.PING_FAILED),
        summary = { s -> "Ping ${s.p("Host")}" + s.store("PingResult", " and save the answer as ") },
    )) {
        val host = text("Host").trim()
        if (host.isEmpty()) throw RpaError.invalidInput("Host name: enter a host.")
        val timeout = int("Timeout")
        if (timeout !in 1..60_000) throw RpaError.invalidInput("Timeout: use 1 to 60000 milliseconds.")
        val reply = device().ping(host, timeout)
        output("PingResult", RpaValue.Bool(reply.reachable))
        output("RoundTripTime", RpaValue.Num(if (reply.reachable) reply.roundTripMs.toDouble() else 0.0))
    }

    // region Saved values

    val saveValue = action(ActionSpec(
        id = "System.SaveValue", name = "Save value", group = GROUP, icon = "save",
        description = "Keeps a value on the phone under a name, so later runs (of this flow or every flow) can read it.",
        params = listOf(
            ParamSpec("Name", "Name", ParamType.Text, "The name to save it under"),
            ParamSpec("Value", "Value", ParamType.General, "What to save: text, a number, a list, a data table…"),
            ParamSpec("Scope", "Keep it for", ParamType.Choice, "Only this flow, or every flow", default = "Flow", options = SCOPES),
        ),
        errors = listOf(SystemErrors.SAVE_FAILED),
        summary = { s -> "Save ${s.p("Value")} as ${s.p("Name")} ${scopeWords(s)}" },
    )) {
        val name = savedName(this)
        runCatching { device().savedValues.set(scope(this), services?.flowId.orEmpty(), name, value("Value")) }
            .onFailure { e -> throw e as? RpaError ?: RpaError(SystemErrors.SAVE_FAILED.code, "'$name' couldn't be saved: ${e.message}") }
    }

    val getSavedValue = action(ActionSpec(
        id = "System.GetSavedValue", name = "Get saved value", group = GROUP, icon = "download",
        description = "Reads a value saved earlier with Save value.",
        params = listOf(
            ParamSpec("Name", "Name", ParamType.Text, "The name it was saved under"),
            ParamSpec("Scope", "Look in", ParamType.Choice, "This flow's values, or the values shared by all flows", default = "Flow", options = listOf(Option("Flow", "This flow"), Option("All", "All flows"))),
            ParamSpec("OnlyThisScope", "Only look there", ParamType.Bool, "When looking in this flow, don't fall back to the values shared by all flows", default = "False", advanced = true),
        ),
        outputs = listOf(OutputSpec("SavedValue", "SavedValue", "General value", "The saved value")),
        errors = listOf(SystemErrors.NOT_SAVED),
        summary = { s -> "Get the saved value ${s.p("Name")}" + s.store("SavedValue") },
    )) {
        val name = savedName(this)
        val store = device().savedValues
        val flowId = services?.flowId.orEmpty()
        val found = when (scope(this)) {
            SavedScope.All -> store.get(SavedScope.All, flowId, name)
            SavedScope.Flow -> store.get(SavedScope.Flow, flowId, name) ?: if (bool("OnlyThisScope")) null else store.get(SavedScope.All, flowId, name)
        } ?: throw RpaError(SystemErrors.NOT_SAVED.code, "Nothing is saved as '$name'.")
        output("SavedValue", found)
    }

    val deleteSavedValue = action(ActionSpec(
        id = "System.DeleteSavedValue", name = "Delete saved value", group = GROUP, icon = "delete",
        description = "Removes a value saved with Save value.",
        params = listOf(
            ParamSpec("Name", "Name", ParamType.Text, "The name it was saved under"),
            ParamSpec("Scope", "Saved for", ParamType.Choice, "This flow only, or all flows", default = "Flow", options = SCOPES),
        ),
        errors = listOf(SystemErrors.NOT_SAVED),
        summary = { s -> "Delete the saved value ${s.p("Name")} ${scopeWords(s)}" },
    )) {
        val name = savedName(this)
        if (!device().savedValues.delete(scope(this), services?.flowId.orEmpty(), name)) throw RpaError(SystemErrors.NOT_SAVED.code, "Nothing is saved as '$name'.")
    }

    private fun savedName(ctx: ActionContext): String = ctx.text("Name").trim().ifEmpty { throw RpaError.invalidInput("Name: enter a name.") }

    // endregion

    /** In the Actions pane's order. */
    val all: List<RpaAction> = listOf(ifApp, waitForApp, openApp, closeApp, ping, saveValue, getSavedValue, deleteSavedValue)
}
