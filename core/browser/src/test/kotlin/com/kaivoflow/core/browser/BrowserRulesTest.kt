package com.kaivoflow.core.browser

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlResolverTest {
    private val g = SearchEngine.Google

    @Test fun `bare domain gets https`() = assertEquals("https://example.com", UrlResolver.resolve("example.com", g))
    @Test fun `domain with path gets https`() = assertEquals("https://example.com/a?b=1", UrlResolver.resolve("example.com/a?b=1", g))
    @Test fun `full url passes through`() = assertEquals("http://x.org/p", UrlResolver.resolve("  http://x.org/p ", g))
    @Test fun `localhost and ip use http`() {
        assertEquals("http://localhost:8080", UrlResolver.resolve("localhost:8080", g))
        assertEquals("http://192.168.1.4/admin", UrlResolver.resolve("192.168.1.4/admin", g))
    }
    @Test fun `host with port is not a scheme`() = assertEquals("https://example.com:8443/x", UrlResolver.resolve("example.com:8443/x", g))
    @Test fun `words become a search`() = assertEquals("https://www.google.com/search?q=what+is+kotlin", UrlResolver.resolve("what is kotlin", g))
    @Test fun `single word becomes a search`() = assertTrue(UrlResolver.resolve("kotlin", g).startsWith("https://www.google.com/search?q=kotlin"))
    @Test fun `numeric tld is a search`() = assertTrue(UrlResolver.resolve("version 1.2", g).contains("search"))
    @Test fun `special schemes pass through`() {
        assertEquals("mailto:a@b.c", UrlResolver.resolve("mailto:a@b.c", g))
        assertEquals("about:blank", UrlResolver.resolve("about:blank", g))
    }
    @Test fun `empty input goes to start page`() = assertEquals(BrowserSettings.HOMEPAGE_START, UrlResolver.resolve("  ", g))
    @Test fun `host of strips www and port`() {
        assertEquals("example.com", UrlResolver.hostOf("https://www.example.com:443/a"))
        assertEquals("sub.site.org", UrlResolver.hostOf("http://user@sub.site.org/x"))
        assertNull(UrlResolver.hostOf("kaivo:start"))
    }
}

class MediaSnifferTest {
    private val all = MediaKind.entries.toSet()

    @Test fun `classifies by extension`() {
        assertEquals(MediaKind.Video, MediaSniffer.kindOf("https://a.com/v/movie.mp4?token=1"))
        assertEquals(MediaKind.Audio, MediaSniffer.kindOf("https://a.com/song.MP3"))
        assertEquals(MediaKind.Stream, MediaSniffer.kindOf("https://a.com/master.m3u8"))
        assertEquals(MediaKind.App, MediaSniffer.kindOf("https://a.com/app.apk"))
    }
    @Test fun `classifies by mime when url has no extension`() {
        assertEquals(MediaKind.Video, MediaSniffer.kindOf("https://a.com/stream", "video/mp4; codecs=avc1"))
        assertEquals(MediaKind.Stream, MediaSniffer.kindOf("https://a.com/play", "application/vnd.apple.mpegurl"))
        assertNull(MediaSniffer.kindOf("https://a.com/page", "text/html"))
    }
    @Test fun `ambiguous containers follow the player`() {
        assertEquals(MediaKind.Video, MediaSniffer.kindOf("https://a.com/clip.ogg", "video/*"))
        assertEquals(MediaKind.Audio, MediaSniffer.kindOf("https://a.com/clip.webm", "audio/*"))
        assertEquals(MediaKind.Audio, MediaSniffer.kindOf("https://a.com/clip.ogg"))
    }
    @Test fun `ignores segments, data urls and disabled kinds`() {
        assertNull(MediaSniffer.shouldCapture("https://cdn.com/hls/segment_12.ts", null, all))
        assertNull(MediaSniffer.shouldCapture("data:video/mp4;base64,AAA", null, all))
        assertNull(MediaSniffer.shouldCapture("https://a.com/pic.png", null, setOf(MediaKind.Video)))
        assertEquals(MediaKind.Video, MediaSniffer.shouldCapture("https://a.com/clip.webm", null, setOf(MediaKind.Video)))
    }
    @Test fun `rejects over long urls`() {
        val long = "https://a.com/" + "x".repeat(MediaSniffer.URL_LENGTH_MAX) + ".mp4"
        assertNull(MediaSniffer.shouldCapture(long, null, all))
    }
    @Test fun `custom extensions include and ignore`() {
        val custom = CustomExtensions.parse("bin, .dat\t!gif")
        assertEquals(MediaKind.Other, MediaSniffer.shouldCapture("https://a.com/file.bin", null, emptySet(), custom))
        assertNull(MediaSniffer.shouldCapture("https://a.com/anim.gif", null, all, custom))
    }
    @Test fun `file name prefers content disposition`() {
        assertEquals("report 2026.pdf", MediaSniffer.fileName("https://a.com/dl?id=3", "attachment; filename=\"report 2026.pdf\""))
        assertEquals("résumé.pdf", MediaSniffer.fileName("https://a.com/x", "attachment; filename*=UTF-8''r%C3%A9sum%C3%A9.pdf"))
    }
    @Test fun `file name from url then title then fallback`() {
        assertEquals("movie.mp4", MediaSniffer.fileName("https://a.com/v/movie.mp4?x=1"))
        assertEquals("My Page.mp4", MediaSniffer.fileName("https://a.com/play", mime = "video/mp4", pageTitle = "My Page"))
        assertEquals("My Page.mp4", MediaSniffer.fileName("https://a.com/movie.mp4", pageTitle = "My Page", preferTitle = true))
        assertEquals("download.bin", MediaSniffer.fileName("https://a.com/"))
    }
    @Test fun `sanitize removes illegal characters and caps length`() {
        assertEquals("a_b_c.mp4", MediaSniffer.sanitize("a/b:c.mp4"))
        val long = MediaSniffer.sanitize("x".repeat(300) + ".mp4")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".mp4"))
    }
}

