package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import com.kaivoflow.core.rpa.web.BrowserPort
import com.kaivoflow.core.rpa.web.WebTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 11: Browser automation. A fake browser answers the page scripts the way the real page helpers would, so the
 * actions' own logic (tabs, waiting, errors, turning answers into values) is checked here; the page scripts run on
 * the phone against real pages.
 */
class Phase11BrowserTest {

    private class FakeBrowser : BrowserPort {
        val tabs = linkedMapOf<String, String>()
        val scripts = mutableListOf<String>()
        var pageHasNext = true
        var opened = 0
        override fun open(url: String, desktop: Boolean): String { val id = "t${++opened}"; tabs[id] = url; return id }
        override fun tabs() = tabs.map { WebTab(it.key, it.value, "Shop") }
        override fun go(tabId: String, url: String) { tabs[tabId] = url }
        override fun history(tabId: String, step: Int) = Unit
        override fun isLoading(tabId: String) = false
        override fun url(tabId: String) = tabs[tabId].orEmpty()
        override fun title(tabId: String) = "Shop"
        override fun close(tabId: String) { tabs.remove(tabId) }
        override fun screenshot(tabId: String, path: String, area: IntArray?) = Unit
        override fun show(url: String) = Unit
        override fun script(tabId: String, script: String, timeoutMs: Long): String? {
            if (tabId !in tabs) return null
            scripts += script
            return when {
                script.contains("state:document.readyState") -> """{"state":"complete","href":"${tabs[tabId]}"}"""
                script.contains("value:\"Missing\"") -> """{"found":false}"""
                script.contains("document.querySelectorAll('table')") -> """{"columns":["Item","Price"],"rows":[["Tea","20"],["Cake","007"]]}"""
                script.contains("value:\"Next\"") -> if (pageHasNext) { pageHasNext = false; "true" } else "false"
                script.contains("document.body&&document.body.innerText") -> if (script.contains("\"in stock\"")) "true" else "false"
                script.contains("meta(n)") -> """{"Title":"Shop","Url":"https://shop.example/","Text":"Welcome","Html":"<html></html>","Description":"A shop","Keywords":""}"""
                script.contains("var __r=") -> if (script.contains("throw")) """{"ok":false,"error":"boom"}""" else """{"ok":true,"value":{"count":3}}"""
                script.contains("KF.find(") -> """{"found":true,"Text":"Buy now","Value":"","Href":"https://shop.example/buy","Src":"","Title":"","Disabled":false,"Custom":"","Tag":"a"}"""
                else -> "null"
            }
        }
    }

    private fun phoneWith(b: FakeBrowser) = object : DevicePort {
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

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)
    private fun run(b: FakeBrowser, vararg steps: RpaStep): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), device = phoneWith(b))
        r.start(); var g = 0
        while (!r.isDone && g++ < 200) r.executeNext()
        return r
    }
    private fun ok(r: RpaRun) = assertEquals("run failed: ${r.lastError?.code} ${r.lastError?.message}", RunState.Finished, r.state)

    @Test fun openFillClickAndReadOnTheSameTab() {
        val b = FakeBrowser()
        val r = run(b,
            step("Web.Open", "Url" to "shop.example"),
            step("Web.Fill", "Target" to "Search", "Text" to "green tea", "PressEnter" to "True"),
            step("Web.Click", "Target" to "Buy now"),
            step("Web.GetElementDetails", "Target" to "Buy now", "Attribute" to "Href"),
            step("Web.GetPageDetails", "Get" to "All"),
        )
        ok(r)
        assertEquals("https://shop.example", b.tabs["t1"])
        assertEquals(Text("t1"), (r.variables["Browser"] as RpaValue.Obj).fields["TabId"])
        assertTrue(b.scripts.any { it.contains("KF.setValue(f,v)") && it.contains("\"green tea\"") && it.contains("KF.key(f,'Enter')") })
        assertEquals(Text("https://shop.example/buy"), r.variables["AttributeValue"])
        assertEquals(Text("A shop"), (r.variables["WebPageProperty"] as RpaValue.Obj).fields["Description"])
    }

    @Test fun missingElementsAndClosedTabsFailClearly() {
        val b = FakeBrowser()
        val r = run(b, step("Web.Open", "Url" to "https://shop.example"), step("Web.Click", "Target" to "Missing", "Wait" to "0"))
        assertEquals("WebElementNotFoundError", r.lastError!!.code)
        assertTrue(r.lastError!!.message.contains("'Missing'"))
        val closed = run(FakeBrowser(), step("Web.Open", "Url" to "https://x.example"), step("Web.Close"), step("Web.Click", "Target" to "Buy now"))
        assertEquals("BrowserTabError", closed.lastError!!.code)
        assertEquals("BrowserTabError", run(FakeBrowser(), step("Web.Click", "Target" to "Buy now")).lastError!!.code)
    }

    @Test fun extractsTablesOverSeveralPagesWithoutDuplicates() {
        val b = FakeBrowser()
        val r = run(b, step("Web.Open", "Url" to "https://shop.example"), step("Web.Extract", "From" to "Table", "NextPage" to "Next", "MaxPages" to "5"))
        ok(r)
        val t = r.variables["DataFromWebPage"] as RpaValue.Table
        assertEquals(listOf("Item", "Price"), t.columns)
        assertEquals(2, t.rows.size)
        assertEquals(Num(20.0), t.rows[0][1])
        assertEquals(Text("007"), t.rows[1][1])
    }

    @Test fun checksTextAndRunsScripts() {
        val b = FakeBrowser()
        val r = run(b,
            step("Web.Open", "Url" to "https://shop.example"),
            step("Control.IfWebPage", "Condition" to "HasText", "Text" to "In stock"),
            step("Variables.SetVariable", "Value" to "yes", outputs = mapOf("Variable" to "Stock")),
            step("Control.End"),
            step("Web.RunScript", "Code" to "return {count: 3};"),
        )
        ok(r)
        assertEquals(Text("yes"), r.variables["Stock"])
        assertEquals(Num(3.0), (r.variables["Result"] as RpaValue.Obj).fields["count"])
        val failed = run(FakeBrowser(), step("Web.Open", "Url" to "https://shop.example"), step("Web.RunScript", "Code" to "throw new Error('boom')"))
        assertEquals("WebScriptError", failed.lastError!!.code)
        assertTrue(failed.lastError!!.message.contains("boom"))
    }

    @Test fun summaries() {
        assertEquals("Open 'https://x' in the browser as Browser", StepSummary.plain(step("Web.Open", "Url" to "https://x")))
        assertEquals("Type 'tea' into 'Search' and press Enter", StepSummary.plain(step("Web.Fill", "Target" to "Search", "Text" to "tea", "PressEnter" to "True")))
        assertEquals("If the page has the text 'Paid' then", StepSummary.plain(step("Control.IfWebPage", "Text" to "Paid")))
    }
}
