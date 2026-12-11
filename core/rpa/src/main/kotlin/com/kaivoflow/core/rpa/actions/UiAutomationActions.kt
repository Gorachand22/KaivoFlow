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
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.core.rpa.ui.UiFinder
import com.kaivoflow.core.rpa.ui.UiNode
import com.kaivoflow.core.rpa.ui.UiScreen

/**
 * Phase 9: the **UI automation** group — using other apps the way a person does, through KaivoFlow's accessibility
 * service: tap elements, fill text fields, tick checkboxes, pick from drop-downs and menus, scroll, read what's on
 * screen, and wait for or check screen content. Elements come from the UI elements pane (picked on the real
 * screen); steps store an element's id ("Element") and its name ("ElementName", for summaries).
 *
 * Desktop window actions (move, resize, minimise, hover) have no phone meaning; the phone's own buttons (Back,
 * Recents, notifications, lock, screenshot) take their place in "Press phone button".
 */
object UiAutomationActions {
    const val GROUP = "UI automation"
    const val READ = "Read the screen"
    const val FORMS = "Fill in forms"

    val SCREEN_ACCESS = ErrorSpec("ScreenAccessError", "Accessibility is off", "KaivoFlow's accessibility service isn't switched on.")
    val NOT_FOUND = ErrorSpec("ElementNotFoundError", "Element not found", "The element isn't on the screen (or didn't appear in time).")
    val ACTION_FAILED = ErrorSpec("UiActionError", "The element didn't react", "The app didn't accept the tap, text or choice.")
    val TIMEOUT = ErrorSpec("TimeoutError", "Timed out", "What it waited for didn't happen in time.")

    // region Shared

    private fun elementParam(key: String = "Element", label: String = "UI element", help: String = "Pick it in the UI elements pane, or capture a new one") =
        ParamSpec(key, label, ParamType.UiElementRef, help)

    /** "Wait for the element up to … seconds" — apps load and animate, so actions wait a little by default. */
    private val waitParam = ParamSpec("Wait", "Wait for the element up to (seconds)", ParamType.Number,
        "If it isn't on screen yet, keep looking this long before failing (0 = don't wait)", default = "10", advanced = true)

    private fun name(s: Summary, key: String = "Element") = if (s["${key}Name"].isNotBlank()) s.e("${key}Name") else if (s[key].isBlank()) "(no element chosen)" else "the element"

    /** The accessibility service, or a clear error explaining how to switch it on. */
    private fun screenDevice(ctx: ActionContext): DevicePort {
        val d = ctx.device()
        if (!d.screenAccessOn()) throw RpaError(SCREEN_ACCESS.code, "Switch on KaivoFlow's accessibility service (the step shows an Allow button) so the flow can use other apps.")
        return d
    }

    private fun savedElement(ctx: ActionContext, key: String): UiElement {
        val id = ctx.raw(key)
        if (id.isBlank()) throw RpaError.invalidInput("${ctx.spec.param(key)?.label ?: "UI element"}: choose a UI element.")
        return ctx.services?.uiElement(id) ?: throw RpaError(NOT_FOUND.code, "The UI element '${ctx.raw("${key}Name").ifBlank { id }}' was removed from this flow.")
    }

    /** Finds the element now (null when it isn't there). Values in selectors may use %variables%. */
    private fun locate(ctx: ActionContext, key: String): Pair<UiScreen, UiNode?> {
        val el = savedElement(ctx, key)
        val screen = screenDevice(ctx).screen()
        return screen to UiFinder.find(screen.root, el) { ctx.eval(it).asText() }
    }

    /**
     * The element, waiting for it up to the step's "Wait" seconds (the run calls the step again until it shows or
     * time is up). Fails with ElementNotFoundError, naming the element.
     */
    fun element(ctx: ActionContext, key: String = "Element"): UiNode {
        var found: UiNode? = null
        var shown = ""
        val wait = if (ctx.spec.param("Wait") != null) ctx.number("Wait").coerceAtLeast(0.0) else 0.0
        val el = savedElement(ctx, key)
        val what = el.name.ifBlank { ctx.raw("${key}Name").ifBlank { "The element" } }
        ctx.pollUntil(wait, {
            // Most misses are the wrong app on screen (often KaivoFlow itself when a flow starts): say so.
            val other = if (el.app.isNotBlank() && shown.isNotBlank() && shown != el.app) " The screen shows $shown, but the element is in ${el.appName.ifBlank { el.app }} — open that app first (Open app)." else ""
            RpaError(NOT_FOUND.code, "$what isn't on the screen" + (if (wait > 0) " (waited ${com.kaivoflow.core.rpa.model.formatNumber(wait)} s)." else ".") + other)
        }, everyMs = 400) {
            val (screen, node) = locate(ctx, key)
            shown = screen.packageName
            found = node
            found != null
        }
        return found!!
    }

    /** Does [action] on the element, or on the nearest ancestor that accepts it (a tap on an icon inside a button). */
    private fun perform(ctx: ActionContext, node: UiNode, action: UiAction, text: String? = null, what: String): Unit {
        val d = ctx.device()
        if (d.act(node.handle, action, text)) return
        // Fall back to a real touch at its centre for taps.
        if (action == UiAction.Click && !node.bounds.isEmpty && d.gesture(Gesture(Gesture.Kind.Tap, node.bounds.centerX, node.bounds.centerY))) return
        if (action == UiAction.LongClick && !node.bounds.isEmpty && d.gesture(Gesture(Gesture.Kind.LongPress, node.bounds.centerX, node.bounds.centerY, durationMs = 700))) return
        throw RpaError(ACTION_FAILED.code, "${ctx.raw("ElementName").ifBlank { "The element" }} didn't accept $what.")
    }

