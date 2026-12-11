package com.kaivoflow.feature.browser.automation

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.kaivoflow.core.browser.BrowserTab
import com.kaivoflow.core.browser.Recording
import com.kaivoflow.core.browser.RecordingRules
import com.kaivoflow.core.browser.RpaAction
import com.kaivoflow.core.browser.RpaRunLog
import com.kaivoflow.core.browser.RpaStep
import com.kaivoflow.core.browser.ScheduleKind
import com.kaivoflow.feature.browser.data.BrowserJson
import com.kaivoflow.feature.browser.data.PasswordStore
import com.kaivoflow.feature.browser.engine.BrowserEngine
import com.kaivoflow.feature.browser.scripts.RpaScripts
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Saved recordings, in `files/browser/recordings.json`. */
@Singleton
class RecordingStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val file = File(context.filesDir, "browser/recordings.json")
    private val serializer = ListSerializer(Recording.serializer())
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Recording>> = _items.asStateFlow()

    fun get(id: String) = _items.value.firstOrNull { it.id == id }
    fun save(r: Recording) = change { list -> if (list.any { it.id == r.id }) list.map { if (it.id == r.id) r else it } else list + r }
    fun delete(id: String) = change { it.filterNot { r -> r.id == id } }
    fun duplicate(id: String) { get(id)?.let { save(it.copy(id = UUID.randomUUID().toString(), name = it.name + " (copy)", runs = emptyList(), lastRun = 0, schedule = it.schedule.copy(kind = ScheduleKind.Off))) } }

    private fun change(t: (List<Recording>) -> List<Recording>) {
        _items.update(t)
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(BrowserJson.encodeToString(serializer, _items.value))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
        RpaAlarm.set(context, _items.value)
    }

    private fun load(): List<Recording> = runCatching { if (file.exists()) BrowserJson.decodeFromString(serializer, file.readText()) else emptyList() }.getOrDefault(emptyList())
}

/** What the runner is doing, for the progress bar over the page. */
data class RunState(val recordingId: String, val name: String, val step: Int, val total: Int, val title: String, val tabId: String, val background: Boolean, val error: String? = null)

/**
 * Plays recordings back in a tab: opens the start page, waits for pages to load, finds each element (selector,
 * then XPath, then text, retrying until the timeout), glows it and acts. Works in a visible tab or a hidden one
 * for scheduled runs.
 */
