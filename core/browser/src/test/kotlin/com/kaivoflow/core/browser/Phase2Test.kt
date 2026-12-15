package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterEngineTest {
    private val list = AdBlocker.build(
        listOf(
            """
            [Adblock Plus 2.0]
            ! Title: test
            ||ads.example.com^
            ||tracker.io^${'$'}third-party
            /banner/*/ad_
            &adtype=
            ||cdn.site.com/ads/${'$'}domain=news.com|~blog.news.com
            @@||ads.example.com/allowed.js
            ||popunder.net^${'$'}popup
            ||video.example^${'$'}redirect=noopmp4-1s
            @@||trusted.org^${'$'}document
            @@||shop.com^${'$'}elemhide
            ##.ad-slot
            ###top-banner
            news.com##.sponsored
            ~news.com##.generic-promo
            news.com#@#.ad-slot
            example.com#?#div:has-text(Ad)
            """.trimIndent(),
            "0.0.0.0 hosts-ad.net\n127.0.0.1 pixel.track",
        )
    )

    @Test fun `host rules block subdomains`() {
        assertTrue(list.shouldBlock("https://x.ads.example.com/a.js", "news.com"))
        assertTrue(list.shouldBlock("https://hosts-ad.net/p", "news.com"))
    }
    @Test fun `exception beats block`() = assertFalse(list.shouldBlock("https://ads.example.com/allowed.js", "news.com"))
    @Test fun `third-party option`() {
        assertTrue(list.shouldBlock("https://tracker.io/t.gif", "news.com"))
        assertFalse(list.shouldBlock("https://tracker.io/t.gif", "tracker.io"))
    }
    @Test fun `wildcard and substring patterns`() {
        assertTrue(list.shouldBlock("https://x.com/banner/300/ad_1.png", "news.com"))
        assertTrue(list.shouldBlock("https://x.com/load?id=1&adtype=video", "news.com"))
        assertFalse(list.shouldBlock("https://x.com/banner/300/logo.png", "news.com"))
    }
    @Test fun `domain option includes and excludes`() {
        assertTrue(list.shouldBlock("https://cdn.site.com/ads/1.js", "www.news.com"))
        assertFalse(list.shouldBlock("https://cdn.site.com/ads/1.js", "blog.news.com"))
        assertFalse(list.shouldBlock("https://cdn.site.com/ads/1.js", "other.com"))
    }
    @Test fun `redirect rules answer with their stand-in`() = assertEquals(BlockVerdict.Redirect("noopmp4-1s"), list.check("https://video.example/x.mp4", "a.com"))
    @Test fun `document exception whitelists a site`() = assertFalse(list.shouldBlock("https://ads.example.com/x.js", "trusted.org"))
    @Test fun `popup rules apply to popups only`() {
        assertFalse(list.shouldBlock("https://popunder.net/go", "a.com"))
        assertTrue(list.shouldBlockPopup("https://popunder.net/go", "a.com"))
        assertTrue(list.shouldBlockPopup("https://hosts-ad.net/x", "a.com"))
        assertFalse(list.shouldBlockPopup("https://wikipedia.org/x", "a.com"))
    }
    @Test fun `cosmetic css respects domains and exceptions`() {
        val news = list.cosmeticCss("www.news.com")
        assertTrue(news.contains(".sponsored"))
        assertTrue(news.contains("#top-banner"))
        assertFalse(news.contains(".ad-slot"))
        assertFalse(news.contains(".generic-promo"))
        val other = list.cosmeticCss("other.com")
        assertTrue(other.contains(".ad-slot") && other.contains(".generic-promo"))
        assertFalse(other.contains(".sponsored"))
        assertFalse(other.contains("has-text"))
        assertEquals("", list.cosmeticCss("shop.com"))
    }
    @Test fun `base domain handles country suffixes`() {
        assertEquals("example.co.uk", AdBlocker.baseDomain("a.b.example.co.uk"))
        assertEquals("site.in", AdBlocker.baseDomain("m.site.in"))
        assertEquals("example.com", AdBlocker.baseDomain("www.example.com"))
    }
    @Test fun `ad server check for redirects`() {
        assertTrue(list.isAdServer("https://go.hosts-ad.net/click"))
        assertFalse(list.isAdServer("https://news.com/"))
    }
}

