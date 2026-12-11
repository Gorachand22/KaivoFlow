package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.Summary
import com.kaivoflow.core.rpa.data.JsonCodec
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.web.BrowserPort
import com.kaivoflow.core.rpa.web.WebScripts
import com.kaivoflow.core.rpa.web.WebSelectors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Phase 11: the **Browser automation** group, run in KaivoFlow's own browser: open pages, click, fill in forms, tick
 * boxes, choose from lists, wait for and check content, read pages and elements, extract tables and lists (over
 * several pages), run JavaScript, take screenshots and download files. Sign-ins and cookies are the browser's own,
 * so a site you're signed in to in the browser is signed in for the flow too.
 *
 * Elements are found by their words (what you see: "Sign in", a field's placeholder or label), by a CSS selector,
 * or by an XPath — see [WebScripts]. A step stores the tab as %Browser% (from Open web page).
 */
object BrowserActions {
    const val GROUP = "Browser automation"
    const val READ = "Read web pages"
    const val FORMS = "Fill in web forms"

    val NO_BROWSER = ErrorSpec("BrowserUnavailableError", "Browser not available", "The built-in browser couldn't be used here.")
    val TAB_GONE = ErrorSpec("BrowserTabError", "The tab is closed", "The browser tab was closed, or it isn't a browser tab.")
    val NOT_FOUND = ErrorSpec("WebElementNotFoundError", "Element not found", "Nothing on the page matched (or it didn't appear in time).")
    val LOAD_TIMEOUT = ErrorSpec("TimeoutError", "The page didn't load in time", "The page or the content didn't arrive in time.")
    val SCRIPT_FAILED = ErrorSpec("WebScriptError", "The page refused", "The page's script failed or the page changed while acting.")

    private const val BROWSER_KIND = "Browser"
    private val json = Json { ignoreUnknownKeys = true }

    // region Shared

    private fun tabParam() = ParamSpec("Browser", "Browser tab", ParamType.General, "The tab from Open web page", default = "%Browser%")

    private fun targetParams(label: String = "Element", help: String = "What it says (its text, label or placeholder), or a CSS selector / XPath") = listOf(
        ParamSpec("By", "Find it by", ParamType.Choice, "How to recognise it", default = "Text", options = listOf(
            Option("Text", "What it says (text, label, placeholder)"), Option("Element", "A saved web element"), Option("Css", "CSS selector"), Option("Xpath", "XPath"),
        )),
        ParamSpec("Element", label, ParamType.UiElementRef, "A web element from the Elements pane (recorded or picked in the browser)", visibleWhen = mapOf("By" to setOf("Element"))),
        ParamSpec("Target", label, ParamType.Text, help, visibleWhen = mapOf("By" to setOf("Text", "Css", "Xpath"))),
        ParamSpec("Index", "Which one (1 = first)", ParamType.Number, "When several match, take this one", default = "1", advanced = true),
        ParamSpec("Wait", "Wait for it up to (seconds)", ParamType.Number, "If it isn't on the page yet, keep looking this long", default = "10", advanced = true),
    )

    private fun loadParams(defaultWait: Boolean) = listOf(
        ParamSpec("WaitLoad", "Wait for the page to load", ParamType.Bool, "Wait until the next page has loaded before going on", default = defaultWait.toString().replaceFirstChar { it.uppercase() }, advanced = true),
        ParamSpec("LoadTimeout", "Page load timeout (seconds)", ParamType.Number, "Fail if the page takes longer", default = "30", advanced = true, visibleWhen = mapOf("WaitLoad" to setOf("True"))),
        ParamSpec("Popups", "If the page asks something (OK / Cancel)", ParamType.Choice, "What to answer the page's pop-up questions", default = "accept", options = listOf(
            Option("accept", "Answer OK"), Option("dismiss", "Answer Cancel"),
        ), advanced = true),
    )

    private fun target(ctx: ActionContext, prefix: String = ""): WebScripts.Target {
        if (ctx.raw("${prefix}By") == "Element") {
            val id = ctx.raw("${prefix}Element")
            if (id.isBlank()) throw RpaError.invalidInput("${ctx.spec.param("${prefix}Element")?.label ?: "Element"}: choose a web element.")
            val el = ctx.services?.uiElement(id) ?: throw RpaError(NOT_FOUND.code, "The web element '${ctx.raw("${prefix}ElementName").ifBlank { id }}' was removed from this flow.")
            if (!el.isWeb) throw RpaError.invalidInput("'${el.name}' is an element of a phone app; choose a web element.")
            return WebScripts.Target("el", WebSelectors.toJson(el) { ctx.eval(it).asText() }, 1, el.name)
        }
        val by = when (ctx.raw("${prefix}By")) { "Css" -> "css"; "Xpath" -> "xpath"; else -> "text" }
        val value = ctx.text("${prefix}Target")
        if (value.isBlank()) throw RpaError.invalidInput("${ctx.spec.param("${prefix}Target")?.label ?: "Element"}: say which element (its words, or a selector).")
        val index = if (ctx.spec.param("${prefix}Index") != null) ctx.int("${prefix}Index").coerceAtLeast(1) else 1
        return WebScripts.Target(by, value, index)
    }

    private fun targetWords(s: Summary, prefix: String = ""): String = when (s["${prefix}By"]) {
        "Element" -> if (s["${prefix}ElementName"].isNotBlank()) s.e("${prefix}ElementName") else if (s["${prefix}Element"].isBlank()) "(no element chosen)" else "the element"
        "Css", "Xpath" -> "the element ${s.p("${prefix}Target")}"
        else -> s.p("${prefix}Target")
    }

    private fun port(ctx: ActionContext): BrowserPort = ctx.device().browser
        ?: throw RpaError(NO_BROWSER.code, "The built-in browser isn't available here; run the flow on the phone.")

    /** The step's tab: a Browser value (from Open web page) or a tab id. */
    private fun tab(ctx: ActionContext): String {
        val v = try { ctx.value("Browser") } catch (e: RpaError) {
            if (e.code == "VariableNotFoundError") throw RpaError(TAB_GONE.code, "Browser tab: add Open web page before this step (it makes %Browser%).") else throw e
        }
        val id = (v as? RpaValue.Obj)?.takeIf { it.kind == BROWSER_KIND }?.fields?.get("TabId")?.asText() ?: v.asText().trim()
        if (id.isBlank()) throw RpaError(TAB_GONE.code, "Browser tab: add Open web page first (it makes %Browser%).")
        if (port(ctx).tabs().none { it.id == id }) throw RpaError(TAB_GONE.code, "That browser tab is closed. Open the page again.")
        return id
    }

    private fun tabValue(p: BrowserPort, id: String) = RpaValue.Obj(linkedMapOf(
        "TabId" to RpaValue.Text(id), "Url" to RpaValue.Text(p.url(id)), "Title" to RpaValue.Text(p.title(id)),
    ), BROWSER_KIND)

    /** Sleeps [ms], ending early (with RunStoppedError) when the run is stopped. */
    private fun pause(ctx: ActionContext, ms: Long) {
        val c = ctx.services?.cancellation
        var left = ms
        while (left > 0) {
            if (c?.isCancelled == true) throw RpaError("RunStoppedError", "The run was stopped.")
            Thread.sleep(minOf(left, 100)); left -= 100
        }
    }

    /** Runs [body] (with the helpers) in the tab; the parsed JSON result. */
    private fun run(ctx: ActionContext, tabId: String, body: String, timeoutMs: Long = 15_000): JsonElement {
        val popups = if (ctx.spec.param("Popups") != null) ctx.raw("Popups").ifBlank { "accept" } else "accept"
        val raw = port(ctx).script(tabId, WebScripts.wrap(body, popups), timeoutMs)
            ?: throw RpaError(SCRIPT_FAILED.code, "The page didn't answer (it may still be loading, or the tab was closed).")
        return runCatching { json.parseToJsonElement(raw) }.getOrDefault(JsonNull)
    }

    /**
     * Finds the step's element (waiting up to its "Wait" seconds) and runs [act] on it as `el`; [act] returns an
     * object. Fails with WebElementNotFoundError naming what it looked for.
     */
    private fun onElement(ctx: ActionContext, tabId: String, act: String, prefix: String = ""): JsonObject {
        val t = target(ctx, prefix)
        val wait = if (ctx.spec.param("Wait") != null) (ctx.number("Wait").coerceAtLeast(0.0) * 1000).toLong() else 0L
        val started = System.currentTimeMillis()
        while (true) {
            val r = run(ctx, tabId, "var el=KF.find(${t.toJs()}); if(!el) return {found:false}; var out=(function(){ $act })(); out=out||{}; out.found=true; return out;")
            val o = r as? JsonObject
            if (o?.get("error") != null) throw RpaError(SCRIPT_FAILED.code, "The page refused: ${o["error"]!!.jsonPrimitive.content}")
            if (o?.get("found")?.jsonPrimitive?.booleanOrNull == true) return o
            if (System.currentTimeMillis() - started >= wait) {
                val what = when (t.by) { "text" -> "anything saying '${t.value}'"; "el" -> t.label; else -> "an element matching ${t.value}" }
                throw RpaError(NOT_FOUND.code, "The page has no $what" + (if (wait > 0) " (waited ${wait / 1000} s)." else ".") + " It shows: ${port(ctx).title(tabId).ifBlank { port(ctx).url(tabId) }}")
            }
            pause(ctx, 500)
        }
    }

    /**
     * Waits for the page to finish loading after a click or navigation, when the step asks to. First it waits for
     * the page to start changing (a new address, or loading begins) — otherwise the old page, still "complete",
     * would count as loaded — then until the new one is complete. [navigates] says a new page is sure to come
     * (Go to, Open); after a click that changes nothing, it goes on after a short look.
     */
    private fun waitLoaded(ctx: ActionContext, tabId: String, before: String?, navigates: Boolean, force: Boolean = false) {
        if (!force && (ctx.spec.param("WaitLoad") == null || !ctx.bool("WaitLoad"))) return
        val limit = (if (ctx.spec.param("LoadTimeout") != null) ctx.number("LoadTimeout").coerceIn(1.0, 600.0) else 30.0) * 1000
        val p = port(ctx)
        val started = System.currentTimeMillis()
        val lookFor = if (navigates) minOf(limit, 8_000.0) else 1_200.0
        while (System.currentTimeMillis() - started < lookFor) {
            if (p.isLoading(tabId) || (before != null && p.url(tabId) != before)) break
            pause(ctx, 150)
        }
        while (true) {
            // Loaded = not loading, the document complete, and it is the new document: just after a navigation
            // starts, the tab already reports the new address while the old page still answers scripts.
            val ready = !p.isLoading(tabId) && runCatching {
                val o = run(ctx, tabId, "return {state:document.readyState, href:location.href};", 3000).jsonObject
                str(o, "state") == "complete" && sameAddress(str(o, "href"), p.url(tabId))
            }.getOrDefault(false)
            if (ready) return
            if (System.currentTimeMillis() - started > limit) throw RpaError(LOAD_TIMEOUT.code, "${p.url(tabId)} didn't finish loading within ${(limit / 1000).toInt()} seconds.")
            pause(ctx, 250)
        }
    }

    private fun sameAddress(a: String, b: String) = a.substringBefore('#').trimEnd('/') == b.substringBefore('#').trimEnd('/')

    private fun bool(o: JsonObject, key: String) = o[key]?.jsonPrimitive?.booleanOrNull == true
    private fun str(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty()

    // endregion

    // region Tabs and navigation

    val open = action(ActionSpec(
        id = "Web.Open", name = "Open web page", group = GROUP, icon = "globe",
        description = "Opens a web page in a new tab of KaivoFlow's browser (in the background, signed in like the browser) and keeps it as %Browser% for the next steps.",
        params = listOf(
            ParamSpec("Url", "Address", ParamType.Text, "Like https://example.com"),
            ParamSpec("Desktop", "Ask for the desktop site", ParamType.Bool, "Some sites show more on their desktop version", default = "False", advanced = true),
        ) + loadParams(true).filter { it.key != "Popups" },
        outputs = listOf(OutputSpec("Browser", "Browser", "Browser tab", "The tab, for the next browser steps")),
        errors = listOf(NO_BROWSER, LOAD_TIMEOUT),
        summary = { s -> "Open ${s.p("Url")}" + s.store("Browser", " in the browser as ") },
    )) {
        val p = port(this)
        val url = normalise(text("Url"))
        val id = p.open(url, bool("Desktop"))
        // A new tab starts loading at once; a short look is enough to see it begin.
        waitLoaded(this, id, before = p.url(id).takeIf { it != url }, navigates = false)
        output("Browser", tabValue(p, id))
    }

    /** "example.com" → "https://example.com". */
    private fun normalise(url: String): String {
        val u = url.trim()
        if (u.isEmpty()) throw RpaError.invalidInput("Address: type a web address.")
        return if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(u)) u else "https://$u"
    }

    val useTab = action(ActionSpec(
        id = "Web.UseTab", name = "Use open tab", group = GROUP, icon = "tabs",
        description = "Picks a tab this flow opened earlier (by words in its address or title) to go on working in it.",
        params = listOf(
            ParamSpec("Match", "Find the tab by", ParamType.Choice, "Address or title", default = "Url", options = listOf(Option("Url", "Its address contains"), Option("Title", "Its title contains"))),
            ParamSpec("Words", "Words", ParamType.Text, "Like shop.example or Cart"),
        ),
        outputs = listOf(OutputSpec("Browser", "Browser", "Browser tab", "The tab")),
        errors = listOf(NO_BROWSER, TAB_GONE),
        summary = { s -> "Use the open tab whose ${if (s["Match"] == "Title") "title" else "address"} contains ${s.p("Words")}" + s.store("Browser", " as ") },
    )) {
        val p = port(this)
        val words = text("Words").trim()
        val hit = p.tabs().lastOrNull { (if (raw("Match") == "Title") it.title else it.url).contains(words, ignoreCase = true) }
            ?: throw RpaError(TAB_GONE.code, "No open tab has '$words' in its ${if (raw("Match") == "Title") "title" else "address"}.")
        output("Browser", tabValue(p, hit.id))
    }

    val goTo = action(ActionSpec(
        id = "Web.GoTo", name = "Go to web page", group = GROUP, icon = "external",
        description = "Goes to another address in the tab, or back, forward, or reloads the page.",
        params = listOf(
            tabParam(),
            ParamSpec("Navigate", "Go", ParamType.Choice, "Where", default = "Url", options = listOf(Option("Url", "To an address"), Option("Back", "Back"), Option("Forward", "Forward"), Option("Reload", "Reload the page"))),
            ParamSpec("Url", "Address", ParamType.Text, "Like https://example.com/page", visibleWhen = mapOf("Navigate" to setOf("Url"))),
        ) + loadParams(true).filter { it.key != "Popups" },
        errors = listOf(TAB_GONE, LOAD_TIMEOUT),
        summary = { s -> when (s["Navigate"]) { "Back" -> "Go back"; "Forward" -> "Go forward"; "Reload" -> "Reload the page"; else -> "Go to ${s.p("Url")}" } },
    )) {
        val id = tab(this); val p = port(this)
        val before = p.url(id)
        when (raw("Navigate")) { "Back" -> p.history(id, -1); "Forward" -> p.history(id, 1); "Reload" -> p.history(id, 0); else -> p.go(id, normalise(text("Url"))) }
        waitLoaded(this, id, before = if (raw("Navigate") == "Reload") null else before, navigates = true)
    }

    val close = action(ActionSpec(
        id = "Web.Close", name = "Close tab", group = GROUP, icon = "close",
        description = "Closes the browser tab the flow was working in.",
        params = listOf(tabParam()),
        errors = listOf(TAB_GONE),
        summary = { s -> "Close the browser tab ${s.p("Browser")}" },
    )) { port(this).close(tab(this)) }

    val show = action(ActionSpec(
        id = "Web.Show", name = "Show web page", group = GROUP, icon = "visibility",
        description = "Opens the tab's page in the browser screen so you can see it (and carry on by hand).",
        params = listOf(tabParam()),
        errors = listOf(TAB_GONE),
        summary = { s -> "Show ${s.p("Browser")} in the browser" },
    )) { val id = tab(this); port(this).show(port(this).url(id)) }

    // endregion

    // region Acting on the page

    val click = action(ActionSpec(
        id = "Web.Click", name = "Click on web page", group = GROUP, icon = "touch",
        description = "Clicks a link or button on the page, found by what it says or by a selector.",
        params = listOf(tabParam()) + targetParams("Link or button") + listOf(
            ParamSpec("How", "How", ParamType.Choice, "The kind of click", default = "Click", options = listOf(Option("Click", "Click"), Option("Double", "Double click"))),
        ) + loadParams(true),
        errors = listOf(NOT_FOUND, TAB_GONE, LOAD_TIMEOUT, SCRIPT_FAILED),
        summary = { s -> (if (s["How"] == "Double") "Double-click " else "Click ") + targetWords(s) },
    )) {
        val id = tab(this)
        val before = port(this).url(id)
        onElement(this, id, "KF.click(el, ${if (raw("How") == "Double") 2 else 1}); return {};")
        waitLoaded(this, id, before, navigates = false)
    }

    val hover = action(ActionSpec(
        id = "Web.Hover", name = "Hover over element", group = GROUP, icon = "touch",
        description = "Tells the page the pointer is over an element, for menus that only open on hover.",
        params = listOf(tabParam()) + targetParams(),
        errors = listOf(NOT_FOUND, TAB_GONE),
        summary = { s -> "Hover over ${targetWords(s)}" },
    )) {
        onElement(this, tab(this), "KF.touch(el); ['pointerover','mouseover','mouseenter','pointerenter','mousemove'].forEach(function(t){ el.dispatchEvent(new MouseEvent(t,{bubbles:true})); }); return {};")
    }

    val fill = action(ActionSpec(
        id = "Web.Fill", name = "Fill text field on web page", group = GROUP, subgroup = FORMS, icon = "text",
        description = "Types text into a field on the page (search boxes, forms, sign-in fields), found by its label or placeholder.",
        params = listOf(tabParam()) + targetParams("Field", "The field's label or placeholder (like Email), or a selector") + listOf(
            ParamSpec("Text", "Text", ParamType.Text, "What to type (with %variables% if you like)"),
            ParamSpec("IfNotEmpty", "If it has text already", ParamType.Choice, "Replace it or add to it", default = "Replace", options = listOf(Option("Replace", "Replace it"), Option("Append", "Add to the end"))),
            ParamSpec("PressEnter", "Press Enter after typing", ParamType.Bool, "Sends a search or a form", default = "False"),
        ) + loadParams(false),
        errors = listOf(NOT_FOUND, TAB_GONE, SCRIPT_FAILED, LOAD_TIMEOUT),
        summary = { s -> (if (s["IfNotEmpty"] == "Append") "Add ${s.p("Text")} to " else "Type ${s.p("Text")} into ") + targetWords(s) + if (s.bool("PressEnter")) " and press Enter" else "" },
    )) {
        val id = tab(this)
        val before = port(this).url(id)
        val text = JsonPrimitive(text("Text")).toString()
        val append = raw("IfNotEmpty") == "Append"
        onElement(this, id, "var f=KF.field(el); var v=${if (append) "(f.value||f.innerText||'')+$text" else text}; KF.setValue(f,v);" +
            (if (bool("PressEnter")) "KF.key(f,'Enter');" else "") + "return {};")
        // Enter usually sends a search or form: wait for what comes next.
        waitLoaded(this, id, before, navigates = false, force = bool("PressEnter"))
    }

    val focus = action(ActionSpec(
        id = "Web.Focus", name = "Focus text field on web page", group = GROUP, subgroup = FORMS, icon = "edit",
        description = "Puts the cursor in a field on the page.",
        params = listOf(tabParam()) + targetParams("Field", "The field's label or placeholder, or a selector"),
        errors = listOf(NOT_FOUND, TAB_GONE),
        summary = { s -> "Put the cursor in ${targetWords(s)}" },
    )) { onElement(this, tab(this), "var f=KF.field(el); KF.touch(f); f.focus(); return {};") }

    val setCheckbox = action(ActionSpec(
        id = "Web.SetCheckbox", name = "Set checkbox on web page", group = GROUP, subgroup = FORMS, icon = "checklist",
        description = "Ticks or unticks a checkbox (or switch) on the page; nothing changes if it's already that way.",
        params = listOf(tabParam()) + targetParams("Checkbox", "Its label, or a selector") + listOf(
            ParamSpec("State", "Make it", ParamType.Choice, "The state you want", default = "Checked", options = listOf(Option("Checked", "Ticked"), Option("Unchecked", "Unticked"), Option("Toggle", "The other way round"))),
        ),
        errors = listOf(NOT_FOUND, TAB_GONE),
        summary = { s -> when (s["State"]) { "Unchecked" -> "Untick "; "Toggle" -> "Flip "; else -> "Tick " } + targetWords(s) },
    )) {
        val want = when (raw("State")) { "Unchecked" -> "false"; "Toggle" -> "!f.checked"; else -> "true" }
        onElement(this, tab(this), "var f=KF.field(el); var w=$want; if(f.checked!==undefined){ if(f.checked!==w) KF.click(f); } else if((f.getAttribute('aria-checked')==='true')!==w) KF.click(f); return {};")
    }

    val selectRadio = action(ActionSpec(
        id = "Web.SelectRadio", name = "Select radio button on web page", group = GROUP, subgroup = FORMS, icon = "radio",
        description = "Chooses one option of a group of radio buttons on the page.",
        params = listOf(tabParam()) + targetParams("Option", "The option's label, or a selector"),
        errors = listOf(NOT_FOUND, TAB_GONE),
        summary = { s -> "Choose ${targetWords(s)}" },
    )) { onElement(this, tab(this), "var f=KF.field(el); if(!f.checked) KF.click(f); return {};") }

    val setDropDown = action(ActionSpec(
        id = "Web.SetDropDown", name = "Choose from drop-down on web page", group = GROUP, subgroup = FORMS, icon = "list",
        description = "Picks an option in a drop-down list on the page, by its words, its position or its value — or clears it.",
        params = listOf(tabParam()) + targetParams("Drop-down", "Its label, or a selector") + listOf(
            ParamSpec("Operation", "Choose", ParamType.Choice, "How to choose", default = "Text", options = listOf(
                Option("Text", "By its words"), Option("Index", "By position (1 = first)"), Option("Value", "By value"), Option("Clear", "Clear the choice"),
            )),
            ParamSpec("Option", "Option", ParamType.Text, "The option's words, number or value; several on separate lines for a list that allows many", visibleWhen = mapOf("Operation" to setOf("Text", "Index", "Value"))),
        ),
        errors = listOf(NOT_FOUND, TAB_GONE, SCRIPT_FAILED),
        summary = { s -> if (s["Operation"] == "Clear") "Clear ${targetWords(s)}" else "Choose ${s.p("Option")} in ${targetWords(s)}" },
    )) {
        val wants = JsonPrimitive(text("Option")).toString()
        val op = JsonPrimitive(raw("Operation").ifBlank { "Text" }).toString()
        onElement(this, tab(this), """
            var f=KF.field(el); if(f.tagName!=='SELECT') return {error:'it is not a drop-down list'};
            var op=$op, wants=$wants.split('\n').map(function(w){return w.trim();}).filter(function(w){return w;});
            var opts=[].slice.call(f.options), missing=[];
            if(op==='Clear'){ opts.forEach(function(o){o.selected=false;}); f.selectedIndex=-1; }
            else { if(!f.multiple) opts.forEach(function(o){o.selected=false;});
              wants.forEach(function(w){ var hit=null;
                if(op==='Index') hit=opts[parseInt(w,10)-1];
                else if(op==='Value') hit=opts.filter(function(o){return o.value===w;})[0];
                else hit=opts.filter(function(o){return o.text.trim().toLowerCase()===w.toLowerCase();})[0]||opts.filter(function(o){return o.text.toLowerCase().indexOf(w.toLowerCase())>=0;})[0];
                if(hit) hit.selected=true; else missing.push(w); }); }
            if(missing.length) return {error:'no option '+missing.join(', ')};
            f.dispatchEvent(new Event('input',{bubbles:true})); f.dispatchEvent(new Event('change',{bubbles:true})); return {};
        """.trimIndent())
    }

    // endregion

    // region Check and wait

    private val CONTENT = listOf(Option("HasElement", "has the element"), Option("NoElement", "doesn't have the element"), Option("HasText", "has the text"), Option("NoText", "doesn't have the text"))

    private fun contentParams(verb: String) = listOf(
        tabParam(),
        ParamSpec("Condition", verb, ParamType.Choice, "What to look for", default = "HasText", options = CONTENT),
        ParamSpec("Text", "Text", ParamType.Text, "Words to look for on the page", visibleWhen = mapOf("Condition" to setOf("HasText", "NoText"))),
    ) + targetParams().filter { it.key != "Wait" }.map { it.copy(visibleWhen = it.visibleWhen + mapOf("Condition" to setOf("HasElement", "NoElement"))) } + listOf(
        ParamSpec("State", "Only when it is", ParamType.Choice, "Also check whether it can be used", default = "Any", options = listOf(Option("Any", "In any state"), Option("Enabled", "Enabled"), Option("Disabled", "Disabled")),
            visibleWhen = mapOf("Condition" to setOf("HasElement", "NoElement"))),
    )

    /** Whether the page now meets an If / Wait step's condition. */
    fun contentCondition(ctx: ActionContext): Boolean {
        val id = tab(ctx)
        return when (val c = ctx.raw("Condition").ifBlank { "HasText" }) {
            "HasText", "NoText" -> {
                val want = ctx.text("Text")
                if (want.isBlank()) throw RpaError.invalidInput("Text: write the words to look for.")
                val has = run(ctx, id, "return (document.body&&document.body.innerText||'').toLowerCase().indexOf(${JsonPrimitive(want.lowercase())})>=0;").jsonPrimitive.booleanOrNull == true
                has == (c == "HasText")
            }
            else -> {
                val state = when (ctx.raw("State")) { "Enabled" -> "!el.disabled"; "Disabled" -> "!!el.disabled"; else -> "true" }
                val has = run(ctx, id, "var el=KF.find(${target(ctx).toJs()}); return !!el && ($state);").jsonPrimitive.booleanOrNull == true
                has == (c == "HasElement")
            }
        }
    }

    private fun contentWords(s: Summary) = when (s["Condition"].ifBlank { "HasText" }) {
        "NoText" -> "doesn't have the text ${s.p("Text")}"
        "HasElement" -> "has ${targetWords(s)}"
        "NoElement" -> "doesn't have ${targetWords(s)}"
        else -> "has the text ${s.p("Text")}"
    }

    val ifPage = action(ActionSpec(
        id = "Control.IfWebPage", name = "If web page contains", group = GROUP, icon = "visibility", block = BlockRole.If,
        description = "Runs the actions inside it only when the page shows (or doesn't show) some text or an element.",
        params = contentParams("If the page"),
        errors = listOf(TAB_GONE),
        summary = { s -> "If the page ${contentWords(s)} then" },
    )) { note(if (contentCondition(this)) "True: the actions inside run." else "False: the actions inside are skipped.") }

    val waitFor = action(ActionSpec(
        id = "Web.WaitFor", name = "Wait for web page content", group = GROUP, icon = "timer",
        description = "Waits until the page shows (or stops showing) some text or an element — like results after a search.",
        params = contentParams("Wait until the page") + listOf(
            ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop waiting and fail if it takes too long", default = "True"),
            ParamSpec("Timeout", "Seconds to wait", ParamType.Number, "How long to wait", default = "30", visibleWhen = mapOf("FailAfter" to setOf("True"))),
        ),
        errors = listOf(LOAD_TIMEOUT, TAB_GONE),
        summary = { s -> "Wait until the page ${contentWords(s)}" + if (s.bool("FailAfter")) " (at most ${s.p("Timeout")} seconds)" else "" },
    )) {
        val timeout = if (bool("FailAfter")) number("Timeout").coerceAtLeast(0.0) else null
        pollUntil(timeout, { RpaError(LOAD_TIMEOUT.code, "The page didn't change as expected in time.") }, everyMs = 500) { contentCondition(this) }
    }

    // endregion

    // region Reading

    val getPageDetails = action(ActionSpec(
        id = "Web.GetPageDetails", name = "Get details of web page", group = GROUP, subgroup = READ, icon = "info",
        description = "Reads the page: its title, address, text, HTML source, description or keywords — or all of them.",
        params = listOf(tabParam(), ParamSpec("Get", "Read", ParamType.Choice, "What to read", default = "Title", options = listOf(
            Option("Title", "Its title"), Option("Url", "Its address"), Option("Text", "Its text"), Option("Html", "Its HTML source"),
            Option("Description", "Its description"), Option("Keywords", "Its keywords"), Option("All", "Everything (an object)"),
        ))),
        outputs = listOf(OutputSpec("Property", "WebPageProperty", "General value", "What was read")),
        errors = listOf(TAB_GONE, SCRIPT_FAILED),
        summary = { s -> "Read the page's ${s.label("Get").removePrefix("Its ").removePrefix("Everything (an object)").ifBlank { "details" }}" + s.store("Property") },
    )) {
        val id = tab(this)
        val o = run(this, id, "function meta(n){ var m=document.querySelector('meta[name=\"'+n+'\"],meta[property=\"og:'+n+'\"]'); return m?m.content:''; }" +
            "return {Title:document.title, Url:location.href, Text:KF.text(document.body||document.documentElement), Html:document.documentElement.outerHTML, Description:meta('description'), Keywords:meta('keywords')};").jsonObject
        output("Property", if (raw("Get") == "All") RpaValue.Obj(linkedMapOf(*o.entries.filter { it.key != "Html" }.map { it.key to JsonCodec.fromElement(it.value) }.toTypedArray()))
        else RpaValue.Text(str(o, raw("Get").ifBlank { "Title" })))
    }

    val getElementDetails = action(ActionSpec(
        id = "Web.GetElementDetails", name = "Get details of element on web page", group = GROUP, subgroup = READ, icon = "info",
        description = "Reads one element: its text, its value, its link, its picture address, whether it's there or disabled, or any attribute.",
        params = listOf(tabParam()) + targetParams() + listOf(
            ParamSpec("Attribute", "Read", ParamType.Choice, "What to read", default = "Text", options = listOf(
                Option("Text", "Its text"), Option("Value", "A field's value"), Option("Href", "Its link address"), Option("Src", "Its picture / media address"),
                Option("Title", "Its title"), Option("Exists", "Whether it's on the page"), Option("Disabled", "Whether it's disabled"),
                Option("Custom", "Another attribute"), Option("All", "Everything (an object)"),
            )),
            ParamSpec("AttributeName", "Attribute name", ParamType.Text, "Like data-price or aria-label", visibleWhen = mapOf("Attribute" to setOf("Custom"))),
        ),
        outputs = listOf(OutputSpec("Value", "AttributeValue", "General value", "What was read")),
        errors = listOf(NOT_FOUND, TAB_GONE),
        summary = { s -> "Read ${s.label("Attribute").removePrefix("Its ").lowercase()} of ${targetWords(s)}" + s.store("Value") },
    )) {
        val id = tab(this)
        if (raw("Attribute") == "Exists") {
            output("Value", RpaValue.Bool(run(this, id, "return !!KF.find(${target(this).toJs()});").jsonPrimitive.booleanOrNull == true)); return@action
        }
        val name = JsonPrimitive(text("AttributeName")).toString()
        val o = onElement(this, id, "return {Text:KF.text(el), Value:(el.value!=null?String(el.value):''), Href:(el.href||(el.closest&&el.closest('a')&&el.closest('a').href)||''), Src:(el.currentSrc||el.src||''), Title:(el.title||''), Disabled:!!el.disabled, Custom:(el.getAttribute($name)||''), Tag:el.tagName.toLowerCase()};")
        output("Value", when (raw("Attribute")) {
            "Disabled" -> RpaValue.Bool(bool(o, "Disabled"))
            "All" -> RpaValue.Obj(linkedMapOf(*listOf("Text", "Value", "Href", "Src", "Title", "Tag").map { it to RpaValue.Text(str(o, it)) }.toTypedArray(), "Disabled" to RpaValue.Bool(bool(o, "Disabled"))))
            else -> RpaValue.Text(str(o, raw("Attribute").ifBlank { "Text" }))
        })
    }

    val extract = action(ActionSpec(
        id = "Web.Extract", name = "Extract data from web page", group = GROUP, subgroup = READ, icon = "table",
        description = "Collects data from the page into a data table: an HTML table, repeating items (like search results or products), all links, or the text — over several pages if you like.",
        params = listOf(
            tabParam(),
            ParamSpec("From", "Collect", ParamType.Choice, "What to collect", default = "Table", options = listOf(
                Option("Table", "A table on the page"), Option("Items", "Repeating items (results, products, posts)"), Option("Links", "All the links"), Option("Text", "All the text"),
            )),
            ParamSpec("TableNumber", "Which table (1 = first)", ParamType.Number, "When the page has several tables", default = "1", visibleWhen = mapOf("From" to setOf("Table"))),
            ParamSpec("ItemCss", "Each item is (CSS selector)", ParamType.Text, "Like .product or li.result", visibleWhen = mapOf("From" to setOf("Items"))),
            ParamSpec("Fields", "Columns", ParamType.Text, "One per line: Column name = CSS inside the item (like Price = .price). Empty: each line of the item's text becomes a column.",
                optional = true, visibleWhen = mapOf("From" to setOf("Items"))),
            ParamSpec("NextPage", "Next page button (its words)", ParamType.Text, "Click this to collect more pages, like Next (empty: only this page)", optional = true, advanced = true, visibleWhen = mapOf("From" to setOf("Table", "Items", "Links"))),
            ParamSpec("MaxPages", "At most this many pages", ParamType.Number, "Stop after this many", default = "5", advanced = true, visibleWhen = mapOf("From" to setOf("Table", "Items", "Links"))),
        ),
        outputs = listOf(OutputSpec("Data", "DataFromWebPage", "Data table", "What was collected")),
        errors = listOf(NOT_FOUND, TAB_GONE, LOAD_TIMEOUT),
        summary = { s -> "Collect " + when (s["From"]) { "Items" -> "the items ${s.p("ItemCss")}"; "Links" -> "all the links"; "Text" -> "all the text"; else -> "table ${s.p("TableNumber")}" } + " from the page" + s.store("Data", " into ") },
    )) {
        val id = tab(this)
        if (raw("From") == "Text") { output("Data", RpaValue.Text(run(this, id, "return KF.text(document.body);").jsonPrimitive.content)); return@action }
        val fields = text("Fields").lines().map { it.trim() }.filter { it.contains('=') }.map { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        val script = when (raw("From")) {
            "Items" -> {
                val css = text("ItemCss").trim().ifEmpty { throw RpaError.invalidInput("Each item is: write the CSS selector of one item.") }
                val f = fields.joinToString(",", "[", "]") { (n, c) -> "[${JsonPrimitive(n)},${JsonPrimitive(c)}]" }
                """var items=[].slice.call(document.querySelectorAll(${JsonPrimitive(css)})), f=$f;
                   if(!f.length){ var rows=items.map(function(i){ return KF.text(i).split('\n').map(function(x){return x.trim();}).filter(function(x){return x;}); });
                     var w=rows.reduce(function(m,r){return Math.max(m,r.length);},0); var cols=[]; for(var k=1;k<=w;k++) cols.push('Column'+k); return {columns:cols, rows:rows}; }
                   return {columns:f.map(function(x){return x[0];}), rows:items.map(function(i){ return f.map(function(x){ var e=i.querySelector(x[1]); if(!e) return '';
                     return e.tagName==='A'&&!KF.text(e)?e.href:(e.tagName==='IMG'?(e.currentSrc||e.src):KF.text(e)); }); })};"""
            }
            "Links" -> "var a=[].slice.call(document.querySelectorAll('a[href]')); return {columns:['Text','Url'], rows:a.map(function(x){return [KF.text(x)||x.title||'', x.href];})};"
            else -> "var t=document.querySelectorAll('table')[${int("TableNumber").coerceAtLeast(1) - 1}]; if(!t) return {missing:true};" +
                "var trs=[].slice.call(t.rows), head=t.tHead&&t.tHead.rows[0]?[].slice.call(t.tHead.rows[0].cells):(trs.length&&[].every.call(trs[0].cells,function(c){return c.tagName==='TH';})?[].slice.call(trs[0].cells):null);" +
                "var body=trs.filter(function(r){return !head||r!==head[0].parentElement;}); var w=Math.max.apply(null,[head?head.length:0].concat(body.map(function(r){return r.cells.length;})));" +
                "var cols=[]; for(var k=0;k<w;k++) cols.push(head&&head[k]?KF.text(head[k])||('Column'+(k+1)):'Column'+(k+1));" +
                "return {columns:cols, rows:body.map(function(r){ return [].slice.call(r.cells).map(function(c){return KF.text(c);}); })};"
        }
        var columns: List<String> = emptyList()
        val rows = LinkedHashSet<List<String>>()
        val pages = if (isSet("NextPage")) int("MaxPages").coerceIn(1, 100) else 1
        for (page in 1..pages) {
            val o = run(this, id, script, 30_000) as? JsonObject ?: throw RpaError(SCRIPT_FAILED.code, "The page didn't answer.")
            if (o["missing"] != null) throw RpaError(NOT_FOUND.code, "The page has no table number ${int("TableNumber")}.")
            val cols = (o["columns"] as? kotlinx.serialization.json.JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
            if (columns.isEmpty()) columns = cols
            (o["rows"] as? kotlinx.serialization.json.JsonArray)?.forEach { r -> rows += (r as kotlinx.serialization.json.JsonArray).map { (it as? JsonPrimitive)?.content.orEmpty() } }
            if (page == pages) break
            val beforeNext = port(this).url(id)
            val next = run(this, id, "var el=KF.find(${WebScripts.Target("text", text("NextPage")).toJs()}); if(!el||el.disabled||el.getAttribute('aria-disabled')==='true') return false; KF.click(el,1); return true;")
            if (next.jsonPrimitive.booleanOrNull != true) break
            waitLoaded(this, id, before = beforeNext, navigates = false, force = true)
            pause(this, 400)
        }
        val width = maxOf(columns.size, rows.maxOfOrNull { it.size } ?: 0)
        val names = com.kaivoflow.core.rpa.data.CsvCodec.uniqueNames((0 until width).map { columns.getOrNull(it)?.takeIf { c -> c.isNotBlank() } ?: "Column${it + 1}" })
        output("Data", RpaValue.Table(names, rows.map { r -> (0 until width).map { cell(r.getOrElse(it) { "" }) } }))
    }

    /** A cell's value: numbers stay text when they have leading zeros; plain numbers become numbers. */
    private fun cell(s: String): RpaValue = if (Regex("-?(0|[1-9]\\d*)(\\.\\d+)?").matches(s.trim())) s.trim().toDoubleOrNull()?.let { RpaValue.Num(it) } ?: RpaValue.Text(s) else RpaValue.Text(s)

    val runScript = action(ActionSpec(
        id = "Web.RunScript", name = "Run JavaScript on web page", group = GROUP, icon = "code",
        description = "Runs your own JavaScript inside the page (it can read and change the page) and gives back what it returns.",
        params = listOf(tabParam(), ParamSpec("Code", "JavaScript", ParamType.Code, "Runs in the page. End with return …; the value comes back in Result. KF.find({by:'text',value:'Buy'}) finds elements like the other steps.",
            default = "return document.title;")),
        outputs = listOf(OutputSpec("Result", "Result", "General value", "What the script returned")),
        errors = listOf(TAB_GONE, SCRIPT_FAILED),
        summary = { s -> "Run JavaScript on the page" + s.store("Result", " and save the result as ") },
    )) {
        val code = raw("Code")
        if (code.isBlank()) throw RpaError.invalidInput("JavaScript: write some code.")
        val r = run(this, tab(this), "try { var __r=(function(){ $code \n})(); return {ok:true, value:(__r===undefined?null:__r)}; } catch(e) { return {ok:false, error:String(e&&e.message||e)}; }", 30_000)
        val o = r as? JsonObject ?: throw RpaError(SCRIPT_FAILED.code, "The page didn't answer.")
        if (!bool(o, "ok")) throw RpaError(SCRIPT_FAILED.code, "The script failed: ${str(o, "error")}")
        output("Result", o["value"]?.let(JsonCodec::fromElement) ?: RpaValue.Blank)
    }

    val screenshot = action(ActionSpec(
        id = "Web.Screenshot", name = "Take screenshot of web page", group = GROUP, subgroup = READ, icon = "image",
        description = "Saves a picture of what the page shows, or of one element, as a PNG file.",
        params = listOf(
            tabParam(),
            ParamSpec("Capture", "Of", ParamType.Choice, "The page or one element", default = "Page", options = listOf(Option("Page", "What the page shows"), Option("Element", "One element"))),
        ) + targetParams().map { it.copy(visibleWhen = it.visibleWhen + mapOf("Capture" to setOf("Element"))) } + listOf(
            ParamSpec("File", "Save as", ParamType.FilePath, "Where to save it, like Pictures/page.png (empty: KaivoFlow's folder with the date in the name)", optional = true),
        ),
        outputs = listOf(OutputSpec("Screenshot", "Screenshot", "File", "The picture file")),
        errors = listOf(TAB_GONE, NOT_FOUND, FileErrors.ACCESS),
        summary = { s -> "Take a screenshot of " + (if (s["Capture"] == "Element") targetWords(s) else "the page") + s.store("Screenshot", " and save it as ") },
    )) {
        val id = tab(this)
        val area = if (raw("Capture") == "Element") {
            val o = onElement(this, id, "KF.touch(el); var r=el.getBoundingClientRect(), d=window.devicePixelRatio||1; return {x:Math.round(r.left*d), y:Math.round(r.top*d), w:Math.round(r.width*d), h:Math.round(r.height*d)};")
            intArrayOf(str(o, "x").toDouble().toInt(), str(o, "y").toDouble().toInt(), str(o, "w").toDouble().toInt(), str(o, "h").toDouble().toInt())
        } else null
        val file = if (isSet("File")) Files.one(this, "File", "Save as")
        else java.io.File(device().appFolder(), "screenshots/page_" + java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date()) + ".png")
        file.parentFile?.mkdirs()
        port(this).screenshot(id, file.path, area)
        device().fileChanged(file.path)
        output("Screenshot", Files.fileValue(file))
    }

    val downloadLink = action(ActionSpec(
        id = "Web.DownloadLink", name = "Download link on web page", group = GROUP, icon = "download",
        description = "Downloads what a link on the page points to (a PDF, a picture, a file), signed in like the browser.",
        params = listOf(tabParam()) + targetParams("Link", "The link's words, or a selector") + listOf(
            ParamSpec("Destination", "Save to", ParamType.FolderPath, "The folder to save it in"),
        ),
        outputs = listOf(OutputSpec("File", "DownloadedFile", "File", "The downloaded file")),
        errors = listOf(NOT_FOUND, TAB_GONE, HttpActions.FAILED, FileErrors.ACCESS),
        summary = { s -> "Download ${targetWords(s)} to ${s.p("Destination")}" + s.store("File", " and save it as ") },
    )) {
        val id = tab(this)
        val o = onElement(this, id, "var a=el.closest&&el.closest('a')||el; return {href:(a.href||a.src||''), name:(a.download||'')};")
        val href = str(o, "href").ifBlank { throw RpaError(NOT_FOUND.code, "That element isn't a link to a file.") }
        val folder = Files.one(this, "Destination", "Save to").apply { mkdirs() }
        val name = str(o, "name").ifBlank { java.net.URLDecoder.decode(href.substringBefore('?').substringAfterLast('/'), "UTF-8") }.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "download" }
        val file = Files.freeName(java.io.File(folder, name))
        val cookie = run(this, id, "return document.cookie;").jsonPrimitive.content
        try {
            val conn = java.net.URL(href).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 30_000; conn.readTimeout = 60_000
            if (cookie.isNotBlank()) conn.setRequestProperty("Cookie", cookie)
            conn.setRequestProperty("Referer", port(this).url(id))
            conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
        } catch (e: Exception) {
            throw RpaError(HttpActions.FAILED.code, "Couldn't download $href: ${e.message}")
        }
        device().fileChanged(file.path)
        output("File", Files.fileValue(file))
    }

    // endregion

    val all: List<RpaAction> = listOf(open, useTab, goTo, close, show, click, hover, fill, focus, setCheckbox, selectRadio, setDropDown, ifPage, waitFor, getPageDetails, getElementDetails, extract, runScript, screenshot, downloadLink)
}