    /** An element as a value with its parts, for "Get details" and lists. */
    fun nodeValue(n: UiNode): RpaValue.Obj = RpaValue.Obj(linkedMapOf(
        "Text" to RpaValue.Text(n.text), "Label" to RpaValue.Text(n.label), "Id" to RpaValue.Text(n.id), "Hint" to RpaValue.Text(n.hint),
        "Kind" to RpaValue.Text(n.role), "Enabled" to RpaValue.Bool(n.enabled), "Checked" to RpaValue.Bool(n.checked),
        "Selected" to RpaValue.Bool(n.selected), "Focused" to RpaValue.Bool(n.focused),
        "X" to RpaValue.Num(n.bounds.left.toDouble()), "Y" to RpaValue.Num(n.bounds.top.toDouble()),
        "Width" to RpaValue.Num(n.bounds.width.toDouble()), "Height" to RpaValue.Num(n.bounds.height.toDouble()),
    ), "UI element")

    // endregion

    // region Tap, scroll, menus, tabs, drag

    val tap = action(ActionSpec(
        id = "UI.Tap", name = "Tap UI element", group = GROUP, icon = "touch",
        description = "Taps, long-presses or double-taps an element in another app, like a finger would.",
        params = listOf(
            elementParam(help = "The element to tap"),
            ParamSpec("How", "How", ParamType.Choice, "The kind of touch", default = "Tap", options = listOf(Option("Tap", "Tap"), Option("LongPress", "Long press"), Option("DoubleTap", "Double tap"))),
            ParamSpec("RealTouch", "Touch the screen at its place", ParamType.Bool, "Off: ask the app directly (works even when something covers it). On: a real touch at its position.", default = "False", advanced = true),
            ParamSpec("OffsetX", "Move right by (pixels)", ParamType.Number, "Touch this far right of its centre (negative = left)", default = "0", advanced = true, visibleWhen = mapOf("RealTouch" to setOf("True"))),
            ParamSpec("OffsetY", "Move down by (pixels)", ParamType.Number, "Touch this far below its centre (negative = up)", default = "0", advanced = true, visibleWhen = mapOf("RealTouch" to setOf("True"))),
            waitParam,
        ),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> when (s["How"]) { "LongPress" -> "Long press "; "DoubleTap" -> "Double tap "; else -> "Tap " } + name(s) },
    )) {
        val node = element(this)
        val how = raw("How")
        if (bool("RealTouch") || how == "DoubleTap") {
            val x = node.bounds.centerX + int("OffsetX"); val y = node.bounds.centerY + int("OffsetY")
            val kind = when (how) { "LongPress" -> Gesture.Kind.LongPress; "DoubleTap" -> Gesture.Kind.DoubleTap; else -> Gesture.Kind.Tap }
            if (!device().gesture(Gesture(kind, x, y, durationMs = if (kind == Gesture.Kind.LongPress) 700 else 0))) throw RpaError(ACTION_FAILED.code, "The phone didn't accept the touch.")
        } else perform(this, node, if (how == "LongPress") UiAction.LongClick else UiAction.Click, what = "the tap")
    }

    val scroll = action(ActionSpec(
        id = "UI.Scroll", name = "Scroll", group = GROUP, icon = "swap",
        description = "Scrolls a list or page in another app, once or until an element comes into view.",
        params = listOf(
            ParamSpec("Area", "Scroll", ParamType.Choice, "Which part of the screen", default = "Screen", options = listOf(Option("Screen", "The main list on screen"), Option("Element", "A list I pick"))),
            elementParam("List", "List to scroll", "The list or scroll area").copy(visibleWhen = mapOf("Area" to setOf("Element"))),
            ParamSpec("Direction", "Direction", ParamType.Choice, "Which way the content moves into view", default = "Down", options = listOf(
                Option("Down", "Down (see more below)"), Option("Up", "Up (back to the top)"), Option("Right", "Right"), Option("Left", "Left"),
            )),
            ParamSpec("Until", "Until", ParamType.Choice, "Scroll once, or keep going until something shows", default = "Once", options = listOf(Option("Once", "Scroll once"), Option("Element", "An element is on screen"), Option("End", "It reaches the end"))),
            elementParam("Target", "Element to bring into view", "Stop scrolling when this is on screen").copy(visibleWhen = mapOf("Until" to setOf("Element"))),
            ParamSpec("MaxScrolls", "At most this many times", ParamType.Number, "Give up after this many scrolls", default = "20", visibleWhen = mapOf("Until" to setOf("Element", "End"))),
        ),
        outputs = listOf(OutputSpec("Scrolled", "Scrolled", "Numeric value", "How many times it scrolled")),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> "Scroll " + (if (s["Area"] == "Element") name(s, "List") + " " else "") + s["Direction"].lowercase() +
            when (s["Until"]) { "Element" -> " until ${name(s, "Target")} is on screen"; "End" -> " to the end"; else -> "" } },
    )) {
        val d = screenDevice(this)
        val forward = raw("Direction") in setOf("Down", "Right")
        val until = raw("Until")
        val max = if (until == "Once") 1 else int("MaxScrolls").coerceIn(1, 500)
        fun container(): UiNode {
            val screen = d.screen()
            return if (raw("Area") == "Element") UiFinder.find(screen.root, savedElement(this, "List")) { eval(it).asText() }
                ?: throw RpaError(NOT_FOUND.code, "${raw("ListName").ifBlank { "The list" }} isn't on the screen.")
            else screen.root.walk().filter { it.scrollable && it.visible }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
                ?: throw RpaError(NOT_FOUND.code, "There is nothing to scroll on this screen.")
        }
        var n = 0
        while (n < max) {
            if (until == "Element" && locate(this, "Target").second != null) break
            val c = container()
            val before = c.allText()
            val moved = d.act(c.handle, if (forward) UiAction.ScrollForward else UiAction.ScrollBackward) || swipe(d, c.bounds, raw("Direction"))
            if (!moved) { if (until == "Once") throw RpaError(ACTION_FAILED.code, "The list didn't scroll.") else break }
            n++
            Thread.sleep(350)
            // Nothing new came into view: the list is at its end.
            if (until != "Once" && container().allText() == before) break
        }
        if (until == "Element" && locate(this, "Target").second == null) throw RpaError(NOT_FOUND.code, "${raw("TargetName").ifBlank { "The element" }} didn't come into view after $n scrolls.")
        output("Scrolled", RpaValue.Num(n.toDouble()))
    }

    /** A finger swipe across [b] that moves its content in [direction]. */
    private fun swipe(d: DevicePort, b: Bounds, direction: String): Boolean {
        val cx = b.centerX; val cy = b.centerY; val dx = b.width / 3; val dy = b.height / 3
        val g = when (direction) {
            "Down" -> Gesture(Gesture.Kind.Swipe, cx, cy + dy, cx, cy - dy, 300)
            "Up" -> Gesture(Gesture.Kind.Swipe, cx, cy - dy, cx, cy + dy, 300)
            "Right" -> Gesture(Gesture.Kind.Swipe, cx + dx, cy, cx - dx, cy, 300)
            else -> Gesture(Gesture.Kind.Swipe, cx - dx, cy, cx + dx, cy, 300)
        }
        return d.gesture(g)
    }

    val selectTab = action(ActionSpec(
        id = "UI.SelectTab", name = "Select tab", group = GROUP, icon = "tabs",
        description = "Switches to a tab in another app (like Chats, Status or Calls).",
        params = listOf(elementParam(help = "The tab to switch to"), waitParam),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> "Select the tab ${name(s)}" },
    )) {
        val node = element(this)
        if (!node.selected) perform(this, node, UiAction.Click, what = "the tap")
    }

    val selectMenuOption = action(ActionSpec(
        id = "UI.SelectMenuOption", name = "Select menu option", group = GROUP, icon = "menu",
        description = "Opens a menu (like the ⋮ button) and picks an option by its words, going into sub-menus if needed.",
        params = listOf(
            elementParam("Element", "Menu button", "The button that opens the menu (leave empty if the menu is already open)").copy(optional = true),
            ParamSpec("Path", "Option", ParamType.Text, "The option's words; for a sub-menu write each step separated by >, like Settings > Privacy"),
            waitParam,
        ),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> (if (s["Element"].isNotBlank()) "Open ${name(s)} and select " else "Select ") + s.p("Path") },
    )) {
        val d = screenDevice(this)
        if (raw("Element").isNotBlank() && services?.firstTry != false) perform(this, element(this), UiAction.Click, what = "the tap")
        val parts = text("Path").split('>').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) throw RpaError.invalidInput("Option: write the option's words.")
        for (part in parts) {
            var hit: UiNode? = null
            repeat(15) { if (hit == null) { hit = byText(d.screen().root, part); if (hit == null) Thread.sleep(300) } }
            val node = hit ?: throw RpaError(NOT_FOUND.code, "The menu has no option '$part'.")
            perform(this, node, UiAction.Click, what = "the tap on '$part'")
            Thread.sleep(300)
        }
    }

    /** The visible element whose text or label is [text] (exact first, then starting with it). */
    private fun byText(root: UiNode, text: String): UiNode? {
        val nodes = root.walk().filter { it.visible && !it.bounds.isEmpty }.toList()
        return nodes.firstOrNull { it.text.trim().equals(text, true) || it.label.trim().equals(text, true) }
            ?: nodes.firstOrNull { it.text.trim().startsWith(text, true) || it.label.trim().startsWith(text, true) }
    }

    val drag = action(ActionSpec(
        id = "UI.Drag", name = "Drag UI element", group = GROUP, icon = "move",
        description = "Presses and drags one element onto another (like moving an icon or a list item).",
        params = listOf(
            elementParam("Element", "Element to drag", "What to pick up"),
            elementParam("Target", "Drop onto", "Where to let go"),
            ParamSpec("HoldMs", "Hold before dragging (ms)", ParamType.Number, "Some apps need a long press before an item moves", default = "600", advanced = true),
            waitParam,
        ),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> "Drag ${name(s)} onto ${name(s, "Target")}" },
    )) {
        val from = element(this)
        val to = element(this, "Target")
        val hold = int("HoldMs").coerceIn(0, 5000).toLong()
        if (!device().gesture(Gesture(Gesture.Kind.Swipe, from.bounds.centerX, from.bounds.centerY, to.bounds.centerX, to.bounds.centerY, hold + 600)))
            throw RpaError(ACTION_FAILED.code, "The phone didn't accept the drag.")
    }

    val expandCollapse = action(ActionSpec(
        id = "UI.ExpandCollapse", name = "Expand or collapse", group = GROUP, icon = "unfold",
        description = "Opens or closes a section that folds (a group in a list, a details panel).",
        params = listOf(
            elementParam(help = "The section to open or close"),
            ParamSpec("Operation", "Do", ParamType.Choice, "Open or close it", default = "Expand", options = listOf(Option("Expand", "Expand (open)"), Option("Collapse", "Collapse (close)"))),
            waitParam,
        ),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> (if (s["Operation"] == "Collapse") "Collapse " else "Expand ") + name(s) },
    )) {
        val node = element(this)
        val ok = device().act(node.handle, if (raw("Operation") == "Collapse") UiAction.Collapse else UiAction.Expand)
        if (!ok) perform(this, node, UiAction.Click, what = "the tap")
    }

    val phoneButton = action(ActionSpec(
        id = "UI.PhoneButton", name = "Press phone button", group = GROUP, icon = "phone",
        description = "Presses one of the phone's own buttons: Back, Home, Recent apps, notifications, quick settings, lock, screenshot or split screen.",
        params = listOf(ParamSpec("Button", "Button", ParamType.Choice, "Which button", default = PhoneButton.Back.name, options = PhoneButton.entries.map { Option(it.name, it.label) })),
        errors = listOf(ACTION_FAILED, SCREEN_ACCESS, DeviceActions.FEATURE),
        summary = { s -> "Press " + s.label("Button").replaceFirstChar { it.lowercase() }.let { if (s["Button"] in setOf("Back", "Home")) "the $it button" else it } },
    )) {
        val b = PhoneButton.entries.firstOrNull { it.name == raw("Button") } ?: PhoneButton.Back
        if (!screenDevice(this).phoneButton(b)) throw RpaError(ACTION_FAILED.code, "The phone didn't do '${b.label}' (it may not be available on this phone).")
        // Let the screen finish its animation, so the next step sees where the button led.
        Thread.sleep(if (b == PhoneButton.Screenshot) 1200 else 600)
    }

    // endregion

    // region Check and wait

    private val CONTENT_CONDITIONS = listOf(
        Option("HasElement", "has the element"), Option("NoElement", "doesn't have the element"), Option("HasText", "has the text"), Option("NoText", "doesn't have the text"),
    )

    private fun contentParams(verb: String) = listOf(
        ParamSpec("Condition", verb, ParamType.Choice, "What to look for", default = "HasElement", options = CONTENT_CONDITIONS),
        elementParam(help = "The element to look for").copy(visibleWhen = mapOf("Condition" to setOf("HasElement", "NoElement"))),
        ParamSpec("State", "Only when it is", ParamType.Choice, "Also check whether it can be used", default = "Any", options = listOf(Option("Any", "In any state"), Option("Enabled", "Enabled"), Option("Disabled", "Disabled (greyed out)")),
            visibleWhen = mapOf("Condition" to setOf("HasElement", "NoElement"))),
        ParamSpec("Text", "Text", ParamType.Text, "Words to look for anywhere on screen", visibleWhen = mapOf("Condition" to setOf("HasText", "NoText"))),
    )

    /** Whether the screen now meets an If / Wait step's condition. */
    fun contentCondition(ctx: ActionContext): Boolean {
        val c = ctx.raw("Condition")
        return when (c) {
            "HasText", "NoText" -> {
                val want = ctx.text("Text")
                if (want.isBlank()) throw RpaError.invalidInput("Text: write the words to look for.")
                val all = screenDevice(ctx).screen().root.walk().any { it.visible && (it.text.contains(want, true) || it.label.contains(want, true)) }
                all == (c == "HasText")
            }
            else -> {
                val node = locate(ctx, "Element").second?.takeIf {
                    when (ctx.raw("State")) { "Enabled" -> it.enabled; "Disabled" -> !it.enabled; else -> true }
                }
                (node != null) == (c != "NoElement")
            }
        }
    }

    private fun contentWords(s: Summary): String = when (s["Condition"]) {
        "NoElement" -> "doesn't have ${name(s)}"
        "HasText" -> "has the text ${s.p("Text")}"
        "NoText" -> "doesn't have the text ${s.p("Text")}"
        else -> "has ${name(s)}" + when (s["State"]) { "Enabled" -> " (enabled)"; "Disabled" -> " (disabled)"; else -> "" }
    }

    val ifScreen = action(ActionSpec(
        id = "Control.IfScreen", name = "If screen contains", group = GROUP, icon = "visibility", block = BlockRole.If,
        description = "Runs the actions inside it only when the screen shows (or doesn't show) an element or some text.",
        params = contentParams("If the screen"),
        errors = listOf(SCREEN_ACCESS),
        summary = { s -> "If the screen ${contentWords(s)} then" },
    )) { note(if (contentCondition(this)) "True: the actions inside run." else "False: the actions inside are skipped.") }

    val waitForScreen = action(ActionSpec(
        id = "UI.WaitForScreen", name = "Wait for screen content", group = GROUP, icon = "timer",
        description = "Waits until the screen shows (or stops showing) an element or some text — like waiting for a page to load.",
        params = contentParams("Wait until the screen") + listOf(
            ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop waiting and fail if it takes too long", default = "True"),
            ParamSpec("Timeout", "Seconds to wait", ParamType.Number, "How long to wait before giving up", default = "30", visibleWhen = mapOf("FailAfter" to setOf("True"))),
        ),
        errors = listOf(TIMEOUT, SCREEN_ACCESS),
        summary = { s -> "Wait until the screen ${contentWords(s)}" + if (s.bool("FailAfter")) " (at most ${s.p("Timeout")} seconds)" else "" },
    )) {
        val timeout = if (bool("FailAfter")) number("Timeout").coerceAtLeast(0.0) else null
        pollUntil(timeout, { RpaError(TIMEOUT.code, "The screen didn't change as expected in time.") }, everyMs = 500) { contentCondition(this) }
    }

    // endregion

    // region Read the screen

    val getScreenDetails = action(ActionSpec(
        id = "UI.GetScreenDetails", name = "Get screen details", group = GROUP, subgroup = READ, icon = "phone",
        description = "Reads which app and screen is showing, every text on it, and the screen size.",
        outputs = listOf(OutputSpec("ScreenDetails", "ScreenDetails", "Custom object", "Parts: %ScreenDetails.App%, .Title, .Text, .Width, .Height")),
        errors = listOf(SCREEN_ACCESS),
        summary = { s -> "Read the screen's details" + s.store("ScreenDetails") },
    )) {
        val sc = screenDevice(this).screen()
        output("ScreenDetails", RpaValue.Obj(linkedMapOf(
            "App" to RpaValue.Text(sc.packageName), "Title" to RpaValue.Text(sc.title),
            "Text" to RpaValue.ListV(sc.root.allText().map(RpaValue::Text)),
            "Width" to RpaValue.Num(sc.width.toDouble()), "Height" to RpaValue.Num(sc.height.toDouble()),
        )))
    }

    val getElementDetails = action(ActionSpec(
        id = "UI.GetElementDetails", name = "Get details of UI element", group = GROUP, subgroup = READ, icon = "info",
        description = "Reads an element: its text, whether it's there, where it is, whether it's enabled or ticked — or everything at once.",
        params = listOf(
            elementParam(help = "The element to read"),
            ParamSpec("Attribute", "Read", ParamType.Choice, "What to read", default = "Text", options = listOf(
                Option("Text", "Its text"), Option("Label", "Its label (what screen readers say)"), Option("Hint", "Its hint (grey text in an empty field)"),
                Option("Id", "Its id"), Option("Class", "Its kind (class)"), Option("Exists", "Whether it's on screen"), Option("Bounds", "Where it is and its size"),
                Option("Enabled", "Whether it's enabled"), Option("Checked", "Whether it's ticked / switched on"), Option("Selected", "Whether it's selected"),
                Option("All", "Everything (an object)"),
            )),
            waitParam,
        ),
        outputs = listOf(OutputSpec("AttributeValue", "AttributeValue", "General value", "What was read")),
        errors = listOf(NOT_FOUND, SCREEN_ACCESS),
        summary = { s -> "Read " + when (s["Attribute"]) {
            "Exists" -> "whether ${name(s)} is on screen"; "Bounds" -> "where ${name(s)} is"; "Enabled" -> "whether ${name(s)} is enabled"
            "Checked" -> "whether ${name(s)} is ticked"; "Selected" -> "whether ${name(s)} is selected"; "All" -> "everything about ${name(s)}"
            "Label" -> "the label of ${name(s)}"; "Hint" -> "the hint of ${name(s)}"; "Id" -> "the id of ${name(s)}"; "Class" -> "the kind of ${name(s)}"
            else -> "the text of ${name(s)}"
        } + s.store("AttributeValue") },
    )) {
        if (raw("Attribute") == "Exists") { output("AttributeValue", RpaValue.Bool(locate(this, "Element").second != null)); return@action }
        val n = element(this)
        output("AttributeValue", when (raw("Attribute")) {
            "Bounds" -> RpaValue.Obj(linkedMapOf("X" to RpaValue.Num(n.bounds.left.toDouble()), "Y" to RpaValue.Num(n.bounds.top.toDouble()),
                "Width" to RpaValue.Num(n.bounds.width.toDouble()), "Height" to RpaValue.Num(n.bounds.height.toDouble())))
            "Enabled" -> RpaValue.Bool(n.enabled)
            "Checked" -> RpaValue.Bool(n.checked)
            "Selected" -> RpaValue.Bool(n.selected)
            "Label" -> RpaValue.Text(n.label)
            "Hint" -> RpaValue.Text(n.hint)
            "Id" -> RpaValue.Text(n.id)
            "Class" -> RpaValue.Text(n.className)
            "All" -> nodeValue(n)
            else -> RpaValue.Text(n.text.ifBlank { n.label })
        })
    }

    val getChecked = action(ActionSpec(
        id = "UI.GetChecked", name = "Get ticked checkboxes", group = GROUP, subgroup = READ, icon = "checklist",
        description = "Reads which checkboxes or switches in a group are ticked, or whether one is.",
        params = listOf(
            elementParam(help = "A group with checkboxes, or one checkbox"),
            ParamSpec("Operation", "Read", ParamType.Choice, "A group or one", default = "Group", options = listOf(Option("Group", "Names of the ticked ones in the group"), Option("One", "Whether this one is ticked"))),
            waitParam,
        ),
        outputs = listOf(OutputSpec("Checked", "CheckedItems", "General value", "A list of names, or True / False")),
        errors = listOf(NOT_FOUND, SCREEN_ACCESS),
        summary = { s -> (if (s["Operation"] == "One") "Read whether ${name(s)} is ticked" else "Read the ticked items in ${name(s)}") + s.store("Checked") },
    )) {
        val n = element(this)
        output("Checked", if (raw("Operation") == "One") RpaValue.Bool(n.checked)
        else RpaValue.ListV(n.walk().filter { it.checkable && it.checked && it.role != "RadioButton" }.map { RpaValue.Text(labelOf(it, n)) }.toList()))
    }

    val getSelectedRadio = action(ActionSpec(
        id = "UI.GetSelectedRadio", name = "Get selected radio button", group = GROUP, subgroup = READ, icon = "radio",
        description = "Reads which option is chosen in a group of radio buttons, or whether one is chosen.",
        params = listOf(
            elementParam(help = "A group of radio buttons, or one"),
            ParamSpec("Operation", "Read", ParamType.Choice, "A group or one", default = "Group", options = listOf(Option("Group", "The chosen one's name in the group"), Option("One", "Whether this one is chosen"))),
            waitParam,
        ),
        outputs = listOf(OutputSpec("Selected", "SelectedOption", "General value", "The chosen option's name, or True / False")),
        errors = listOf(NOT_FOUND, SCREEN_ACCESS),
        summary = { s -> (if (s["Operation"] == "One") "Read whether ${name(s)} is chosen" else "Read the chosen option in ${name(s)}") + s.store("Selected") },
    )) {
        val n = element(this)
        output("Selected", if (raw("Operation") == "One") RpaValue.Bool(n.checked)
        else RpaValue.Text(n.walk().firstOrNull { it.checkable && it.checked }?.let { labelOf(it, n) }.orEmpty()))
    }

    /** A checkbox's words: its own text, or the text next to it in its row. */
    private fun labelOf(item: UiNode, root: UiNode): String {
        if (item.displayName.isNotBlank()) return item.displayName
        val parent = UiFinder.ancestors(root, item).lastOrNull() ?: return ""
        return parent.allText().firstOrNull().orEmpty()
    }

    val extract = action(ActionSpec(
        id = "UI.Extract", name = "Extract data from screen", group = GROUP, subgroup = READ, icon = "table",
        description = "Collects what's on screen: every text, or each row of a list as a data table (scrolling to get more rows if you like).",
        params = listOf(
            ParamSpec("Area", "From", ParamType.Choice, "The whole screen or one list", default = "List", options = listOf(Option("List", "A list I pick (one row per item)"), Option("Screen", "The whole screen (every text)"))),
            elementParam("List", "List", "The list to read").copy(visibleWhen = mapOf("Area" to setOf("List"))),
            ParamSpec("ScrollMore", "Scroll to collect more rows", ParamType.Bool, "Keep scrolling the list and add the rows that appear", default = "False", visibleWhen = mapOf("Area" to setOf("List"))),
            ParamSpec("MaxScrolls", "At most this many scrolls", ParamType.Number, "Stop after this many", default = "10", visibleWhen = mapOf("ScrollMore" to setOf("True"))),
            waitParam,
        ),
        outputs = listOf(OutputSpec("Data", "ExtractedData", "Data table / list", "A data table (rows of a list) or a list of texts")),
        errors = listOf(NOT_FOUND, SCREEN_ACCESS),
        summary = { s -> (if (s["Area"] == "Screen") "Collect every text on the screen" else "Collect the rows of ${name(s, "List")}" + if (s.bool("ScrollMore")) ", scrolling for more" else "") + s.store("Data", " into ") },
    )) {
        val d = screenDevice(this)
        if (raw("Area") == "Screen") { output("Data", RpaValue.ListV(d.screen().root.allText().map(RpaValue::Text))); return@action }
        var list = element(this, "List")
        val rows = LinkedHashSet<List<String>>()
        fun collect(l: UiNode) = l.children.filter { it.visible }.map { it.allText() }.filter { it.isNotEmpty() }.forEach { rows += it }
        collect(list)
        if (bool("ScrollMore")) repeat(int("MaxScrolls").coerceIn(0, 200)) {
            val before = rows.size
            if (!d.act(list.handle, UiAction.ScrollForward)) return@repeat
            Thread.sleep(450)
            list = locate(this, "List").second ?: return@repeat
            collect(list)
            if (rows.size == before) return@repeat
        }
        val width = rows.maxOfOrNull { it.size } ?: 0
        val columns = (1..width).map { "Column$it" }
        output("Data", RpaValue.Table(columns, rows.map { r -> (0 until width).map { RpaValue.Text(r.getOrElse(it) { "" }) } }))
    }

    val screenshot = action(ActionSpec(
        id = "UI.Screenshot", name = "Take screenshot", group = GROUP, subgroup = READ, icon = "image",
        description = "Saves a picture of the screen, or of one element, as a PNG file.",
        params = listOf(
            ParamSpec("Area", "Of", ParamType.Choice, "The whole screen or one element", default = "Screen", options = listOf(Option("Screen", "The whole screen"), Option("Element", "One element"))),
            elementParam().copy(visibleWhen = mapOf("Area" to setOf("Element"))),
            ParamSpec("File", "Save as", ParamType.FilePath, "Where to save it, like Pictures/receipt.png (empty: KaivoFlow's folder with the date in the name)", optional = true),
            waitParam,
        ),
        outputs = listOf(OutputSpec("Screenshot", "Screenshot", "File", "The picture file")),
        errors = listOf(NOT_FOUND, SCREEN_ACCESS, FileErrors.ACCESS, DeviceActions.FEATURE),
        summary = { s -> "Take a screenshot of " + (if (s["Area"] == "Element") name(s) else "the screen") + s.store("Screenshot", " and save it as ") },
    )) {
        val d = screenDevice(this)
        val area = if (raw("Area") == "Element") element(this).bounds else null
        val path = if (isSet("File")) Files.one(this, "File", "Save as")
        else java.io.File(d.appFolder(), "screenshots/screenshot_" + java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date()) + ".png")
        path.parentFile?.mkdirs()
        d.screenshot(path.path, area)
        d.fileChanged(path.path)
        output("Screenshot", Files.fileValue(path))
    }

    // endregion

    // region Fill in forms

    val focusField = action(ActionSpec(
        id = "UI.FocusField", name = "Focus text field", group = GROUP, subgroup = FORMS, icon = "edit",
        description = "Puts the cursor in a text field (the keyboard opens), ready for typing.",
        params = listOf(elementParam(help = "The text field"), waitParam),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> "Put the cursor in ${name(s)}" },
    )) {
        val n = element(this)
        if (!device().act(n.handle, UiAction.Focus)) perform(this, n, UiAction.Click, what = "the focus")
    }

    val fillField = action(ActionSpec(
        id = "UI.FillField", name = "Fill text field", group = GROUP, subgroup = FORMS, icon = "text",
        description = "Types text into a text field in another app: a search box, a message, a form field.",
        params = listOf(
            elementParam(help = "The text field"),
            ParamSpec("Text", "Text", ParamType.Text, "What to type (with %variables% if you like)"),
            ParamSpec("IfNotEmpty", "If it has text already", ParamType.Choice, "Replace it or add to it", default = "Replace", options = listOf(Option("Replace", "Replace it"), Option("Append", "Add to the end"))),
            ParamSpec("TapFirst", "Tap it first", ParamType.Bool, "Some apps only accept text after a tap", default = "False", advanced = true),
            waitParam,
        ),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> (if (s["IfNotEmpty"] == "Append") "Add ${s.p("Text")} to " else "Type ${s.p("Text")} into ") + name(s) },
    )) {
        val n = element(this)
        if (!n.editable && n.role != "TextField") throw RpaError(ACTION_FAILED.code, "${raw("ElementName").ifBlank { "The element" }} isn't a text field.")
        if (bool("TapFirst")) perform(this, n, UiAction.Click, what = "the tap")
        // A text field's text is its hint when it's empty on some phones.
        val current = if (n.text == n.hint) "" else n.text
        val value = if (raw("IfNotEmpty") == "Append") current + text("Text") else text("Text")
        perform(this, n, UiAction.SetText, value, what = "the text")
    }

    val pressButton = action(ActionSpec(
        id = "UI.PressButton", name = "Press button", group = GROUP, subgroup = FORMS, icon = "touch",
        description = "Presses a button in another app (Send, OK, Next…).",
        params = listOf(elementParam(help = "The button"), waitParam),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> "Press ${name(s)}" },
    )) {
        val n = element(this)
        if (!n.enabled) throw RpaError(ACTION_FAILED.code, "${raw("ElementName").ifBlank { "The button" }} is greyed out (disabled).")
        perform(this, n, UiAction.Click, what = "the press")
    }

    val selectRadio = action(ActionSpec(
        id = "UI.SelectRadio", name = "Select radio button", group = GROUP, subgroup = FORMS, icon = "radio",
        description = "Chooses one option in a group of radio buttons.",
        params = listOf(elementParam(help = "The radio button to choose"), waitParam),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> "Choose ${name(s)}" },
    )) {
        val n = element(this)
        if (!n.checked) perform(this, n, UiAction.Click, what = "the choice")
    }

    val setCheckbox = action(ActionSpec(
        id = "UI.SetCheckbox", name = "Set checkbox or switch", group = GROUP, subgroup = FORMS, icon = "checklist",
        description = "Ticks or unticks a checkbox, or turns a switch on or off. Nothing changes if it's already that way.",
        params = listOf(
            elementParam(help = "The checkbox or switch"),
            ParamSpec("State", "Make it", ParamType.Choice, "The state you want", default = "Checked", options = listOf(Option("Checked", "Ticked / on"), Option("Unchecked", "Unticked / off"), Option("Toggle", "The other way round"))),
            waitParam,
        ),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> when (s["State"]) { "Unchecked" -> "Untick "; "Toggle" -> "Flip "; else -> "Tick " } + name(s) },
    )) {
        val n = element(this)
        val want = when (raw("State")) { "Unchecked" -> false; "Toggle" -> !n.checked; else -> true }
        if (n.checked != want) perform(this, n, UiAction.Click, what = "the tap")
    }

    val setDropDown = action(ActionSpec(
        id = "UI.SetDropDown", name = "Choose from drop-down", group = GROUP, subgroup = FORMS, icon = "list",
        description = "Opens a drop-down list in another app and picks an option by its words or position.",
        params = listOf(
            elementParam(help = "The drop-down list"),
            ParamSpec("By", "Choose by", ParamType.Choice, "Words or position", default = "Text", options = listOf(Option("Text", "Its words"), Option("Index", "Its position (1 = first)"))),
            ParamSpec("Option", "Option", ParamType.Text, "The option's words, or its number"),
            waitParam,
        ),
        errors = listOf(NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS),
        summary = { s -> "Choose ${if (s["By"] == "Index") "option number " else ""}${s.p("Option")} in ${name(s)}" },
    )) {
        val d = screenDevice(this)
        val n = element(this)
        val want = text("Option").trim()
        if (want.isEmpty()) throw RpaError.invalidInput("Option: write the option.")
        if (raw("By") == "Text" && n.allText().any { it.equals(want, true) }) return@action
        perform(this, n, UiAction.Click, what = "the tap")
        var hit: UiNode? = null
        repeat(10) {
            if (hit != null) return@repeat
            Thread.sleep(300)
            val root = d.screen().root
            hit = if (raw("By") == "Index") {
                val i = want.toIntOrNull()?.minus(1) ?: throw RpaError.invalidInput("Option: '$want' isn't a number.")
                root.walk().firstOrNull { it.role == "List" && it.visible }?.children?.filter { it.visible }?.getOrNull(i)
            } else byText(root, want)
        }
        perform(this, hit ?: throw RpaError(NOT_FOUND.code, "The drop-down has no option '$want'."), UiAction.Click, what = "the choice")
    }

    // endregion

    // region Images

    val IMAGE_NOT_FOUND = ErrorSpec("ImageNotFoundError", "Image not found", "The picture isn't on the screen (or didn't appear in time).")

    private fun imageParams() = listOf(
        ParamSpec("Image", "Image", ParamType.ImageRef, "Pick it in the Images pane, or capture a new one"),
        ParamSpec("Tolerance", "Tolerance", ParamType.Number, "How different it may look (0 = exactly the same; 10 suits most screens; raise it if it's missed)", default = "10", advanced = true),
        ParamSpec("Area", "Look in", ParamType.Choice, "The whole screen or a part of it", default = "Screen", options = listOf(Option("Screen", "The whole screen"), Option("Part", "A part of the screen")), advanced = true),
        ParamSpec("AreaX", "From left (pixels)", ParamType.Number, "Where the part starts, from the left", default = "0", advanced = true, visibleWhen = mapOf("Area" to setOf("Part"))),
        ParamSpec("AreaY", "From top (pixels)", ParamType.Number, "Where the part starts, from the top", default = "0", advanced = true, visibleWhen = mapOf("Area" to setOf("Part"))),
        ParamSpec("AreaWidth", "Width (pixels)", ParamType.Number, "How wide the part is", default = "1080", advanced = true, visibleWhen = mapOf("Area" to setOf("Part"))),
        ParamSpec("AreaHeight", "Height (pixels)", ParamType.Number, "How tall the part is", default = "1000", advanced = true, visibleWhen = mapOf("Area" to setOf("Part"))),
    )

    private fun imageName(s: Summary) = s["ImageName"].ifBlank { if (s["Image"].isBlank()) "(no image chosen)" else "the image" }

    /** Looks for the step's image on the screen now; null when it isn't there. */
    fun findImage(ctx: ActionContext): com.kaivoflow.core.rpa.ui.ImageMatch? {
        val id = ctx.raw("Image")
        if (id.isBlank()) throw RpaError.invalidInput("Image: choose an image.")
        val img = ctx.services?.image(id) ?: throw RpaError(IMAGE_NOT_FOUND.code, "The image '${ctx.raw("ImageName").ifBlank { id }}' was removed from this flow.")
        val d = screenDevice(ctx)
        val picture = d.loadPicture(img.file)
        val area = if (ctx.raw("Area") == "Part") Bounds(ctx.int("AreaX"), ctx.int("AreaY"), ctx.int("AreaX") + ctx.int("AreaWidth"), ctx.int("AreaY") + ctx.int("AreaHeight")) else null
        return com.kaivoflow.core.rpa.ui.ImageFinder.find(d.screenPicture(), picture, ctx.number("Tolerance").coerceIn(0.0, 100.0), area)
    }

    private val imageOutputs = listOf(
        OutputSpec("X", "ImageX", "Numeric value", "Its centre, from the left"),
        OutputSpec("Y", "ImageY", "Numeric value", "Its centre, from the top"),
    )

    private fun ActionContext.outputCentre(m: com.kaivoflow.core.rpa.ui.ImageMatch) {
        output("X", RpaValue.Num(m.bounds.centerX.toDouble())); output("Y", RpaValue.Num(m.bounds.centerY.toDouble()))
    }

    fun imageCondition(ctx: ActionContext): Boolean = (findImage(ctx) != null) != (ctx.raw("Condition") == "NotExists")

    val ifImage = action(ActionSpec(
        id = "Control.IfImage", name = "If image", group = GROUP, icon = "image", block = BlockRole.If,
        description = "Runs the actions inside it only when a picture is (or isn't) on the screen, for things that have no text, like icons and game buttons.",
        params = listOf(ParamSpec("Condition", "If the image", ParamType.Choice, "On screen or not", default = "Exists", options = listOf(Option("Exists", "is on screen"), Option("NotExists", "isn't on screen")))) + imageParams(),
        errors = listOf(SCREEN_ACCESS, IMAGE_NOT_FOUND, DeviceActions.FEATURE),
        summary = { s -> "If ${imageName(s)} ${if (s["Condition"] == "NotExists") "isn't" else "is"} on screen then" },
    )) { note(if (imageCondition(this)) "True: the actions inside run." else "False: the actions inside are skipped.") }

    val waitForImage = action(ActionSpec(
        id = "UI.WaitForImage", name = "Wait for image", group = GROUP, icon = "timer",
        description = "Waits until a picture appears on the screen (or goes away), and gives where it is.",
        params = listOf(ParamSpec("WaitFor", "Wait until it", ParamType.Choice, "Appears or disappears", default = "Appear", options = listOf(Option("Appear", "appears"), Option("Disappear", "disappears")))) + imageParams() + listOf(
            ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop waiting and fail if it takes too long", default = "True"),
            ParamSpec("Timeout", "Seconds to wait", ParamType.Number, "How long to wait before giving up", default = "30", visibleWhen = mapOf("FailAfter" to setOf("True"))),
        ),
        outputs = imageOutputs.map { it.copy(visibleWhen = mapOf("WaitFor" to setOf("Appear"))) },
        errors = listOf(TIMEOUT, SCREEN_ACCESS, IMAGE_NOT_FOUND, DeviceActions.FEATURE),
        summary = { s -> "Wait until ${imageName(s)} ${if (s["WaitFor"] == "Disappear") "disappears" else "appears"}" + if (s.bool("FailAfter")) " (at most ${s.p("Timeout")} seconds)" else "" },
    )) {
        val gone = raw("WaitFor") == "Disappear"
        val timeout = if (bool("FailAfter")) number("Timeout").coerceAtLeast(0.0) else null
        var match: com.kaivoflow.core.rpa.ui.ImageMatch? = null
        pollUntil(timeout, { RpaError(TIMEOUT.code, "${raw("ImageName").ifBlank { "The image" }} didn't ${if (gone) "go away" else "appear"} in time.") }, everyMs = 700) {
            match = findImage(this); (match == null) == gone
        }
        match?.let { outputCentre(it) }
    }

    val tapImage = action(ActionSpec(
        id = "UI.TapImage", name = "Tap image", group = GROUP, icon = "touch",
        description = "Finds a picture on the screen and taps it, for icons and buttons that have no text or id.",
        params = imageParams().take(1) + listOf(
            ParamSpec("How", "How", ParamType.Choice, "The kind of touch", default = "Tap", options = listOf(Option("Tap", "Tap"), Option("LongPress", "Long press"), Option("DoubleTap", "Double tap"))),
            ParamSpec("OffsetX", "Move right by (pixels)", ParamType.Number, "Touch this far right of its centre (negative = left)", default = "0", advanced = true),
            ParamSpec("OffsetY", "Move down by (pixels)", ParamType.Number, "Touch this far below its centre (negative = up)", default = "0", advanced = true),
            ParamSpec("Wait", "Wait for it up to (seconds)", ParamType.Number, "If it isn't on screen yet, keep looking this long", default = "10", advanced = true),
        ) + imageParams().drop(1),
        outputs = imageOutputs,
        errors = listOf(IMAGE_NOT_FOUND, ACTION_FAILED, SCREEN_ACCESS, DeviceActions.FEATURE),
        summary = { s -> when (s["How"]) { "LongPress" -> "Long press "; "DoubleTap" -> "Double tap "; else -> "Tap " } + imageName(s) },
    )) {
        var match: com.kaivoflow.core.rpa.ui.ImageMatch? = null
        val wait = number("Wait").coerceAtLeast(0.0)
        pollUntil(wait, { RpaError(IMAGE_NOT_FOUND.code, "${raw("ImageName").ifBlank { "The image" }} isn't on the screen.") }, everyMs = 700) { match = findImage(this); match != null }
        val m = match!!
        val kind = when (raw("How")) { "LongPress" -> Gesture.Kind.LongPress; "DoubleTap" -> Gesture.Kind.DoubleTap; else -> Gesture.Kind.Tap }
        if (!device().gesture(Gesture(kind, m.bounds.centerX + int("OffsetX"), m.bounds.centerY + int("OffsetY"), durationMs = if (kind == Gesture.Kind.LongPress) 700 else 0)))
            throw RpaError(ACTION_FAILED.code, "The phone didn't accept the touch.")
        outputCentre(m)
    }

    // endregion

    val all: List<RpaAction> = listOf(
        tap, scroll, selectTab, selectMenuOption, drag, expandCollapse, phoneButton, ifScreen, waitForScreen,
        getScreenDetails, getElementDetails, getChecked, getSelectedRadio, extract, screenshot,
        focusField, fillField, pressButton, selectRadio, setCheckbox, setDropDown,
        ifImage, waitForImage, tapImage,
    )
}
