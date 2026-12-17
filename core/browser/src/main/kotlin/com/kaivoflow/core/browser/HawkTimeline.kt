package com.kaivoflow.core.browser

/**
 * Reads the timing out of the pieces a web player hands to the browser (Media Source Extensions), so 🦅 Hawk can
 * rebuild the whole video in order however the player fetched it: from the middle, twice after a seek, in another
 * quality after a speed change. Players append fragmented MP4 (hls.js, Shaka, dash.js, Video.js) or WebM.
 */
object MediaPieces {

    /** What a setup piece (init segment) says: container, clock per track, picture size. */
    data class InitInfo(
        val webm: Boolean,
        /** fMP4: track id → timescale (ticks per second). */
        val timescales: Map<Long, Long> = emptyMap(),
        /** fMP4: track id → default sample duration (trex). */
        val defaultDurations: Map<Long, Long> = emptyMap(),
        /** WebM: nanoseconds per timecode tick. */
        val webmScaleNs: Long = 1_000_000,
        val width: Int = 0,
        val height: Int = 0,
        /** Bytes of the setup itself; anything after it in the same append is media. */
        val length: Int = 0,
    )

    /** Seconds (player clock, before the SourceBuffer's timestampOffset) a media piece covers. */
    data class Span(val start: Double, val end: Double?)

    fun isInit(b: ByteArray): Boolean = isMp4Init(b) || isWebmInit(b)

    private fun isMp4Init(b: ByteArray): Boolean {
        var p = 0
        while (p + 8 <= b.size) {
            val (size, type, head) = box(b, p, b.size) ?: return false
            if (type == "moov") return true
            if (type == "moof" || type == "mdat") return false
            if (size <= 0) return false
            p += size.toInt().coerceAtLeast(head)
        }
        return false
    }

    private fun isWebmInit(b: ByteArray) = b.size >= 4 && (b[0].toInt() and 0xFF) == 0x1A && (b[1].toInt() and 0xFF) == 0x45 && (b[2].toInt() and 0xFF) == 0xDF && (b[3].toInt() and 0xFF) == 0xA3

    fun parseInit(b: ByteArray): InitInfo? = when {
        isWebmInit(b) -> webmInit(b)
        isMp4Init(b) -> mp4Init(b)
        else -> null
    }

    /** The span of a media piece, or null when it carries no timing of its own (the rest of a piece cut in two). */
    fun span(b: ByteArray, init: InitInfo): Span? = if (init.webm) webmSpan(b, init) else mp4Span(b, init)

    /**
     * Where the last cluster (WebM) or moof (fMP4) in [b] begins, 0 if none does. Players such as YouTube hand a
     * segment over in several appends; the time a piece covers is read again from here as more of it arrives.
     */
    fun lastUnit(b: ByteArray, init: InitInfo): Int {
        var at = 0
        if (init.webm) {
            var p = 0
            while (true) {
                val c = el(b, p) ?: break
                if (c.id != CLUSTER) break
                at = p
                if (c.unknownSize || c.end >= b.size) break
                p = c.end.toInt()
            }
        } else {
            var p = 0
            while (p + 8 <= b.size) {
                val (size, type, _) = box(b, p, b.size) ?: break
                if (type == "moof") at = p
                if (p + size >= b.size) break
                p = (p + size).toInt()
            }
        }
        return at
    }

    // region fragmented MP4

    private val TOP = setOf("styp", "sidx", "moof", "mdat", "emsg", "prft", "free", "skip", "ftyp", "moov")

    /** size, type, header length of the box at [p]; null when it is not a sensible box. */
    private fun box(b: ByteArray, p: Int, end: Int): Triple<Long, String, Int>? {
        if (p + 8 > end) return null
        var size = u32(b, p)
        val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
        if (!type.all { it.isLetterOrDigit() || it == ' ' }) return null
        var head = 8
        if (size == 1L) { if (p + 16 > end) return null; size = u64(b, p + 8); head = 16 }
        else if (size == 0L) size = (end - p).toLong()
        if (size < head) return null
        return Triple(size, type, head)
    }

    private inline fun children(b: ByteArray, from: Int, to: Int, f: (type: String, start: Int, end: Int) -> Unit) {
        var p = from
        while (p + 8 <= to) {
            val (size, type, head) = box(b, p, to) ?: return
            val end = (p + size).coerceAtMost(to.toLong()).toInt()
            f(type, p + head, end)
            p = end
        }
    }

