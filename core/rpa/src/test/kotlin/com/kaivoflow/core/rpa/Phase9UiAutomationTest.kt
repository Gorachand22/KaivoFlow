package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.actions.DeviceNeeds
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.Gesture
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PhoneButton
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.actions.UiAction
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiAttribute
import com.kaivoflow.core.rpa.ui.UiCondition
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.core.rpa.ui.UiFinder
import com.kaivoflow.core.rpa.ui.UiLevel
import com.kaivoflow.core.rpa.ui.UiNode
import com.kaivoflow.core.rpa.ui.UiOperator
import com.kaivoflow.core.rpa.ui.UiScreen
import com.kaivoflow.core.rpa.ui.UiSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 9: UI automation — finding elements on a screen snapshot and acting on them. */
class Phase9UiAutomationTest {

    /** A small chat app screen; [act] changes it like the real app would. */
    private inner class FakeApp : DevicePort {
        val did = mutableListOf<String>()
        var message = ""
        var notify = false
        var on = true
        var loadedAfter = 0
        var calls = 0
        var t = 0L
        override fun installedApps() = emptyList<AppInfo>()
        override fun isInstalled(packageName: String) = true
        override fun appOnScreen(): String? = "com.chat"
        override fun openApp(packageName: String, link: String?) = Unit
        override fun closeApp(packageName: String) = true
        override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
        override val savedValues = MemorySavedValues()
        override fun now() = t.also { t += 500 }
        override fun screenAccessOn() = on
        override fun screen(): UiScreen {
            calls++
            var h = 0
            fun n(role: String, text: String = "", label: String = "", id: String = "", hint: String = "", b: Bounds = Bounds(0, 0, 100, 50), index: Int = 0,
                  checkable: Boolean = false, checked: Boolean = false, editable: Boolean = false, scrollable: Boolean = false, enabled: Boolean = true, kids: List<UiNode> = emptyList()) =
                UiNode(role, text = text, label = label, id = id, hint = hint, bounds = b, index = index, checkable = checkable, checked = checked, editable = editable,
                    scrollable = scrollable, enabled = enabled, clickable = true, children = kids, handle = h++, packageName = "com.chat")
            val loaded = calls > loadedAfter
            val rows = listOf("Ana|Hi there|10:01", "Raj|See you|09:40").mapIndexed { i, r ->
                val (who, msg, time) = r.split('|')
                n("View", b = Bounds(0, 100 + i * 80, 1080, 180 + i * 80), index = i, kids = listOf(n("Text", who, index = 0), n("Text", msg, index = 1), n("Text", time, index = 2)))
            }
            val root = n("View", id = "root", b = Bounds(0, 0, 1080, 2000), kids = listOfNotNull(
                n("Text", "Chats", index = 0, b = Bounds(0, 0, 300, 80)),
                n("List", id = "chats", scrollable = true, index = 1, b = Bounds(0, 100, 1080, 1200), kids = rows),
                n("TextField", text = message.ifEmpty { "Message" }, hint = "Message", id = "entry", editable = true, index = 2, b = Bounds(0, 1300, 900, 1400)),
                n("Button", label = "Send", id = "send", index = 3, enabled = message.isNotEmpty(), b = Bounds(900, 1300, 1080, 1400)),
                n("Switch", text = "Notifications", id = "notify", checkable = true, checked = notify, index = 4, b = Bounds(0, 1500, 1080, 1600)),
                if (loaded) n("Text", "Delivered", index = 5) else null,
            ))
            return UiScreen("com.chat", "Chats", root, 1080, 2000)
        }
        override fun act(handle: Int, action: UiAction, text: String?): Boolean {
            val node = screen().root.walk().first { it.handle == handle }
            did += "$action:${node.id.ifBlank { node.text }}" + (text?.let { "=$it" } ?: "")
            if (action == UiAction.SetText) message = text.orEmpty()
            if (action == UiAction.Click && node.id == "notify") notify = !notify
            return true
        }
        override fun gesture(gesture: Gesture): Boolean { did += "gesture:${gesture.kind}@${gesture.x},${gesture.y}"; return true }
        override fun phoneButton(button: PhoneButton): Boolean { did += "button:$button"; return true }
    }

