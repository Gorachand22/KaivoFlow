package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.trigger.PhoneEvent
import com.kaivoflow.core.rpa.trigger.TriggerEvent
import com.kaivoflow.core.rpa.trigger.TriggerKinds
import com.kaivoflow.core.rpa.trigger.TriggerMatcher

/**
 * Phase 13: **Triggers** — flows that start by themselves when something happens on the phone (a notification such
 * as "₹500 received" or a chat message, an SMS, an app opening, a time, the charger, unlocking…), plus
 * "Wait for notification" inside a flow (an OTP, a confirmation).
 *
 * The five trigger kinds are hidden specs here so the usual parameter editor edits them; a flow keeps its triggers in
 * [com.kaivoflow.core.rpa.model.RpaFlow.triggers]. What happened reaches the run as %Trigger% (App, Title, Text,
 * Sender, Amount, Code, Time…).
 */
object TriggerActions {
    const val GROUP = "Triggers"

    val NOTIFICATION_ACCESS = ErrorSpec("NotificationAccessError", "Notification access is off", "KaivoFlow isn't allowed to read notifications.")
    val TIMEOUT = ErrorSpec("TimeoutError", "Timed out", "No matching notification arrived in time.")

    private val MATCH = ParamSpec("Match", "Match the words", ParamType.Choice, "How the words are compared", default = "Contains", options = listOf(
        Option("Contains", "Contains them"), Option("Exact", "Exactly"), Option("Regex", "A pattern (regular expression)"),
    ), advanced = true)

    private val triggerOutput = OutputSpec("Trigger", "Trigger", "Custom object", "What happened: %Trigger.Text%, %Trigger.Amount%, %Trigger.Code%, %Trigger.Time%…")

    /** A trigger kind's editor (hidden from the Actions pane; its step never runs as an action). */
    private fun triggerSpec(id: String, name: String, icon: String, description: String, params: List<ParamSpec>, summary: (com.kaivoflow.core.rpa.catalog.Summary) -> String) =
        action(ActionSpec(id = id, name = name, group = GROUP, icon = icon, description = description, params = params, outputs = listOf(triggerOutput), summary = summary, listed = false)) {
            note("This is a trigger: it starts the flow by itself; it isn't a step.")
        }

    val notification = triggerSpec(TriggerKinds.NOTIFICATION, "When a notification arrives", "bell",
        "Starts the flow when an app shows a notification — a payment received in a payment app, a chat message, a bank alert.",
        listOf(
            ParamSpec("App", "From app", ParamType.AppRef, "The app (empty: any app)", optional = true),
            ParamSpec("Title", "Title contains", ParamType.Text, "Words in the notification's title, like a contact's name (empty: any)", optional = true),
            ParamSpec("Text", "Text contains", ParamType.Text, "Words in its message, like received or ₹ (empty: any)", optional = true),
            MATCH,
            ParamSpec("IgnoreOngoing", "Skip ongoing notifications", ParamType.Bool, "Ignore music, downloads and other notifications that stay", default = "True", advanced = true),
        ),
    ) { s -> "When " + (if (s["AppName"].isNotBlank()) s["AppName"] else "any app") + " shows a notification" +
        (if (s["Title"].isNotBlank()) " titled ${s.p("Title")}" else "") + (if (s["Text"].isNotBlank()) " saying ${s.p("Text")}" else "") }

    val sms = triggerSpec(TriggerKinds.SMS, "When an SMS arrives", "mail",
        "Starts the flow when a text message arrives — a bank SMS, a delivery update, an OTP.",
        listOf(
            ParamSpec("From", "From (contains)", ParamType.Text, "The sender's number or name, like HDFCBK (empty: anyone)", optional = true),
            ParamSpec("Text", "Text contains", ParamType.Text, "Words in the message (empty: any)", optional = true),
            MATCH,
        ),
    ) { s -> "When an SMS arrives" + (if (s["From"].isNotBlank()) " from ${s.p("From")}" else "") + (if (s["Text"].isNotBlank()) " saying ${s.p("Text")}" else "") }

    val appOpened = triggerSpec(TriggerKinds.APP_OPENED, "When an app opens", "apps",
        "Starts the flow when you open an app (needs KaivoFlow's accessibility service).",
        listOf(ParamSpec("App", "App", ParamType.AppRef, "The app to watch")),
    ) { s -> "When ${s["AppName"].ifBlank { "an app" }} opens" }

