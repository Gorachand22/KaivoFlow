package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.catalog.SummaryTokens
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every action in every category, checked the same way: what people read (name, description, every field's label
 * and help, the step's sentence) and what the editor relies on (defaults among the choices, "shown when" rules that
 * point at real fields, variable names a flow can use). One list of problems, so a slip anywhere shows up here.
 */
class CatalogQualityTest {

    private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")

    @Test fun everyActionReadsWellAndIsWiredRight() {
        val problems = ArrayList<String>()
        val ids = HashSet<String>()
        for (a in RpaCatalog.actions) {
            val s = a.spec
            fun bad(msg: String) { problems += "${s.id}: $msg" }
            if (!ids.add(s.id)) bad("id used twice")
            if (s.name.isBlank()) bad("no name")
            if (s.name.length > 40) bad("name longer than 40 characters (cut off in lists)")
            if (s.listed && s.description.isBlank()) bad("no description")
            if (s.description.isNotBlank() && !s.description.trimEnd().endsWith(".")) bad("description doesn't end with a full stop")
            val keys = s.params.map { it.key }
            if (keys.size != keys.toSet().size) bad("a parameter key is used twice")
            for (p in s.params) {
                if (p.label.isBlank()) bad("${p.key}: no label")
                if (p.type == ParamType.Choice) {
                    if (p.options.isEmpty()) bad("${p.key}: a choice with no options")
                    if (p.default != null && p.options.none { it.value == p.default }) bad("${p.key}: default '${p.default}' isn't one of its options")
                    if (p.options.map { it.value }.toSet().size != p.options.size) bad("${p.key}: an option is listed twice")
                }
                if (p.type == ParamType.Bool && p.default != null && p.default !in setOf("True", "False")) bad("${p.key}: on/off default '${p.default}' should be True or False")
                for ((k, allowed) in p.visibleWhen) {
                    val other = s.param(k)
                    if (other == null) bad("${p.key}: shown when '$k', which isn't a field")
                    else if (other.type == ParamType.Choice) allowed.filter { v -> other.options.none { it.value == v } }.forEach { bad("${p.key}: shown when $k is '$it', which isn't one of its options") }
                }
            }
            for (o in s.outputs) {
                if (!identifier.matches(o.defaultName)) bad("output ${o.key}: '${o.defaultName}' isn't a variable name")
                for (k in o.visibleWhen.keys) if (s.param(k) == null) bad("output ${o.key}: shown when '$k', which isn't a field")
            }
            // The step's sentence, as a new step shows it: no leftover markers, nothing blank.
            if (s.listed) {
                val step = s.newStep("t", emptySet())
                val text = runCatching { StepSummary.plain(step) }.getOrElse { e -> bad("its sentence fails: ${e.message}"); null } ?: continue
                if (text.isBlank()) bad("empty sentence")
                if (text.contains(SummaryTokens.OPEN) || text.contains(SummaryTokens.CLOSE)) bad("sentence shows a raw marker: $text")
                if (text.contains("null")) bad("sentence shows 'null': $text")
            }
        }
        assertEquals("Catalog problems:\n" + problems.joinToString("\n"), 0, problems.size)
    }

    @Test fun searchFindsActionsByAnyWords() {
        fun first(q: String) = RpaCatalog.search(q).firstOrNull()?.spec?.id
        assertEquals("Excel.Write", first("write to excel"))
        assertEquals("Excel.Write", first("Write to worksheet"))
        org.junit.Assert.assertEquals("Call web service", RpaCatalog.search("web service").first().spec.name)
        org.junit.Assert.assertTrue(RpaCatalog.search("zzqq nothing").isEmpty())
        assertEquals(RpaCatalog.actions.count { it.spec.listed }, RpaCatalog.search("  ").size)
    }

    @Test fun flowsExportAndImportAsFiles() {
        val el = com.kaivoflow.core.rpa.ui.UiElement("e1", "Button 'OK'", app = "com.x", image = "/phone/pic.jpg",
            selectors = listOf(com.kaivoflow.core.rpa.ui.UiSelector("By text", listOf(com.kaivoflow.core.rpa.ui.UiLevel("Button")))))
        val img = com.kaivoflow.core.rpa.ui.RpaImage("i1", "Logo", "/phone/logo.png", 10, 10)
        val flow = com.kaivoflow.core.rpa.model.RpaFlow("old", "Pay bill",
            subflows = listOf(com.kaivoflow.core.rpa.model.RpaSubflow("Main", listOf(com.kaivoflow.core.rpa.model.RpaStep("s1", "UI.Tap", mapOf("Element" to "e1"))))),
            uiElements = listOf(el), images = listOf(img),
            triggers = listOf(com.kaivoflow.core.rpa.trigger.RpaTrigger("t1", com.kaivoflow.core.rpa.trigger.TriggerKinds.SCHEDULE, mapOf("Repeat" to "Daily"))))
        val text = com.kaivoflow.core.rpa.model.FlowExchange.export(flow) { path -> if (path == "/phone/logo.png") byteArrayOf(1, 2, 3) else null }
        org.junit.Assert.assertFalse("no local paths in the file", text.contains("/phone/"))
        val r = com.kaivoflow.core.rpa.model.FlowExchange.import(text, imagePath = { f, i -> "/new/$f/$i.png" }, now = 5, newId = { "new" }).getOrThrow()
        assertEquals("new", r.flow.id)
        assertEquals("Pay bill (imported)", r.flow.name)
        assertEquals("e1", r.flow.main.steps.single().params["Element"])
        assertEquals("", r.flow.uiElements.single().image)
        assertEquals("/new/new/i1.png", r.flow.images.single().file)
        assertEquals(listOf<Byte>(1, 2, 3), r.imageFiles["i1"]!!.toList())
        org.junit.Assert.assertFalse("triggers start off", r.flow.triggers.single().enabled)
        org.junit.Assert.assertTrue(com.kaivoflow.core.rpa.model.FlowExchange.import("{}", { _, _ -> "" }).isFailure)
        assertEquals("This file isn't a KaivoFlow RPA flow.", com.kaivoflow.core.rpa.model.FlowExchange.import("hello", { _, _ -> "" }).exceptionOrNull()?.message)
    }
}
