package com.kaivoflow.feature.browser.plugins

import android.content.Context
import com.kaivoflow.core.browser.BearInfo
import com.kaivoflow.core.browser.BearParser
import com.kaivoflow.core.browser.PluginId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 🐻 Bear: asks yt-dlp what video sits behind a page and in which qualities. The download itself then runs on
 * KaivoFlow's own engine (many connections, resumable, in the downloads list), which is faster than yt-dlp's.
 * The browser's own cookies and user agent are handed over, so signed-in pages work without exporting cookies.
 */
@Singleton
class Bear @Inject constructor(
    @ApplicationContext private val context: Context,
    private val plugins: PluginManager,
) {
    val ready: Boolean get() = plugins.isInstalled(PluginId.Bear)

    /** Runs yt-dlp on [url]. [playlist] lists a playlist's videos instead of reading only the one. */
    suspend fun look(url: String, cookies: String?, userAgent: String?, referer: String?, playlist: Boolean = false): BearInfo = withContext(Dispatchers.IO) {
        if (!ready) throw IOException("Install Bear first (Plugins)")
        val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
        val cookieFile = File(context.cacheDir, "bear-cookies.txt")
        val args = ArrayList<String>()
        args += listOf("--no-cache-dir", "-J", "--no-warnings", "--no-progress")
        args += if (playlist) listOf("--flat-playlist", "--yes-playlist") else listOf("--no-playlist")
        File(plugins.pythonDir, "libqjs.so").takeIf { it.exists() }?.let { args += listOf("--js-runtimes", "quickjs:${it.path}") }
        if (!cookies.isNullOrBlank() && host.isNotEmpty()) {
            cookieFile.writeText(BearParser.cookieFile(host, cookies))
            args += listOf("--cookies", cookieFile.path)
        }
        userAgent?.takeIf { it.isNotBlank() }?.let { args += listOf("--user-agent", it) }
        referer?.takeIf { it.startsWith("http") }?.let { args += listOf("--referer", it) }
        if (plugins.isInstalled(PluginId.FFmpeg)) args += listOf("--ffmpeg-location", File(plugins.ffmpegDir, "libffmpeg.so").path)
        args += url
        try {
            val (code, out, err) = run(args)
            if (code != 0 || out.isBlank()) throw IOException(cleanError(err) ?: "Bear found no video on this page")
            BearParser.parse(out, ffmpeg = plugins.isInstalled(PluginId.FFmpeg))
        } finally {
            cookieFile.delete()
        }
    }

    /** yt-dlp's version, to show on the Plugins page and check the install works. */
    suspend fun version(): String? = withContext(Dispatchers.IO) { runCatching { run(listOf("--version")).second.trim() }.getOrNull()?.takeIf { it.isNotBlank() } }

    private suspend fun run(args: List<String>): Triple<Int, String, String> {
        val py = plugins.pythonDir
        val boot = File(plugins.root, "boot.py").apply { writeText(BOOT) }
        val cmd = listOf(plugins.linker, File(py, "libpython.so").path, boot.path, plugins.root.path, plugins.linker, plugins.ytDlpFile.path) + args
        val pb = ProcessBuilder(cmd).directory(plugins.homeDir)
        pb.environment().apply {
            put("PYTHONHOME", File(py, "usr").path)
            put("LD_LIBRARY_PATH", listOfNotNull(File(py, "usr/lib").path, File(plugins.ffmpegDir, "usr/lib").takeIf { it.exists() }?.path).joinToString(":"))
            put("SSL_CERT_FILE", File(py, "usr/etc/tls/cert.pem").path)
            put("HOME", plugins.homeDir.path)
            put("TMPDIR", context.cacheDir.path)
            put("LANG", "C.UTF-8")
            put("PYTHONIOENCODING", "utf-8")
        }
        val process = pb.start()
        return try {
            runInterruptible {
                val err = StringBuilder()
                // When the look is cancelled the process is closed under this reader; that must not take the app down.
                val errThread = Thread { runCatching { process.errorStream.bufferedReader().forEachLine { if (err.length < 20_000) err.appendLine(it) } } }.apply { isDaemon = true; start() }
                val out = process.inputStream.bufferedReader().readText()
                if (!process.waitFor(3, TimeUnit.MINUTES)) { process.destroyForcibly(); throw IOException("Bear took too long") }
                errThread.join(2_000)
                Triple(process.exitValue(), out, err.toString())
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    /** yt-dlp's last ERROR line, without its long help links. */
    private fun cleanError(err: String): String? = err.lineSequence().lastOrNull { it.startsWith("ERROR:") }
        ?.removePrefix("ERROR:")?.trim()?.substringBefore(" See  https")?.substringBefore(". Use --cookies")?.takeIf { it.isNotBlank() }

    companion object {
        /**
         * Starts yt-dlp inside Python. Android 10+ lets an app run its own downloaded programs only through the system
         * loader, so any helper yt-dlp starts from the plugins folder (QuickJS for YouTube, FFmpeg) is started that way.
         */
        private val BOOT = """
            import sys, subprocess, runpy
            _root, _linker, _ytdlp = sys.argv[1], sys.argv[2], sys.argv[3]
            _init = subprocess.Popen.__init__
            def _popen(self, args, *a, **k):
                if isinstance(args, (list, tuple)) and args and str(args[0]).startswith(_root):
                    args = [_linker] + [str(x) for x in args]
                return _init(self, args, *a, **k)
            subprocess.Popen.__init__ = _popen
            sys.argv = ['yt-dlp'] + sys.argv[4:]
            runpy.run_path(_ytdlp, run_name='__main__')
        """.trimIndent()
    }
}
