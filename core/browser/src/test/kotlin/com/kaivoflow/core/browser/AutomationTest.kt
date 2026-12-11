package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class AutomationTest {

    @Test fun `extension manifest content scripts are read`() {
        val manifest = """
            { "manifest_version": 3, "name": "OmniSaver", "version": "1.0.0", "author": "me",
              "content_scripts": [
                { "js": ["content_scripts/twitter.js"], "css": ["css/styles.css"], "matches": ["*://*.x.com/*", "*://*.twitter.com/*"] },
                { "js": [], "matches": ["*://none/*"] },
                { "js": ["content_scripts/reddit.js"], "matches": ["*://*.reddit.com/*"], "exclude_matches": ["*://*.reddit.com/settings/*"] }
              ] }
        """.trimIndent()
        val info = ExtensionManifest.parse(manifest)!!
        assertEquals("OmniSaver", info.name)
        assertEquals(2, info.entries.size)
        assertEquals(listOf("css/styles.css"), info.entries[0].css)
        assertEquals("x.com", ExtensionManifest.label(info.entries[0]))
        assertEquals(listOf("*://*.reddit.com/settings/*"), info.entries[1].excludes)
        assertNull(ExtensionManifest.parse("""{"name":"no scripts"}"""))
        assertNull(ExtensionManifest.parse("not json"))
    }

    @Test fun `site scripts match like content scripts`() {
        val s = SiteScript("1", "x", matches = listOf("*://*.x.com/*"), excludes = listOf("*://x.com/settings*"))
        assertTrue(s.appliesTo("https://x.com/elonmusk"))
        assertTrue(s.appliesTo("https://mobile.x.com/home"))
        assertFalse(s.appliesTo("https://x.com/settings/account"))
        assertFalse(s.appliesTo("https://reddit.com/"))
        assertFalse(s.copy(enabled = false).appliesTo("https://x.com/a"))
    }

    @Test fun `user script header becomes a site script`() {
        val code = "// ==UserScript==\n// @name  Saver\n// @match *://*.reddit.com/*\n// @version 2.1\n// ==/UserScript==\nconsole.log(1)"
        val s = ScriptHeader.read(code, "id", "fallback")
        assertEquals("Saver", s.name)
        assertEquals(listOf("*://*.reddit.com/*"), s.matches)
        assertEquals("2.1", s.version)
        assertEquals("fallback", ScriptHeader.read("alert(1)", "id", "fallback").name)
        assertTrue(ScriptHeader.template("example.com").contains("*://*.example.com/*"))
    }

    @Test fun `recorder merges typing and drops follow-up opens`() {
        var steps = emptyList<RpaStep>()
        steps = RecordingRules.add(steps, RpaStep(RpaAction.Open, url = "https://a.com"))
        steps = RecordingRules.add(steps, RpaStep(RpaAction.Click, selector = "#q"))
        steps = RecordingRules.add(steps, RpaStep(RpaAction.Type, selector = "#q", value = "ka"))
        steps = RecordingRules.add(steps, RpaStep(RpaAction.Type, selector = "#q", value = "kaivo"))
        steps = RecordingRules.add(steps, RpaStep(RpaAction.Click, selector = "#go"))
        steps = RecordingRules.add(steps, RpaStep(RpaAction.Open, url = "https://a.com/results"))
        assertEquals(listOf(RpaAction.Open, RpaAction.Type, RpaAction.Click), steps.map { it.action })
        assertEquals("kaivo", steps[1].value)
        assertEquals(listOf(RpaAction.Type, RpaAction.Open, RpaAction.Click), RecordingRules.move(steps, 0, 1).map { it.action })
    }

    private val zone = ZoneOffset.UTC
    private fun at(h: Int, m: Int, day: Int = 27) = LocalDateTime.of(2026, 11, day, h, m).toInstant(zone).toEpochMilli()

    @Test fun `schedules compute their next run`() {
        val now = at(10, 0) // Friday 27 Nov 2026
        assertNull(RpaSchedule().nextRun(now, zone = zone))
        assertEquals(at(9, 0, 28), RpaSchedule(ScheduleKind.Daily, hour = 9).nextRun(now, zone = zone))
        assertEquals(at(11, 30), RpaSchedule(ScheduleKind.Daily, hour = 11, minute = 30).nextRun(now, zone = zone))
        assertEquals(at(9, 0, 30), RpaSchedule(ScheduleKind.Weekly, hour = 9, days = setOf(1)).nextRun(now, zone = zone)) // next Monday
        assertNull(RpaSchedule(ScheduleKind.Once, at = now - 1).nextRun(now, zone = zone))
        assertEquals(now + 60_000, RpaSchedule(ScheduleKind.Once, at = now + 60_000).nextRun(now, zone = zone))
        assertEquals(now - 600_000 + 3_600_000, RpaSchedule(ScheduleKind.Interval, everyMinutes = 60).nextRun(now, lastRun = now - 600_000, zone = zone))
        assertNotNull(RpaSchedule(ScheduleKind.Daily).describe())
    }

    @Test fun `earliest alarm across recordings`() {
        val now = at(10, 0)
        val a = Recording("a", "A", "https://a", schedule = RpaSchedule(ScheduleKind.Daily, hour = 12))
        val b = Recording("b", "B", "https://b", schedule = RpaSchedule(ScheduleKind.Daily, hour = 11))
        assertEquals("b" to at(11, 0), RecordingRules.nextAlarm(listOf(a, b, Recording("c", "C", "x")), now, zone))
    }
}