    val schedule = triggerSpec(TriggerKinds.SCHEDULE, "On a schedule", "clock",
        "Starts the flow at set times: once, every few minutes, every day, or on chosen days.",
        listOf(
            ParamSpec("Repeat", "Repeat", ParamType.Choice, "How often", default = "Daily", options = listOf(
                Option("Once", "Once"), Option("Minutes", "Every few minutes"), Option("Daily", "Every day"), Option("Weekly", "On chosen days"),
            )),
            ParamSpec("Time", "At (24-hour, HH:mm)", ParamType.Text, "Like 08:30 or 21:00", default = "09:00", visibleWhen = mapOf("Repeat" to setOf("Once", "Daily", "Weekly"))),
            ParamSpec("Date", "On (yyyy-MM-dd)", ParamType.Text, "Like 2026-12-25", visibleWhen = mapOf("Repeat" to setOf("Once"))),
            ParamSpec("Minutes", "Every (minutes)", ParamType.Number, "At least 1", default = "15", visibleWhen = mapOf("Repeat" to setOf("Minutes"))),
            ParamSpec("Days", "Days", ParamType.Text, "Like Mon, Wed, Fri", default = "Mon, Tue, Wed, Thu, Fri", visibleWhen = mapOf("Repeat" to setOf("Weekly"))),
        ),
    ) { s -> when (s["Repeat"]) {
        "Once" -> "Once on ${s.p("Date")} at ${s.p("Time")}"
        "Minutes" -> "Every ${s.p("Minutes")} minutes"
        "Weekly" -> "On ${s.p("Days")} at ${s.p("Time")}"
        else -> "Every day at ${s.p("Time")}"
    } }

    val phone = triggerSpec(TriggerKinds.PHONE, "When something happens on the phone", "phone",
        "Starts the flow when the charger is connected or removed, the battery gets low, the phone is unlocked, or headphones are plugged in or out.",
        listOf(ParamSpec("Event", "When", ParamType.Choice, "What happens", default = PhoneEvent.ChargerConnected.name, options = PhoneEvent.entries.map { Option(it.name, it.label) })),
    ) { s -> "When: " + s.label("Event").replaceFirstChar { it.lowercase() } }

    /** Trigger kinds people can add, in menu order. */
    val kinds: List<RpaAction> = listOf(notification, sms, appOpened, schedule, phone)

    val waitForNotification = action(ActionSpec(
        id = "Trigger.WaitForNotification", name = "Wait for notification", group = GROUP, icon = "bell",
        description = "Waits until an app shows a matching notification and gives its title, text, amount and one-time code — for OTPs and confirmations.",
        params = listOf(
            ParamSpec("App", "From app", ParamType.AppRef, "The app (empty: any app)", optional = true),
            ParamSpec("Title", "Title contains", ParamType.Text, "Words in the title (empty: any)", optional = true),
            ParamSpec("Text", "Text contains", ParamType.Text, "Words in the message (empty: any)", optional = true),
            MATCH,
            ParamSpec("Since", "Count notifications", ParamType.Choice, "Only new ones, or also ones from just before", default = "New", options = listOf(
                Option("New", "Only ones arriving after this step starts"), Option("Recent", "Also ones from the last 2 minutes"),
            ), advanced = true),
            ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop waiting and fail if none arrives", default = "True"),
            ParamSpec("Timeout", "Seconds to wait", ParamType.Number, "How long to wait", default = "120", visibleWhen = mapOf("FailAfter" to setOf("True"))),
        ),
        outputs = listOf(OutputSpec("Notification", "Notification", "Custom object", "%Notification.Text%, %Notification.Title%, %Notification.Code% (an OTP), %Notification.Amount%")),
        errors = listOf(TIMEOUT, NOTIFICATION_ACCESS),
        summary = { s -> "Wait for a notification" + (if (s["AppName"].isNotBlank()) " from ${s["AppName"]}" else "") + (if (s["Text"].isNotBlank()) " saying ${s.p("Text")}" else "") + s.store("Notification", " and save it as ") },
    )) {
        val d = device()
        if (!d.notificationAccessOn()) throw RpaError(NOTIFICATION_ACCESS.code, "Allow Notification access for KaivoFlow (the step shows an Allow button).")
        val started = services?.waitStartedAt(d.now()) ?: d.now()
        val wall = System.currentTimeMillis() - (d.now() - started)
        val since = if (raw("Since") == "Recent") wall - 120_000 else wall
        val app = text("App").trim(); val title = text("Title"); val body = text("Text"); val mode = raw("Match")
        var hit: TriggerEvent.Notification? = null
        val timeout = if (bool("FailAfter")) number("Timeout").coerceAtLeast(1.0) else null
        pollUntil(timeout, { RpaError(TIMEOUT.code, "No matching notification arrived in time.") }, everyMs = 500) {
            hit = d.notificationsSince(since).firstOrNull { n ->
                (app.isEmpty() || n.app == app) && TriggerMatcher.text(title, n.title, mode) && TriggerMatcher.text(body, n.text, mode)
            }
            hit != null
        }
        output("Notification", TriggerMatcher.value(hit!!))
    }

    val all: List<RpaAction> = kinds + waitForNotification
}
