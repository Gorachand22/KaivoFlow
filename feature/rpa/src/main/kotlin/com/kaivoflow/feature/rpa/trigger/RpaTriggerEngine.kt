package com.kaivoflow.feature.rpa.trigger

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.kaivoflow.core.rpa.actions.FlowLookup
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.trigger.PhoneEvent
import com.kaivoflow.core.rpa.trigger.RpaTrigger
import com.kaivoflow.core.rpa.trigger.TriggerEvent
import com.kaivoflow.core.rpa.trigger.TriggerKinds
import com.kaivoflow.core.rpa.trigger.TriggerMatcher
import com.kaivoflow.core.rpa.trigger.TriggerSchedule
import com.kaivoflow.feature.rpa.data.RpaFlowStore
import com.kaivoflow.feature.rpa.device.AndroidDevicePort
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** One automatic run, for the Triggers pane's history. */
@Serializable
data class RpaAutoRun(val flowId: String, val flowName: String, val trigger: String, val startedAt: Long, val endedAt: Long = 0, val result: String = "Running", val error: String = "")

/** Notifications seen recently (for Wait for notification), newest last; kept in memory only. */
object NotificationBuffer {
    private val items = ArrayDeque<TriggerEvent.Notification>()
    @Synchronized fun add(n: TriggerEvent.Notification) { items.addLast(n); while (items.size > 100) items.removeFirst() }
    @Synchronized fun since(wallMs: Long): List<TriggerEvent.Notification> = items.filter { it.at >= wallMs }
}

/**
 * Starts RPA flows by themselves when their triggers fire. Events come from the app's notification listener and
 * SMS receiver (through the Engine's read-only tap, connected in the app module), the accessibility service (apps
 * opening), alarms (schedules) and phone broadcasts (charger, battery, unlock, headphones).
 *
 * Runs happen in the background on this process (kept alive by the system-bound listener and accessibility
 * services). One run per flow at a time: a trigger that fires while its flow is still running is skipped and
 * noted in the history, so a flow can't pile up runs (or start itself in a loop through its own notifications).
 */
