package com.kaivoflow.core.rpa.record

import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.ui.SelectorText
import com.kaivoflow.core.rpa.ui.UiElement
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * One deliberate thing the person did while recording, as the phone (in an app) or the browser (on a web page)
 * saw it. [element] is the element it happened on, with its selectors already written; it isn't in the flow yet.
 */
@Serializable
data class RecordedEvent(
    val kind: Kind,
    val element: UiElement? = null,
    /** Typed text, a chosen option, a key, a scroll direction, a comment, or what to read (Text, Exists…). */
    val value: String = "",
    /** For a checkbox or switch: how it is after the tap. */
    val checked: Boolean? = null,
    /** The app (package) it happened in. */
    val app: String = "",
    val appName: String = "",
    /** For web events: the page it happened on. */
    val url: String = "",
    /** A password: its text is never kept. */
    val sensitive: Boolean = false,
    /** For typing: press Enter after the text. */
    val pressEnter: Boolean = false,
    /** A picture of where it happened, with the element boxed in red (a file), or empty. */
    val snapshot: String = "",
    val at: Long = 0,
) {
    @Serializable
    enum class Kind {
        // In phone apps
        Tap, LongPress, DoubleTap, Type, Check, Scroll, OpenApp, PhoneButton,
        /** A key on the phone's keyboard ([value]: Enter) right after typing in an app. */
        Key,
        // On web pages in the built-in browser
        WebOpen, WebClick, WebType, WebSelect, WebCheck, WebRadio, WebKey,
        // From the element menu: read or wait for an element, take its picture; and notes
        GetText, WaitAppear, WaitDisappear, Screenshot, Comment,
        /** Wait until the screen shows [value] (the element's words now); wait until the element can be used. */
        WaitText, WaitEnabled,
        /** Collect a list's rows as a data table. */
        ExtractList,
    }

    val isWeb: Boolean get() = kind.name.startsWith("Web") || element?.isWeb == true

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** An event the web recorder reported (see WebScripts.recorder); null when it isn't one. */
        fun fromWeb(text: String, at: Long = 0, snapshot: String = ""): RecordedEvent? {
            val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
            fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString || it.toString() != "null" }?.content.orEmpty()
            val kind = runCatching { Kind.valueOf(str("kind")) }.getOrNull() ?: return null
            val url = str("url")
            val el = o["el"]?.let { com.kaivoflow.core.rpa.web.WebSelectors.fromCapture(it.toString(), "rec", url = url) }
            if (el == null && kind !in setOf(Kind.WebOpen, Kind.Comment)) return null
            val checked = (o["checked"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
            return RecordedEvent(kind, el, value = str("value"), checked = checked, url = url, sensitive = str("sensitive") == "true", snapshot = snapshot, at = at)
        }
    }
}

/** A recorded step as the recorder shows it: the step, the element it uses and the picture of where it happened. */
data class RecordedItem(val step: RpaStep, val element: UiElement?, val snapshot: String = "")

/** What a recording becomes: the steps to add, the elements they need (new ones only), and notes for the person. */
data class RecordingResult(val steps: List<RpaStep>, val elements: List<UiElement>, val notes: List<String>)

/**
 * The recording as it happens: every deliberate action becomes a flow step the moment it's done, written the way a
 * person would write it, so what the recorder shows is exactly what goes into the flow.
 *  - Typing into a field is one "Fill text field" with the final text (the tap that put the cursor there is folded
 *    in; Enter right after it becomes "press Enter").
 *  - A tap on a checkbox or switch becomes "Set checkbox", on a radio button "Select radio button", on a button
 *    "Press button", anything else "Tap UI element".
 *  - Working in a new app starts with "Open app"; the first web page with "Open web page".
 *  - Noise is dropped: taps on the home screen (the "Open app" says it better), a tap repeated by accident, a tap
 *    into a field just filled, a second scroll the same way.
 *  - The same element recorded twice is saved once; an element the flow already has is reused.
 *  - Passwords are never kept: the step is added with an empty text and a note asks for a variable.
 * Steps can be removed or changed while recording; [result] gives the steps to add.
 */
