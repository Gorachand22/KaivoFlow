package com.kaivoflow.feature.browser.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

/**
 * Joins and re-wraps media without re-encoding: the pictures and sound are copied as they are into a new container,
 * so it takes seconds and loses nothing. Used to join a site's separate video and sound files, to turn stream
 * pieces (.ts) into a normal MP4, and by Hawk to join what it recorded.
 */
object MediaMux {

    /** One input: a file path or a content:// address. */
    class Source(val path: String? = null, val uri: Uri? = null) {
        fun open(context: Context): MediaExtractor = MediaExtractor().also { ex ->
            if (uri != null) ex.setDataSource(context, uri, null) else ex.setDataSource(path!!)
        }
    }

    /**
     * Copies every video and audio track of [sources] into [out]. Takes the first video track found and the first
     * audio track found (so a video-only file plus a sound-only file become one video with sound).
     * WebM when the tracks are VP8/VP9/Opus/Vorbis, MP4 otherwise. Returns the container's extension.
     */
    fun join(context: Context, sources: List<Source>, out: File, mp4Only: Boolean = false): String {
        val extractors = sources.map { it.open(context) }
        try {
            data class Pick(val ex: MediaExtractor, val index: Int, val format: MediaFormat)
            val picks = ArrayList<Pick>()
            for (kind in listOf("video/", "audio/")) {
                run found@{
                    extractors.forEach { ex ->
                        for (i in 0 until ex.trackCount) {
                            val f = ex.getTrackFormat(i)
                            if (f.getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true) { picks += Pick(ex, i, f); return@found }
                        }
                    }
                }
            }
            if (picks.isEmpty()) error("No video or sound found to join")
            val mimes = picks.map { it.format.getString(MediaFormat.KEY_MIME).orEmpty() }
            val webm = mimes.all { it in WEBM_MIMES }
            if (webm && mp4Only) error("These tracks only fit WebM")
            out.delete()
            val muxer = MediaMuxer(out.path, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val tracks = picks.map { muxer.addTrack(it.format) }
                // Keep the source's rotation so phone videos stay upright.
                picks.firstOrNull { it.format.containsKey("rotation-degrees") }?.let { runCatching { muxer.setOrientationHint(it.format.getInteger("rotation-degrees")) } }
                muxer.start()
                val buffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
                val info = MediaCodec.BufferInfo()
                // Each track gets its own reader so samples can be written in time order (interleaved).
                val readers = picks.mapIndexed { n, pick ->
                    val ex = if (picks.count { it.ex === pick.ex } > 1 && n > 0) sources[extractors.indexOf(pick.ex)].open(context) else pick.ex
                    ex.selectTrack(pick.index)
                    ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    ex
                }
                val firstUs = LongArray(readers.size) { readers[it].sampleTime.coerceAtLeast(0) }
                // Streams rarely start at zero: shift every track by the earliest start so they stay in step.
                val base = firstUs.minOrNull() ?: 0L
                val done = BooleanArray(readers.size)
                // A recording stitched from pieces can repeat a sample or jump back; B-frames legitimately come a little
                // out of order, so only exact repeats and big jumps back are dropped.
                val maxUs = LongArray(readers.size) { -1 }
                val recent = Array(readers.size) { java.util.ArrayDeque<Long>() }
                try {
                    while (true) {
                        var next = -1
                        for (n in readers.indices) if (!done[n] && (next < 0 || readers[n].sampleTime < readers[next].sampleTime)) next = n
                        if (next < 0) break
                        val ex = readers[next]
                        buffer.clear()
                        val size = ex.readSampleData(buffer, 0)
                        if (size < 0) { done[next] = true; continue }
                        val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        val t = (ex.sampleTime - base).coerceAtLeast(0)
                        val seen = recent[next]
                        if (t !in seen && t > maxUs[next] - 1_000_000) {
                            info.set(0, size, t, flags)
                            muxer.writeSampleData(tracks[next], buffer, info)
                            maxUs[next] = maxOf(maxUs[next], t)
                            seen.addLast(t); if (seen.size > 64) seen.removeFirst()
                        }
                        if (!ex.advance()) done[next] = true
                    }
                } finally {
                    readers.forEach { r -> if (extractors.none { it === r }) runCatching { r.release() } }
                }
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
            }
            return if (webm) "webm" else "mp4"
        } finally {
            extractors.forEach { runCatching { it.release() } }
        }
    }

