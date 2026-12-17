package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class HawkTimelineTest {
    // Tiny fMP4 builder: just the boxes Hawk reads.
    private fun box(type: String, vararg body: ByteArray): ByteArray {
        val content = body.fold(ByteArray(0)) { a, b -> a + b }
        return int(8 + content.size) + type.toByteArray(Charsets.ISO_8859_1) + content
    }
    private fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun zeros(n: Int) = ByteArray(n)

    private fun init(height: Int, timescale: Int = 90000, trexDur: Int = 3000): ByteArray {
        val tkhd = box("tkhd", zeros(4), zeros(8), int(1), zeros(4 + 4 + 8 + 8 + 36), int(1280 shl 16), int(height shl 16))
        val mdhd = box("mdhd", zeros(4), zeros(8), int(timescale), zeros(8))
        val trak = box("trak", tkhd, box("mdia", mdhd))
        val trex = box("trex", zeros(4), int(1), int(1), int(trexDur), zeros(8))
        return box("ftyp", "isom".toByteArray()) + box("moov", box("mvhd", zeros(100)), trak, box("mvex", trex))
    }

    /** A segment of [count] samples at [base] ticks, each [dur] ticks (in trun when [perSample]). */
    private fun segment(base: Long, count: Int, dur: Int, perSample: Boolean = true, payload: Int = 100): ByteArray {
        val tfhd = box("tfhd", byteArrayOf(0, 0, 0, 0), int(1))
        val tfdt = box("tfdt", byteArrayOf(1, 0, 0, 0), int((base ushr 32).toInt()), int(base.toInt()))
        val trun = if (perSample) box("trun", byteArrayOf(0, 0, 1, 0), int(count), *Array(count) { int(dur) })
        else box("trun", byteArrayOf(0, 0, 0, 0), int(count))
        return box("styp", "msdh".toByteArray()) + box("moof", box("mfhd", zeros(8)), box("traf", tfhd, tfdt, trun)) + box("mdat", zeros(payload))
    }

    @Test fun `reads fMP4 setup and piece timing`() {
        val info = MediaPieces.parseInit(init(720))!!
        assertEquals(720, info.height)
        assertEquals(90000L, info.timescales[1L])
        val span = MediaPieces.span(segment(900_000, 60, 3000), info)!!
        assertEquals(10.0, span.start, 1e-9)
        assertEquals(12.0, span.end!!, 1e-9)
        // trex default duration when trun has none
        val span2 = MediaPieces.span(segment(0, 30, 0, perSample = false), info)!!
        assertEquals(1.0, span2.end!!, 1e-9)
        // the rest of a cut piece has no timing of its own
        assertNull(MediaPieces.span(zeros(50), info))
        assertTrue(MediaPieces.isInit(init(720)))
        assertTrue(!MediaPieces.isInit(segment(0, 1, 1)))
    }

    @Test fun `setup and first media in one append`() {
        val both = init(1080) + segment(0, 10, 3000)
        val info = MediaPieces.parseInit(both)!!
        assertEquals(init(1080).size, info.length)
        val rest = both.copyOfRange(info.length, both.size)
        assertNotNull(MediaPieces.span(rest, info))
    }

    @Test fun `reads WebM setup and cluster time`() {
        val o = ByteArrayOutputStream()
        // EBML header (empty), Segment of unknown size, Info{TimecodeScale=1ms}, Tracks{TrackEntry{Video{W=640,H=360}}}
        o.write(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x80.toByte()))
        o.write(byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67, 0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        o.write(byteArrayOf(0x15, 0x49, 0xA9.toByte(), 0x66, 0x87.toByte(), 0x2A, 0xD7.toByte(), 0xB1.toByte(), 0x83.toByte(), 0x0F, 0x42, 0x40))
        val video = byteArrayOf(0xB0.toByte(), 0x82.toByte(), 0x02, 0x80.toByte(), 0xBA.toByte(), 0x82.toByte(), 0x01, 0x68)
        val entry = byteArrayOf(0xE0.toByte(), (0x80 or video.size).toByte()) + video
        val tracks = byteArrayOf(0xAE.toByte(), (0x80 or entry.size).toByte()) + entry
        o.write(byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B, (0x80 or tracks.size).toByte())); o.write(tracks)
        val initBytes = o.toByteArray()
        val info = MediaPieces.parseInit(initBytes)!!
        assertTrue(info.webm); assertEquals(360, info.height)
        // Cluster{Timecode=5000, SimpleBlock(track1, rel=+40)}
        val cluster = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75, 0x8A.toByte(), 0xE7.toByte(), 0x82.toByte(), 0x13, 0x88.toByte(), 0xA3.toByte(), 0x84.toByte(), 0x81.toByte(), 0x00, 0x28, 0x80.toByte())
        val span = MediaPieces.span(cluster, info)!!
        assertEquals(5.0, span.start, 1e-9)
        assertTrue(span.end!! > 5.039)
    }

    /** Cluster{Timecode=[tc] ms, SimpleBlock(track 1, +[rel] ms)}. */
    private fun cluster(tc: Int, rel: Int): ByteArray {
        val body = byteArrayOf(0xE7.toByte(), 0x82.toByte(), (tc shr 8).toByte(), tc.toByte(), 0xA3.toByte(), 0x84.toByte(), 0x81.toByte(), (rel shr 8).toByte(), rel.toByte(), 0x80.toByte())
        return byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75, (0x80 or body.size).toByte()) + body
    }

    private fun webmInfo() = MediaPieces.InitInfo(webm = true, webmScaleNs = 1_000_000L)

    @Test fun `a segment handed over in parts is timed as a whole`() {
        val info = webmInfo()
        val a = cluster(5000, 40); val b = cluster(6000, 500)
        // One append may close one cluster and open the next: both count.
        val both = MediaPieces.span(a + b, info)!!
        assertEquals(5.0, both.start, 1e-9); assertTrue(both.end!! > 6.5)
        assertEquals(a.size, MediaPieces.lastUnit(a + b, info))
        // YouTube-style: the first append ends inside the second cluster; reading again from its start sees it all.
        val first = a + b.copyOfRange(0, 6)
        val scan = MediaPieces.lastUnit(first, info)
        assertEquals(a.size, scan)
        val again = MediaPieces.span((first + b.copyOfRange(6, b.size)).copyOfRange(scan, a.size + b.size), info)!!
        assertEquals(6.0, again.start, 1e-9); assertTrue(again.end!! > 6.5)
    }

    private fun p(gen: Int, seq: Long, s: Double, e: Double, bytes: Long = 1000) = HawkTimeline.Piece(gen, seq, s, e, bytes)

    @Test fun `best quality wins per moment, repeats dropped, order by time`() {
        val heights = mapOf(1 to 360, 2 to 1080)
        val pieces = listOf(
            p(1, 1, 0.0, 4.0), p(1, 2, 4.0, 8.0), p(2, 3, 8.0, 12.0, 5000), p(2, 4, 12.0, 16.0, 5000),
            p(2, 5, 0.0, 4.0, 5000), // re-fetched in better quality after a seek back
            p(2, 6, 12.0, 16.0, 5000), // same piece twice
        )
        val chosen = HawkTimeline.choose(pieces, heights)
        assertEquals(listOf(0.0, 4.0, 8.0, 12.0), chosen.map { it.start })
        assertEquals(listOf(2, 1, 2, 2), chosen.map { it.gen })
        assertEquals(listOf(4.0..8.0), HawkTimeline.lowQuality(chosen, heights, min = 2.0))
        assertEquals(3, HawkTimeline.runs(chosen).size)
    }

    @Test fun `a piece that overlaps the last one but reaches further is kept, so no time is lost`() {
        val heights = mapOf(1 to 1080, 2 to 184)
        // 70-80 in 1080p, then the player switched and sent 76-100 in a lower quality, then 100-110 in 1080p again.
        val pieces = listOf(p(1, 1, 60.0, 70.0, 9000), p(1, 2, 70.0, 80.0, 9000), p(2, 3, 76.0, 100.0, 500), p(1, 4, 100.0, 110.0, 9000))
        val chosen = HawkTimeline.choose(pieces, heights)
        assertEquals(listOf(60.0, 70.0, 76.0, 100.0), chosen.map { it.start })
        // Every second between 60 and 110 is in the chosen pieces.
        assertEquals(listOf(60.0..110.0), HawkTimeline.coverage(chosen))
        // The overlapping piece opens its own stretch (the join cuts the one before where it starts).
        assertEquals(listOf(listOf(1L, 2L), listOf(3L), listOf(4L)), HawkTimeline.runs(chosen).map { r -> r.map { it.seq } })
    }

    @Test fun `two qualities cut at different seconds do not take turns`() {
        val heights = mapOf(1 to 1080, 2 to 720)
        // 1080p in 2 s pieces for 0-20, 720p in 3 s pieces from 9 to 30 (another quality, cut elsewhere).
        val hi = (0 until 10).map { p(1, it.toLong(), it * 2.0, it * 2.0 + 2, 9000) }
        val lo = (0 until 7).map { p(2, 100L + it, 9.0 + it * 3, 12.0 + it * 3, 3000) }
        val chosen = HawkTimeline.choose(hi + lo, heights)
        // All of 1080p first, then 720p only where 1080p ends: one switch, no time lost.
        assertEquals(listOf(listOf(1), listOf(2)), HawkTimeline.runs(chosen).map { r -> r.map { it.gen }.distinct() })
        assertEquals(listOf(0.0..30.0), HawkTimeline.coverage(chosen))
        assertEquals(18.0, chosen.first { it.gen == 2 }.start!!, 1e-9)
    }

    @Test fun `a hole inside one quality starts a new stretch`() {
        val chosen = HawkTimeline.choose(listOf(p(1, 1, 0.0, 10.0), p(1, 2, 10.0, 20.0), p(1, 3, 40.0, 50.0)))
        assertEquals(listOf(listOf(1L, 2L), listOf(3L)), HawkTimeline.runs(chosen).map { r -> r.map { it.seq } })
    }

    @Test fun `gaps and coverage`() {
        val pieces = listOf(p(1, 1, 0.0, 10.0), p(1, 2, 10.0, 20.0), p(1, 3, 50.0, 60.0))
        val cov = HawkTimeline.coverage(pieces)
        assertEquals(listOf(0.0..20.0, 50.0..60.0), cov)
        assertEquals(30.0, HawkTimeline.covered(cov), 1e-9)
        assertEquals(listOf(20.0..50.0, 60.0..100.0), HawkTimeline.gaps(cov, 0.0, 100.0))
    }

    @Test fun `pieces without an end take the next start`() {
        val pieces = listOf(HawkTimeline.Piece(1, 1, 0.0, null, 10), HawkTimeline.Piece(1, 2, 5.0, null, 10))
        val ends = HawkTimeline.withEnds(pieces).map { it.end }
        assertEquals(listOf(5.0, 10.0), ends)
    }
}