    private fun el(id: String, name: String, vararg conditions: UiCondition, role: String = "") = UiElement(id, name, "com.chat", selectors = listOf(UiSelector(levels = listOf(UiLevel(role, conditions.toList())))))
    private val entry = el("e1", "Text field 'Message'", UiCondition(UiAttribute.Id, UiOperator.Equals, "entry"))
    private val send = el("e2", "Button 'Send'", UiCondition(UiAttribute.Label, UiOperator.Equals, "Send"), role = "Button")
    private val notifySwitch = el("e3", "Switch 'Notifications'", UiCondition(UiAttribute.Id, UiOperator.Equals, "notify"))
    private val chats = el("e4", "List 'chats'", UiCondition(UiAttribute.Id, UiOperator.Equals, "chats"))
    private val delivered = el("e5", "Text 'Delivered'", UiCondition(UiAttribute.Text, UiOperator.Equals, "Delivered"))
    private val byVar = el("e6", "Chat row", UiCondition(UiAttribute.Text, UiOperator.Equals, "%Who%"))

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)
    private fun run(app: FakeApp, vararg steps: RpaStep, vars: Map<String, RpaValue> = emptyMap()): RpaRun {
        val flow = RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList())), uiElements = listOf(entry, send, notifySwitch, chats, delivered, byVar))
        val r = RpaRun(flow, initialVariables = vars, device = app)
        r.start(); var guard = 0
        while (!r.isDone && guard++ < 1000) r.executeNext()
        return r
    }
    private fun ok(r: RpaRun) = assertEquals("run failed: ${r.lastError?.code} ${r.lastError?.message}", RunState.Finished, r.state)

    @Test fun fillTypePressAndTick() {
        val app = FakeApp()
        val r = run(app,
            step("UI.FillField", "Element" to "e1", "Text" to "Hi %Who%"),
            step("UI.FillField", "Element" to "e1", "Text" to "!", "IfNotEmpty" to "Append"),
            step("UI.PressButton", "Element" to "e2"),
            step("UI.SetCheckbox", "Element" to "e3", "State" to "Checked"),
            step("UI.SetCheckbox", "Element" to "e3", "State" to "Checked"),
            vars = mapOf("Who" to Text("Ana")),
        )
        ok(r)
        assertEquals(listOf("SetText:entry=Hi Ana", "SetText:entry=Hi Ana!", "Click:send", "Click:notify"), app.did)
    }

    @Test fun disabledButtonsAndMissingElementsFailClearly() {
        val r = run(FakeApp(), step("UI.PressButton", "Element" to "e2", "Wait" to "0"))
        assertEquals("UiActionError", r.lastError!!.code)
        assertTrue(r.lastError!!.message.contains("greyed out"))
        val missing = run(FakeApp().apply { loadedAfter = 1000 }, step("UI.Tap", "Element" to "e5", "Wait" to "2"))
        assertEquals("ElementNotFoundError", missing.lastError!!.code)
        val off = FakeApp().apply { on = false }
        assertEquals("ScreenAccessError", run(off, step("UI.Tap", "Element" to "e2")).lastError!!.code)
    }

    @Test fun waitsForContentAndChecksIt() {
        val app = FakeApp().apply { loadedAfter = 3 }
        val r = run(app,
            step("UI.WaitForScreen", "Condition" to "HasElement", "Element" to "e5", "Timeout" to "10"),
            step("Control.IfScreen", "Condition" to "HasText", "Text" to "deliver"),
            step("Variables.SetVariable", "Value" to "seen", outputs = mapOf("Variable" to "State")),
            step("Control.End"),
            step("Control.IfScreen", "Condition" to "HasElement", "Element" to "e2", "State" to "Enabled"),
            step("Variables.SetVariable", "Value" to "wrong", outputs = mapOf("Variable" to "State")),
            step("Control.End"),
        )
        ok(r)
        assertEquals(Text("seen"), r.variables["State"])
    }

    @Test fun readsDetailsAndExtractsListRows() {
        val r = run(FakeApp(),
            step("UI.GetElementDetails", "Element" to "e1", "Attribute" to "All"),
            step("UI.GetElementDetails", "Element" to "e5", "Attribute" to "Exists", outputs = mapOf("AttributeValue" to "HasDelivered")),
            step("UI.Extract", "List" to "e4"),
            step("UI.GetScreenDetails"),
            step("UI.GetChecked", "Element" to "e3", "Operation" to "One"),
        )
        ok(r)
        assertEquals(Text("entry"), (r.variables["AttributeValue"] as RpaValue.Obj).fields["Id"])
        val table = r.variables["ExtractedData"] as RpaValue.Table
        assertEquals(2, table.rows.size)
        assertEquals(listOf(Text("Raj"), Text("See you"), Text("09:40")), table.rows[1])
        assertEquals(Text("com.chat"), (r.variables["ScreenDetails"] as RpaValue.Obj).fields["App"])
        assertEquals(RpaValue.Bool(false), r.variables["CheckedItems"])
    }

    @Test fun selectorValuesCanUseVariablesAndTapsFallBack() {
        val app = FakeApp()
        val r = run(app, step("UI.Tap", "Element" to "e6", "How" to "DoubleTap"), vars = mapOf("Who" to Text("Raj")))
        ok(r)
        assertEquals("gesture:DoubleTap@50,25", app.did.single())
    }

    @Test fun scrollPhoneButtonsAndMenus() {
        val app = FakeApp()
        val r = run(app, step("UI.Scroll", "Direction" to "Down"), step("UI.PhoneButton", "Button" to "Recents"), step("UI.SelectMenuOption", "Path" to "Chats"))
        ok(r)
        assertEquals(listOf("ScrollForward:chats", "button:Recents", "Click:Chats"), app.did)
    }

    @Test fun pickedElementsGetAStableSelectorAndName() {
        val screen = FakeApp().screen()
        val sendNode = screen.root.walk().first { it.id == "send" }
        val selectors = UiFinder.selectorsFor(screen.root, sendNode)
        assertEquals("By id", selectors.first().name)
        assertEquals(sendNode.handle, UiFinder.find(screen.root, UiElement("x", "x", selectors = selectors))!!.handle)
        assertEquals("Button 'Send'", UiFinder.nameFor(sendNode))
        val raj = screen.root.walk().first { it.text == "Raj" }
        val rajSelectors = UiFinder.selectorsFor(screen.root, raj)
        assertEquals(raj.handle, UiFinder.find(screen.root, UiElement("y", "y", selectors = rajSelectors))!!.handle)
        assertNotNull(UiFinder.at(screen.root, 950, 1350)?.takeIf { it.id == "send" })
        assertEquals("TextField", UiFinder.roleOf("android.widget.EditText"))
        assertEquals("Switch", UiFinder.roleOf("androidx.appcompat.widget.SwitchCompat"))
    }

    @Test fun aPageMadeUpIdIsNeverUsedAndRepeatedWordsKeepTheirPlace() {
        assertTrue(UiFinder.looksGenerated("fc_ONYXa8npLJSMseMP293niAo_1"))
        assertTrue(UiFinder.looksGenerated(":r3:"))
        assertFalse(UiFinder.looksGenerated("search_box"))
        assertFalse(UiFinder.looksGenerated("btnSendMessage"))
        assertFalse(UiFinder.looksGenerated("knowledge-finance-wholepage__entity-summary"))
        val b = Bounds(0, 0, 100, 50)
        val price1 = UiNode("Text", text = "410.65", bounds = b, index = 1, handle = 11)
        val price2 = UiNode("Text", text = "410.65", bounds = Bounds(0, 60, 100, 110), index = 0, handle = 12)
        val card = UiNode("View", id = "fc_ONYXa8npLJSMseMP293niAo_1", bounds = Bounds(0, 0, 500, 500), index = 0, handle = 2,
            children = listOf(UiNode("Text", text = "Prev close", bounds = b, index = 0, handle = 10), price1))
        val root = UiNode("View", bounds = Bounds(0, 0, 1080, 2400), handle = 1, children = listOf(card, UiNode("View", index = 1, handle = 3, bounds = b, children = listOf(price2))))
        val sel = UiFinder.selectorsFor(root, price1)
        assertTrue(sel.none { s -> s.levels.any { l -> l.conditions.any { it.value.startsWith("fc_") } } })
        assertEquals("By text in its place", sel.first().name)
        assertEquals(11, UiFinder.find(root, UiElement("p", "p", selectors = sel))!!.handle)
        // Under a named parent the position comes first, and its words in that place are kept as the next try.
        val named = card.copy(id = "knowledge-finance-wholepage__entity-summary")
        val root2 = root.copy(children = listOf(named, root.children[1]))
        val sel2 = UiFinder.selectorsFor(root2, named.children[1])
        // Under a named parent: its words in that place first, to tap it and (like the desktop product) to read it.
        assertEquals("By text in its place", sel2.first().name)
        assertEquals("knowledge-finance-wholepage__entity-summary", sel2.first().levels.first().conditions.first().value)
        val reading = UiFinder.forReading(sel2).map { it.name }
        assertEquals("By text in its place", reading.first())
        assertTrue(reading.indexOf("By position") < reading.indexOf("By text").let { if (it < 0) Int.MAX_VALUE else it })
    }

    @Test fun aPriceFoundByItsPlaceMustStillBeANumber() {
        val words = UiSelector("Words in place", listOf(UiLevel("View", listOf(UiCondition(UiAttribute.Id, value = "rso"))), UiLevel("Text", listOf(UiCondition(UiAttribute.Text, value = "1,32,585.00 Indian Rupee")))))
        val place = UiSelector("By position", listOf(UiLevel("View", listOf(UiCondition(UiAttribute.Id, value = "rso"))), UiLevel("Text", emptyList(), child = true)))
        val price = UiElement("p", "Gold price", selectors = listOf(words, place))
        fun page(text: String) = UiNode("View", bounds = Bounds(0, 0, 1080, 2400), handle = 1, children = listOf(
            UiNode("View", id = "rso", bounds = Bounds(0, 0, 1080, 900), handle = 2, children = listOf(UiNode("Text", text = text, bounds = Bounds(0, 0, 500, 90), handle = 3)))))
        // The price changed: still found by its place.
        assertEquals(3, UiFinder.find(page("1,33,010.00 Indian Rupee"), price)!!.handle)
        // Another page has words there, not a number: not found, so the step fails instead of reading the wrong thing.
        assertEquals(null, UiFinder.find(page("Tesla Inc"), price))
        // Without a number in its words, the place alone is enough.
        val ravi = words.copy(levels = words.levels.dropLast(1) + UiLevel("Text", listOf(UiCondition(UiAttribute.Text, value = "Ravi"))))
        val name = price.copy(selectors = listOf(ravi, place))
        assertEquals(3, UiFinder.find(page("Asha"), name)!!.handle)
    }

    @Test fun accessBannerAndSummaries() {
        assertTrue(DeviceNeed.ScreenAccess in DeviceNeeds.of(step("UI.Tap")))
        assertFalse(DeviceNeed.ScreenAccess in DeviceNeeds.of(step("Device.Vibrate")))
        assertEquals("Type 'Hi' into Button 'Send'", StepSummary.plain(step("UI.FillField", "Element" to "e2", "ElementName" to "Button 'Send'", "Text" to "Hi")))
        assertEquals("Press the back button", StepSummary.plain(step("UI.PhoneButton")))
        assertEquals("If the screen has the text 'Paid' then", StepSummary.plain(step("Control.IfScreen", "Condition" to "HasText", "Text" to "Paid")))
    }
}
