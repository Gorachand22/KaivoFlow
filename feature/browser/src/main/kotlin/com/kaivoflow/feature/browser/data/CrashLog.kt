package com.kaivoflow.feature.browser.data

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * A local crash log: when the app dies, the reason is written to a file on this phone (never sent anywhere).
 * Next time the browser opens it says so and offers to share the report, if the person wants to.
 */
object CrashLog {
    private const val FILE = "browser/last-crash.txt"
    private const val SEEN = "browser/last-crash.seen"
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val text = buildString {
            append("KaivoFlow ").append(version ?: "?").append(" · Android ").append(Build.VERSION.RELEASE).append(" (").append(Build.VERSION.SDK_INT).append(")")
            append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append("Time: ").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())).append('\n')
            append("Thread: ").append(thread.name).append("\n\n")
            append(trace.take(24_000))
        }
        File(context.filesDir, FILE).apply { parentFile?.mkdirs() }.writeText(text)
    }

    /** The report of a crash the person has not been told about yet (null: none). Marks it as told. */
    fun takeUnseen(context: Context): String? {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return null
        val seen = File(context.filesDir, SEEN)
        if (seen.exists() && seen.lastModified() >= f.lastModified()) return null
        runCatching { seen.writeText("1"); seen.setLastModified(System.currentTimeMillis()) }
        return runCatching { f.readText() }.getOrNull()
    }

    fun clear(context: Context) {
        File(context.filesDir, FILE).delete()
        File(context.filesDir, SEEN).delete()
    }
}
