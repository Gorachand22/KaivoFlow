package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.Summary
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.ui.UiNode

/**
 * Phase 12: the **Touch and keyboard** group — what a phone has instead of a mouse and keyboard: tap a place, swipe,
 * pinch to zoom, tap any text on screen, type into the field that has the cursor, press keys like Enter or Paste,
 * block touches while a flow works, and wait for a volume button press (a phone's "shortcut key").
 *
 * Places are in pixels or in percent of the screen; percent makes a flow work on phones with other screen sizes.
 * Desktop-only actions (mouse pointer shape, Caps/Num Lock, keyboard layout) have no phone meaning.
 */
object TouchActions {
    const val GROUP = "Touch and keyboard"

    val GESTURE_FAILED = ErrorSpec("GestureError", "The touch didn't happen", "The phone refused the gesture (the place may be off screen).")
    val NO_FIELD = ErrorSpec("NoFocusedFieldError", "No field has the cursor", "Tap a text field first (or use Fill text field).")
    val TEXT_NOT_FOUND = ErrorSpec("TextNotFoundError", "Text not on screen", "The words aren't on the screen (or didn't appear in time).")
    val TIMEOUT = ErrorSpec("TimeoutError", "Timed out", "Nothing happened in time.")

    // region Shared

    private val unitParam = ParamSpec("Unit", "Measured in", ParamType.Choice, "Pixels, or percent of the screen (works on any screen size)", default = "Percent", options = listOf(
        Option("Percent", "Percent of the screen (0–100)"), Option("Pixels", "Pixels"),
    ))

    private fun screenDevice(ctx: ActionContext): DevicePort {
        val d = ctx.device()
        if (!d.screenAccessOn()) throw RpaError(UiAutomationActions.SCREEN_ACCESS.code, "Switch on KaivoFlow's accessibility service (the step shows an Allow button) so the flow can touch the screen.")
        return d
    }

    /** A point from the step's (key)X / (key)Y in screen pixels, converting percent when asked. */
    private fun point(ctx: ActionContext, x: String, y: String): Pair<Int, Int> {
        val px = ctx.number(x); val py = ctx.number(y)
        if (ctx.raw("Unit") == "Pixels") return px.toInt() to py.toInt()
        if (px !in 0.0..100.0 || py !in 0.0..100.0) throw RpaError.invalidInput("Percent values go from 0 to 100.")
        val (w, h) = screenDevice(ctx).screenSize()
        return (w * px / 100).toInt().coerceIn(0, w - 1) to (h * py / 100).toInt().coerceIn(0, h - 1)
    }

    private fun where(s: Summary, x: String = "X", y: String = "Y") = if (s["Unit"] == "Pixels") "(${s[x]}, ${s[y]})" else "(${s[x]} %, ${s[y]} %)"

    // endregion

    val tap = action(ActionSpec(
        id = "Touch.Tap", name = "Tap at position", group = GROUP, icon = "touch",
        description = "Touches a place on the screen like a finger: tap, long press or double tap.",
        params = listOf(
            unitParam,
            ParamSpec("X", "Across", ParamType.Number, "From the left edge", default = "50"),
            ParamSpec("Y", "Down", ParamType.Number, "From the top edge", default = "50"),
            ParamSpec("How", "How", ParamType.Choice, "The kind of touch", default = "Tap", options = listOf(Option("Tap", "Tap"), Option("LongPress", "Long press"), Option("DoubleTap", "Double tap"))),
            ParamSpec("HoldMs", "Hold for (ms)", ParamType.Number, "How long to keep the finger down", default = "700", advanced = true, visibleWhen = mapOf("How" to setOf("LongPress"))),
        ),
        errors = listOf(GESTURE_FAILED, UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> when (s["How"]) { "LongPress" -> "Long press"; "DoubleTap" -> "Double tap"; else -> "Tap" } + " at ${where(s)}" },
    )) {
        val (x, y) = point(this, "X", "Y")
        val kind = when (raw("How")) { "LongPress" -> Gesture.Kind.LongPress; "DoubleTap" -> Gesture.Kind.DoubleTap; else -> Gesture.Kind.Tap }
        val hold = if (kind == Gesture.Kind.LongPress) int("HoldMs").coerceIn(300, 10_000).toLong() else 0
        if (!screenDevice(this).gesture(Gesture(kind, x, y, durationMs = hold))) throw RpaError(GESTURE_FAILED.code, "The phone didn't accept the touch at ($x, $y).")
    }