    private fun mp4Init(b: ByteArray): InitInfo {
        val scales = HashMap<Long, Long>()
        val defaults = HashMap<Long, Long>()
        var w = 0; var h = 0; var length = 0
        children(b, 0, b.size) { type, s, e ->
            if (type == "moov") {
                length = e
                children(b, s, e) { t2, s2, e2 ->
                    when (t2) {
                        "trak" -> {
                            var id = 0L; var scale = 0L
                            children(b, s2, e2) { t3, s3, e3 ->
                                if (t3 == "tkhd") {
                                    val v = b[s3].toInt()
                                    id = u32(b, s3 + if (v == 1) 20 else 12)
                                    val wh = s3 + if (v == 1) 88 else 76
                                    if (wh + 8 <= e3) { val tw = (u32(b, wh) shr 16).toInt(); val th = (u32(b, wh + 4) shr 16).toInt(); if (tw * th > w * h) { w = tw; h = th } }
                                }
                                if (t3 == "mdia") children(b, s3, e3) { t4, s4, _ ->
                                    if (t4 == "mdhd") { val v = b[s4].toInt(); scale = u32(b, s4 + if (v == 1) 20 else 12) }
                                }
                            }
                            if (id > 0 && scale > 0) scales[id] = scale
                        }
                        "mvex" -> children(b, s2, e2) { t3, s3, _ -> if (t3 == "trex") defaults[u32(b, s3 + 4)] = u32(b, s3 + 12) }
                    }
                }
            }
        }
        return InitInfo(webm = false, timescales = scales, defaultDurations = defaults, width = w, height = h, length = length)
    }

    private fun mp4Span(b: ByteArray, init: InitInfo): Span? {
        // A piece must open with a box a player starts segments with; otherwise it continues the last one.
        val first = box(b, 0, b.size) ?: return null
        if (first.second !in TOP) return null
        var start = Double.MAX_VALUE; var end = -1.0
        children(b, 0, b.size) { type, s, e ->
            if (type != "moof") return@children
            children(b, s, e) { t2, s2, e2 ->
                if (t2 != "traf") return@children
                var track = 0L; var defDur = 0L; var base = -1L; var total = 0L
                children(b, s2, e2) { t3, s3, _ ->
                    when (t3) {
                        "tfhd" -> {
                            val flags = u24(b, s3 + 1)
                            track = u32(b, s3 + 4)
                            var q = s3 + 8
                            if (flags and 0x1 != 0) q += 8
                            if (flags and 0x2 != 0) q += 4
                            if (flags and 0x8 != 0) defDur = u32(b, q)
                        }
                        "tfdt" -> base = if (b[s3].toInt() == 1) u64(b, s3 + 4) else u32(b, s3 + 4)
                        "trun" -> {
                            val flags = u24(b, s3 + 1)
                            val count = u32(b, s3 + 4).toInt()
                            var q = s3 + 8
                            if (flags and 0x1 != 0) q += 4
                            if (flags and 0x4 != 0) q += 4
                            val per = listOf(0x100, 0x200, 0x400, 0x800).count { flags and it != 0 } * 4
                            if (flags and 0x100 != 0) {
                                for (i in 0 until count) { if (q + 4 > b.size) break; total += u32(b, q); q += per }
                            } else total += count * (defDur.takeIf { it > 0 } ?: init.defaultDurations[track] ?: 0L)
                        }
                    }
                }
                val scale = init.timescales[track] ?: init.timescales.values.firstOrNull() ?: return@children
                if (base < 0) return@children
                start = minOf(start, base.toDouble() / scale)
                end = maxOf(end, (base + total).toDouble() / scale)
            }
        }
        if (start == Double.MAX_VALUE) return null
        return Span(start, end.takeIf { it > start })
    }

    // endregion

    // region WebM

    private const val SEGMENT = 0x18538067L
    private const val INFO = 0x1549A966L
    private const val TRACKS = 0x1654AE6BL
    private const val CLUSTER = 0x1F43B675L