class CaptureListTest {
    private fun m(url: String, size: Long? = null) = CapturedMedia(url, MediaKind.Video, "f.mp4", sizeBytes = size)

    @Test fun `dedupes by url ignoring fragment and merges size`() {
        val list = CaptureList().add(m("https://a.com/v.mp4")).add(m("https://a.com/v.mp4#t=3", 100))
        assertEquals(1, list.count)
        assertEquals(100L, list.items.first().sizeBytes)
    }
    @Test fun `newest first and bounded`() {
        var list = CaptureList()
        repeat(5) { list = list.add(m("https://a.com/$it.mp4"), max = 3) }
        assertEquals(listOf("https://a.com/4.mp4", "https://a.com/3.mp4", "https://a.com/2.mp4"), list.items.map { it.url })
    }
    @Test fun `filter by kind name and size`() {
        val list = CaptureList().add(m("https://a.com/small.mp4", 10 * 1024)).add(m("https://a.com/big.mp4", 9_000 * 1024))
        assertEquals(1, list.filter(CaptureFilter(minSizeKb = 1_000)).size)
        assertEquals(1, list.filter(CaptureFilter(nameContains = "small")).size)
        assertEquals(0, list.filter(CaptureFilter(kinds = setOf(MediaKind.Audio))).size)
    }
    @Test fun `format bytes`() {
        assertEquals("Unknown size", formatBytes(null))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("770 KB", formatBytes(788_493))
    }
}

class AdBlockerTest {
    private val rules = AdBlocker.parse(
        """
        # comment
        ! adblock comment
        0.0.0.0 ads.example.com
        127.0.0.1 tracker.net
        badhost.org
        ||doubleclick.net^
        ||cdn.ads.io^${'$'}third-party
        @@||good.doubleclick.net^
        ||site.com/path/*
        example.com##.banner
        """.trimIndent()
    )

    @Test fun `parses hosts and adblock rules`() = assertEquals(6, rules.ruleCount)
    @Test fun `blocks host and subdomains`() {
        assertTrue(rules.shouldBlock("https://ads.example.com/x.js", "news.com"))
        assertTrue(rules.shouldBlock("https://x.doubleclick.net/p", "news.com"))
        assertTrue(rules.shouldBlock("https://badhost.org/", null))
        assertFalse(rules.shouldBlock("https://example.com/", "news.com"))
    }
    @Test fun `exception wins`() = assertFalse(rules.shouldBlock("https://good.doubleclick.net/a", "news.com"))
    @Test fun `whitelisted page is never filtered`() = assertFalse(rules.shouldBlock("https://ads.example.com/x", "www.news.com", setOf("news.com")))
    @Test fun `default rules load`() = assertTrue(AdBlocker.parse(AdBlocker.DEFAULT_RULES).ruleCount > 30)
}

class TabsStateTest {
    private fun t(id: String, incognito: Boolean = false) = BrowserTab(id, incognito = incognito)