    val swipe = action(ActionSpec(
        id = "Touch.Swipe", name = "Swipe", group = GROUP, icon = "swap",
        description = "Swipes a finger across the screen: up, down, left or right, or from one place to another.",
        params = listOf(
            ParamSpec("Mode", "Swipe", ParamType.Choice, "A direction, or exact places", default = "Direction", options = listOf(Option("Direction", "In a direction"), Option("Points", "From one place to another"))),
            ParamSpec("Direction", "Direction", ParamType.Choice, "Which way the finger moves", default = "Up", options = listOf(
                Option("Up", "Up (shows what's below)"), Option("Down", "Down (shows what's above)"), Option("Left", "Left (next page / photo)"), Option("Right", "Right (previous page / photo)"),
            ), visibleWhen = mapOf("Mode" to setOf("Direction"))),
            ParamSpec("Distance", "Distance (% of the screen)", ParamType.Number, "How far the finger travels", default = "50", visibleWhen = mapOf("Mode" to setOf("Direction"))),
            unitParam.copy(visibleWhen = mapOf("Mode" to setOf("Points"))),
            ParamSpec("FromX", "From across", ParamType.Number, "Start, from the left", default = "50", visibleWhen = mapOf("Mode" to setOf("Points"))),
            ParamSpec("FromY", "From down", ParamType.Number, "Start, from the top", default = "75", visibleWhen = mapOf("Mode" to setOf("Points"))),
            ParamSpec("ToX", "To across", ParamType.Number, "End, from the left", default = "50", visibleWhen = mapOf("Mode" to setOf("Points"))),
            ParamSpec("ToY", "To down", ParamType.Number, "End, from the top", default = "25", visibleWhen = mapOf("Mode" to setOf("Points"))),
            ParamSpec("DurationMs", "Speed (ms for the whole swipe)", ParamType.Number, "Short = flick, long = slow drag", default = "350", advanced = true),
        ),
        errors = listOf(GESTURE_FAILED, UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> if (s["Mode"] == "Points") "Swipe from ${where(s, "FromX", "FromY")} to ${where(s, "ToX", "ToY")}" else "Swipe ${s["Direction"].lowercase()}" },
    )) {
        val d = screenDevice(this)
        val (from, to) = if (raw("Mode") == "Points") point(this, "FromX", "FromY") to point(this, "ToX", "ToY") else {
            val (w, h) = d.screenSize()
            val dist = number("Distance").coerceIn(5.0, 95.0) / 100
            val cx = w / 2; val cy = h / 2; val dx = (w * dist / 2).toInt(); val dy = (h * dist / 2).toInt()
            when (raw("Direction")) {
                "Down" -> (cx to cy - dy) to (cx to cy + dy)
                "Left" -> (cx + dx to cy) to (cx - dx to cy)
                "Right" -> (cx - dx to cy) to (cx + dx to cy)
                else -> (cx to cy + dy) to (cx to cy - dy)
            }
        }
        val ms = int("DurationMs").coerceIn(50, 10_000).toLong()
        if (!d.gesture(Gesture(Gesture.Kind.Swipe, from.first, from.second, to.first, to.second, ms))) throw RpaError(GESTURE_FAILED.code, "The phone didn't accept the swipe.")
        Thread.sleep(250)
    }

    val pinch = action(ActionSpec(
        id = "Touch.Pinch", name = "Pinch to zoom", group = GROUP, icon = "unfold",
        description = "Two fingers spreading (zoom in) or pinching together (zoom out), like on maps and photos.",
        params = listOf(
            ParamSpec("Zoom", "Zoom", ParamType.Choice, "In or out", default = "In", options = listOf(Option("In", "In (fingers spread)"), Option("Out", "Out (fingers pinch)"))),
            unitParam,
            ParamSpec("X", "Centre across", ParamType.Number, "Where, from the left", default = "50"),
            ParamSpec("Y", "Centre down", ParamType.Number, "Where, from the top", default = "50"),
            ParamSpec("Amount", "How much (% of the screen width)", ParamType.Number, "How far the fingers move", default = "40", advanced = true),
            ParamSpec("DurationMs", "Speed (ms)", ParamType.Number, "How long the pinch takes", default = "500", advanced = true),
        ),
        errors = listOf(GESTURE_FAILED, UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> "Pinch to zoom ${s["Zoom"].lowercase()} at ${where(s)}" },
    )) {
        val d = screenDevice(this)
        val (x, y) = point(this, "X", "Y")
        val span = (d.screenSize().first * number("Amount").coerceIn(5.0, 90.0) / 100).toInt()
        val small = (span / 5).coerceAtLeast(60)
        val (a, b) = if (raw("Zoom") == "Out") small + span to small else small to small + span
        if (!d.pinch(x, y, a, b, int("DurationMs").coerceIn(100, 5000).toLong())) throw RpaError(GESTURE_FAILED.code, "The phone didn't accept the pinch.")
        Thread.sleep(300)
    }