    private val WEBM_MIMES = setOf("video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9", "audio/opus", "audio/vorbis")

    /**
     * Joins stretches of one stream recorded in different qualities ([video] runs one after another, [audio] runs
     * alongside; empty [audio] = the sound inside the video runs) into [out] by copying, never re-encoding: seconds
     * for a full movie, flat memory, any length. The picture track takes the tallest stretch's setup; every keyframe
     * of a stretch with another setup carries its own (H.264 / H.265 parameter sets in the frame, as HLS players do
     * when they switch quality), so it plays and seeks right. VP8 / VP9 frames carry their size themselves.
     * Returns the extension; throws when the stretches can't share one track (different codecs).
     */
    /**
     * One stretch: a file and where it starts on the recording's clock (seconds). Needed because Android's extractor
     * ignores a fragment's own start time (tfdt) and reads every file as if it began at 0.
     */
    class Stretch(val file: File, val startSec: Double?)

    fun joinRuns(context: Context, video: List<Stretch>, audio: List<Stretch>, out: File): String {
        val chains = ArrayList<Chain>()
        try {
            if (video.isNotEmpty()) Chain(context, video, "video/").takeIf { it.usable }?.let { chains += it }
            Chain(context, audio.ifEmpty { video }, "audio/").takeIf { it.usable }?.let { chains += it }
            if (chains.isEmpty()) error("No video or sound found to join")
            val webm = chains.all { it.mime in WEBM_MIMES }
            out.delete()
            val muxer = MediaMuxer(out.path, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val tracks = chains.map { muxer.addTrack(it.trackFormat) }
                muxer.start()
                var buffer = ByteBuffer.allocateDirect(4 shl 20)
                val info = MediaCodec.BufferInfo()
                val base = chains.minOf { it.firstUs }
                while (true) {
                    var next = -1
                    for (n in chains.indices) if (!chains[n].done && (next < 0 || chains[n].time < chains[next].time)) next = n
                    if (next < 0) break
                    val c = chains[next]
                    val need = c.sampleSize() + c.prefixFor().size
                    if (need > buffer.capacity()) buffer = ByteBuffer.allocateDirect(need + (1 shl 20))
                    buffer.clear()
                    val size = c.read(buffer)
                    if (size > 0 && c.keep()) {
                        info.set(0, size, (c.time - base).coerceAtLeast(0), if (c.sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(tracks[next], buffer, info)
                        c.wrote()
                    }
                    c.advance()
                }
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
            }
            return if (webm) "webm" else "mp4"
        } finally {
            chains.forEach { it.close() }
        }
    }

    /** One track read across several files in order, as if it were one. */
    private class Chain(@Suppress("unused") private val context: Context, stretches: List<Stretch>, kind: String) {
        private class Run(val file: File, val track: Int, val format: MediaFormat, val startUs: Long?)
        private val runs: List<Run> = stretches.mapNotNull { st ->
            val f = st.file
            runCatching {
                val ex = MediaExtractor().apply { setDataSource(f.path) }
                try { (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true }?.let { Run(f, it, ex.getTrackFormat(it), st.startSec?.let { s -> (s * 1e6).toLong() }) } }
                finally { ex.release() }
            }.getOrNull()
        }
        val usable = runs.isNotEmpty() && runs.map { it.format.getString(MediaFormat.KEY_MIME) }.distinct().size == 1
        val mime: String = runs.firstOrNull()?.format?.getString(MediaFormat.KEY_MIME).orEmpty()
        /** The tallest stretch's setup names the track; for sound, the first one's. */
        val trackFormat: MediaFormat = (runs.maxByOrNull { if (it.format.containsKey(MediaFormat.KEY_HEIGHT)) it.format.getInteger(MediaFormat.KEY_HEIGHT) else 0 } ?: runs.firstOrNull())?.format ?: MediaFormat()
        private val trackSetup = setupOf(trackFormat)
        private var at = -1
        private var ex: MediaExtractor? = null
        private var prefix = ByteArray(0)
        /** Added to this stretch's own sample times to put them on the recording's clock. */
        private var shift = 0L
        /** Where the next stretch starts on the recording's clock: this one stops there (the later one takes over). */
        private var cutUs = Long.MAX_VALUE
        var done = false; private set
        var time = 0L; private set
        var sync = false; private set
        private var maxUs = Long.MIN_VALUE
        private val recent = java.util.ArrayDeque<Long>()
        val firstUs: Long

        init { nextRun(); firstUs = if (done) Long.MAX_VALUE else time }

        private fun nextRun() {
            ex?.release(); ex = null
            while (++at < runs.size) {
                val r = runs[at]
                val e = runCatching { MediaExtractor().apply { setDataSource(r.file.path); selectTrack(r.track) } }.getOrNull() ?: continue
                if (e.sampleTime < 0) { e.release(); continue }
                // Its first sample sits at its start on the recording's clock; without one it follows the last.
                shift = (r.startUs ?: if (maxUs == Long.MIN_VALUE) e.sampleTime else maxUs + 20_000) - e.sampleTime
                // Only cut when the next one really starts later: one that starts at or before this one is not a takeover.
                cutUs = runs.getOrNull(at + 1)?.startUs?.takeIf { it > e.sampleTime + shift } ?: Long.MAX_VALUE
                ex = e
                // A stretch with a setup other than the track's carries its own in each keyframe.
                val setup = setupOf(r.format)
                prefix = if (mime.startsWith("video/") && setup.isNotEmpty() && !setup.contentEquals(trackSetup)) setup else ByteArray(0)
                load(); return
            }
            done = true
        }
        private fun load() {
            val e = ex ?: return
            time = e.sampleTime + shift; sync = e.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            // Reached the next stretch's start: what is left here is in the next one too. Leaving the tail out (in decode
            // order) never breaks a picture; the next stretch opens on a keyframe.
            if (time >= cutUs - 1_000) nextRun()
        }
        fun sampleSize(): Int = ex?.sampleSize?.toInt()?.coerceAtLeast(0) ?: 0
        fun prefixFor(): ByteArray = if (sync) prefix else ByteArray(0)
        fun read(buf: ByteBuffer): Int {
            val e = ex ?: return -1
            val pre = prefixFor()
            buf.put(pre)
            val n = e.readSampleData(buf, pre.size)
            return if (n < 0) -1 else n + pre.size
        }
        /** Stretches overlap a little where they meet: repeats and big jumps back are left out (B-frames may come a bit out of order). */
        fun keep(): Boolean = time !in recent && (maxUs == Long.MIN_VALUE || time > maxUs - 1_000_000) && (time > maxUs || mime.startsWith("video/"))
        fun wrote() { maxUs = maxOf(maxUs, time); recent.addLast(time); if (recent.size > 64) recent.removeFirst() }
        fun advance() { val e = ex ?: return; if (e.advance()) load() else nextRun() }
        fun close() { ex?.release(); ex = null }

        companion object {
            /** H.264 / H.265 parameter sets as the extractor gives them (start-code form), empty for other codecs. */
            fun setupOf(f: MediaFormat): ByteArray {
                val m = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (m != MediaFormat.MIMETYPE_VIDEO_AVC && m != MediaFormat.MIMETYPE_VIDEO_HEVC) return ByteArray(0)
                val o = java.io.ByteArrayOutputStream()
                for (k in listOf("csd-0", "csd-1", "csd-2")) f.getByteBuffer(k)?.let { b -> val d = b.duplicate().apply { rewind() }; val a = ByteArray(d.remaining()); d.get(a); o.write(a) }
                return o.toByteArray()
            }
        }
    }

    /** Copies [file] over a finished download's bytes (content:// or a path), replacing them. */
    fun copyOver(context: Context, file: File, contentUri: String?, path: String?) {
        if (contentUri != null) {
            context.contentResolver.openOutputStream(Uri.parse(contentUri), "wt")!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
        } else {
            file.copyTo(File(path!!), overwrite = true)
        }
    }
}
