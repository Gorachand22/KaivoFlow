package com.kaivoflow.core.work.alwayson

import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.kaivoflow.core.engine.alwayson.PhoneEventSparks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * The Engine's phone-event sources (MacroDroid-style Sparks): broadcast receivers for charger, screen, airplane mode, apps
 * installed, ringer, Do Not Disturb, dark mode and calls; a default-network callback; the accelerometer for shake; and a
 * usage-stats poll for "app opened". Each exists only while a live Spark of its kind does, and every event goes to
 * [DeviceEvents.phone], which writes the Inbox row (persist first, dedupe, evidence).
 */
class PhoneEventSources(
    private val context: Context,
    private val events: DeviceEvents,
) {
    private var scope: CoroutineScope? = null
    private val receivers = HashMap<String, BroadcastReceiver>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var shakeListener: SensorEventListener? = null
    private var appPoll: Job? = null

    @Volatile private var shakeNeed = 2.5
    private var lastShakeAt = 0L
    private var lastNight: Boolean? = null
    private var lastAirplane: Boolean? = null
    private var callState = TelephonyManager.CALL_STATE_IDLE
    private var callRang = false
    private var callAnswered = false
    private var lastOnline: Boolean? = null

    fun start(scope: CoroutineScope) { this.scope = scope }

    /** What is armed right now, by Spark type. */
    fun active(type: String): Boolean = when (type) {
        PhoneEventSparks.NETWORK -> networkCallback != null
        PhoneEventSparks.SHAKE -> shakeListener != null
        PhoneEventSparks.APP_LAUNCH -> appPoll?.isActive == true
        else -> type in receivers
    }

    /** Registers the sources [wanted] needs and drops the rest. [shakeThreshold] is the lightest shake any Spark accepts. */
    fun refresh(wanted: Set<String>, shakeThreshold: Double) {
        shakeNeed = shakeThreshold
        toggle(PhoneEventSparks.POWER, wanted, IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) }) { i ->
            val connected = i.action == Intent.ACTION_POWER_CONNECTED
            emit(PhoneEventSparks.POWER, mapOf("event" to if (connected) "connected" else "disconnected"), i.action ?: "")
        }
        toggle(PhoneEventSparks.SCREEN, wanted, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        }) { i ->
            val event = when (i.action) { Intent.ACTION_SCREEN_ON -> "on"; Intent.ACTION_SCREEN_OFF -> "off"; else -> "unlocked" }
            emit(PhoneEventSparks.SCREEN, mapOf("event" to event), event)
        }
        toggle(PhoneEventSparks.AIRPLANE, wanted, IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED)) { i ->
            val on = i.getBooleanExtra("state", false)
            if (lastAirplane == on) return@toggle
            lastAirplane = on
            emit(PhoneEventSparks.AIRPLANE, mapOf("event" to if (on) "on" else "off", "enabled" to on), "$on")
        }
        toggle(PhoneEventSparks.APP_INSTALL, wanted, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }) { i ->
            val pkg = i.data?.schemeSpecificPart ?: return@toggle
            val replacing = i.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            val event = when (i.action) {
                Intent.ACTION_PACKAGE_REPLACED -> "updated"
                Intent.ACTION_PACKAGE_ADDED -> if (replacing) return@toggle else "installed"
                else -> "removed"
            }
            emit(PhoneEventSparks.APP_INSTALL, mapOf("event" to event, "packageName" to pkg), "$event:$pkg")
        }
        toggle(PhoneEventSparks.RINGER, wanted, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION)) { i ->
            val mode = when (i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                AudioManager.RINGER_MODE_NORMAL -> "normal"
                else -> return@toggle
            }
            emit(PhoneEventSparks.RINGER, mapOf("mode" to mode), mode)
        }
        toggle(PhoneEventSparks.DND, wanted, IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)) { _ ->
            val filter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter ?: return@toggle
            val on = filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            val name = when (filter) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms"
                NotificationManager.INTERRUPTION_FILTER_NONE -> "total_silence"
                else -> "off"
            }
            emit(PhoneEventSparks.DND, mapOf("event" to if (on) "on" else "off", "filter" to name), name)
        }
        toggle(PhoneEventSparks.DARK_MODE, wanted, IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED)) { _ ->
            val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            if (lastNight == null) { lastNight = night; return@toggle }
            if (lastNight == night) return@toggle
            lastNight = night
            emit(PhoneEventSparks.DARK_MODE, mapOf("event" to if (night) "on" else "off"), "$night")
        }
        if (PhoneEventSparks.DARK_MODE in wanted && lastNight == null) {
            lastNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        val callAllowed = ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        toggle(PhoneEventSparks.CALL, if (callAllowed) wanted else wanted - PhoneEventSparks.CALL, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)) { i -> onCall(i) }

        if (PhoneEventSparks.NETWORK in wanted) registerNetwork() else unregisterNetwork()
        if (PhoneEventSparks.SHAKE in wanted) registerShake() else unregisterShake()
        if (PhoneEventSparks.APP_LAUNCH in wanted && usageAccess()) startAppPoll() else stopAppPoll()
    }

    fun stop() {
        receivers.values.forEach { runCatching { context.unregisterReceiver(it) } }
        receivers.clear()
        unregisterNetwork(); unregisterShake(); stopAppPoll()
        scope = null
    }

    /** True when the person granted usage access (needed to see which app is on screen). */
    fun usageAccess(): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    // ---- plumbing ----

    private fun emit(type: String, payload: Map<String, Any?>, key: String) {
        val s = scope ?: return
        s.launch { events.phone(type, payload, key) }
    }

    private fun toggle(type: String, wanted: Set<String>, filter: IntentFilter, onEvent: (Intent) -> Unit) {
        val has = type in receivers
        if (type in wanted && !has) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) = onEvent(intent)
            }
            // System broadcasts: exported is required for some (package, phone state) on API 33+.
            runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED) }
                .onSuccess { receivers[type] = receiver }
        } else if (type !in wanted && has) {
            receivers.remove(type)?.let { runCatching { context.unregisterReceiver(it) } }
        }
    }

    // ---- calls: RINGING -> OFFHOOK -> IDLE is answered then ended; RINGING -> IDLE is missed; OFFHOOK first is outgoing ----

    private fun onCall(i: Intent) {
        val state = when (i.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> TelephonyManager.CALL_STATE_RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> TelephonyManager.CALL_STATE_OFFHOOK
            TelephonyManager.EXTRA_STATE_IDLE -> TelephonyManager.CALL_STATE_IDLE
            else -> return
        }
        @Suppress("DEPRECATION")
        val number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
        val event = when {
            state == TelephonyManager.CALL_STATE_RINGING && callState == TelephonyManager.CALL_STATE_IDLE -> { callRang = true; callAnswered = false; "incoming" }
            state == TelephonyManager.CALL_STATE_OFFHOOK && callState == TelephonyManager.CALL_STATE_RINGING -> { callAnswered = true; "answered" }
            state == TelephonyManager.CALL_STATE_OFFHOOK && callState == TelephonyManager.CALL_STATE_IDLE -> { callRang = false; callAnswered = true; "outgoing" }
            state == TelephonyManager.CALL_STATE_IDLE && callState != TelephonyManager.CALL_STATE_IDLE ->
                if (callRang && !callAnswered) "missed" else "ended"
            else -> null
        }
        // Android sends each state twice (once with the number); report each change once.
        if (state == callState && event == null) return
        callState = state
        if (event != null) emit(PhoneEventSparks.CALL, mapOf("event" to event, "number" to number), "$event:${System.currentTimeMillis() / 2000}")
    }

    // ---- network ----

    private fun registerNetwork() {
        if (networkCallback != null) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
                val type = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    else -> "other"
                }
                if (lastOnline == true) return
                lastOnline = true
                emit(PhoneEventSparks.NETWORK, mapOf("event" to "online", "type" to type, "metered" to !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)), "online:$type")
            }

            override fun onLost(network: Network) {
                if (cm.activeNetwork != null) return
                if (lastOnline == false) return
                lastOnline = false
                emit(PhoneEventSparks.NETWORK, mapOf("event" to "offline", "type" to "none"), "offline")
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
    }

    private fun unregisterNetwork() {
        val cb = networkCallback ?: return
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        networkCallback = null
        lastOnline = null
    }

    // ---- shake: acceleration well above gravity, at most once every 1.5 seconds ----

    private fun registerShake() {
        if (shakeListener != null) return
        val sm = context.getSystemService(SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
                val g = sqrt((x * x + y * y + z * z).toDouble()) / SensorManager.GRAVITY_EARTH
                val now = System.currentTimeMillis()
                if (g >= shakeNeed && now - lastShakeAt > 1_500) {
                    lastShakeAt = now
                    emit(PhoneEventSparks.SHAKE, mapOf("force" to (kotlin.math.round(g * 10) / 10)), "$now")
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)) shakeListener = listener
    }

    private fun unregisterShake() {
        val l = shakeListener ?: return
        runCatching { context.getSystemService(SensorManager::class.java)?.unregisterListener(l) }
        shakeListener = null
    }

    // ---- app opened/closed: the foreground app from usage events, checked every 2 seconds ----

    private fun startAppPoll() {
        if (appPoll?.isActive == true) return
        val s = scope ?: return
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return
        appPoll = s.launch {
            var current: String? = null
            var since = System.currentTimeMillis() - 5_000
            while (isActive) {
                val now = System.currentTimeMillis()
                runCatching {
                    val evs = usm.queryEvents(since, now)
                    val e = UsageEvents.Event()
                    var latest: String? = null
                    while (evs.hasNextEvent()) {
                        evs.getNextEvent(e)
                        @Suppress("DEPRECATION")
                        val resumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) e.eventType == UsageEvents.Event.ACTIVITY_RESUMED
                        else e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                        if (resumed) latest = e.packageName
                    }
                    if (latest != null && latest != current) {
                        current?.let { emit(PhoneEventSparks.APP_LAUNCH, mapOf("event" to "closed", "packageName" to it), "closed:$it:$now") }
                        emit(PhoneEventSparks.APP_LAUNCH, mapOf("event" to "opened", "packageName" to latest), "opened:$latest:$now")
                        current = latest
                    }
                }
                since = now
                // No app can open while the screen is off, so the check slows down there. Events since the last
                // check are still read, because [since] only moves forward after a read.
                val screenOn = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
                delay(if (screenOn) 2_000 else 10_000)
            }
        }
    }

    private fun stopAppPoll() {
        appPoll?.cancel()
        appPoll = null
    }
}