    @Test fun `open selects and can insert after current`() {
        val s = TabsState().open(t("a")).open(t("b")).select("a").open(t("c"), afterCurrent = true)
        assertEquals(listOf("a", "c", "b"), s.tabs.map { it.id })
        assertEquals("c", s.selectedId)
    }
    @Test fun `closing selected picks right neighbour then left`() {
        val s = TabsState().open(t("a")).open(t("b")).open(t("c")).select("b")
        assertEquals("c", s.close("b").selectedId)
        assertEquals("b", s.select("c").close("c").selectedId)
    }
    @Test fun `closing keeps mode when possible`() {
        val s = TabsState().open(t("a")).open(t("i1", true)).open(t("b")).open(t("i2", true)).select("i1")
        assertEquals("i2", s.close("i1").selectedId)
    }
    @Test fun `the recording tab is remembered only while it is kept`() {
        val s = TabsState().open(t("a")).open(t("i", true)).copy(recordingTabId = "a")
        assertEquals("a", s.forPersistence().recordingTabId)
        assertEquals(null, s.copy(recordingTabId = "i").forPersistence().recordingTabId)
    }
    @Test fun `undo restores at same position`() {
        val s = TabsState().open(t("a")).open(t("b")).open(t("c")).close("b").undoClose()
        assertEquals(listOf("a", "b", "c"), s.tabs.map { it.id })
        assertEquals("b", s.selectedId)
    }
    @Test fun `incognito tabs are not undoable nor persisted`() {
        val s = TabsState().open(t("a")).open(t("i", true))
        assertTrue(s.close("i").recentlyClosed.isEmpty())
        assertEquals(listOf("a"), s.forPersistence().tabs.map { it.id })
        assertEquals("a", s.forPersistence().selectedId)
    }
    @Test fun `neighbour stays within mode`() {
        val s = TabsState().open(t("a")).open(t("i", true)).open(t("b")).select("a")
        assertEquals("b", s.neighbour(1).selectedId)
        assertEquals("a", s.neighbour(-1).selectedId)
    }
    @Test fun `close all of one mode`() {
        val s = TabsState().open(t("a")).open(t("i", true)).closeAll(incognito = true)
        assertEquals(listOf("a"), s.tabs.map { it.id })
        assertEquals("a", s.selectedId)
    }
    @Test fun `state survives json`() {
        val s = TabsState().open(t("a")).open(t("b")).close("a")
        val json = Json.encodeToString(TabsState.serializer(), s)
        assertEquals(s, Json.decodeFromString(TabsState.serializer(), json))
    }
}

class LibraryTest {
    @Test fun `visit dedupes reload and skips internal pages`() {
        val lib = BrowserLibrary().visit("https://a.com", "A", 1).visit("https://a.com", "", 2).visit("kaivo:start", "", 3)
        assertEquals(1, lib.history.size)
        assertEquals("A", lib.history.first().title)
        assertEquals(2L, lib.history.first().visitedAt)
    }
    @Test fun `toggle bookmark`() {
        val lib = BrowserLibrary().toggleBookmark("https://a.com", "", 1)
        assertTrue(lib.isBookmarked("https://a.com"))
        assertEquals("a.com", lib.bookmarks.first().title)
        assertFalse(lib.toggleBookmark("https://a.com", "", 2).isBookmarked("https://a.com"))
    }
    @Test fun `suggest ranks host prefix first`() {
        val lib = BrowserLibrary().visit("https://other.com/kotlin", "Kotlin docs", 1).visit("https://kotlinlang.org", "Home", 2)
        assertEquals("https://kotlinlang.org", lib.suggest("kotlin").first().url)
    }
    @Test fun `settings decode with missing fields`() {
        val json = Json { ignoreUnknownKeys = true }
        val s = json.decodeFromString(BrowserSettings.serializer(), """{"blockAds":false,"unknown":1}""")
        assertFalse(s.blockAds)
        assertEquals(SearchEngine.Google, s.searchEngine)
    }
}

class UserAgentsTest {
    @Test fun `desktop tab wins and wv marker is removed`() {
        val ua = "Mozilla/5.0 (Linux; Android 14; RMX3461 Build/UP1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/130.0 Mobile Safari/537.36"
        assertEquals(UserAgents.DESKTOP, UserAgents.forTab(BrowserSettings(), tabDesktop = true, webViewDefault = ua))
        val clean = UserAgents.forTab(BrowserSettings(), tabDesktop = false, webViewDefault = ua)
        assertFalse(clean.contains("; wv"))
        assertFalse(clean.contains("Version/4.0"))
    }
}
