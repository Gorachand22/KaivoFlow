package com.kaivoflow.feature.browser.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kaivoflow.core.browser.PageDiff
import com.kaivoflow.core.browser.PageWatch
import com.kaivoflow.feature.browser.BrowserLinks
import com.kaivoflow.feature.browser.download.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Page monitor: the watched pages, kept in one small file, checked in the background by [PageWatchWorker]
 * (WorkManager, only on a network, battery-friendly) with a notification when the readable text changes.
 */
object PageWatches {
    private const val FILE = "browser/watches.json"
    private const val WORK = "kaivo_page_watch"
    private const val CHANNEL = "browser_page_watch"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ser = ListSerializer(PageWatch.serializer())
    private val _all = MutableStateFlow<List<PageWatch>>(emptyList())
    val all: StateFlow<List<PageWatch>> = _all.asStateFlow()
    @Volatile private var loaded = false

    private fun file(context: Context) = File(context.filesDir, FILE)

    @Synchronized fun load(context: Context): List<PageWatch> {
        if (!loaded) {
            _all.value = runCatching { json.decodeFromString(ser, file(context).readText()) }.getOrDefault(emptyList())
            loaded = true
        }
        return _all.value
    }

    @Synchronized private fun save(context: Context, list: List<PageWatch>) {
        _all.value = list
        runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(json.encodeToString(ser, list))
            tmp.renameTo(f)
        }
    }

    @Synchronized fun update(context: Context, change: (List<PageWatch>) -> List<PageWatch>) {
        // Re-read so a check that ran in the worker meanwhile is not overwritten.
        loaded = false
        save(context, change(load(context)))
    }

    fun add(context: Context, url: String, title: String, focus: String, everyMinutes: Int): PageWatch {
        val w = PageWatch(UUID.randomUUID().toString(), url, title.ifBlank { url }, focus.trim(), everyMinutes.coerceAtLeast(15))
        update(context) { list -> list.filterNot { it.url == url && it.focus == w.focus } + w }
        schedule(context)
        checkNow(context)
        return w
    }

    fun remove(context: Context, id: String) {
        update(context) { list -> list.filterNot { it.id == id } }
        schedule(context)
    }

    fun markSeen(context: Context) = update(context) { list -> list.map { it.copy(unseen = false) } }

    /** Keeps one periodic job (at the shortest interval anyone asked for) while something is watched. */
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        val list = load(context)
        if (list.isEmpty()) { wm.cancelUniqueWork(WORK); return }
        val every = list.minOf { it.everyMinutes }.toLong().coerceAtLeast(15)
        val req = PeriodicWorkRequestBuilder<PageWatchWorker>(every, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(WORK)
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun checkNow(context: Context) {
        WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<PageWatchWorker>().setInputData(androidx.work.workDataOf("force" to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
        )
    }

    /** Fetches [w] once and returns it updated (the first check only records the starting text). */
    internal fun check(w: PageWatch): PageWatch {
        val now = System.currentTimeMillis()
        return runCatching {
            val req = Request.Builder().url(w.url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml")
                .build()
            val html = Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                r.body?.string().orEmpty().take(3_000_000)
            }
            val text = PageDiff.focused(PageDiff.visibleText(html), w.focus).take(20_000)
            if (text.isEmpty() && w.focus.isNotBlank()) return@runCatching w.copy(lastChecked = now, error = "\"${w.focus}\" is no longer on the page")
            if (w.lastChecked == 0L || w.lastText.isEmpty()) return@runCatching w.copy(lastText = text, lastChecked = now, error = "")
            val change = PageDiff.summary(w.lastText, text)
            if (change.isEmpty()) w.copy(lastChecked = now, error = "")
            else w.copy(lastText = text, lastChecked = now, changedAt = now, lastChange = change, unseen = true, error = "")
        }.getOrElse { e -> w.copy(lastChecked = now, error = e.message?.take(120) ?: "Couldn't load") }
    }

    internal fun notifyChanged(context: Context, w: PageWatch) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Page changes", NotificationManager.IMPORTANCE_DEFAULT))
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        val open = launch.setAction(Intent.ACTION_VIEW).putExtra(BrowserLinks.EXTRA_URL, w.url).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(context, w.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Changed: ${w.title}")
            .setContentText(w.lastChange)
            .setStyle(NotificationCompat.BigTextStyle().bigText(w.lastChange))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(w.id.hashCode(), n) }
    }
}

/** Checks every page that is due (or all of them, for "Check now") and notifies about the ones that changed. */
class PageWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val force = inputData.getBoolean("force", false)
        val now = System.currentTimeMillis()
        val due = PageWatches.load(applicationContext).filter { force || now - it.lastChecked >= it.everyMinutes * 60_000L - 60_000L }
        for (w in due) {
            val checked = PageWatches.check(w)
            PageWatches.update(applicationContext) { list -> list.map { if (it.id == w.id) checked.copy(unseen = checked.unseen || it.unseen) else it } }
            if (checked.changedAt != w.changedAt) PageWatches.notifyChanged(applicationContext, checked)
        }
        Result.success()
    }
}