class DownloadPlannerTest {
    @Test fun `splits into equal parts with remainder on last`() {
        val parts = DownloadPlanner.initialParts(10_000_000, resumable = true, maxParts = 4)
        assertEquals(4, parts.size)
        assertEquals(0L, parts.first().start)
        assertEquals(9_999_999L, parts.last().end)
        assertEquals(10_000_000L, parts.sumOf { it.length })
    }
    @Test fun `small or non resumable files use one part`() {
        assertEquals(1, DownloadPlanner.initialParts(100_000, true, 8).size)
        assertEquals(1, DownloadPlanner.initialParts(50_000_000, false, 8).size)
        assertEquals(-1L, DownloadPlanner.initialParts(-1, false, 8).single().end)
    }
    @Test fun `smart split halves the largest remaining part`() {
        val parts = listOf(DownloadPart(0, 0, 9_999_999, downloaded = 9_999_999 + 1), DownloadPart(1, 10_000_000, 19_999_999, downloaded = 1_000_000))
        val (updated, newPart) = DownloadPlanner.split(parts)!!
        val donor = updated.first { it.index == 1 }
        assertEquals(donor.end + 1, newPart.start)
        assertEquals(19_999_999L, newPart.end)
        assertEquals(parts.sumOf { it.length } , updated.sumOf { it.length })
    }
    @Test fun `files start in pieces of at least two megabytes`() {
        assertEquals(3, DownloadPlanner.initialParts(6L * 1024 * 1024, true, 16).size)
        assertEquals(1, DownloadPlanner.initialParts(3L * 1024 * 1024, true, 16).size)
        assertEquals(16, DownloadPlanner.initialParts(500L * 1024 * 1024, true, 16).size)
    }
    @Test fun `a part that finishes soon on its own is not cut`() {
        // 10 MB left at 2 MB/s ends in 5 s: leave it. At 500 KB/s it needs 20 s: cut it.
        assertFalse(DownloadPlanner.shouldSplit(10L * 1024 * 1024, 2L * 1024 * 1024))
        assertTrue(DownloadPlanner.shouldSplit(10L * 1024 * 1024, 500L * 1024))
        assertTrue(DownloadPlanner.shouldSplit(10L * 1024 * 1024, 0))
        assertFalse(DownloadPlanner.shouldSplit(600L * 1024, 0))
        val parts = listOf(DownloadPart(0, 0, 9_999_999, downloaded = 1_000_000), DownloadPart(1, 10_000_000, 29_999_999, downloaded = 1_000_000))
        val (_, cut) = DownloadPlanner.split(parts) { it.index == 0 }!!
        assertTrue(cut.start in 1_000_000..9_999_999)
    }
    @Test fun `no split when parts are nearly done`() {
        val parts = listOf(DownloadPart(0, 0, 999_999, downloaded = 900_000))
        assertNull(DownloadPlanner.split(parts))
    }
    @Test fun `backoff grows and caps`() {
        assertEquals(1000L, DownloadPlanner.backoffMs(0))
        assertEquals(8000L, DownloadPlanner.backoffMs(3))
        assertEquals(30_000L, DownloadPlanner.backoffMs(10))
    }
    @Test fun `speed meter and eta`() {
        val m = SpeedMeter()
        m.add(0, 0); m.add(1000, 500_000); m.add(2000, 1_000_000)
        assertEquals(500_000L, m.bytesPerSecond())
        assertEquals(4L, SpeedMeter.etaSeconds(2_000_000, 500_000))
        assertEquals("1m 5s", SpeedMeter.formatEta(65))
    }
    @Test fun `progress uses parts or segments`() {
        val t = DownloadTask("1", "u", "f", MediaKind.Video, "x", totalBytes = 200, parts = listOf(DownloadPart(0, 0, 199, 50)))
        assertEquals(0.25f, t.progress!!, 0.001f)
        val s = t.copy(stream = StreamInfo("p", segmentCount = 10, segmentsDone = 5))
        assertEquals(0.5f, s.progress!!, 0.001f)
    }
}

class HlsParserTest {
    private val master = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2"
        360/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
        https://cdn.x.com/720/index.m3u8
    """.trimIndent()

    private val media = """
        #EXTM3U
        #EXT-X-TARGETDURATION:6
        #EXT-X-MEDIA-SEQUENCE:7
        #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x000102030405060708090a0b0c0d0e0f
        #EXTINF:6.0,
        seg7.ts
        #EXT-X-KEY:METHOD=AES-128,URI="key2.bin"
        #EXTINF:5.5,
        seg8.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test fun `master lists variants best first with absolute urls`() {
        val p = HlsParser.parse(master, "https://site.com/hls/master.m3u8") as HlsParser.Master
        assertEquals(2, p.variants.size)
        assertEquals("https://cdn.x.com/720/index.m3u8", p.variants.first().url)
        assertEquals("https://site.com/hls/360/index.m3u8", p.variants.last().url)
        assertTrue(p.variants.first().label.startsWith("720p"))
    }
    @Test fun `media playlist segments keys and ivs`() {
        val p = HlsParser.parse(media, "https://site.com/a/index.m3u8") as HlsParser.Media
        assertEquals(2, p.segments.size)
        assertFalse(p.isLive)
        assertEquals(11.5, p.totalDuration, 0.001)
        assertEquals("https://site.com/a/key.bin", p.segments[0].key!!.uri)
        assertEquals(15, p.segments[0].key!!.iv!![15].toInt())
        // No explicit IV: the media sequence number is used.
        val iv = HlsParser.ivFor(p.segments[1])
        assertEquals(8, iv[15].toInt())
        assertEquals("ts", HlsParser.outputExtension(p))
    }
}

