package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginsTest {
    private val youtube = javaClass.classLoader!!.getResource("bear_youtube.json")!!.readText()

    @Test fun `bear offers every height, best first, with sound joined in`() {
        val info = BearParser.parse(youtube)
        assertEquals("Big Buck Bunny 60fps 4K - Official Blender Foundation Short Film", info.title)
        val labels = info.choices.map { it.label }
        assertTrue(labels.first().startsWith("4K"))
        assertEquals("Audio only", labels.last())
        val hd = info.choices.first { it.label.startsWith("1080p") }
        // Without FFmpeg only MP4-family tracks are picked, and H.264 wins over AV1 at the same height.
        assertTrue(hd.url.endsWith("/137") || hd.url.endsWith("/299"))
        assertNotNull(hd.audioUrl)
        assertTrue(hd.audioUrl!!.endsWith("/258")) // best AAC, not the squashed DRC copy
        assertEquals("mp4", hd.ext)
        assertTrue(info.choices.none { it.url.contains("sb") })
    }

    @Test fun `audio only is AAC when the built-in joiner is used`() {
        val audio = BearParser.parse(youtube).choices.last()
        assertTrue(audio.audioOnly)
        assertEquals("m4a", audio.ext)
    }

    @Test fun `a single file site still gives one choice`() {
        val info = BearParser.parse("""{"title":"Clip","url":"https://cdn.example/clip.mp4","ext":"mp4","http_headers":{"Referer":"https://example.com"}}""")
        assertEquals(1, info.choices.size)
        assertEquals("https://example.com", info.choices[0].headers["Referer"])
        assertFalse(info.choices[0].audioOnly)
    }

    private val instagram = javaClass.classLoader!!.getResource("bear_instagram.json")!!.readText()

    @Test fun `instagram upright reel - labels from the short side, original file suggested without ffmpeg`() {
        val info = BearParser.parse(instagram)
        val labels = info.videoChoices.map { it.label }
        assertEquals(listOf("1080p", "720p", "540p", "Original"), labels)
        // VP9 + AAC cannot be copied into MP4 by the phone: converted, so the ready-made file is suggested.
        assertEquals(BearJoin.Convert, info.videoChoices[0].join)
        assertTrue(info.suggested!!.label == "Original")
        assertEquals(BearJoin.None, info.suggested!!.join)
        assertEquals(1, info.audioChoices.size)
        assertEquals("m4a", info.audioChoices[0].ext)
        assertEquals(12, info.formats.size)
    }

    @Test fun `instagram with ffmpeg - 1080p is copied and suggested`() {
        val info = BearParser.parse(instagram, ffmpeg = true)
        assertEquals(BearJoin.Copy, info.videoChoices[0].join)
        assertEquals("1080p", info.suggested!!.label)
        assertEquals("mp4", info.suggested!!.ext)
    }

    @Test fun `hand picked video and sound make one choice`() {
        val info = BearParser.parse(youtube)
        val v = info.formats.first { it.id == "299" }
        val a = info.formats.first { it.id == "140" }
        val c = BearParser.combine(v, a, null, ffmpeg = false)
        assertEquals(BearJoin.Copy, c.join)
        assertEquals("299+140", c.key)
        assertTrue(c.label.startsWith("1080p"))
    }

    @Test fun `youtube best is a copy join and suggested`() {
        val info = BearParser.parse(youtube)
        assertTrue(info.suggested!!.join == BearJoin.Copy)
    }

    @Test fun `cookie file has one line per cookie`() {
        val file = BearParser.cookieFile("www.example.com", "a=1; b=two=2")
        assertTrue(file.contains(".example.com\tTRUE\t/\tTRUE\t0\ta\t1"))
        assertTrue(file.contains("\tb\ttwo=2"))
    }
}

class StreamPiecesTest {
    private fun m(url: String, kind: MediaKind) = CapturedMedia(url, kind, url.substringAfterLast('/'))

