package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptRulesTest {
    private val good = "// ==UserScript==\n// @name  Saver\n// @match *://*.reddit.com/*\n// ==/UserScript==\nconsole.log(1)"

    @Test fun `a script with a proper header passes`() {
        val r = ScriptRules.checkScript(good, "saver.user.js")
        assertTrue(r.problems.toString(), r.ok)
        assertTrue(r.notes.isEmpty())
    }

    @Test fun `a script without header, name, match or code is refused with each reason`() {
        assertTrue(ScriptRules.checkScript("alert(1)", "a.js").problems.single().contains("header is missing"))
        val bare = ScriptRules.checkScript("// ==UserScript==\n// @version 1\n// ==/UserScript==\n", "a.js").problems
        assertEquals(3, bare.size) // no name, no match, no code
        assertFalse(ScriptRules.checkScript(good, "photo.png").ok)
        assertTrue(ScriptRules.checkScript(good, "pack.zip").problems.single().contains("Folder or .zip"))
        val badMatch = good.replace("*://*.reddit.com/*", "reddit.com")
        assertTrue(ScriptRules.checkScript(badMatch, "a.js").problems.single().contains("not a valid site pattern"))
    }

    @Test fun `unsupported userscript features become notes, not problems`() {
        val r = ScriptRules.checkScript(good.replace("// ==/UserScript==", "// @require https://x/lib.js\n// @grant GM_download\n// ==/UserScript=="), "a.js")
        assertTrue(r.ok)
        assertEquals(2, r.notes.size)
    }

    private fun ext(manifest: String, vararg files: String) = (mapOf("ext/manifest.json" to manifest) + files.associate { "ext/$it" to "x" }).mapValues { it.value.encodeToByteArray() }

    private val manifest = """{ "manifest_version": 3, "name": "Mine", "version": "1.0",
        "background": { "service_worker": "bg.js" }, "action": { "default_popup": "p.html" },
        "content_scripts": [{ "matches": ["*://*.x.com/*"], "js": ["content.js"], "css": ["s.css"] }] }"""

    @Test fun `a valid extension passes and lists what is skipped`() {
        val r = ScriptRules.checkPack(ext(manifest, "content.js", "s.css"))
        assertTrue(r.problems.toString(), r.ok)
        assertTrue(r.notes.single().contains("background, toolbar popup"))
    }

    @Test fun `extension problems are specific`() {
        assertTrue(ScriptRules.checkPack(mapOf("a.js" to ByteArray(1))).problems.single().contains("manifest.json is missing"))
        assertTrue(ScriptRules.checkPack(ext("{ not json")).problems.single().contains("not valid JSON"))
        assertTrue(ScriptRules.checkPack(ext(manifest, "content.js")).problems.single().contains("\"s.css\", but that file is not in the folder"))
        val noScripts = ScriptRules.checkPack(ext("""{"manifest_version":3,"name":"A"}""")).problems
        assertTrue(noScripts.single().contains("no \"content_scripts\""))
        val missing = ScriptRules.checkPack(ext("""{"content_scripts":[{"js":["c.js"]}]}""", "c.js")).problems
        assertEquals(3, missing.size) // manifest_version, name, matches
    }

    @Test fun `a folder of scripts checks every file and names the bad one`() {
        val ok = ScriptRules.checkScriptFolder(mapOf("mine/a.js" to good.encodeToByteArray(), "mine/readme.md" to ByteArray(3)))
        assertTrue(ok.problems.toString(), ok.ok)
        val bad = ScriptRules.checkScriptFolder(mapOf("a.js" to good.encodeToByteArray(), "b.js" to "alert(1)".encodeToByteArray()))
        assertTrue(bad.problems.single().startsWith("b.js: The header is missing"))
        assertTrue(ScriptRules.checkScriptFolder(mapOf("x/readme.md" to ByteArray(1))).problems.single().contains("no .js file"))
        assertEquals(listOf("a/one.js"), ScriptRules.scriptFiles(listOf("a/one.js", "a/lib/deep.js")))
    }

    @Test fun `manifest must be at the top or in one top folder`() {
        assertEquals("manifest.json", ScriptRules.manifestPath(listOf("manifest.json", "a/manifest.json")))
        assertEquals("a/manifest.json", ScriptRules.manifestPath(listOf("a/manifest.json", "a/c.js")))
        assertNull(ScriptRules.manifestPath(listOf("a/b/manifest.json")))
    }

    @Test fun `site patterns`() {
        listOf("*://*.x.com/*", "https://x.com/watch*", "<all_urls>", "*://*/*", "/^https:\\/\\/a\\.com/").forEach { assertNull(it, ScriptRules.patternProblem(it)) }
        listOf("x.com", "ftp://x.com/*", "file:///sdcard/*", "/[unclosed/").forEach { assertTrue(it, ScriptRules.patternProblem(it) != null) }
    }
}
