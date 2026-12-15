package com.kaivoflow.feature.browser.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Makes one playable file out of downloaded tracks, or moves a file into another container for real (not just a
 * new name). Tries the cheapest way that works:
 * 1. the phone's own muxer (copies the tracks, seconds even for big files: MP4 with H.264/H.265 + AAC, WebM),
 * 2. the FFmpeg plugin when installed (copies any codec into MP4 / MKV),
 * 3. Media3 Transformer (re-encodes what the container cannot hold, e.g. VP9 into H.264 or AC-3 into AAC).
 */
@androidx.annotation.OptIn(UnstableApi::class)
object MediaJoin {

    enum class Way(val label: String) { Copied("copied"), Ffmpeg("copied with FFmpeg"), Converted("converted") }

    /** What the result is and how it was made. [ext] is "mp4" or "webm". */
    data class Result(val ext: String, val way: Way)

    /** Joins [video] (its picture) and [audio] (its sound; null = keep [video]'s own) into [out]. */
    suspend fun join(context: Context, video: MediaMux.Source, audio: MediaMux.Source?, out: File, mp4Only: Boolean = false): Result {
        val sources = listOfNotNull(video, audio)
        // 1. Built-in copy.
        runCatching { withContext(Dispatchers.IO) { MediaMux.join(context, sources, out, mp4Only) } }
            .onSuccess { return Result(it, Way.Copied) }
        // 2. FFmpeg copy (it needs plain files).
        if (Ffmpeg.available(context)) {
            val temps = ArrayList<File>()
            val ok = runCatching {
                val v = asFile(context, video, temps)
                val a = audio?.let { asFile(context, it, temps) }
                val target = File(out.path + ".mp4")
                Ffmpeg.join(context, v, a, target)
                out.delete(); target.renameTo(out)
            }
            temps.forEach { it.delete() }
            if (ok.isSuccess) return Result("mp4", Way.Ffmpeg)
        }
        // 3. Re-encode on the phone's hardware.
        convertJoin(context, video.uri(), audio?.uri(), out)
        return Result("mp4", Way.Converted)
    }

    private fun MediaMux.Source.uri(): Uri = uri ?: Uri.fromFile(File(path!!))

    private suspend fun asFile(context: Context, s: MediaMux.Source, temps: MutableList<File>): String = withContext(Dispatchers.IO) {
        s.path?.takeIf { File(it).canRead() }?.let { return@withContext it }
        val f = File(context.cacheDir, "join/ff-${System.nanoTime()}").also { it.parentFile?.mkdirs(); temps += it }
        context.contentResolver.openInputStream(s.uri!!)!!.use { input -> f.outputStream().use { input.copyTo(it, 1 shl 20) } }
        f.path
    }

    /**
     * Joins stretches recorded in different qualities into one H.264 + AAC MP4: [video] parts one after another
     * (each scaled to the tallest part's height), [audio] parts one after another alongside.
     */
    suspend fun concat(context: Context, video: List<File>, audio: List<File>, out: File) = withContext(Dispatchers.Main) {
        out.delete()
        val tallest = video.maxOfOrNull { f ->
            runCatching {
                val ex = android.media.MediaExtractor().apply { setDataSource(f.path) }
                try { (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    ?.getInteger(android.media.MediaFormat.KEY_HEIGHT) ?: 0 } finally { ex.release() }
            }.getOrDefault(0)
        } ?: 0
        fun item(f: File, removeAudio: Boolean, removeVideo: Boolean) = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(f)))
            .setRemoveAudio(removeAudio).setRemoveVideo(removeVideo)
            .apply { if (!removeVideo && tallest > 0) setEffects(androidx.media3.transformer.Effects(emptyList(), listOf(androidx.media3.effect.Presentation.createForHeight(tallest)))) }
            .build()
        val sequences = ArrayList<EditedMediaItemSequence>()
        if (video.isNotEmpty()) sequences += EditedMediaItemSequence(video.map { item(it, removeAudio = audio.isNotEmpty(), removeVideo = false) })
        if (audio.isNotEmpty()) sequences += EditedMediaItemSequence(audio.map { item(it, removeAudio = false, removeVideo = true) })
        val composition = Composition.Builder(sequences).build()
        suspendCancellableCoroutine { cont ->
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(Unit) }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()
            cont.invokeOnCancellation { runCatching { transformer.cancel() }; out.delete() }
            transformer.start(composition, out.path)
        }
    }

    /** Transformer: the picture of [video] with the sound of [audio], as H.264 + AAC MP4. */
    private suspend fun convertJoin(context: Context, video: Uri, audio: Uri?, out: File) = withContext(Dispatchers.Main) {
        out.delete()
        val composition = if (audio == null) {
            Composition.Builder(EditedMediaItemSequence(EditedMediaItem.Builder(MediaItem.fromUri(video)).build())).build()
        } else {
            Composition.Builder(
                EditedMediaItemSequence(EditedMediaItem.Builder(MediaItem.fromUri(video)).setRemoveAudio(true).build()),
                EditedMediaItemSequence(EditedMediaItem.Builder(MediaItem.fromUri(audio)).setRemoveVideo(true).build()),
            ).build()
        }
        suspendCancellableCoroutine { cont ->
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(Unit) }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()
            cont.invokeOnCancellation { runCatching { transformer.cancel() }; out.delete() }
            transformer.start(composition, out.path)
        }
    }

    /** What a file really is inside, from its first bytes: "mkv", "webm", "mp4", "ts", "flv", "avi" or null. */
    fun sniff(context: Context, s: MediaMux.Source): String? = runCatching {
        val head = ByteArray(64)
        val n = (s.path?.let { File(it).inputStream() } ?: context.contentResolver.openInputStream(s.uri!!))!!.use { it.read(head) }
        when {
            n >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() ->
                if (String(head, 0, n, Charsets.ISO_8859_1).contains("webm")) "webm" else "mkv"
            n >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "moov", "mdat", "free", "wide") -> "mp4"
            n >= 1 && head[0] == 0x47.toByte() -> "ts"
            n >= 3 && String(head, 0, 3, Charsets.ISO_8859_1) == "FLV" -> "flv"
            n >= 12 && String(head, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(head, 8, 4, Charsets.ISO_8859_1) == "AVI " -> "avi"
            else -> null
        }
    }.getOrNull()
}