    private fun webmInit(b: ByteArray): InitInfo {
        var scale = 1_000_000L; var w = 0; var h = 0; var length = b.size
        // EBML header, then Segment (often of unknown size) holding Info, Tracks… and later Clusters.
        val ebml = el(b, 0) ?: return InitInfo(webm = true)
        val seg = el(b, ebml.end.toInt().coerceAtMost(b.size)) ?: return InitInfo(webm = true)
        if (seg.id != SEGMENT) return InitInfo(webm = true)
        var p = seg.dataStart
        while (p < b.size) {
            val e = el(b, p) ?: break
            if (e.id == CLUSTER) { length = p; break }
            val end = e.end.coerceAtMost(b.size.toLong()).toInt()
            if (e.id == INFO) walk(b, e.dataStart, end) { c -> if (c.id == 0x2AD7B1L) scale = uint(b, c.dataStart, c.size.toInt()) }
            if (e.id == TRACKS) walk(b, e.dataStart, end) { entry ->
                if (entry.id == 0xAEL) walk(b, entry.dataStart, entry.end.toInt().coerceAtMost(end)) { c ->
                    if (c.id == 0xE0L) walk(b, c.dataStart, c.end.toInt().coerceAtMost(end)) { v ->
                        if (v.id == 0xB0L) w = maxOf(w, uint(b, v.dataStart, v.size.toInt()).toInt())
                        if (v.id == 0xBAL) h = maxOf(h, uint(b, v.dataStart, v.size.toInt()).toInt())
                    }
                }
            }
            if (e.unknownSize) break
            p = end
        }
        return InitInfo(webm = true, webmScaleNs = scale, width = w, height = h, length = length)
    }

    /** Every cluster from the start of [b] on (one append may hold the end of one and the start of the next). */
    private fun webmSpan(b: ByteArray, init: InitInfo): Span? {
        var first = -1.0; var last = -1.0
        var p = 0
        while (true) {
            val c = el(b, p) ?: break
            if (c.id != CLUSTER) break
            var tc = -1L; var maxRel = 0L
            val end = if (c.unknownSize) b.size else c.end.coerceAtMost(b.size.toLong()).toInt()
            walk(b, c.dataStart, end) { e ->
                when (e.id) {
                    0xE7L -> tc = uint(b, e.dataStart, e.size.toInt())
                    0xA3L -> maxRel = maxOf(maxRel, blockRel(b, e.dataStart))
                    0xA0L -> walk(b, e.dataStart, e.end.toInt().coerceAtMost(end)) { g -> if (g.id == 0xA1L) maxRel = maxOf(maxRel, blockRel(b, g.dataStart)) }
                }
            }
            if (tc >= 0) {
                val s = tc * init.webmScaleNs / 1e9
                if (first < 0) first = s
                last = maxOf(last, (tc + maxRel) * init.webmScaleNs / 1e9 + 0.02)
            }
            if (c.unknownSize || c.end >= b.size) break
            p = c.end.toInt()
        }
        return if (first < 0) null else Span(first, last)
    }

    private fun blockRel(b: ByteArray, p: Int): Long {
        val track = vint(b, p) ?: return 0
        val q = p + track.second
        if (q + 2 > b.size) return 0
        return ((b[q].toInt() shl 8) or (b[q + 1].toInt() and 0xFF)).toShort().toLong().coerceAtLeast(0)
    }

    private class El(val id: Long, val dataStart: Int, val size: Long, val unknownSize: Boolean) { val end get() = dataStart + size }

    private fun el(b: ByteArray, p: Int): El? {
        if (p >= b.size) return null
        val first = b[p].toInt() and 0xFF
        if (first == 0) return null
        val idLen = Integer.numberOfLeadingZeros(first) - 23
        if (idLen !in 1..4 || p + idLen > b.size) return null
        var id = 0L
        for (i in 0 until idLen) id = (id shl 8) or (b[p + i].toLong() and 0xFF)
        val (size, sl) = vint(b, p + idLen) ?: return null
        val unknown = size == (1L shl (7 * sl)) - 1
        return El(id, p + idLen + sl, if (unknown) (b.size - p - idLen - sl).toLong() else size, unknown)
    }

    private inline fun walk(b: ByteArray, from: Int, to: Int, f: (El) -> Unit) {
        var p = from
        while (p < to) {
            val e = el(b, p) ?: return
            f(e)
            if (e.unknownSize) return
            p = e.end.coerceAtMost(to.toLong()).toInt()
            if (e.size <= 0 && e.dataStart >= p) p = e.dataStart
        }
    }

    /** EBML variable-size integer: value and length in bytes. */
    private fun vint(b: ByteArray, p: Int): Pair<Long, Int>? {
        if (p >= b.size) return null
        val first = b[p].toInt() and 0xFF
        if (first == 0) return null
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (p + len > b.size) return null
        var v = (first and (0xFF shr len)).toLong()
        for (i in 1 until len) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
        return v to len
    }