class RecorderSession(
    private val existing: List<UiElement> = emptyList(),
    private val launchers: Set<String> = emptySet(),
    private val browserVar: String = "Browser",
    private val newId: () -> String = { UUID.randomUUID().toString().take(8) },
    /** Variable names the flow already uses (a recorded read gets a fresh one). */
    private val takenVariables: Set<String> = emptySet(),
) {
    /** What one [add] did, for the recorder's feedback. */
    enum class Change { Added, Updated, Ignored }

    private val list = ArrayList<RecordedItem>()
    private val created = LinkedHashMap<String, UiElement>()
    private val takenNames = existing.map { it.name }.toMutableSet()
    private val variables = takenVariables.toMutableSet()
    private var lastApp: String? = null
    private var lastAt = 0L

    val items: List<RecordedItem> get() = list.toList()
    val size: Int get() = list.size

    /** Adds what the person just did; see the class comment for how actions fold together. */
    fun add(e: RecordedEvent): Change {
        if (!e.isWeb && e.app in launchers && e.kind in APP_TOUCHES) return Change.Ignored
        val prev = list.lastOrNull()
        val sinceLast = if (lastAt > 0 && e.at > 0) e.at - lastAt else Long.MAX_VALUE
        lastAt = e.at

        // Folding into the previous step.
        when (e.kind) {
            RecordedEvent.Kind.Type, RecordedEvent.Kind.WebType -> {
                val fill = if (e.isWeb) "Web.Fill" else "UI.FillField"
                // Typed, cleared with the field's clear (×) button, typed again: the last text is all that counts.
                val before = list.getOrNull(list.lastIndex - 1)
                if (prev != null && before != null && prev.step.action in TAPS && isClearButton(prev) && before.step.action == fill && sameElement(before.element, e.element)) {
                    list.removeAt(list.lastIndex)
                    return update(list.lastIndex, before.copy(step = before.step.withParams("Text" to text(e)), snapshot = e.snapshot.ifBlank { before.snapshot }))
                }
                // A tap on a clear (×) button right before typing: filling replaces the text anyway.
                if (prev != null && prev.step.action in TAPS && isClearButton(prev) && !sameElement(prev.element, e.element)) list.removeAt(list.lastIndex)
                val last = list.lastOrNull()
                if (last != null && last !== prev && sameElement(last.element, e.element) && last.step.action == fill) return update(list.lastIndex, last.copy(step = last.step.withParams("Text" to text(e))))
                if (prev != null && list.lastOrNull() === prev && sameElement(prev.element, e.element)) {
                    if (prev.step.action == fill) return update(list.lastIndex, prev.copy(step = prev.step.withParams("Text" to text(e)), snapshot = e.snapshot.ifBlank { prev.snapshot }))
                    if (prev.step.action in TAPS) { list.removeAt(list.lastIndex) }
                }
            }
            RecordedEvent.Kind.Tap, RecordedEvent.Kind.WebClick -> if (prev != null && sameElement(prev.element, e.element)) {
                if (prev.step.action in FILLS) return Change.Ignored
                if (prev.step.action in TAPS && sinceLast < 700) return Change.Ignored
            }
            RecordedEvent.Kind.WebKey -> if (e.value == "Enter" && prev?.step?.action == "Web.Fill" && (e.element == null || sameElement(prev.element, e.element))) {
                return update(list.lastIndex, prev.copy(step = prev.step.withParams("PressEnter" to "True")))
            }
            RecordedEvent.Kind.Key -> if (prev == null || prev.step.action != "UI.FillField") return Change.Ignored
            RecordedEvent.Kind.Scroll -> if (prev?.step?.action == "UI.Scroll" && prev.step.params["Direction"] == e.value) return Change.Ignored
            RecordedEvent.Kind.WebOpen -> if (prev != null && prev.step.action in setOf("Web.Open", "Web.GoTo")) {
                return update(list.lastIndex, prev.copy(step = prev.step.withParams("Url" to escape(e.url.ifBlank { e.value }))))
            }
            else -> {}
        }

        // Starting in an app or on a web page.
        if (!e.isWeb && e.app.isNotBlank() && e.app !in launchers && e.app != lastApp && e.kind !in setOf(RecordedEvent.Kind.Comment, RecordedEvent.Kind.PhoneButton)) {
            lastApp = e.app
            if (e.kind == RecordedEvent.Kind.OpenApp) return append(RecordedItem(openApp(e), null))
            append(RecordedItem(openApp(e), null))
        } else if (e.kind == RecordedEvent.Kind.OpenApp) return Change.Ignored
        if (e.isWeb && e.kind != RecordedEvent.Kind.WebOpen && !webOpened() && e.url.isNotBlank()) {
            append(RecordedItem(step("Web.Open", mapOf("Url" to escape(e.url)), mapOf("Browser" to browserVar)), null))
        }

        val item = itemFor(e) ?: return Change.Ignored
        return append(item)
    }

    /** Takes a step out (its element goes too when nothing else uses it). */
    fun remove(index: Int) { if (index in list.indices) dropAt(index) }

    /** Takes the last step out. */
    fun undo(): Boolean = if (list.isEmpty()) false else { dropAt(list.lastIndex); true }

    /** Removes a step; an element made in this session that no step uses any more goes too, freeing its name. */
    private fun dropAt(index: Int) {
        val el = list.removeAt(index).element ?: return
        if (el.id in created && list.none { it.element?.id == el.id }) {
            created.remove(el.id)
            takenNames -= el.name
        }
    }

    /** Changes a step's settings (the text to type, what to read…), keeping its element. */
    fun change(index: Int, params: Map<String, String>) {
        val it = list.getOrNull(index) ?: return
        list[index] = it.copy(step = it.step.copy(params = it.step.params + params))
    }

    /** Points a step at another element (picked again on the screen), keeping everything else. */
    fun repick(index: Int, element: UiElement, snapshot: String = "") {
        val it = list.getOrNull(index) ?: return
        val el = element(element.copy(image = element.image.ifBlank { snapshot }))
        val key = if ("Element" in it.step.params) "Element" else return
        list[index] = it.copy(step = it.step.withParams(key to el.id, "${key}Name" to el.name), element = el, snapshot = snapshot.ifBlank { it.snapshot })
    }

    /**
     * Changes how a step's element is found (its selectors, edited as text while recording). Every recorded step
     * using that new element follows; an element the flow already had is copied rather than changed.
     */
    fun setSelectors(index: Int, selectors: List<com.kaivoflow.core.rpa.ui.UiSelector>) {
        val item = list.getOrNull(index) ?: return
        val el = item.element ?: return
        if (selectors.isEmpty()) return
        if (el.id in created) {
            val changed = el.copy(selectors = selectors)
            created[el.id] = changed
            list.replaceAll { if (it.element?.id == el.id) it.copy(element = changed) else it }
        } else {
            val copy = element(el.copy(id = "rec", name = el.name + " (edited)", selectors = selectors))
            list[index] = item.copy(step = item.step.withParams("Element" to copy.id, "ElementName" to copy.name), element = copy)
        }
    }

    /** Adds a note between steps. */
    fun comment(text: String): Change = add(RecordedEvent(RecordedEvent.Kind.Comment, value = text))

    /**
     * The steps to add: inside a Region named [region] (none when null), the new elements they use, and notes for
     * what needs a hand (passwords that weren't kept).
     */
    fun result(region: String? = null): RecordingResult {
        val steps = list.map { it.step }
        val used = steps.flatMap { it.params.values }.toSet()
        val notes = steps.mapIndexedNotNull { i, s ->
            if (s.action in FILLS && s.params["Text"].isNullOrEmpty() && s.params["Sensitive"] == "True") "Step ${i + 1}: a password was typed. It isn't recorded; put it (or a variable) in the step." else null
        }
        val clean = steps.map { s -> if ("Sensitive" in s.params) s.copy(params = s.params - "Sensitive") else s }
        val wrapped = if (region == null || clean.isEmpty()) clean else
            listOf(step("Control.Region", mapOf("Name" to region))) + clean + step("Control.EndRegion", emptyMap())
        return RecordingResult(wrapped, created.values.filter { it.id in used }, notes)
    }

    // region Building steps

    private fun append(item: RecordedItem): Change { list += item; return Change.Added }
    private fun update(index: Int, item: RecordedItem): Change { list[index] = item; return Change.Updated }

    private fun webOpened() = list.any { it.step.action == "Web.Open" }

    private fun openApp(e: RecordedEvent) = step("System.OpenApp", mapOf("App" to e.app, "AppName" to e.appName.ifBlank { e.app }, "After" to "Continue", "Start" to "Fresh"))

    private fun itemFor(e: RecordedEvent): RecordedItem? {
        fun on(action: String, extra: Map<String, String> = emptyMap(), outputs: Map<String, String> = emptyMap(), target: UiElement? = e.element): RecordedItem? {
            val recorded = target ?: return null
            val el = element(recorded.copy(image = recorded.image.ifBlank { e.snapshot }))
            val target = if (e.isWeb) mapOf("Browser" to "%$browserVar%", "By" to "Element") else emptyMap()
            return RecordedItem(step(action, target + mapOf("Element" to el.id, "ElementName" to el.name) + extra, outputs), el, e.snapshot)
        }
        fun plain(action: String, params: Map<String, String>) = RecordedItem(step(action, params), null, e.snapshot)
        return when (e.kind) {
            RecordedEvent.Kind.Tap -> if (roleOf(e.element) == "Button") on("UI.PressButton") else on("UI.Tap", mapOf("How" to "Tap"))
            RecordedEvent.Kind.LongPress -> on("UI.Tap", mapOf("How" to "LongPress"))
            RecordedEvent.Kind.DoubleTap -> on("UI.Tap", mapOf("How" to "DoubleTap"))
            RecordedEvent.Kind.Check -> if (roleOf(e.element) == "RadioButton") on("UI.SelectRadio")
                else on("UI.SetCheckbox", mapOf("State" to if (e.checked == false) "Unchecked" else "Checked"))
            RecordedEvent.Kind.Type -> on("UI.FillField", fillParams(e)).also { if (e.pressEnter && it != null) { list += it; return plain("Touch.PressKey", mapOf("Key" to "Enter")) } }
            RecordedEvent.Kind.Scroll -> plain("UI.Scroll", mapOf("Area" to "Screen", "Direction" to e.value.ifBlank { "Down" }, "Until" to "Once"))
            RecordedEvent.Kind.PhoneButton -> plain("UI.PhoneButton", mapOf("Button" to e.value.ifBlank { "Back" }))
            RecordedEvent.Kind.Key -> plain("Touch.PressKey", mapOf("Key" to e.value.ifBlank { "Enter" }))
            RecordedEvent.Kind.OpenApp -> null
            RecordedEvent.Kind.WebOpen -> if (!webOpened()) RecordedItem(step("Web.Open", mapOf("Url" to escape(e.url.ifBlank { e.value })), mapOf("Browser" to browserVar)), null)
                else plain("Web.GoTo", mapOf("Browser" to "%$browserVar%", "Url" to escape(e.url.ifBlank { e.value })))
            RecordedEvent.Kind.WebClick -> on("Web.Click")
            RecordedEvent.Kind.WebType -> on("Web.Fill", fillParams(e) + ("PressEnter" to if (e.pressEnter) "True" else "False"))
            RecordedEvent.Kind.WebKey -> if (e.element != null && e.value == "Enter") on("Web.Fill", mapOf("Text" to "", "IfNotEmpty" to "Append", "PressEnter" to "True")) else null
            RecordedEvent.Kind.WebSelect -> on("Web.SetDropDown", mapOf("Operation" to "Text", "Option" to escape(e.value)))
            RecordedEvent.Kind.WebCheck -> on("Web.SetCheckbox", mapOf("State" to if (e.checked == false) "Unchecked" else "Checked"))
            RecordedEvent.Kind.WebRadio -> on("Web.SelectRadio")
            RecordedEvent.Kind.GetText -> {
                val attr = e.value.ifBlank { "Text" }
                // What's read changes (a price, a count): the element is found by where it is first; finding it by
                // today's words stays as a later try the person can choose instead.
                val read = e.element?.let(::placeFirst) ?: e.element
                if (e.isWeb) on("Web.GetElementDetails", mapOf("Attribute" to attr), mapOf("Value" to variable(attr)), read)
                else on("UI.GetElementDetails", mapOf("Attribute" to attr), mapOf("AttributeValue" to variable(attr)), read)
            }
            RecordedEvent.Kind.WaitAppear, RecordedEvent.Kind.WaitDisappear -> {
                val cond = mapOf("Condition" to if (e.kind == RecordedEvent.Kind.WaitAppear) "HasElement" else "NoElement")
                on(if (e.isWeb) "Web.WaitFor" else "UI.WaitForScreen", cond)
            }
            RecordedEvent.Kind.WaitText -> plain("UI.WaitForScreen", mapOf("Condition" to "HasText", "Text" to escape(e.value)))
            RecordedEvent.Kind.WaitEnabled -> on("UI.WaitForScreen", mapOf("Condition" to "HasElement", "State" to "Enabled"))
            RecordedEvent.Kind.ExtractList -> on("UI.Extract", mapOf("Area" to "List"), mapOf("Data" to variable("Rows")))?.let { item ->
                // The list is the step's "List", not its "Element".
                val p = item.step.params
                item.copy(step = item.step.copy(params = p - "Element" - "ElementName" + mapOf("List" to p["Element"].orEmpty(), "ListName" to p["ElementName"].orEmpty())))
            }
            RecordedEvent.Kind.Screenshot -> if (e.isWeb) on("Web.Screenshot", mapOf("Capture" to "Element")) else on("UI.Screenshot", mapOf("Area" to "Element"))
            RecordedEvent.Kind.Comment -> plain("Control.Comment", mapOf("Comment" to escape(e.value)))
        }
    }

    /**
     * The order for a step that reads a value, like the desktop product: its words under its parents first
     * (div[Id="quote"] > span[Text="410.65"]), then the ways that don't use its words (its place), then its words
     * anywhere. A run tries them in that order, so when the value has changed it is still found by its place.
     */
    private fun placeFirst(el: UiElement): UiElement {
        fun ownText(sel: com.kaivoflow.core.rpa.ui.UiSelector) =
            sel.levels.lastOrNull()?.conditions?.any { it.attribute == com.kaivoflow.core.rpa.ui.UiAttribute.Text } == true
        var sels = el.selectors
        if (sels.none { !ownText(it) }) {
            // Only its words find it: add its place, so a changed value is still found.
            val sel = sels.firstOrNull { it.levels.size > 1 } ?: sels.first()
            val last = sel.levels.last()
            val kept = last.conditions.filterNot { it.attribute == com.kaivoflow.core.rpa.ui.UiAttribute.Text }
            if (sel.levels.size > 1 || kept.isNotEmpty() || last.ordinal >= 0)
                sels = sels + sel.copy(name = "By position", levels = sel.levels.dropLast(1) + last.copy(conditions = kept))
        }
        val (text, place) = sels.partition(::ownText)
        val (inPlace, anywhere) = text.partition { it.levels.size > 1 }
        return el.copy(selectors = inPlace + place + anywhere)
    }

    /**
     * The person tapped the field before typing (the keyboard needs it), so the step taps it too: the field then has
     * the cursor and a "Press Enter" after it works, just as it did while recording.
     */
    private fun fillParams(e: RecordedEvent) = mapOf("Text" to text(e), "IfNotEmpty" to "Replace") +
        (if (!e.isWeb) mapOf("TapFirst" to "True") else emptyMap()) + (if (e.sensitive) mapOf("Sensitive" to "True") else emptyMap())

    /** A field's own clear (×) button, by its name ("Clear input", "Clear text", "Clear search"…). */
    private fun isClearButton(item: RecordedItem): Boolean = item.step.params["ElementName"].orEmpty().contains("clear", ignoreCase = true)

    private fun text(e: RecordedEvent) = if (e.sensitive) "" else escape(e.value)

    /** A fresh variable for something read: Text, Text2… (Exists → ElementExists). */
    private fun variable(attr: String): String {
        val base = when (attr) { "Exists" -> "ElementExists"; "All" -> "ElementDetails"; "Text" -> "ElementText"; "Rows" -> "ListRows"; else -> "Element$attr" }
        val name = if (base !in variables) base else (2..999).map { "$base$it" }.first { it !in variables }
        variables += name
        return name
    }

    /** The flow's element for a recorded one: an equal existing/new element, or the recorded one, named uniquely. */
    private fun element(e: UiElement): UiElement {
        existing.firstOrNull { sameElement(it, e) }?.let { return it }
        created.values.firstOrNull { sameElement(it, e) }?.let { old ->
            // Recorded again in this session: keep any new way of finding it as a later try.
            val more = e.selectors.filter { n -> old.selectors.none { it.levels == n.levels } }
            if (more.isEmpty()) return old
            return old.copy(selectors = old.selectors + more).also { created[it.id] = it }
        }
        val base = e.name.ifBlank { "Element" }
        val name = if (base !in takenNames) base else (2..999).map { "$base $it" }.first { it !in takenNames }
        takenNames += name
        val el = e.copy(id = "el" + newId(), name = name)
        created[el.id] = el
        return el
    }

    private fun step(action: String, params: Map<String, String>, outputs: Map<String, String> = emptyMap()): RpaStep {
        val spec = RpaCatalog.spec(action) ?: error("unknown action $action")
        val defaults = spec.params.filter { it.default != null }.associate { it.key to it.default!! }
        val outs = spec.outputs.associate { it.key to it.defaultName } + outputs
        return RpaStep("r" + newId(), action, defaults + params, outs)
    }

    private fun RpaStep.withParams(vararg p: Pair<String, String>) = copy(params = params + p)

    private fun sameElement(a: UiElement?, b: UiElement?): Boolean =
        a != null && b != null && a.kind == b.kind && a.app == b.app && (signature(a) == signature(b) || ways(a).contains(signature(b)) || ways(b).contains(signature(a)))

    /** Every enabled way an element is found, as text: a read puts its words first, a tap its place, same element. */
    private fun ways(e: UiElement): Set<String> = e.selectors.filter { it.enabled }.map { SelectorText.format(it) }.toSet()

    // endregion

    companion object {
        private val APP_TOUCHES = setOf(RecordedEvent.Kind.Tap, RecordedEvent.Kind.LongPress, RecordedEvent.Kind.DoubleTap, RecordedEvent.Kind.Scroll, RecordedEvent.Kind.Type, RecordedEvent.Kind.Check)
        private val TAPS = setOf("UI.Tap", "UI.PressButton", "Web.Click")
        private val FILLS = setOf("UI.FillField", "Web.Fill")

        /** Two recorded elements are the same element when their first selector reads the same. */
        fun signature(e: UiElement): String = e.selectors.firstOrNull { it.enabled }?.let { SelectorText.format(it) }.orEmpty()

        /** The element's kind from its first selector's last step (Button, CheckBox…; a, input… for web). */
        private fun roleOf(e: UiElement?): String = e?.selectors?.firstOrNull()?.levels?.lastOrNull()?.role.orEmpty()

        /** Recorded text is literal: a '%' must not start a variable. */
        private fun escape(s: String) = s.replace("%", "%%")
    }
}

/** A whole list of recorded events at once (tests, imports): the same rules as a live [RecorderSession]. */
object RecordingConverter {
    fun convert(
        events: List<RecordedEvent>,
        existing: List<UiElement> = emptyList(),
        launchers: Set<String> = emptySet(),
        browserVar: String = "Browser",
        newId: () -> String = { UUID.randomUUID().toString().take(8) },
    ): RecordingResult {
        val s = RecorderSession(existing, launchers, browserVar, newId)
        events.forEach { s.add(it) }
        return s.result()
    }
}
