package com.kaivoflow.feature.browser.media

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The FFmpeg plugin, when installed: copies tracks into any container (VP9 + AAC into MP4, anything into MKV)
 * without re-encoding. The binary runs through the system linker, as Android does not run files from app data.
 */
object Ffmpeg {
    private fun root(context: Context) = File(context.filesDir, "plugins")
    private fun dir(context: Context) = File(root(context), "ffmpeg")
    private val linker = if (Build.SUPPORTED_ABIS.firstOrNull().orEmpty().contains("64")) "/system/bin/linker64" else "/system/bin/linker"

    fun available(context: Context) = File(dir(context), "libffmpeg.so").exists()

    /** Runs ffmpeg with [args]; throws with its last error line when it fails. */
    suspend fun run(context: Context, args: List<String>, timeoutMin: Long = 30) = withContext(Dispatchers.IO) {
        val ff = dir(context)
        val py = File(root(context), "python")
        val pb = ProcessBuilder(listOf(linker, File(ff, "libffmpeg.so").path, "-hide_banner", "-nostdin", "-loglevel", "error") + args)
            .directory(context.cacheDir).redirectErrorStream(true)
        pb.environment().apply {
            // FFmpeg's own libraries, and the shared ones that ship with the Python runtime when it is there.
            put("LD_LIBRARY_PATH", listOf(File(ff, "usr/lib"), File(py, "usr/lib")).filter { it.exists() }.joinToString(":") { it.path })
            put("HOME", context.cacheDir.path)
            put("TMPDIR", context.cacheDir.path)
        }
        val process = pb.start()
        try {
            runInterruptible {
                val out = process.inputStream.bufferedReader().readText()
                if (!process.waitFor(timeoutMin, TimeUnit.MINUTES)) throw IOException("FFmpeg took too long")
                if (process.exitValue() != 0) throw IOException("FFmpeg: " + (out.lines().lastOrNull { it.isNotBlank() } ?: "failed (${process.exitValue()})"))
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    /** Copies the first picture of [video] and the first sound of [audio] (or of [video]) into [out], untouched. */
    suspend fun join(context: Context, video: String, audio: String?, out: File) {
        out.delete()
        val args = ArrayList<String>()
        args += listOf("-y", "-i", video)
        if (audio != null) args += listOf("-i", audio)
        args += listOf("-map", "0:v:0?", "-map", if (audio != null) "1:a:0?" else "0:a?", "-c", "copy")
        // MP4 players want the index first; subtitles that MP4 cannot hold are dropped rather than failing.
        if (out.name.endsWith(".mp4") || out.name.endsWith(".m4a")) args += listOf("-movflags", "+faststart")
        args += out.path
        run(context, args)
    }
}