    private fun uint(b: ByteArray, p: Int, n: Int): Long { var v = 0L; for (i in 0 until n.coerceAtMost(8)) if (p + i < b.size) v = (v shl 8) or (b[p + i].toLong() and 0xFF); return v }

    // endregion

    private fun u32(b: ByteArray, p: Int): Long = if (p + 4 > b.size) 0 else
        ((b[p].toLong() and 0xFF) shl 24) or ((b[p + 1].toLong() and 0xFF) shl 16) or ((b[p + 2].toLong() and 0xFF) shl 8) or (b[p + 3].toLong() and 0xFF)
    private fun u24(b: ByteArray, p: Int): Int = if (p + 3 > b.size) 0 else
        ((b[p].toInt() and 0xFF) shl 16) or ((b[p + 1].toInt() and 0xFF) shl 8) or (b[p + 2].toInt() and 0xFF)
    private fun u64(b: ByteArray, p: Int): Long = (u32(b, p) shl 32) or u32(b, p + 4)
}

/**
 * The recording's map: which pieces cover which seconds, in which quality. Hawk keeps every piece the player
 * appended (even twice, even in several qualities) and builds the file from the best piece for each moment.
 */
object HawkTimeline {

    /** One appended piece. [gen] is the setup it belongs to (a new quality or a new player = a new gen). */
    data class Piece(val gen: Int, val seq: Long, val start: Double?, val end: Double?, val bytes: Long)

    /** A setup's quality: taller picture first, then more bytes per second. */
    data class Quality(val height: Int, val bytesPerSec: Double)

    /** End of a piece whose own end is unknown: where the next piece of its quality starts. */
    fun withEnds(pieces: List<Piece>): List<Piece> {
        val byGen = pieces.filter { it.start != null }.groupBy { it.gen }.mapValues { (_, l) -> l.sortedBy { it.start } }
        return pieces.map { p ->
            if (p.start == null || p.end != null) p else {
                val list = byGen[p.gen].orEmpty()
                val i = list.indexOf(p)
                val next = list.getOrNull(i + 1)?.start
                val typical = list.zipWithNext { a, b -> b.start!! - a.start!! }.filter { it > 0 }.sorted().let { if (it.isEmpty()) 2.0 else it[it.size / 2] }
                p.copy(end = if (next != null && next > p.start) next else p.start + typical)
            }
        }
    }

    fun quality(pieces: List<Piece>, heights: Map<Int, Int>): Map<Int, Quality> = pieces.filter { it.start != null && it.end != null }.groupBy { it.gen }.mapValues { (gen, l) ->
        val secs = l.sumOf { (it.end!! - it.start!!).coerceAtLeast(0.0) }
        Quality(heights[gen] ?: 0, if (secs > 0) l.sumOf { it.bytes } / secs else 0.0)
    }

    private fun better(a: Quality?, b: Quality?): Boolean = when {
        a == null -> false
        b == null -> true
        a.height != b.height -> a.height > b.height
        else -> a.bytesPerSec > b.bytesPerSec * 1.15
    }

