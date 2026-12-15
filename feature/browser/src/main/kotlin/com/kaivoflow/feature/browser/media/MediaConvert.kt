package com.kaivoflow.feature.browser.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What a finished video can be turned into. */
enum class ConvertPreset(val label: String, val detail: String, val ext: String) {
    PlayEverywhere("MP4 · plays everywhere", "H.264 + AAC: opens in every gallery, player and app", "mp4"),
    Smaller720("MP4 · 720p (smaller)", "Same video at 720p, usually a third of the size", "mp4"),
    Smaller480("MP4 · 480p (smallest)", "For sending on chat apps", "mp4"),
    AudioOnly("Audio only · M4A", "Just the sound, as AAC", "m4a"),
}

/**
 * Re-encodes with Media3 Transformer on the phone's hardware encoders. Slower than [MediaMux] (every frame is
 * decoded and encoded again) but changes what [MediaMux] cannot: the codec, the size, or dropping the picture.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object MediaConvert {

    /** Converts [input] into [out]; [onProgress] gets 0..100. Runs Transformer on the main thread as it requires. */
    suspend fun convert(context: Context, input: Uri, preset: ConvertPreset, out: File, onProgress: (Int) -> Unit) = coroutineScope {
        out.delete()
        withContext(Dispatchers.Main) {
            val item = EditedMediaItem.Builder(MediaItem.fromUri(input))
                .setRemoveVideo(preset == ConvertPreset.AudioOnly)
                .setEffects(
                    Effects(
                        emptyList(),
                        when (preset) {
                            ConvertPreset.Smaller720 -> listOf(Presentation.createForHeight(720))
                            ConvertPreset.Smaller480 -> listOf(Presentation.createForHeight(480))
                            else -> emptyList()
                        },
                    ),
                )
                .build()
            val holder = ProgressHolder()
            lateinit var transformer: Transformer
            val ticker = launch {
                while (true) {
                    delay(500)
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                }
            }
            try {
                suspendCancellableCoroutine { cont ->
                    transformer = Transformer.Builder(context)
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
                    transformer.start(item, out.path)
                }
            } finally {
                ticker.cancel()
            }
        }
    }
}