class TabGroupsTest {
    private fun t(id: String, incognito: Boolean = false) = BrowserTab(id, incognito = incognito)
    private val base = TabsState().open(t("a")).open(t("b")).open(t("c")).open(t("d"))

    @Test fun `create group gathers tabs together`() {
        val s = base.createGroup("g", listOf("a", "c"))
        assertEquals(listOf("a", "c", "b", "d"), s.tabs.map { it.id })
        assertEquals(listOf("a", "c"), s.tabsIn("g").map { it.id })
    }
    @Test fun `add and remove keep group contiguous`() {
        val s = base.createGroup("g", listOf("a", "b")).addToGroup("d", "g")
        assertEquals(listOf("a", "b", "d", "c"), s.tabs.map { it.id })
        val r = s.removeFromGroup("a")
        assertEquals(listOf("b", "d", "a", "c"), r.tabs.map { it.id })
        assertNull(r.tabs.first { it.id == "a" }.groupId)
    }
    @Test fun `empty groups disappear`() {
        val s = base.createGroup("g", listOf("a")).close("a")
        assertTrue(s.groups.isEmpty())
    }
    @Test fun `private tabs never join normal groups`() {
        val s = base.open(t("p", true)).createGroup("g", listOf("a"))
        assertEquals(s, s.addToGroup("p", "g"))
        assertEquals(s, s.createGroup("h", listOf("a", "p")))
    }
    @Test fun `close group closes its tabs`() {
        val (s, closed) = base.createGroup("g", listOf("b", "c")).closeGroup("g")
        assertEquals(listOf("b", "c"), closed)
        assertEquals(listOf("a", "d"), s.tabs.map { it.id })
        assertTrue(s.groups.isEmpty())
    }
    @Test fun `switcher items show a group once at its first tab`() {
        val items = base.createGroup("g", listOf("b", "d")).switcherItems(false)
        assertEquals(listOf("t:a", "g:g", "t:c"), items.map { it.key })
    }
    @Test fun `groups survive persistence`() {
        val s = base.createGroup("g", listOf("a", "b")).renameGroup("g", "Work").forPersistence()
        assertEquals("Work", s.group("g")!!.name)
    }
}

class ExtrasTest {
    @Test fun `url patterns`() {
        assertTrue(UrlPattern.matches("*://*.example.com/*", "https://example.com/a"))
        assertTrue(UrlPattern.matches("*://*.example.com/*", "http://m.example.com/x/y"))
        assertFalse(UrlPattern.matches("*://*.example.com/*", "https://notexample.com/"))
        assertTrue(UrlPattern.matches("https://site.com/watch*", "https://site.com/watch?v=1"))
        assertTrue(UrlPattern.matches("*", "https://any.org"))
    }
    @Test fun `long press order keeps new items`() {
        val r = LongPressItem.resolve(listOf("CopyLink", "Preview"), setOf("Preview"))
        assertEquals(LongPressItem.CopyLink, r[0].first)
        assertFalse(r[1].second)
        assertEquals(LongPressItem.entries.size, r.size)
    }
    @Test fun `capture sort orders`() {
        val items = listOf(
            CapturedMedia("a", MediaKind.Audio, "b.mp3", sizeBytes = 10, capturedAt = 1),
            CapturedMedia("v", MediaKind.Video, "a.mp4", sizeBytes = 30, capturedAt = 2),
            CapturedMedia("i", MediaKind.Image, "c.png", sizeBytes = null, capturedAt = 3),
        )
        assertEquals(listOf("v", "a", "i"), CaptureSort.SizeDesc.apply(items).map { it.url })
        assertEquals(listOf("a", "v", "i"), CaptureSort.SizeAsc.apply(items).map { it.url })
        assertEquals(listOf("v", "i", "a"), CaptureSort.VideoFirst.apply(items).map { it.url })
        assertEquals(listOf("v", "a", "i"), CaptureSort.NameAsc.apply(items).map { it.url })
        assertNotNull(MediaMask.css(20))
    }
    @Test fun `default capture sort puts the biggest file on top`() {
        val items = listOf(
            CapturedMedia("tiny", MediaKind.Image, "t.png", sizeBytes = 1_000, capturedAt = 5),
            CapturedMedia("big", MediaKind.Video, "b.mp4", sizeBytes = 1_000_000_000, capturedAt = 1),
            CapturedMedia("mid", MediaKind.Video, "m.mp4", sizeBytes = 1_000_000, capturedAt = 3),
            CapturedMedia("hls", MediaKind.Stream, "s.m3u8", sizeBytes = null, capturedAt = 2),
            CapturedMedia("unknown", MediaKind.Other, "u.bin", sizeBytes = null, capturedAt = 4),
            CapturedMedia("midNew", MediaKind.Video, "n.mp4", sizeBytes = 1_000_000, capturedAt = 9),
        )
        assertEquals(listOf("hls", "big", "midNew", "mid", "tiny", "unknown"), CaptureSort.Default.apply(items).map { it.url })
    }
}