@Singleton
class RpaRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: BrowserEngine,
    private val store: RecordingStore,
    private val passwords: PasswordStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<RunState?>(null)
    val state: StateFlow<RunState?> = _state.asStateFlow()
    private var job: Job? = null

    fun stop() { job?.cancel(); job = null; _state.value = null }

    /**
     * Runs [recording] in [tabId] (a visible tab), or in a hidden tab when [tabId] is null. [onDone] gets the log.
     */
    fun run(recording: Recording, tabId: String?, onDone: (RpaRunLog) -> Unit = {}): Job {
        job?.cancel()
        val hidden = tabId == null
        val id = tabId ?: "rpa-" + UUID.randomUUID().toString().take(8)
        val started = System.currentTimeMillis()
        val extracted = mutableListOf<String>()
        val j = scope.launch {
            var log: RpaRunLog
            try {
                if (hidden) engine.obtain(BrowserTab(id = id, url = recording.startUrl, openedAt = started, lastActiveAt = started))
                repeat(recording.repeat.coerceIn(1, 100)) { round ->
                    progress(recording, id, hidden, 0, "Opening ${recording.startUrl}")
                    if (round > 0 || !hidden) navigate(id, recording.startUrl)
                    waitForLoad(id, 30_000)
                    recording.steps.forEachIndexed { i, step ->
                        progress(recording, id, hidden, i + 1, step.title)
                        val result = runStep(id, step, recording)
                        if (result.first == "ok") { if (step.action == RpaAction.Extract && result.second.isNotBlank()) extracted += result.second }
                        else if (!step.optional) error("Step ${i + 1} (${step.title}): " + if (result.first == "notfound") "element not found" else result.second)
                        delay(recording.stepDelayMs.coerceIn(0, 10_000))
                    }
                }
                log = RpaRunLog(System.currentTimeMillis(), true, "Finished ${recording.steps.size} steps", extracted, System.currentTimeMillis() - started)
            } catch (e: CancellationException) {
                log = RpaRunLog(System.currentTimeMillis(), false, "Stopped", extracted, System.currentTimeMillis() - started)
            } catch (e: Throwable) {
                log = RpaRunLog(System.currentTimeMillis(), false, e.message ?: "Failed", extracted, System.currentTimeMillis() - started)
                _state.update { it?.copy(error = log.message) }
            }
            store.get(recording.id)?.let { store.save(it.withRun(log)) }
            if (hidden) engine.destroy(id)
            if (_state.value?.error == null) _state.value = null else { delay(4_000); _state.value = null }
            onDone(log)
        }
        job = j
        return j
    }

    private fun progress(r: Recording, tab: String, hidden: Boolean, step: Int, title: String) {
        _state.value = RunState(r.id, r.name, step, r.steps.size, title, tab, hidden)
    }

    private fun navigate(tabId: String, url: String) { engine.load(tabId, url) }

    private suspend fun waitForLoad(tabId: String, timeoutMs: Long) {
        delay(300)
        withTimeoutOrNull(timeoutMs) { while (engine.isLoading(tabId) || engine.peek(tabId) == null) delay(200) }
        delay(400)
    }

    private suspend fun eval(tabId: String, js: String): String {
        val d = CompletableDeferred<String?>()
        engine.evaluate(tabId, js) { d.complete(it) }
        val raw = withTimeoutOrNull(10_000) { d.await() }
        return runCatching { if (raw != null && raw.startsWith("\"")) JSONTokener(raw).nextValue() as String else raw.orEmpty() }.getOrDefault("")
    }

    /** Returns (status, text). */
    private suspend fun runStep(tabId: String, step: RpaStep, r: Recording): Pair<String, String> {
        when (step.action) {
            RpaAction.Open -> { navigate(tabId, step.url); waitForLoad(tabId, 30_000); return "ok" to "" }
            RpaAction.Wait -> { delay(step.waitMs.coerceIn(0, 600_000)); return "ok" to "" }
            RpaAction.Back -> { engine.peek(tabId)?.goBack(); waitForLoad(tabId, 20_000); return "ok" to "" }
            RpaAction.Reload -> { engine.peek(tabId)?.reload(); waitForLoad(tabId, 30_000); return "ok" to "" }
            RpaAction.Download -> { engine.peek(tabId)?.loadUrl(step.url); delay(1_000); return "ok" to "" }
            else -> Unit
        }
        val value = if (step.fromVault) {
            val host = com.kaivoflow.core.browser.UrlResolver.hostOf(engine.urlOf(tabId))
            passwords.forHost(host).firstOrNull()?.password ?: return "error" to "no saved password for ${host ?: "this site"}"
        } else step.value
        val deadline = System.currentTimeMillis() + r.timeoutSec.coerceIn(1, 120) * 1000L
        var last: Pair<String, String> = "notfound" to ""
        while (System.currentTimeMillis() < deadline) {
            val o = runCatching { JSONObject(eval(tabId, RpaScripts.exec(step, value))) }.getOrNull()
            last = (o?.optString("status") ?: "error") to (o?.optString("text") ?: "")
            if (last.first != "notfound") break
            delay(500)
        }
        // A tap or Enter may start loading a new page: let it finish before the next step.
        if (last.first == "ok" && (step.action == RpaAction.Click || step.action == RpaAction.Key)) { delay(500); if (engine.isLoading(tabId)) waitForLoad(tabId, 30_000) }
        return last
    }
}

/** The one alarm for the next scheduled automation. */
object RpaAlarm {
    const val EXTRA_ID = "recording"
    fun set(context: Context, items: List<Recording>) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val next = RecordingRules.nextAlarm(items, System.currentTimeMillis())
        val pi = PendingIntent.getBroadcast(context, 91, Intent(context, RpaAlarmReceiver::class.java).putExtra(EXTRA_ID, next?.first), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (next == null) { am.cancel(pi); return }
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.second, pi)
            else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.second, pi)
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface RpaEntryPoint {
    fun runner(): RpaRunner
    fun recordings(): RecordingStore
}

/** A scheduled automation is due: run it in the background service. */
class RpaAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(RpaAlarm.EXTRA_ID) ?: return
        runCatching { ContextCompat.startForegroundService(context, Intent(context, RpaService::class.java).putExtra(RpaAlarm.EXTRA_ID, id)) }
    }
}

/** Runs scheduled automations in a hidden tab, with a notification while it works and one with the result. */
class RpaService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(RpaAlarm.EXTRA_ID)
        val ep = EntryPointAccessors.fromApplication(applicationContext, RpaEntryPoint::class.java)
        val rec = id?.let { ep.recordings().get(it) }
        channel()
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Running automation").setContentText(rec?.name ?: "").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(77, n)
        if (rec == null) { stopSelf(); return START_NOT_STICKY }
        ep.runner().run(rec, null) { log ->
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(rec.id.hashCode(), Notification.Builder(this, CHANNEL).setSmallIcon(if (log.ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                .setContentTitle((if (log.ok) "Done: " else "Failed: ") + rec.name)
                .setContentText(log.message + if (log.extracted.isNotEmpty()) " · " + log.extracted.first().take(80) else "")
                .setStyle(Notification.BigTextStyle().bigText(log.message + "\n" + log.extracted.joinToString("\n").take(1500)))
                .setAutoCancel(true).build())
            RpaAlarm.set(applicationContext, ep.recordings().items.value)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Browser automations", NotificationManager.IMPORTANCE_LOW))
    }

    private companion object { const val CHANNEL = "kaivo_browser_rpa" }
}
