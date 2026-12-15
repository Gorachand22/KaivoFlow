package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