    /**
     * The pieces to write, in time order, without repeats: for each moment the best quality caught. Pieces without
     * any timing (a container Hawk cannot read) keep the order they came in.
     */
    fun choose(pieces: List<Piece>, heights: Map<Int, Int> = emptyMap()): List<Piece> {
        val untimed = pieces.filter { it.start == null }
        val timedAll = withEnds(pieces.filter { it.start != null })
        if (timedAll.isEmpty()) return untimed.sortedBy { it.seq }
        val q = quality(timedAll, heights)
        // Pieces of the same moment (a re-fetch, or another quality): the best one; the newest when equal.
        val slots = ArrayList<Piece>()
        for (p in timedAll.sortedWith(compareBy<Piece> { it.start }.thenBy { it.seq })) {
            val same = slots.indexOfLast { kotlin.math.abs(it.start!! - p.start!!) < 0.12 && kotlin.math.abs((it.end ?: 0.0) - (p.end ?: 0.0)) < 1.0 }
            if (same < 0) slots += p
            else {
                val o = slots[same]
                // Better quality wins; at equal quality the newer copy (a re-fetch is the same bytes, or fixes a cut one).
                if (better(q[p.gen], q[o.gen]) || (!better(q[o.gen], q[p.gen]) && p.seq > o.seq)) slots[same] = p
            }
        }
        // Walk the clock: at each point take, of the pieces that reach past it, the best quality; at equal quality the
        // one that simply goes on from here (no cut), then the one reaching furthest. So two qualities whose pieces
        // are cut at different seconds never take turns, and no second that some piece holds is left out.
        val sorted = slots.sortedBy { it.start }
        val active = ArrayList<Piece>()
        val out = ArrayList<Piece>()
        var cursor = sorted.first().start!!
        var next = 0
        while (true) {
            while (next < sorted.size && sorted[next].start!! <= cursor + 0.3) active += sorted[next++]
            active.removeAll { it.end!! <= cursor + 0.05 }
            if (active.isEmpty()) { if (next >= sorted.size) break; cursor = sorted[next].start!!; continue } // a hole
            val c = cursor
            val pick = active.reduce { a, b ->
                when {
                    better(q[a.gen], q[b.gen]) -> a
                    better(q[b.gen], q[a.gen]) -> b
                    (a.start!! >= c - 0.3) != (b.start!! >= c - 0.3) -> if (a.start!! >= c - 0.3) a else b
                    kotlin.math.abs(a.end!! - b.end!!) > 0.05 -> if (a.end!! > b.end!!) a else b
                    else -> if (a.seq >= b.seq) a else b
                }
            }
            active.remove(pick)
            // It starts back inside what is already chosen (the file is cut over to it there, see [runs]): pieces it
            // holds from their very start are left out.
            while (out.isNotEmpty() && out.last().start!! >= pick.start!! - 0.3) out.removeAt(out.size - 1)
            out += pick
            cursor = maxOf(cursor, pick.end!!)
        }
        return out
    }

    /** Joined stretches of time covered by [pieces]. */
    fun coverage(pieces: List<Piece>, joinGap: Double = 0.6): List<ClosedFloatingPointRange<Double>> {
        val spans = withEnds(pieces).filter { it.start != null && it.end != null }.map { it.start!! to it.end!! }.sortedBy { it.first }
        val out = ArrayList<ClosedFloatingPointRange<Double>>()
        for ((s, e) in spans) {
            val last = out.lastOrNull()
            if (last != null && s <= last.endInclusive + joinGap) out[out.size - 1] = last.start..maxOf(last.endInclusive, e)
            else out += s..e
        }
        return out
    }

    fun covered(ranges: List<ClosedFloatingPointRange<Double>>) = ranges.sumOf { it.endInclusive - it.start }

    /** Holes of at least [min] seconds between [from] and [to] (the video's length), given what is covered. */
    fun gaps(ranges: List<ClosedFloatingPointRange<Double>>, from: Double, to: Double, min: Double = 1.5): List<ClosedFloatingPointRange<Double>> {
        val out = ArrayList<ClosedFloatingPointRange<Double>>()
        var p = from
        for (r in ranges.sortedBy { it.start }) {
            if (r.start - p >= min) out += p..r.start
            p = maxOf(p, r.endInclusive)
        }
        if (to - p >= min) out += p..to
        return out
    }

    /** Stretches where only a lower quality than the best one caught was written (worth fetching again). */
    fun lowQuality(chosen: List<Piece>, heights: Map<Int, Int>, min: Double = 2.0): List<ClosedFloatingPointRange<Double>> {
        val best = chosen.maxOfOrNull { heights[it.gen] ?: 0 } ?: return emptyList()
        if (best == 0) return emptyList()
        val low = chosen.filter { (heights[it.gen] ?: 0) in 1 until best && it.start != null && it.end != null }
        return coverage(low, 0.6).filter { it.endInclusive - it.start >= min }
    }

    /**
     * Consecutive chosen pieces of one setup that follow each other in time: each run becomes one file. A jump (a hole,
     * or a piece that starts back inside the last one) starts a new run, because a file is read as one unbroken stretch
     * and only a run's start is placed on the recording's clock.
     */
    fun runs(chosen: List<Piece>): List<List<Piece>> {
        val out = ArrayList<MutableList<Piece>>()
        for (p in chosen) {
            val prev = out.lastOrNull()?.last()
            val follows = prev != null && prev.gen == p.gen &&
                (prev.end == null || p.start == null || kotlin.math.abs(p.start - prev.end) <= 0.3)
            if (follows) out.last() += p else out += mutableListOf(p)
        }
        return out
    }
}
