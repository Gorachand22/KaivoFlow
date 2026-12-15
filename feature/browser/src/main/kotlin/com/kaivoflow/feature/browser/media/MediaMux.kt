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

    /** Copies [file] over a finished download's bytes (content:// or a path), replacing them. */
    fun copyOver(context: Context, file: File, contentUri: String?, path: String?) {
        if (contentUri != null) {
            context.contentResolver.openOutputStream(Uri.parse(contentUri), "wt")!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
        } else {
            file.copyTo(File(path!!), overwrite = true)
        }
    }
}