    val tapText = action(ActionSpec(
        id = "Touch.TapText", name = "Tap text on screen", group = GROUP, icon = "text",
        description = "Finds words on the screen in any app and taps them — no need to pick the element first.",
        params = listOf(
            ParamSpec("Text", "Words", ParamType.Text, "What the screen says, like Settings or Accept"),
            ParamSpec("Match", "Match", ParamType.Choice, "Exactly, or words that contain it", default = "Exact", options = listOf(Option("Exact", "Exactly these words"), Option("Contains", "Contains these words"), Option("Regex", "A pattern (regular expression)"))),
            ParamSpec("How", "How", ParamType.Choice, "The kind of touch", default = "Tap", options = listOf(Option("Tap", "Tap"), Option("LongPress", "Long press"), Option("DoubleTap", "Double tap"))),
            ParamSpec("Occurrence", "Which one (1 = first)", ParamType.Number, "When the words appear several times", default = "1", advanced = true),
            ParamSpec("Wait", "Wait for it up to (seconds)", ParamType.Number, "If it isn't on screen yet, keep looking this long", default = "10", advanced = true),
        ),
        outputs = listOf(OutputSpec("X", "TextX", "Numeric value", "Where it was tapped, from the left"), OutputSpec("Y", "TextY", "Numeric value", "From the top")),
        errors = listOf(TEXT_NOT_FOUND, GESTURE_FAILED, UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> when (s["How"]) { "LongPress" -> "Long press"; "DoubleTap" -> "Double tap"; else -> "Tap" } + " the words ${s.p("Text")}" },
    )) {
        val d = screenDevice(this)
        val want = text("Text").trim()
        if (want.isEmpty()) throw RpaError.invalidInput("Words: write what to tap.")
        val regex = if (raw("Match") == "Regex") runCatching { Regex(want, RegexOption.IGNORE_CASE) }.getOrElse { throw RpaError.invalidInput("Words: '$want' isn't a valid pattern.") } else null
        fun hits(root: UiNode): List<UiNode> = root.walk().filter { n ->
            n.visible && !n.bounds.isEmpty && listOf(n.text, n.label).any { t ->
                val v = t.trim()
                v.isNotEmpty() && when { regex != null -> regex.containsMatchIn(v); raw("Match") == "Contains" -> v.contains(want, true); else -> v.equals(want, true) }
            }
        }.toList()
        val nth = int("Occurrence").coerceAtLeast(1)
        var found: UiNode? = null
        pollUntil(number("Wait").coerceAtLeast(0.0), { RpaError(TEXT_NOT_FOUND.code, "'$want' isn't on the screen.") }, everyMs = 400) {
            found = hits(d.screen().root).getOrNull(nth - 1); found != null
        }
        val n = found!!
        val kind = when (raw("How")) { "LongPress" -> Gesture.Kind.LongPress; "DoubleTap" -> Gesture.Kind.DoubleTap; else -> Gesture.Kind.Tap }
        if (!d.gesture(Gesture(kind, n.bounds.centerX, n.bounds.centerY, durationMs = if (kind == Gesture.Kind.LongPress) 700 else 0)))
            throw RpaError(GESTURE_FAILED.code, "The phone didn't accept the touch on '$want'.")
        output("X", RpaValue.Num(n.bounds.centerX.toDouble())); output("Y", RpaValue.Num(n.bounds.centerY.toDouble()))
    }

