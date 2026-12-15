package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brave-style Shields: the list syntax Brave's engine reads, levels, scriptlets and the query filter. */
class ShieldsTest {

    @Test fun `preprocessor keeps the mobile chromium branch`() {
        val b = AdBlocker.parse(
            """
            !#if env_mobile
            ||mobile-ads.com^
            !#else
            ||desktop-ads.com^
            !#endif
            !#if env_firefox
            ||firefox-only.com^
            !#endif
            !#if !env_safari && (env_chromium || env_edge)
            ||chromium-ads.com^
            !#endif
            """.trimIndent(),
        )
        assertTrue(b.shouldBlock("https://mobile-ads.com/a.js", "news.com"))
        assertFalse(b.shouldBlock("https://desktop-ads.com/a.js", "news.com"))
        assertFalse(b.shouldBlock("https://firefox-only.com/a.js", "news.com"))
        assertTrue(b.shouldBlock("https://chromium-ads.com/a.js", "news.com"))
    }

    @Test fun `scriptlet arguments parse like uBlock`() {
        assertEquals("set" to listOf("ytInitialPlayerResponse.adPlacements", "undefined"),
            AdBlocker.parseScriptlet("set, ytInitialPlayerResponse.adPlacements, undefined"))
        assertEquals("trusted-rpfr" to listOf("\"adPlacements\"", "\"no_ads\"", "player?"),
            AdBlocker.parseScriptlet("trusted-rpfr, '\"adPlacements\"', '\"no_ads\"', player?"))
        val (name, args) = AdBlocker.parseScriptlet("""trusted-replace-xhr-response, /"adPlacements.*?([A-Z]"\}|"\}{2\,4})\}\]\,/, , /playlist\?list=/""")!!
        assertEquals("trusted-replace-xhr-response", name)
        assertEquals(listOf("""/"adPlacements.*?([A-Z]"\}|"\}{2,4})\}\],/""", "", """/playlist\?list=/"""), args)
    }

    @Test fun `youtube scriptlets apply to every youtube host, trusted only from trusted lists`() {
        val text = """
            m.youtube.com,www.youtube.com,youtube-nocookie.com##+js(set, ytInitialPlayerResponse.adPlacements, undefined)
            www.youtube.com##+js(trusted-rpfr, '"adSlots"', '"no_ads"', player?)
            youtube.*##+js(json-prune, playerResponse.adPlacements)
        """.trimIndent()
        val trusted = AdBlocker.buildSources(listOf(AdBlocker.Source(text, trusted = true)))
        val untrusted = AdBlocker.buildSources(listOf(AdBlocker.Source(text, trusted = false)))
        assertEquals(listOf("set.js", "trusted-rpfr.js", "json-prune.js"), trusted.scriptlets("www.youtube.com").map { it.resourceName })
        assertEquals(listOf("set.js", "json-prune.js"), untrusted.scriptlets("www.youtube.com").map { it.resourceName })
        assertEquals(listOf("json-prune.js"), trusted.scriptlets("www.youtube.co.in").map { it.resourceName })
        assertTrue(trusted.scriptlets("example.com").isEmpty())
    }

    @Test fun `scriptlet exceptions`() {
        val b = AdBlocker.parse(
            """
            news.com,blog.com##+js(set, a, 1)
            news.com##+js(set, b, 2)
            news.com#@#+js(set, a, 1)
            blog.com#@#+js()
            ~shop.com##+js(nowoif)
            """.trimIndent(),
        )
        assertEquals(listOf(listOf("b", "2")), b.scriptlets("www.news.com").filter { it.name == "set" }.map { it.args })
        assertTrue(b.scriptlets("blog.com").isEmpty())
        assertTrue(b.scriptlets("example.org").any { it.name == "nowoif" })
        assertFalse(b.scriptlets("shop.com").any { it.name == "nowoif" })
    }