@Singleton
class RpaTriggerEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: RpaFlowStore,
    private val device: AndroidDevicePort,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val lastStart = ConcurrentHashMap<String, Long>()
    private val historyFile = File(context.filesDir, "rpa/autoruns.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val _history = MutableStateFlow(loadHistory())
    /** The latest automatic runs, newest first. */
    val history: StateFlow<List<RpaAutoRun>> = _history.asStateFlow()
    private var receiverOn = false
    private var lastApp: String? = null
    @Volatile private var started = false

    /** Called once at app start: schedules alarms, listens for phone events, and follows flow changes. */
    fun start() {
        if (started) return
        started = true
        current = this
        scope.launch { store.flows.collect { flows -> refresh(flows) } }
    }

    private fun triggers(flows: List<RpaFlow>) = flows.flatMap { f -> f.triggers.filter { it.enabled }.map { f to it } }

    /** Re-arms schedules and phone-event listening for the flows as they are now. */
    private fun refresh(flows: List<RpaFlow>) {
        val all = triggers(flows)
        val schedules = all.filter { it.second.kind == TriggerKinds.SCHEDULE }
        schedules.forEach { (f, t) -> schedule(f, t) }
        // Schedules turned off, removed or in deleted flows: their alarms go too.
        val now = schedules.map { (f, t) -> f.id to t.id }.toSet()
        (armed - now).forEach { (flowId, triggerId) -> context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(flowId, triggerId)) }
        armed.clear(); armed.addAll(now)
        val wantPhone = all.any { it.second.kind == TriggerKinds.PHONE }
        if (wantPhone && !receiverOn) registerPhoneReceiver()
    }

    // region Events in

    fun onNotification(app: String, title: String, text: String, postedAt: Long, ongoing: Boolean) {
        if (app == context.packageName) return
        val e = TriggerEvent.Notification(app, device.appLabel(app), title, text, postedAt, ongoing)
        NotificationBuffer.add(e)
        fire(e)
    }

    fun onSms(sender: String, body: String, at: Long) = fire(TriggerEvent.Sms(sender, body, at))

    /** From the accessibility service: an app's window came to the front. */
    fun onAppOnScreen(app: String) {
        if (app == lastApp || app == context.packageName || app == "com.android.systemui") { lastApp = app; return }
        lastApp = app
        fire(TriggerEvent.AppOpened(app, device.appLabel(app), System.currentTimeMillis()))
    }

    fun onAlarm(flowId: String, triggerId: String) {
        val flow = store.get(flowId) ?: return
        val t = flow.triggers.firstOrNull { it.id == triggerId && it.enabled } ?: return
        startRun(flow, t, TriggerEvent.Scheduled(triggerId, System.currentTimeMillis()))
        schedule(flow, t)
    }

    private fun fire(e: TriggerEvent) {
        if (!started) return
        triggers(store.flows.value).filter { (_, t) -> TriggerMatcher.matches(t, e) }.forEach { (f, t) -> startRun(f, t, e) }
    }

    // endregion

    // region Running

    private fun describe(t: RpaTrigger): String = com.kaivoflow.core.rpa.run.StepSummary.plain(com.kaivoflow.core.rpa.model.RpaStep(t.id, t.kind, t.params))

    private fun startRun(flow: RpaFlow, t: RpaTrigger, e: TriggerEvent) {
        val now = System.currentTimeMillis()
        // The same event can arrive twice (notification updates): ignore repeats within 3 seconds.
        if (now - (lastStart[flow.id + t.id] ?: 0) < 3_000) return
        lastStart[flow.id + t.id] = now
        if (!running.add(flow.id)) {
            record(RpaAutoRun(flow.id, flow.name, describe(t), now, now, "Skipped", "It was still running from an earlier trigger."))
            return
        }
        val entry = RpaAutoRun(flow.id, flow.name, describe(t), now)
        record(entry)
        scope.launch {
            var result = entry
            try {
                val lookup = FlowLookup { id -> store.get(id) }
                val r = RpaRun(flow, initialVariables = mapOf("Trigger" to TriggerMatcher.value(e)), flows = lookup, device = device)
                r.start()
                var steps = 0
                while (!r.isDone && steps++ < MAX_STEPS) {
                    val o = r.executeNext()
                    (o?.retryInMs ?: o?.pollInMs ?: o?.waitMs?.takeIf { it > 0 })?.let { delay(it) }
                    if (flow.runDelayMs > 0) delay(flow.runDelayMs.toLong())
                }
                if (!r.isDone) r.stop()
                result = entry.copy(endedAt = System.currentTimeMillis(), result = if (r.state == RunState.Finished) "Done" else if (r.state == RunState.Failed) "Failed" else "Stopped",
                    error = r.lastError?.message.orEmpty())
            } catch (x: Throwable) {
                result = entry.copy(endedAt = System.currentTimeMillis(), result = "Failed", error = x.message ?: x.javaClass.simpleName)
            } finally {
                runCatching { device.keepScreenOn(false) }
                runCatching { device.blockTouches(false) }
                running.remove(flow.id)
                replace(entry, result)
            }
        }
    }

    private fun record(r: RpaAutoRun) { _history.update { (listOf(r) + it).take(HISTORY) }; saveHistory() }
    private fun replace(old: RpaAutoRun, new: RpaAutoRun) { _history.update { list -> list.map { if (it == old) new else it } }; saveHistory() }

    private fun loadHistory(): List<RpaAutoRun> = runCatching { json.decodeFromString(ListSerializer(RpaAutoRun.serializer()), historyFile.readText()) }.getOrDefault(emptyList())
    private fun saveHistory() { runCatching { historyFile.parentFile?.mkdirs(); historyFile.writeText(json.encodeToString(ListSerializer(RpaAutoRun.serializer()), _history.value)) } }

    // endregion

    // region Schedules

    /** Schedules with an alarm set now (flow id, trigger id). */
    private val armed = HashSet<Pair<String, String>>()

    private fun alarmIntent(flowId: String, triggerId: String): PendingIntent = PendingIntent.getBroadcast(context, (flowId + triggerId).hashCode(),
        Intent(context, RpaAlarmReceiver::class.java).putExtra(EXTRA_FLOW, flowId).putExtra(EXTRA_TRIGGER, triggerId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(flow: RpaFlow, t: RpaTrigger) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmIntent(flow.id, t.id)
        val at = TriggerSchedule.next(t, System.currentTimeMillis()) ?: return am.cancel(pi)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    // endregion

    // region Phone events

    private fun registerPhoneReceiver() {
        receiverOn = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_HEADSET_PLUG)
        }
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val now = System.currentTimeMillis()
                val battery = c.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                val detail = mapOf("Battery" to RpaValue.Num(battery.toDouble()))
                val event = when (i.action) {
                    Intent.ACTION_POWER_CONNECTED -> PhoneEvent.ChargerConnected
                    Intent.ACTION_POWER_DISCONNECTED -> PhoneEvent.ChargerDisconnected
                    Intent.ACTION_BATTERY_LOW -> PhoneEvent.BatteryLow
                    Intent.ACTION_USER_PRESENT -> PhoneEvent.Unlocked
                    Intent.ACTION_HEADSET_PLUG -> if (isInitialStickyBroadcast) return else if (i.getIntExtra("state", 0) == 1) PhoneEvent.HeadphonesIn else PhoneEvent.HeadphonesOut
                    else -> return
                }
                fire(TriggerEvent.Phone(event, now, detail))
            }
        }, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    // endregion

    companion object {
        const val EXTRA_FLOW = "flow"
        const val EXTRA_TRIGGER = "trigger"
        private const val MAX_STEPS = 200_000
        private const val HISTORY = 50
        /** For components the system creates (the accessibility service, alarm receivers). */
        @Volatile var current: RpaTriggerEngine? = null
            private set
    }
}

/** A schedule trigger's alarm went off. */
class RpaAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val flow = intent.getStringExtra(RpaTriggerEngine.EXTRA_FLOW) ?: return
        val trigger = intent.getStringExtra(RpaTriggerEngine.EXTRA_TRIGGER) ?: return
        // The app's start-up (Application.onCreate) has created the engine by the time a receiver runs.
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                var engine = RpaTriggerEngine.current
                var waited = 0
                while (engine == null && waited < 5000) { delay(100); waited += 100; engine = RpaTriggerEngine.current }
                engine?.onAlarm(flow, trigger)
            } finally { pending.finish() }
        }
    }
}