    val typeText = action(ActionSpec(
        id = "Touch.Type", name = "Type text", group = GROUP, icon = "edit",
        description = "Types into whichever text field has the cursor, in any app — like typing on the keyboard.",
        params = listOf(
            ParamSpec("Text", "Text", ParamType.Text, "What to type (with %variables% if you like)"),
            ParamSpec("Mode", "The field's text", ParamType.Choice, "Add to it or replace it", default = "Append", options = listOf(Option("Append", "Add at the end"), Option("Replace", "Replace it"))),
            ParamSpec("PressEnter", "Press Enter after typing", ParamType.Bool, "Sends a message or a search", default = "False"),
        ),
        errors = listOf(NO_FIELD, UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> "Type ${s.p("Text")}" + (if (s["Mode"] == "Replace") " (replacing the field's text)" else "") + if (s.bool("PressEnter")) " and press Enter" else "" },
    )) {
        val d = screenDevice(this)
        if (!d.typeText(text("Text"), raw("Mode") == "Replace")) throw RpaError(NO_FIELD.code, "No text field has the cursor. Tap one first (Tap UI element), or use Fill text field.")
        if (bool("PressEnter") && !d.pressKey(KeyAction.Enter)) throw RpaError(NO_FIELD.code, "The field didn't accept Enter.")
    }

    val pressKey = action(ActionSpec(
        id = "Touch.PressKey", name = "Press key", group = GROUP, icon = "edit",
        description = "Presses a key in the field that has the cursor: Enter, Backspace, clear, select all, copy, cut or paste.",
        params = listOf(
            ParamSpec("Key", "Key", ParamType.Choice, "Which key", default = KeyAction.Enter.name, options = KeyAction.entries.map { Option(it.name, it.label) }),
            ParamSpec("Times", "How many times", ParamType.Number, "Press it this many times", default = "1", advanced = true),
        ),
        errors = listOf(NO_FIELD, UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> "Press " + s.label("Key").substringBefore(" (") + if (s["Times"].let { it.isNotBlank() && it != "1" }) " ${s["Times"]} times" else "" },
    )) {
        val d = screenDevice(this)
        val key = KeyAction.entries.firstOrNull { it.name == raw("Key") } ?: KeyAction.Enter
        repeat(int("Times").coerceIn(1, 500)) {
            if (!d.pressKey(key)) throw RpaError(NO_FIELD.code, "No text field has the cursor, or it didn't accept ${key.label.substringBefore(" (")}.")
        }
    }

    val blockTouches = action(ActionSpec(
        id = "Touch.BlockTouches", name = "Block touches", group = GROUP, icon = "shield",
        description = "Stops your touches from disturbing the flow while it works on the screen. Touches come back when you unblock them or the flow ends.",
        params = listOf(ParamSpec("Block", "Touches", ParamType.Choice, "Block or allow them again", default = "Block", options = listOf(Option("Block", "Block them"), Option("Allow", "Allow them again")))),
        errors = listOf(UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> if (s["Block"] == "Allow") "Allow touches again" else "Block touches while the flow works" },
    )) { screenDevice(this).blockTouches(raw("Block") != "Allow") }

    val waitVolume = action(ActionSpec(
        id = "Touch.WaitVolumeKey", name = "Wait for volume button", group = GROUP, icon = "speaker",
        description = "Pauses the flow until you press Volume up or Volume down — handy to continue (or choose) by hand.",
        params = listOf(
            ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop waiting after some time", default = "False"),
            ParamSpec("Timeout", "Seconds to wait", ParamType.Number, "How long to wait", default = "60", visibleWhen = mapOf("FailAfter" to setOf("True"))),
            ParamSpec("OnTimeout", "If no button is pressed", ParamType.Choice, "Fail or go on", default = "Continue", options = listOf(Option("Continue", "Go on (KeyPressed is empty)"), Option("Fail", "Stop with an error")),
                visibleWhen = mapOf("FailAfter" to setOf("True"))),
        ),
        outputs = listOf(OutputSpec("Key", "KeyPressed", "Text value", "Up or Down (empty when nothing was pressed)")),
        errors = listOf(TIMEOUT, UiAutomationActions.SCREEN_ACCESS),
        summary = { s -> "Wait for a volume button" + (if (s.bool("FailAfter")) " (at most ${s.p("Timeout")} seconds)" else "") + s.store("Key", " and save which as ") },
    )) {
        val ms = if (bool("FailAfter")) (number("Timeout").coerceAtLeast(1.0) * 1000).toLong() else null
        val key = screenDevice(this).waitVolumeKey(ms, services?.cancellation)
        if (key == null && services?.cancellation?.isCancelled == true) throw RpaError("RunStoppedError", "The run was stopped.")
        if (key == null && raw("OnTimeout") == "Fail") throw RpaError(TIMEOUT.code, "No volume button was pressed in time.")
        output("Key", RpaValue.Text(key.orEmpty()))
    }

    val all: List<RpaAction> = listOf(tap, swipe, pinch, tapText, typeText, pressKey, blockTouches, waitVolume)
}