    @Test fun `standard spares first-party requests that only generic rules match`() {
        val b = AdBlocker.parse(
            """
            /ads/*
            ||cdn.news.com/sponsor/${'$'}domain=news.com
            ||tracker.net^
            """.trimIndent(),
        )
        val own = "https://www.news.com/ads/banner.png"
        assertEquals(BlockVerdict.Allow, b.check(own, "www.news.com", aggressive = false))
        assertEquals(BlockVerdict.Block, b.check(own, "www.news.com", aggressive = true))
        assertEquals(BlockVerdict.Block, b.check("https://cdn.news.com/sponsor/1.js", "www.news.com", aggressive = false))
        assertEquals(BlockVerdict.Block, b.check("https://other.com/ads/x.png", "www.news.com", aggressive = false))
        assertEquals(BlockVerdict.Block, b.check("https://tracker.net/t.gif", "news.com", aggressive = false))
    }

    @Test fun `important beats exceptions and redirects answer with a stand-in`() {
        val b = AdBlocker.parse(
            """
            ||ads.com^${'$'}important
            @@||ads.com/ok.js
            ||googletagservices.com/tag/js/gpt.js${'$'}script,redirect=googletagservices_gpt.js
            ||imasdk.googleapis.com/js/sdkloader/ima3.js${'$'}script,redirect-rule=google-ima.js
            ||imasdk.googleapis.com^${'$'}third-party
            """.trimIndent(),
        )
        assertEquals(BlockVerdict.Block, b.check("https://ads.com/ok.js", "news.com"))
        assertEquals(BlockVerdict.Redirect("googletagservices_gpt.js"), b.check("https://www.googletagservices.com/tag/js/gpt.js", "news.com"))
        assertEquals(BlockVerdict.Redirect("google-ima.js"), b.check("https://imasdk.googleapis.com/js/sdkloader/ima3.js", "news.com"))
    }

    @Test fun `regex rules with a literal word are indexed and match`() {
        val b = AdBlocker.parse("/^https:\\/\\/[a-z]+\\.example\\/pagead\\/[0-9]+/\$script\n/(a|b)ads/")
        assertTrue(b.shouldBlock("https://cdn.example/pagead/123.js", "news.com"))
        assertFalse(b.shouldBlock("https://cdn.example/page/123.js", "news.com"))
    }

    @Test fun `old patterns that start with a slash keep their options`() {
        val b = AdBlocker.parse("/banner/*\$image,~stylesheet")
        assertTrue(b.shouldBlock("https://x.org/banner/1.png", null, types = setOf(ResourceType.Image)))
        assertFalse(b.shouldBlock("https://x.org/banner/1.css", null, types = setOf(ResourceType.Stylesheet)))
    }

    @Test fun `procedural and style cosmetics are kept for their sites`() {
        val b = AdBlocker.parse(
            """
            news.com##div.card:has-text(Sponsored)
            news.com##.promo:remove()
            news.com##body:style(overflow: auto)
            news.com#@#.promo:remove()
            youtube.*##ytd-ad-slot-renderer
            """.trimIndent(),
        )
        assertEquals(listOf("div.card:has-text(Sponsored)"), b.procedural("www.news.com"))
        assertTrue(b.cosmeticCss("news.com").contains("body{overflow: auto !important}"))
        assertTrue(b.cosmeticCss("m.youtube.com").contains("ytd-ad-slot-renderer"))
    }

    @Test fun `removeparam and the query filter clean links`() {
        val b = AdBlocker.parse("\$removeparam=utm_source\n||shop.com^\$removeparam=ref")
        assertEquals("https://shop.com/p?id=1", QueryFilter.clean("https://shop.com/p?id=1&utm_source=x&ref=y&fbclid=z") { b.removeParams(it) })
        assertEquals("https://youtu.be/abc", QueryFilter.clean("https://youtu.be/abc?si=tracking"))
        assertEquals("https://a.com/x?q=1#top", QueryFilter.clean("https://a.com/x?q=1&gclid=2#top"))
        assertNull(QueryFilter.clean("https://a.com/x?q=1"))
    }

