package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.record.RecordedEvent
import com.kaivoflow.core.rpa.record.RecordedEvent.Kind
import com.kaivoflow.core.rpa.record.RecordingConverter
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.SelectorText
import com.kaivoflow.core.rpa.ui.UiAttribute
import com.kaivoflow.core.rpa.ui.UiCondition
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.core.rpa.ui.UiFinder
import com.kaivoflow.core.rpa.ui.UiLevel
import com.kaivoflow.core.rpa.ui.UiNode
import com.kaivoflow.core.rpa.ui.UiOperator
import com.kaivoflow.core.rpa.ui.UiSelector
import com.kaivoflow.core.rpa.web.BrowserPort
import com.kaivoflow.core.rpa.web.WebSelectors
import com.kaivoflow.core.rpa.web.WebTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Phase 15: the recorder — selectors as text, the finder's ">" and ":eq", web selectors, and recordings turned into steps. */
class Phase15RecorderTest {

    // region Selectors as text

    @Test fun selectorsReadAndWriteAsText() {
        val texts = listOf(
            """List[Id="chats"] > View:eq(2) Button[Text="Send"]""",
            """html > body > div:eq(1) > a[Text^="Sign in"][Href*="login"]""",
            """:root > View > Text[Label@="^Total \d+${'$'}"]""",
            """input[Placeholder="Email"][data-testid!="x"]""",
            """*[Text="Say \"hi\""]:eq(0)""",
        )
        for (t in texts) {
            val web = t.startsWith("html") || t.startsWith("input")
            assertEquals(t, SelectorText.format(SelectorText.parse(t, web = web || t.contains("data-"))))
        }
        val s = SelectorText.parse("""div#main > ul.menu li:eq(3) a[Href${'$'}=".pdf"]""", web = true)
        assertEquals(4, s.levels.size)
        assertEquals(UiCondition(UiAttribute.Id, UiOperator.Equals, "main"), s.levels[0].conditions[0])
        assertEquals(UiCondition(UiAttribute.ClassName, UiOperator.Contains, "menu"), s.levels[1].conditions[0])
        assertTrue(s.levels[1].child); assertFalse(s.levels[2].child)
        assertEquals(3, s.levels[2].ordinal)
        assertEquals(UiOperator.EndsWith, s.levels[3].conditions[0].operator)
        assertTrue(s.anywhere)
        assertFalse(SelectorText.parse(":root > View", web = false).anywhere)

        fun bad(t: String, web: Boolean = false): String {
            try { SelectorText.parse(t, web) } catch (e: SelectorText.ParseError) { return e.message!! }
            fail("should not parse: $t"); return ""
        }
        assertTrue(bad("""Button[Href="x"]""").contains("isn't an attribute of app elements"))
        assertTrue(bad("Button[Text=\"x]").contains("isn't closed"))
        assertTrue(bad("""Button[Text="x"""").contains("Expected ']'"))
        assertTrue(bad("""Button > """).contains("missing"))
        assertTrue(bad("""Button:first""").contains("Expected '('"))
        assertTrue(bad("").contains("empty"))
    }

    // endregion

    // region The finder: ">" and ":eq"

    private fun n(role: String, text: String = "", id: String = "", vararg kids: UiNode) = UiNode(role, text = text, id = id, bounds = Bounds(0, 0, 10, 10), children = kids.mapIndexed { i, k -> k.copy(index = i) })

    private val screen = n("View", "", "root",
        n("List", "", "chats",
            n("Row", "", "", n("Text", "Ravi"), n("Button", "Call")),
            n("Row", "", "", n("Text", "Asha"), n("Button", "Call")),
            n("Row", "", "", n("Text", "Meena"), n("Group", "", "", n("Button", "Call"))),
        ),
        n("Button", "Call", "fab"),
    )

    private fun find(text: String) = UiFinder.findAll(screen, SelectorText.parse(text, web = false))

    @Test fun finderFollowsChildAndOrdinal() {
        assertEquals(4, find("""Button[Text="Call"]""").size)
        // Any depth inside the list vs. direct children of rows
        assertEquals(3, find("""List Button[Text="Call"]""").size)
        assertEquals(2, find("""Row > Button""").size)
        // :eq counts inside each parent: the second row only
        assertEquals("Asha", find("""List > Row:eq(1) > Text""").single().text)
        // First level with :eq: per parent, in screen order
        assertEquals(listOf("Ravi", "Asha", "Meena"), find("""Text:eq(0)""").map { it.text })
        assertEquals(1, find("""Row:eq(2) Button""").size)
        assertEquals("fab", find(""":root > View > Button""").single().id)
        assertEquals(0, find(""":root > List""").size)
        // An unticked middle step lets the next one be anywhere below
        val sel = SelectorText.parse("""List > Row > Group > Button""", web = false)
        assertEquals(1, UiFinder.findAll(screen, sel).size)
        val skipped = sel.copy(levels = sel.levels.mapIndexed { i, l -> if (i == 2) l.copy(enabled = false) else l })
        assertEquals(3, UiFinder.findAll(screen, skipped).size)
    }

    @Test fun pickedElementsGetPathSelectorsWithChildSteps() {
        val target = screen.children[0].children[2].children[1].children[0]
        val sels = UiFinder.selectorsFor(screen, target)
        val byPos = sels.first { it.name == "By position" }
        assertEquals("""List[Id="chats"] > Row[Index="2"] > Group[Index="1"] > Button[Index="0"]""", SelectorText.format(byPos))
        assertEquals(target, UiFinder.findAll(screen, byPos).single())
        // Its words in that place come first (they don't shift when a row is added); the position follows.
        assertEquals("""List[Id="chats"] > Row[Index="2"] > Group[Index="1"] > Button[Text="Call"]""", SelectorText.format(sels.first()))
        assertEquals(target, UiFinder.findAll(screen, sels.first()).single())
        assertEquals("By text in its place", UiFinder.forReading(sels).first().name)
        assertEquals(byPos, UiFinder.forReading(sels)[1])
    }

    // endregion

    // region Web selectors

    private val capture = """{"tag":"a","type":"","text":"Sign in","label":"","placeholder":"","name":"","id":"","href":"/login","rect":[10,20,80,30],
        "sels":[
          {"n":"Default","w":1,"l":[{"t":"nav","c":[{"a":"Id","o":"Equals","v":"top"}],"k":0,"q":-1},{"t":"a","c":[{"a":"Text","o":"Equals","v":"Sign in"}],"k":1,"q":-1}]},
          {"n":"Text","w":1,"l":[{"t":"a","c":[{"a":"Text","o":"Equals","v":"Sign in"}],"k":0,"q":-1}]},
          {"n":"Ordinal","w":1,"l":[{"t":"html","c":[],"k":0,"q":-1},{"t":"body","c":[],"k":1,"q":-1},{"t":"div","c":[],"k":1,"q":1},{"t":"a","c":[{"a":"Custom","n":"data-testid","o":"Equals","v":"login"}],"k":1,"q":0}]}
        ]}"""

    @Test fun webCapturesBecomeElementsAndBackToTheEngine() {
        val el = WebSelectors.fromCapture(capture, "e1", taken = setOf("Link 'Sign in'"), url = "https://www.shop.example/home")!!
        assertEquals("Link 'Sign in' 2", el.name)
        assertTrue(el.isWeb)
        assertEquals("shop.example", el.appName)
        assertEquals(Bounds(10, 20, 90, 50), el.pickedBounds)
        assertEquals(listOf("Default", "Text", "Ordinal"), el.selectors.map { it.name })
        assertEquals("""nav[Id="top"] > a[Text="Sign in"]""", SelectorText.format(el.selectors[0]))
        assertEquals("""html > body > div:eq(1) > a[data-testid="login"]:eq(0)""", SelectorText.format(el.selectors[2]))
        // Back to the engine's form, with %variables% filled in and unticked parts left out
        val edited = el.copy(selectors = listOf(
            el.selectors[0].copy(levels = listOf(el.selectors[0].levels[0].copy(enabled = false), el.selectors[0].levels[1].copy(conditions = listOf(UiCondition(UiAttribute.Text, value = "%Who%"))))),
            el.selectors[1].copy(enabled = false),
        ))
        val js = WebSelectors.toJson(edited) { it.replace("%Who%", "Ravi") }
        assertEquals("""[{"w":1,"l":[{"t":"a","k":0,"q":-1,"c":[{"a":"Text","n":"","o":"Equals","v":"Ravi"}]}]}]""", js)
        assertEquals("Text field 'Email'", WebSelectors.nameFor("input", "email", "Email"))
        assertEquals("Button 'Go'", WebSelectors.nameFor("input", "submit", "Go"))
        assertEquals("Element <section>", WebSelectors.nameFor("section", "", ""))
    }

    private class FakeBrowser : BrowserPort {
        val scripts = mutableListOf<String>()
        override fun open(url: String, desktop: Boolean) = "t1"
        override fun tabs() = listOf(WebTab("t1", "https://shop.example/", "Shop"))
        override fun go(tabId: String, url: String) = Unit
        override fun history(tabId: String, step: Int) = Unit
        override fun isLoading(tabId: String) = false
        override fun url(tabId: String) = "https://shop.example/"
        override fun title(tabId: String) = "Shop"
        override fun close(tabId: String) = Unit
        override fun screenshot(tabId: String, path: String, area: IntArray?) = Unit
        override fun show(url: String) = Unit
        override fun script(tabId: String, script: String, timeoutMs: Long): String? {
            scripts += script
            return when {
                script.contains("state:document.readyState") -> """{"state":"complete","href":"https://shop.example/"}"""
                script.contains("KF.find(") -> if (script.contains("Missing")) """{"found":false}""" else """{"found":true}"""
                else -> "null"
            }
        }
    }

    @Test fun webStepsFindSavedElements() {
        val b = FakeBrowser()
        val el = WebSelectors.fromCapture(capture, "e1", url = "https://shop.example/")!!
        val missing = el.copy(id = "e2", name = "Gone", selectors = listOf(UiSelector("Default", listOf(UiLevel("a", listOf(UiCondition(UiAttribute.Text, value = "Missing")))))))
        val app = UiElement("e3", "Button 'Send'", app = "com.chat", selectors = listOf(UiSelector("By text", listOf(UiLevel("Button")))))
        val phone = object : DevicePort {
            override fun installedApps() = emptyList<AppInfo>()
            override fun isInstalled(packageName: String) = false
            override fun appOnScreen(): String? = null
            override fun openApp(packageName: String, link: String?) = Unit
            override fun closeApp(packageName: String) = true
            override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
            override val savedValues = MemorySavedValues()
            override fun now() = 0L
            override val browser = b
        }
        fun run(vararg steps: RpaStep): RpaRun {
            val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList())), uiElements = listOf(el, missing, app)), device = phone)
            r.start(); var g = 0; while (!r.isDone && g++ < 100) r.executeNext(); return r
        }
        val ok = run(
            RpaStep("a", "Web.UseTab", mapOf("Match" to "Url", "Words" to "shop"), mapOf("Browser" to "Browser")),
            RpaStep("b", "Web.Click", mapOf("By" to "Element", "Element" to "e1", "ElementName" to el.name, "WaitLoad" to "False")),
        )
        assertEquals("run failed: ${ok.lastError?.message}", RunState.Finished, ok.state)
        val click = b.scripts.last { it.contains("KF.click") }
        assertTrue(click.contains("by:\"el\""))
        assertTrue(click.contains("KF.sel = (function()"))
        val gone = run(RpaStep("a", "Web.UseTab", mapOf("Match" to "Url", "Words" to "shop"), mapOf("Browser" to "Browser")), RpaStep("b", "Web.Click", mapOf("By" to "Element", "Element" to "e2", "ElementName" to "Gone", "Wait" to "0")))
        assertEquals("WebElementNotFoundError", gone.lastError?.code)
        assertTrue(gone.lastError!!.message!!.contains("Gone"))
        val wrong = run(RpaStep("a", "Web.UseTab", mapOf("Match" to "Url", "Words" to "shop"), mapOf("Browser" to "Browser")), RpaStep("b", "Web.Click", mapOf("By" to "Element", "Element" to "e3")))
        assertTrue(wrong.lastError!!.message!!.contains("phone app"))
        assertEquals("Click Link 'Sign in'", StepSummary.plain(RpaStep("x", "Web.Click", mapOf("By" to "Element", "Element" to "e1", "ElementName" to "Link 'Sign in'"))))
    }

    // endregion

    // region Recordings become steps

    private fun appEl(name: String, role: String, text: String, app: String = "com.chat") =
        UiElement("tmp", name, app = app, appName = "Chat", selectors = listOf(UiSelector("By text", listOf(UiLevel(role, listOf(UiCondition(UiAttribute.Text, value = text)))))))

    private var ids = 0
    private fun convert(events: List<RecordedEvent>, existing: List<UiElement> = emptyList()) =
        RecordingConverter.convert(events, existing, launchers = setOf("com.launcher"), newId = { "${++ids}" })

    @Test fun theElementMenuWaitsForWordsOrAUsableElementAndCollectsRows() {
        val pay = appEl("Button 'Pay'", "Button", "Pay")
        val list = appEl("List", "List", "", app = "com.chat").copy(selectors = listOf(UiSelector("By id", listOf(UiLevel("List", listOf(UiCondition(UiAttribute.Id, value = "chats")))))))
        val r = convert(listOf(
            RecordedEvent(Kind.WaitText, pay, value = "Paid 100%", app = "com.chat"),
            RecordedEvent(Kind.WaitEnabled, pay, app = "com.chat"),
            RecordedEvent(Kind.ExtractList, list, app = "com.chat"),
        ))
        val (text, usable, rows) = r.steps.filter { it.action != "System.OpenApp" }
        assertEquals("UI.WaitForScreen", text.action)
        assertEquals(mapOf("HasText" to "Paid 100%%"), mapOf(text.params["Condition"] to text.params["Text"]))
        assertEquals("Enabled", usable.params["State"])
        assertEquals("HasElement", usable.params["Condition"])
        assertEquals("UI.Extract", rows.action)
        assertEquals("List", rows.params["Area"])
        assertTrue(rows.params["List"].orEmpty().isNotBlank() && "Element" !in rows.params)
        assertEquals("ListRows", rows.outputs["Data"])
    }

    @Test fun aRemovedStepFreesItsElementAndAReadReusesATappedElement() {
        val place = UiSelector("By position", listOf(UiLevel("View", listOf(UiCondition(UiAttribute.Id, value = "rso"))), UiLevel("Text", emptyList())))
        val words = UiSelector("Words in place", listOf(UiLevel("View", listOf(UiCondition(UiAttribute.Id, value = "rso"))), UiLevel("Text", listOf(UiCondition(UiAttribute.Text, value = "410.65")))))
        val price = UiElement("tmp", "Text '410.65'", app = "com.chat", appName = "Chat", selectors = listOf(place, words))
        val s = com.kaivoflow.core.rpa.record.RecorderSession(newId = { "${++ids}" })
        s.add(RecordedEvent(Kind.WaitEnabled, price, app = "com.chat"))
        s.remove(s.size - 1)
        s.add(RecordedEvent(Kind.GetText, price, app = "com.chat"))
        val r = s.result()
        assertEquals(listOf("Text '410.65'"), r.elements.map { it.name })
        s.add(RecordedEvent(Kind.Tap, price, app = "com.chat"))
        assertEquals(1, s.result().elements.size)
    }

    @Test fun appRecordingsBecomeTidySteps() {
        val search = appEl("Text field 'Search'", "TextField", "Search")
        val send = appEl("Button 'Send'", "Button", "Send")
        val chatRow = appEl("Text 'Ravi'", "Text", "Ravi")
        val notify = appEl("Switch 'Notify'", "Switch", "Notify")
        val events = listOf(
            RecordedEvent(Kind.Tap, appEl("Chat", "Text", "Chat", app = "com.launcher"), app = "com.launcher"),
            RecordedEvent(Kind.OpenApp, app = "com.chat", appName = "Chat"),
            RecordedEvent(Kind.Tap, search, app = "com.chat"),
            RecordedEvent(Kind.Type, search, value = "R", app = "com.chat"),
            RecordedEvent(Kind.Type, search, value = "Ra", app = "com.chat"),
            RecordedEvent(Kind.Type, search, value = "Ravi 100%", app = "com.chat"),
            RecordedEvent(Kind.Tap, search, app = "com.chat"),
            RecordedEvent(Kind.Tap, chatRow, app = "com.chat"),
            RecordedEvent(Kind.LongPress, chatRow, app = "com.chat"),
            RecordedEvent(Kind.Check, notify, checked = false, app = "com.chat"),
            RecordedEvent(Kind.Scroll, value = "Down", app = "com.chat"),
            RecordedEvent(Kind.Scroll, value = "Down", app = "com.chat"),
            RecordedEvent(Kind.Type, appEl("Text field 'PIN'", "TextField", "PIN"), value = "", sensitive = true, app = "com.chat"),
            RecordedEvent(Kind.Tap, send.copy(name = "Button 'Send'"), app = "com.chat"),
            RecordedEvent(Kind.GetText, chatRow, app = "com.chat"),
            RecordedEvent(Kind.PhoneButton, value = "Back"),
            RecordedEvent(Kind.Comment, value = "Done"),
        )
        val existingSend = send.copy(id = "elSend")
        val r = convert(events, existing = listOf(existingSend))
        assertEquals(listOf(
            "System.OpenApp", "UI.FillField", "UI.Tap", "UI.Tap", "UI.SetCheckbox", "UI.Scroll", "UI.FillField", "UI.PressButton", "UI.GetElementDetails", "UI.PhoneButton", "Control.Comment",
        ), r.steps.map { it.action })
        assertEquals("Ravi 100%%", r.steps[1].params["Text"])
        assertEquals("Continue", r.steps[0].params["After"])
        assertEquals("LongPress", r.steps[3].params["How"])
        assertEquals("Unchecked", r.steps[4].params["State"])
        assertEquals("", r.steps[6].params["Text"])
        assertEquals("elSend", r.steps[7].params["Element"])
        assertEquals(1, r.notes.size)
        // New elements only, each once, with unique names
        assertEquals(listOf("Text field 'Search'", "Text 'Ravi'", "Switch 'Notify'", "Text field 'PIN'"), r.elements.map { it.name })
        assertTrue(r.elements.all { it.id.startsWith("el") })
        // Every step is valid and reads well
        val flow = RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, r.steps)), uiElements = r.elements + existingSend)
        // Only the password step asks to be filled in.
        assertEquals(listOf(r.steps[6].id), RpaValidator.check(flow).filter { !it.warning }.map { it.stepId })
        assertEquals("Type 'Ravi 100%' into Text field 'Search'", StepSummary.plain(r.steps[1]))
    }

    @Test fun recordingAnotherAppAddsOpenApp() {
        val r = convert(listOf(RecordedEvent(Kind.Tap, appEl("Button 'OK'", "Button", "OK", app = "com.bank"), app = "com.bank", appName = "Bank")))
        assertEquals(listOf("System.OpenApp", "UI.PressButton"), r.steps.map { it.action })
        assertEquals("com.bank", r.steps[0].params["App"])
    }

    @Test fun webRecordingsBecomeBrowserSteps() {
        val email = """{"rpa":1,"kind":"WebType","url":"https://shop.example/login","value":"me@x.com","el":{"tag":"input","type":"email","text":"","label":"Email","sels":[{"n":"Default","w":1,"l":[{"t":"input","c":[{"a":"Name","o":"Equals","v":"email"}],"k":0,"q":-1}]}]}}"""
        val pass = """{"rpa":1,"kind":"WebType","url":"https://shop.example/login","value":"","sensitive":true,"el":{"tag":"input","type":"password","text":"","label":"Password","sels":[{"n":"Default","w":1,"l":[{"t":"input","c":[{"a":"Type","o":"Equals","v":"password"}],"k":0,"q":-1}]}]}}"""
        val enter = pass.replace("\"WebType\"", "\"WebKey\"").replace("\"value\":\"\"", "\"value\":\"Enter\"")
        val city = """{"rpa":1,"kind":"WebSelect","url":"https://shop.example/a","value":"Pune","el":{"tag":"select","sels":[{"n":"Default","w":1,"l":[{"t":"select","c":[{"a":"Id","o":"Equals","v":"city"}],"k":0,"q":-1}]}]}}"""
        val terms = """{"rpa":1,"kind":"WebCheck","url":"https://shop.example/a","checked":true,"el":{"tag":"input","type":"checkbox","label":"I agree","sels":[{"n":"Default","w":1,"l":[{"t":"input","c":[{"a":"Id","o":"Equals","v":"agree"}],"k":0,"q":-1}]}]}}"""
        val events = listOf(
            RecordedEvent(Kind.WebOpen, url = "https://shop.example/login"),
            RecordedEvent.fromWeb(email)!!, RecordedEvent.fromWeb(email.replace("me@x.com", "me@x.co"))!!.copy(),
            RecordedEvent.fromWeb(pass)!!, RecordedEvent.fromWeb(enter)!!,
            RecordedEvent.fromWeb(city)!!, RecordedEvent.fromWeb(terms)!!,
            RecordedEvent.fromWeb(capture.let { """{"rpa":1,"kind":"WebClick","url":"https://shop.example/a","el":$it}""" })!!,
        )
        val r = convert(events)
        assertEquals(listOf("Web.Open", "Web.Fill", "Web.Fill", "Web.SetDropDown", "Web.SetCheckbox", "Web.Click"), r.steps.map { it.action })
        assertEquals("Browser", r.steps[0].outputs["Browser"])
        assertEquals("me@x.co", r.steps[1].params["Text"])
        assertEquals("False", r.steps[1].params["PressEnter"])
        assertEquals("True", r.steps[2].params["PressEnter"])
        assertEquals("", r.steps[2].params["Text"])
        assertTrue(r.steps.drop(1).all { it.params["By"] == "Element" && it.params["Browser"] == "%Browser%" })
        assertEquals("Pune", r.steps[3].params["Option"])
        assertEquals("Checked", r.steps[4].params["State"])
        assertEquals(listOf("Text field 'Email'", "Text field 'Password'", "Drop-down", "Checkbox 'I agree'", "Link 'Sign in'"), r.elements.map { it.name })
        assertTrue(r.elements.all { it.isWeb })
        val flow = RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, r.steps)), uiElements = r.elements)
        assertEquals(listOf(r.steps[2].id), RpaValidator.check(flow).filter { !it.warning }.map { it.stepId })
        assertEquals("Type 'me@x.co' into Text field 'Email'", StepSummary.plain(r.steps[1]))
        assertNotNull(RecordedEvent.fromWeb("""{"kind":"WebOpen","url":"https://a.b"}"""))
        assertEquals(null, RecordedEvent.fromWeb("""{"kind":"WebClick","url":"https://a.b"}"""))
        assertEquals(null, RecordedEvent.fromWeb("not json"))
    }


    @Test fun liveSessionFoldsAndCanBeCorrected() {
        val search = appEl("Text field 'Search'", "TextField", "Search", app = "com.web")
        val go = appEl("Button 'Go'", "Button", "Go", app = "com.web")
        val price = appEl("Text '410.65'", "Text", "410.65", app = "com.web")
        val s = com.kaivoflow.core.rpa.record.RecorderSession(launchers = setOf("com.launcher"), newId = { "${++ids}" }, takenVariables = setOf("ElementText"))
        assertEquals(com.kaivoflow.core.rpa.record.RecorderSession.Change.Ignored, s.add(RecordedEvent(Kind.Tap, appEl("Web", "Text", "Web", app = "com.launcher"), app = "com.launcher")))
        // The first tap in an app starts with "Open app".
        assertEquals(com.kaivoflow.core.rpa.record.RecorderSession.Change.Added, s.add(RecordedEvent(Kind.Type, search, value = "tesla stock price", pressEnter = true, app = "com.web", appName = "Web", snapshot = "/p/1.jpg", at = 1000)))
        assertEquals(listOf("System.OpenApp", "UI.FillField", "Touch.PressKey"), s.items.map { it.step.action })
        assertEquals("/p/1.jpg", s.items[1].snapshot)
        assertEquals("/p/1.jpg", s.items[1].element!!.image)
        // A tap repeated by accident is one step; the same tap later is a new one.
        assertEquals(com.kaivoflow.core.rpa.record.RecorderSession.Change.Added, s.add(RecordedEvent(Kind.Tap, go, app = "com.web", at = 2000)))
        assertEquals(com.kaivoflow.core.rpa.record.RecorderSession.Change.Ignored, s.add(RecordedEvent(Kind.Tap, go, app = "com.web", at = 2300)))
        assertEquals(com.kaivoflow.core.rpa.record.RecorderSession.Change.Added, s.add(RecordedEvent(Kind.Tap, go, app = "com.web", at = 5000)))
        assertEquals(com.kaivoflow.core.rpa.record.RecorderSession.Change.Added, s.add(RecordedEvent(Kind.GetText, price, value = "Text", app = "com.web", at = 6000)))
        assertEquals(com.kaivoflow.core.rpa.record.RecorderSession.Change.Added, s.add(RecordedEvent(Kind.GetText, price, value = "Exists", app = "com.web", at = 7000)))
        // Reads get fresh variables, past the ones the flow has.
        assertEquals("ElementText2", s.items[5].step.outputs["AttributeValue"])
        assertEquals("ElementExists", s.items[6].step.outputs["AttributeValue"])
        assertEquals("Read the text of Text '410.65' and save it as ElementText2", StepSummary.plain(s.items[5].step).replace(Regex("\\s+"), " ").trim())
        // Corrections while recording: delete, undo, change, pick the element again.
        s.remove(4)
        assertTrue(s.undo())
        s.change(1, mapOf("Text" to "%Company% stock"))
        assertEquals("%Company% stock", s.items[1].step.params["Text"])
        val other = appEl("Button 'Search'", "Button", "Search", app = "com.web")
        s.repick(3, other, "/p/2.jpg")
        assertEquals("Button 'Search'", s.items[3].step.params["ElementName"])
        assertEquals("/p/2.jpg", s.items[3].snapshot)
        // Done: inside a region, with only the elements still used.
        val r = s.result(region = "Recorded steps")
        assertEquals(listOf("Control.Region", "System.OpenApp", "UI.FillField", "Touch.PressKey", "UI.PressButton", "UI.GetElementDetails", "Control.EndRegion"), r.steps.map { it.action })
        assertEquals("Recorded steps", r.steps[0].params["Name"])
        assertEquals(setOf("Text field 'Search'", "Button 'Search'", "Text '410.65'"), r.elements.map { it.name }.toSet())
        val flow = RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, r.steps)), uiElements = r.elements)
        assertEquals(listOf("Parameter 'Text': Variable 'Company' doesn't exist."), RpaValidator.check(flow).filter { !it.warning }.map { it.message })
    }

    @Test fun webMenuReadsAndLiveTypingFold() {
        val field = """{"tag":"input","type":"search","label":"Search","sels":[{"n":"Default","w":1,"l":[{"t":"input","c":[{"a":"Name","o":"Equals","v":"q"}],"k":0,"q":-1}]}]}"""
        val price = """{"tag":"span","text":"410.65","sels":[{"n":"Default","w":1,"l":[{"t":"div","c":[{"a":"Id","o":"Equals","v":"quote"}],"k":0,"q":-1},{"t":"span","c":[{"a":"Text","o":"Equals","v":"410.65"}],"k":1,"q":-1}]},{"n":"Text","w":1,"l":[{"t":"span","c":[{"a":"Text","o":"Equals","v":"410.65"}],"k":0,"q":-1}]}]}"""
        val s = com.kaivoflow.core.rpa.record.RecorderSession(newId = { "${++ids}" })
        s.add(RecordedEvent(Kind.WebOpen, url = "https://www.google.com/"))
        listOf("t", "tesla", "tesla stock price").forEach { v -> s.add(RecordedEvent.fromWeb("""{"kind":"WebType","url":"https://www.google.com/","value":"$v","el":$field}""")!!) }
        s.add(RecordedEvent.fromWeb("""{"kind":"WebKey","url":"https://www.google.com/","value":"Enter","el":$field}""")!!)
        s.add(RecordedEvent.fromWeb("""{"kind":"GetText","url":"https://www.google.com/search","value":"Text","el":$price}""", snapshot = "/p/3.jpg")!!)
        assertEquals(listOf("Web.Open", "Web.Fill", "Web.GetElementDetails"), s.items.map { it.step.action })
        assertEquals("tesla stock price", s.items[1].step.params["Text"])
        assertEquals("True", s.items[1].step.params["PressEnter"])
        assertEquals("ElementText", s.items[2].step.outputs["Value"])
        assertEquals("Text '410.65'", s.items[2].element!!.name)
        assertEquals("/p/3.jpg", s.items[2].snapshot)
        // A read value changes: the element is found by its place, not by today's price.
        // Like the desktop product: its words under its parents first; its place next, so a changed price is still
        // found; its words anywhere last.
        assertEquals(listOf("""div[Id="quote"] > span[Text="410.65"]""", """div[Id="quote"] > span""", """span[Text="410.65"]"""),
            s.items[2].element!!.selectors.map { SelectorText.format(it) })
    }

    @Test fun typingClearedAndTypedAgainIsOneFill() {
        val url = appEl("Text field 'url bar'", "TextField", "url", app = "com.web")
        val clear = appEl("Button 'Clear input'", "Button", "Clear input", app = "com.web")
        val s = com.kaivoflow.core.rpa.record.RecorderSession(newId = { "${++ids}" })
        s.add(RecordedEvent(Kind.Type, url, value = "silver pricesilver price", app = "com.web"))
        s.add(RecordedEvent(Kind.Tap, clear, app = "com.web"))
        s.add(RecordedEvent(Kind.Type, url, value = "silver price", app = "com.web"))
        assertEquals(listOf("System.OpenApp", "UI.FillField"), s.items.map { it.step.action })
        assertEquals("silver price", s.items[1].step.params["Text"])
        assertEquals("True", s.items[1].step.params["TapFirst"])
        // Clearing first, then typing: just the typing.
        val s2 = com.kaivoflow.core.rpa.record.RecorderSession(newId = { "${++ids}" })
        s2.add(RecordedEvent(Kind.Tap, clear, app = "com.web"))
        s2.add(RecordedEvent(Kind.Type, url, value = "copper price", app = "com.web"))
        assertEquals(listOf("System.OpenApp", "UI.FillField"), s2.items.map { it.step.action })
    }

    @Test fun aFieldTapFoldsIntoTypingOnlyWhenItIsTheSameField() {
        val box = appEl("Text field 'Search'", "TextField", "Search", app = "com.web")
        val overlay = appEl("Text field 'Ask'", "TextField", "Ask", app = "com.web")
        val clear = appEl("Button 'Clear input'", "Button", "Clear input", app = "com.web")
        // Tapped and typed into: one Fill (it taps the field first itself).
        val s = com.kaivoflow.core.rpa.record.RecorderSession(newId = { "${++ids}" })
        s.add(RecordedEvent(Kind.Tap, box, app = "com.web"))
        s.add(RecordedEvent(Kind.Type, box, value = "gold", app = "com.web"))
        assertEquals(listOf("System.OpenApp", "UI.FillField"), s.items.map { it.step.action })
        // The tap opened another field (a search page's box opens the search screen): the tap stays, the clear goes.
        val s2 = com.kaivoflow.core.rpa.record.RecorderSession(newId = { "${++ids}" })
        s2.add(RecordedEvent(Kind.Tap, box, app = "com.web"))
        s2.add(RecordedEvent(Kind.Tap, clear, app = "com.web"))
        s2.add(RecordedEvent(Kind.Type, overlay, value = "silver price", app = "com.web"))
        s2.add(RecordedEvent(Kind.Key, value = "Enter", app = "com.web"))
        assertEquals(listOf("System.OpenApp", "UI.Tap", "UI.FillField", "Touch.PressKey"), s2.items.map { it.step.action })
        assertEquals("Text field 'Search'", s2.items[1].element!!.name)
        assertEquals("silver price", s2.items[2].step.params["Text"])
    }

    // endregion
}