    @Test fun `a playlist replaces its pieces and keeps new ones out`() {
        var list = CaptureList().add(m("https://h.test/a/url_1/x.ts", MediaKind.Video)).add(m("https://h.test/clip.mp4", MediaKind.Video))
        list = list.add(m("https://h.test/a/x.m3u8", MediaKind.Stream))
        org.junit.Assert.assertEquals(listOf("https://h.test/a/x.m3u8", "https://h.test/clip.mp4"), list.items.map { it.url })
        list = list.add(m("https://h.test/a/url_2/x.ts", MediaKind.Video))
        org.junit.Assert.assertEquals(2, list.count)
    }
}

class WholeFileTest {
    @Test fun `slice parameters are dropped, others kept`() {
        org.junit.Assert.assertEquals("https://x.fbcdn.net/v/a.mp4?efg=1&oh=2", MediaSniffer.wholeFile("https://x.fbcdn.net/v/a.mp4?efg=1&bytestart=818&byteend=897&oh=2"))
        org.junit.Assert.assertEquals("https://r1.googlevideo.com/videoplayback?itag=137", MediaSniffer.wholeFile("https://r1.googlevideo.com/videoplayback?itag=137&range=0-12345"))
        org.junit.Assert.assertEquals("https://a.test/v.mp4", MediaSniffer.wholeFile("https://a.test/v.mp4?bytestart=0&byteend=9"))
        org.junit.Assert.assertEquals("https://a.test/p?range=all", MediaSniffer.wholeFile("https://a.test/p?range=all"))
    }

    @Test fun `pieces of one track are one capture`() {
        val m = { u: String -> CapturedMedia(u, MediaKind.Video, "a.mp4") }
        val list = CaptureList().add(m("https://x.fbcdn.net/a.mp4?efg=1&bytestart=0&byteend=9")).add(m("https://x.fbcdn.net/a.mp4?efg=1&bytestart=10&byteend=99"))
        org.junit.Assert.assertEquals(1, list.count)
    }
}

class UsableTitleTest {
    @Test fun `addresses are not titles`() {
        org.junit.Assert.assertNull(MediaSniffer.usableTitle("test-videos.co.uk/vids/bigbuckbunny/mkv/360/a.mkv"))
        org.junit.Assert.assertNull(MediaSniffer.usableTitle("https://a.test/x"))
        org.junit.Assert.assertNull(MediaSniffer.usableTitle("video.mkv"))
        org.junit.Assert.assertNull(MediaSniffer.usableTitle("  "))
        org.junit.Assert.assertEquals("Big Buck Bunny - trailer", MediaSniffer.usableTitle("Big Buck Bunny - trailer"))
        org.junit.Assert.assertEquals("Khana", MediaSniffer.usableTitle("Khana"))
        org.junit.Assert.assertEquals("AC/DC live", MediaSniffer.usableTitle("AC/DC live"))
    }
}

class BearSubtitleTest {
    private fun track(name: String) = """[{"ext":"vtt","url":"https://example.invalid/$name.vtt","name":"$name"},{"ext":"srt","url":"https://example.invalid/$name.srt","name":"$name"}]"""
    @Test fun `own captions first, machine translations marked and last`() {
        val json = """{"title":"t","extractor_key":"Youtube","webpage_url":"https://example.invalid/w","language":"en","formats":[],
            "subtitles":{"de":${track("German")},"live_chat":${track("chat")}},
            "automatic_captions":{"ab":${track("Abkhazian")},"en":${track("English")},"en-orig":${track("English (Original)")},"hi":${track("Hindi")}}}"""
        val subs = BearParser.parse(json, ffmpeg = false).subtitles
        org.junit.Assert.assertEquals(listOf("de", "en-orig", "ab", "hi"), subs.map { it.lang })
        org.junit.Assert.assertEquals(listOf(false, false, true, true), subs.map { it.translated })
        org.junit.Assert.assertEquals("srt", subs.first().ext)
    }
}