    @Test fun `list migration folds old lists and keeps the person's own`() {
        val old = listOf(
            FilterListConfig("easylist", "EasyList", "https://easylist.to/easylist/easylist.txt", enabled = true),
            FilterListConfig("easyprivacy", "EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt", enabled = false),
            FilterListConfig("indian", "IndianList", "https://x/indian.txt", enabled = true),
            FilterListConfig("custom-1", "Mine", "https://me/list.txt", builtIn = false),
        )
        val m = FilterListConfig.migrate(old)
        assertTrue(m.first { it.id == "brave-ads" }.enabled)
        assertFalse(m.first { it.id == "brave-privacy" }.enabled)
        assertTrue(m.first { it.id == "indian" }.enabled)
        assertTrue(m.any { it.id == "custom-1" })
        assertFalse(m.any { it.id == "easylist" })
    }

    @Test fun `shields down turns every protection off for the site`() {
        val s = BrowserSettings(adBlockWhitelist = setOf("news.com"), fingerprintProtection = true)
        val down = SiteRules.effective(s, "www.news.com")
        assertFalse(down.shieldsUp); assertFalse(down.fingerprint); assertEquals(CookiePolicy.AllowAll, down.cookies)
        val up = SiteRules.effective(s.copy(siteRules = listOf(SiteRule("shop.com", fingerprintAllowed = setOf(FingerprintApi.Screen)))), "shop.com")
        assertTrue(up.shieldsUp); assertTrue(up.fingerprint)
        assertFalse(FingerprintApi.Screen in up.fingerprintApis); assertTrue(FingerprintApi.WebGL in up.fingerprintApis)
    }

    @Test fun `debounce follows bounce links like Brave`() {
        val d = Debouncer.parse("""[
          {"include":["*://*.prsm1.com/r?*"],"exclude":[],"action":"redirect","param":"url"},
          {"include":["*://*.ouo.today/*"],"exclude":[],"action":"base64,redirect","param":"cr"},
          {"include":["*://*.cdn.ampproject.org/c/s/*"],"pref":"brave.de_amp.enabled","exclude":[],"prepend_scheme":"https","action":"regex-path","param":"^/c/s/(.*)${'$'}"},
          {"include":["*://y2u.be/*"],"exclude":[],"action":"regex-path-template","param":"^/([^/]+)${'$'}","redirect_url_template":"https://www.youtube.com/watch?v=${'$'}1"},
          {"include":["*://same.com/*"],"exclude":[],"action":"redirect","param":"u"}
        ]""")
        assertEquals(5, d.size)
        assertEquals("https://news.site/a?b=1", d.target("https://go.prsm1.com/r?url=https%3A%2F%2Fnews.site%2Fa%3Fb%3D1&x=2"))
        assertEquals("https://real.org/page", d.target("https://ouo.today/?cr=" + java.util.Base64.getEncoder().encodeToString("https://real.org/page".toByteArray())))
        assertEquals("https://www.bbc.com/news/amp/x", d.target("https://www-bbc-com.cdn.ampproject.org/c/s/www.bbc.com/news/amp/x"))
        assertNull(d.target("https://www-bbc-com.cdn.ampproject.org/c/s/www.bbc.com/news/amp/x", deAmp = false))
        assertEquals("https://www.youtube.com/watch?v=abc123", d.target("https://y2u.be/abc123"))
        assertNull(d.target("https://same.com/r?u=https://www.same.com/x"))
        assertNull(d.target("https://go.prsm1.com/r?url=javascript:alert(1)"))
        assertNull(d.target("https://example.com/r?url=https://x.com"))
    }

    @Test fun `clean urls and https upgrade`() {
        val c = CleanUrls.parse("""[{"include":["*://*.facebook.com/*"],"exclude":["*://*.facebook.com/login*"],"params":["__tn__","ref"]}]""")
        assertEquals(setOf("__tn__", "ref"), c.params("https://m.facebook.com/story?id=1&__tn__=x"))
        assertTrue(c.params("https://facebook.com/login?ref=1").isEmpty())
        assertEquals("https://m.facebook.com/story?id=1", QueryFilter.clean("https://m.facebook.com/story?id=1&__tn__=x&ref=y") { c.params("https://m.facebook.com/story?id=1&__tn__=x&ref=y") })

        val h = HttpsUpgrade.parse("columbia.edu\nspeedhunters.com\n")
        assertEquals("https://example.com/a?b", h.upgrade("http://example.com/a?b", emptySet()))
        assertNull(h.upgrade("http://www.columbia.edu/", emptySet()))
        assertNull(h.upgrade("http://192.168.1.1/", emptySet()))
        assertNull(h.upgrade("http://router.local/", emptySet()))
        assertNull(h.upgrade("http://example.com:8080/", emptySet()))
        assertNull(h.upgrade("http://example.com/", setOf("example.com")))
        assertNull(h.upgrade("https://example.com/", emptySet()))
    }

    @Test fun `brave catalog lists are all offered and unique`() {
        val ids = FilterListConfig.DEFAULTS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(FilterListConfig.DEFAULTS.size > 60)
        assertTrue(FilterListConfig.DEFAULTS.filter { it.group == FilterGroup.Regional }.size > 30)
    }

    @Test fun `explain names the rule behind a verdict`() {
        val b = AdBlocker.parse("||ads.example^\n/banner/*\$image,domain=news.com\n@@||ads.example/ok^")
        val e = b.explain("https://ads.example/x.js", "site.com")
        assertEquals(BlockVerdict.Block, e.verdict); assertEquals("||ads.example^", e.rule)
        assertEquals(BlockVerdict.Allow, b.explain("https://ads.example/ok/1", "site.com").verdict)
        assertTrue(b.explain("https://ads.example/ok/1", "site.com").rule!!.startsWith("@@"))
        assertTrue(b.explain("https://news.com/banner/a.png", "news.com", types = setOf(ResourceType.Image)).rule!!.contains("domain=news.com"))
        assertEquals("Shields are down on site.com", b.explain("https://ads.example/x.js", "site.com", whitelist = setOf("site.com")).reason)
    }

    @Test fun `lint explains rules the blocker skips`() {
        val issues = FilterLint.check("""
            ! comment
            ||good.com^
            ||x.com^${'$'}csp=script-src
            ||y.com^${'$'}bogus
            /ads[/
            example.com#${'$'}#.ad { display:none }
            example.com##+js(set, a, 1
            ##div:has-text(Ad)
            example.com##.ok
            *
        """.trimIndent())
        assertEquals(listOf(3, 4, 5, 6, 7, 8, 10), issues.map { it.line })
        assertTrue(issues.all { it.error })
    }

    @Test fun `lists read in parallel give the same verdicts`() {
        val a = AdBlocker.Source("||ads.one^\n||bad.one^\nexample.com##.ad\n")
        val b = AdBlocker.Source("@@||ads.one/ok^\n||bad.one^${'$'}badfilter\n##.banner\n")
        val c = AdBlocker.Source("||three.net^\n")
        val joined = AdBlocker.buildSources(listOf(a, b, c))
        assertEquals(BlockVerdict.Block, joined.check("https://ads.one/x", "site.com"))
        assertEquals(BlockVerdict.Allow, joined.check("https://ads.one/ok/1", "site.com"))
        assertEquals(BlockVerdict.Allow, joined.check("https://bad.one/x", "site.com"))
        assertEquals(BlockVerdict.Block, joined.check("https://three.net/x", "site.com"))
        assertTrue(joined.cosmeticCss("example.com").contains(".ad"))
        assertTrue(joined.cosmeticCss("other.com").contains(".banner"))
    }
}
