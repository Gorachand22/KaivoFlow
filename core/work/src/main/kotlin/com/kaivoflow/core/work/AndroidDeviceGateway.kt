package com.kaivoflow.core.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kaivoflow.core.nodes.DeviceGateway
import com.kaivoflow.core.nodes.UserFileStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Android implementation of the device Steps.
 *
 * Every operation re-checks its permission at call time: a user can revoke SMS or notification
 * access at any moment, and a Flow must fail with a clear message rather than crashing the process.
 */
@Singleton
class AndroidDeviceGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : DeviceGateway {

    override suspend fun sendNotification(title: String, body: String, channel: String, deepLink: String?) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channelId = when (channel) {
            "quiet" -> CHANNEL_QUIET
            "urgent" -> CHANNEL_URGENT
            else -> CHANNEL_DEFAULT
        }
        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                when (channelId) {
                    CHANNEL_QUIET -> "Quiet results"
                    CHANNEL_URGENT -> "Urgent alerts"
                    else -> "Flow results"
                },
                when (channelId) {
                    CHANNEL_QUIET -> NotificationManager.IMPORTANCE_LOW
                    CHANNEL_URGENT -> NotificationManager.IMPORTANCE_HIGH
                    else -> NotificationManager.IMPORTANCE_DEFAULT
                },
            )
        )
        val intent = deepLink?.let { link ->
            Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pending = intent?.let {
            android.app.PendingIntent.getActivity(
                context, System.currentTimeMillis().toInt(), it,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .apply { pending?.let { setContentIntent(it) } }
            .build()
        manager.notify(System.currentTimeMillis().toInt(), notification)
    }

    override suspend fun askOnPhone(title: String, message: String, options: List<String>, timeoutMs: Long): String? {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_URGENT, "Urgent alerts", NotificationManager.IMPORTANCE_HIGH))
        val (id, answer) = PhoneQuestions.open()
        val notifId = id.hashCode()
        val builder = NotificationCompat.Builder(context, CHANNEL_URGENT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setOngoing(true)
            .setAutoCancel(true)
        options.take(3).forEachIndexed { i, option ->
            val tap = Intent(context, PhoneQuestionReceiver::class.java)
                .setAction(PhoneQuestionReceiver.ACTION)
                .putExtra(PhoneQuestionReceiver.EXTRA_ID, id)
                .putExtra(PhoneQuestionReceiver.EXTRA_ANSWER, option)
                .putExtra(PhoneQuestionReceiver.EXTRA_NOTIFICATION, notifId)
            val pi = android.app.PendingIntent.getBroadcast(
                context, notifId * 4 + i, tap,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, option, pi)
        }
        manager.notify(notifId, builder.build())
        return try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { answer.await() }
        } finally {
            PhoneQuestions.close(id)
            manager.cancel(notifId)
        }
    }

    override suspend fun sendSms(to: String, body: String, simSlot: Int?) = withContext(Dispatchers.IO) {
        if (!isSmsPermissionGranted()) throw IllegalStateException("SMS permission is not granted")
        @Suppress("DEPRECATION")
        val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java).createForSubscriptionId(
                simSlot?.let { slot -> runCatching { slot }.getOrDefault(0) } ?: 0
            )
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        val parts = manager.divideMessage(body)
        if (parts.size > 1) {
            manager.sendMultipartTextMessage(to, null, parts, null, null)
        } else {
            manager.sendTextMessage(to, null, body, null, null)
        }
    }

    override suspend fun copyToClipboard(text: String) = withContext(Dispatchers.Main) {
        val manager = context.getSystemService(ClipboardManager::class.java)
        manager.setPrimaryClip(ClipData.newPlainText("KaivoFlow", text))
    }

    override suspend fun openUrlOrApp(uri: String, packageName: String?) = withContext(Dispatchers.Main) {
        val intent = if (packageName != null) {
            context.packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    override suspend fun speak(text: String, language: String) {
        // TextToSpeech needs its own init callback; bridging it to a suspend function keeps the
        // Step executor clean and guarantees we do not speak before the engine is ready.
        val tts = suspendCancellableCoroutine<TextToSpeech?> { continuation ->
            var engine: TextToSpeech? = null
            engine = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) continuation.resume(engine) else continuation.resume(null)
            }
        } ?: return

        try {
            tts.language = runCatching { Locale.forLanguageTag(language) }.getOrDefault(Locale.getDefault())
            withContext(Dispatchers.Main) {
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kaivoflow-${System.currentTimeMillis()}")
            }
            // Give the engine a moment to finish before releasing it.
            kotlinx.coroutines.delay((text.length * 55L).coerceIn(600, 15_000))
        } finally {
            runCatching { tts.stop() }
            runCatching { tts.shutdown() }
        }
    }

    override suspend fun writeFile(fileName: String, content: String): String = withContext(Dispatchers.IO) {
        userFiles.write(fileName, content)
    }

    override suspend fun readFile(fileName: String): String? = withContext(Dispatchers.IO) {
        userFiles.read(fileName)
    }

    override suspend fun vibrate(pattern: List<Long>): Unit = withContext(Dispatchers.Main) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
        val timings = pattern.ifEmpty { listOf(120L) }.toLongArray()
        runCatching {
            vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
        }
        Unit
    }

    override suspend fun isNotificationAccessGranted(): Boolean {
        val enabled = android.provider.Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ).orEmpty()
        return enabled.contains(context.packageName)
    }

    override suspend fun isSmsPermissionGranted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    override suspend fun getBatteryStatus(): Map<String, Any?> = withContext(Dispatchers.IO) {
        val filter = android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryStatus = context.registerReceiver(null, filter)
        val level = batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percentage = if (level >= 0 && scale > 0) (level * 100) / scale else level
        val status = batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                status == android.os.BatteryManager.BATTERY_STATUS_FULL
        val temperature = (batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0

        mapOf(
            "level" to percentage,
            "isCharging" to isCharging,
            "temperatureCelsius" to temperature,
            "status" to if (isCharging) "charging" else "discharging"
        )
    }

    override suspend fun getNetworkStatus(): Map<String, Any?> = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val isConnected = caps != null && (
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        )
        val isWifi = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        val isCellular = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val isMetered = cm?.isActiveNetworkMetered == true

        mapOf(
            "connected" to isConnected,
            "type" to when {
                isWifi -> "wifi"
                isCellular -> "cellular"
                else -> if (isConnected) "other" else "none"
            },
            "metered" to isMetered
        )
    }

    // ---- Binary attachments: app-internal files, never external storage -------------------

    override suspend fun storeBinary(fileName: String, mimeType: String, base64: String): Map<String, Any?>? =
        withContext(Dispatchers.IO) {
            val support = com.kaivoflow.core.nodes.BinarySupport
            val bytes = support.decode(base64) ?: return@withContext null
            val safe = support.safeFileName(fileName)
            // A unique prefix prevents two Runs (or two attachments in one item) overwriting
            // each other when they happen to share a file name.
            val storedName = java.util.UUID.randomUUID().toString().take(8) + "_" + safe
            val dir = File(context.filesDir, "binary").apply { mkdirs() }
            val file = File(dir, storedName)
            file.writeBytes(bytes)
            mapOf(
                "uri" to "kaivo://files/$storedName",
                "mimeType" to mimeType.ifBlank { "application/octet-stream" },
                "fileName" to safe,
                "sizeBytes" to bytes.size.toLong(),
                "checksum" to com.kaivoflow.core.nodes.CryptoMath.sha256Hex(bytes),
            )
        }

    override suspend fun loadBinary(uri: String): String? = withContext(Dispatchers.IO) {
        val support = com.kaivoflow.core.nodes.BinarySupport
        when {
            uri.startsWith("data:") -> support.readDataUri(uri)
            uri.startsWith("kaivo://files/") -> {
                val name = support.safeFileName(uri.removePrefix("kaivo://files/"))
                val file = File(File(context.filesDir, "binary"), name)
                if (file.exists() && file.length() <= 25L * 1024 * 1024) {
                    java.util.Base64.getEncoder().encodeToString(file.readBytes())
                } else null
            }
            uri.startsWith("content://") -> runCatching {
                context.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
                    val bytes = input.readBytes()
                    if (bytes.size <= 25L * 1024 * 1024) {
                        java.util.Base64.getEncoder().encodeToString(bytes)
                    } else null
                }
            }.getOrNull()
            else -> null
        }
    }

    // ---- Extended phone capabilities ---------------------------------------------------

    override suspend fun readClipboard(): String? = withContext(Dispatchers.Main) {
        val manager = context.getSystemService(ClipboardManager::class.java)
        runCatching { manager?.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
    }

    override suspend fun showToast(text: String): Unit = withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(context, text.take(300), android.widget.Toast.LENGTH_SHORT).show()
    }

    override suspend fun shareText(text: String, title: String): Unit = withContext(Dispatchers.Main) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, title)
        }
        val chooser = Intent.createChooser(send, title.ifBlank { "Share via KaivoFlow" })
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(chooser) }
        Unit
    }

    override suspend fun setTorch(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val manager = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                runCatching {
                    manager.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }.getOrDefault(false)
            }
            if (cameraId == null) {
                false
            } else {
                manager.setTorchMode(cameraId, enabled)
                true
            }
        }.getOrDefault(false)
    }

    override suspend fun setVolume(level: Int): Boolean = withContext(Dispatchers.Main) {
        runCatching {
            val audio = context.getSystemService(android.media.AudioManager::class.java)
            val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            val scaled = (level / 100.0 * max).toInt().coerceIn(0, max)
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, scaled, 0)
            true
        }.getOrDefault(false)
    }

    @Suppress("MissingPermission")
    override suspend fun getLocation(): Map<String, Any?> = withContext(Dispatchers.IO) {
        val fine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            return@withContext mapOf("available" to false, "reason" to "Location permission is not granted.")
        }
        val manager = context.getSystemService(android.location.LocationManager::class.java)
            ?: return@withContext mapOf("available" to false, "reason" to "Location is unavailable on this device.")
        val providers = manager.getProviders(true)
        val cached = providers.mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
            .maxByOrNull { it.time }
        // A cached fix older than two minutes (or none at all) is refreshed with one live reading, up to 12 seconds.
        val fresh = if (cached == null || System.currentTimeMillis() - cached.time > 120_000L) currentFix(manager, providers) else null
        val location = fresh ?: cached
        if (location == null) {
            mapOf("available" to false, "reason" to "No last known location yet.")
        } else {
            mapOf(
                "available" to true,
                "latitude" to location.latitude,
                "longitude" to location.longitude,
                "accuracyMeters" to location.accuracy,
                "provider" to location.provider,
                "timestamp" to location.time,
            )
        }
    }

    override suspend fun getWifiInfo(): Map<String, Any?> = withContext(Dispatchers.IO) {
        try {
            @Suppress("DEPRECATION")
            val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE)
                as? android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val info = manager?.connectionInfo
            // Without location access Android hides the network name as "<unknown ssid>"; say so instead of showing it.
            val ssid = info?.ssid?.trim('"')?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
            mapOf(
                "connected" to (info != null && info.networkId != -1),
                "ssid" to ssid,
                "ssidHidden" to (info != null && info.networkId != -1 && ssid == null),
                "rssi" to info?.rssi,
                "linkSpeedMbps" to info?.linkSpeed,
            )
        } catch (e: Exception) {
            mapOf("connected" to false, "reason" to (e.message ?: "Wi-Fi state is unavailable."))
        }
    }

    override suspend fun lookupContact(query: String): Map<String, Any?> = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) return@withContext mapOf("found" to false, "reason" to "Contacts permission is not granted.")
        try {
            val projection = arrayOf(
                android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            val selection = "${android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
            val cursor = context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                arrayOf("%$query%", "%$query%"),
                null,
            )
            cursor?.use { c ->
                if (c.moveToFirst()) {
                    return@withContext mapOf(
                        "found" to true,
                        "query" to query,
                        "name" to c.getString(0),
                        "number" to c.getString(1),
                    )
                }
            }
            mapOf("found" to false, "query" to query)
        } catch (e: Exception) {
            mapOf("found" to false, "reason" to (e.message ?: "Contacts lookup failed."))
        }
    }

    override suspend fun addCalendarEvent(
        title: String,
        startMillis: Long,
        endMillis: Long,
        description: String,
    ): String? = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR)
            != PackageManager.PERMISSION_GRANTED
        ) return@withContext null
        try {
            val values = android.content.ContentValues().apply {
                put(android.provider.CalendarContract.Events.DTSTART, startMillis)
                put(android.provider.CalendarContract.Events.DTEND, endMillis.coerceAtLeast(startMillis + 60_000L))
                put(android.provider.CalendarContract.Events.TITLE, title)
                put(android.provider.CalendarContract.Events.DESCRIPTION, description)
                // The id of a calendar the person can write to (primary first); "1" does not exist on many phones.
                put(android.provider.CalendarContract.Events.CALENDAR_ID, writableCalendarId() ?: return@withContext null)
                put(android.provider.CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
            }
            context.contentResolver.insert(android.provider.CalendarContract.Events.CONTENT_URI, values)?.toString()
        } catch (e: Exception) {
            null
        }
    }

    /** One live location reading from the best enabled provider; null when none answers in time. */
    @Suppress("MissingPermission")
    private suspend fun currentFix(manager: android.location.LocationManager, providers: List<String>): android.location.Location? {
        val provider = listOf(
            android.location.LocationManager.GPS_PROVIDER,
            android.location.LocationManager.NETWORK_PROVIDER,
            android.location.LocationManager.PASSIVE_PROVIDER,
        ).firstOrNull { it in providers } ?: return null
        return kotlinx.coroutines.withTimeoutOrNull(12_000L) {
            suspendCancellableCoroutine { cont ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val signal = android.os.CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    runCatching {
                        manager.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { loc -> if (cont.isActive) cont.resume(loc) }
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                } else {
                    val listener = object : android.location.LocationListener {
                        override fun onLocationChanged(location: android.location.Location) { if (cont.isActive) cont.resume(location) }
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                        override fun onProviderDisabled(provider: String) { if (cont.isActive) cont.resume(null) }
                    }
                    cont.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
                    @Suppress("DEPRECATION")
                    runCatching { manager.requestSingleUpdate(provider, listener, android.os.Looper.getMainLooper()) }
                        .onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
        }
    }

    /** A visible calendar the person may add events to, the primary one first. */
    private fun writableCalendarId(): Long? = runCatching {
        context.contentResolver.query(
            android.provider.CalendarContract.Calendars.CONTENT_URI,
            arrayOf(android.provider.BaseColumns._ID, android.provider.CalendarContract.Calendars.IS_PRIMARY),
            "${android.provider.CalendarContract.Calendars.VISIBLE} = 1 AND " +
                "${android.provider.CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${android.provider.CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}",
            null,
            "${android.provider.CalendarContract.Calendars.IS_PRIMARY} DESC",
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
    }.getOrNull()

    // ---- Phone controls -----------------------------------------------------------------

    override suspend fun getDeviceInfo(): Map<String, Any?> = withContext(Dispatchers.IO) {
        val stat = runCatching { android.os.StatFs(context.filesDir.absolutePath) }.getOrNull()
        val memory = android.app.ActivityManager.MemoryInfo().also {
            runCatching { context.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(it) }
        }
        val power = context.getSystemService(android.os.PowerManager::class.java)
        val gb = 1024.0 * 1024 * 1024
        fun round1(v: Double) = kotlin.math.round(v * 10) / 10
        mapOf(
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "androidVersion" to Build.VERSION.RELEASE,
            "sdk" to Build.VERSION.SDK_INT,
            "storageFreeGb" to stat?.let { round1(it.availableBytes / gb) },
            "storageTotalGb" to stat?.let { round1(it.totalBytes / gb) },
            "memoryFreeGb" to round1(memory.availMem / gb),
            "memoryTotalGb" to round1(memory.totalMem / gb),
            "lowMemory" to memory.lowMemory,
            "screenOn" to (power?.isInteractive == true),
            "powerSaver" to (power?.isPowerSaveMode == true),
            "uptimeMinutes" to android.os.SystemClock.elapsedRealtime() / 60_000,
            "language" to Locale.getDefault().toLanguageTag(),
            "timezone" to java.util.TimeZone.getDefault().id,
        )
    }

    override suspend fun setAlarm(hour: Int, minute: Int, label: String): Boolean = withContext(Dispatchers.Main) {
        val intent = Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
            putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
            putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.isSuccess
    }

    override suspend fun startTimer(seconds: Int, label: String): Boolean = withContext(Dispatchers.Main) {
        val intent = Intent(android.provider.AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(android.provider.AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
            putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.isSuccess
    }

    override suspend fun dial(number: String): Boolean = withContext(Dispatchers.Main) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.isSuccess
    }

    override suspend fun mediaKey(action: String): Boolean = withContext(Dispatchers.Main) {
        val code = when (action) {
            "play" -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> android.view.KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> android.view.KeyEvent.KEYCODE_MEDIA_STOP
            else -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        runCatching {
            val audio = context.getSystemService(android.media.AudioManager::class.java)
            audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
        }.isSuccess
    }

    override suspend fun setRingerMode(mode: String): String? = withContext(Dispatchers.Main) {
        val audio = context.getSystemService(android.media.AudioManager::class.java)
            ?: return@withContext "Sound settings are unavailable on this phone."
        val target = when (mode) {
            "silent" -> android.media.AudioManager.RINGER_MODE_SILENT
            "normal" -> android.media.AudioManager.RINGER_MODE_NORMAL
            else -> android.media.AudioManager.RINGER_MODE_VIBRATE
        }
        // Leaving or entering silent needs Do Not Disturb access on Android 7+.
        val nm = context.getSystemService(NotificationManager::class.java)
        if ((target == android.media.AudioManager.RINGER_MODE_SILENT || audio.ringerMode == android.media.AudioManager.RINGER_MODE_SILENT) &&
            nm?.isNotificationPolicyAccessGranted == false
        ) {
            return@withContext "Allow Do Not Disturb access for KaivoFlow in Android settings to switch silent mode."
        }
        runCatching { audio.ringerMode = target }.exceptionOrNull()?.let { "The phone refused the ringer change: ${it.message}" }
    }

    override suspend fun composeEmail(to: List<String>, subject: String, body: String): Boolean = withContext(Dispatchers.Main) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, to.toTypedArray())
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.isSuccess
    }

    // ---- Phone settings and readings ----------------------------------------------------

    override suspend fun setDnd(mode: String): String? = withContext(Dispatchers.Main) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return@withContext "Do Not Disturb is unavailable."
        if (!nm.isNotificationPolicyAccessGranted) return@withContext "Allow Do Not Disturb access for KaivoFlow in Android settings."
        val filter = when (mode) {
            "off" -> NotificationManager.INTERRUPTION_FILTER_ALL
            "alarms" -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            "silence" -> NotificationManager.INTERRUPTION_FILTER_NONE
            else -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
        runCatching { nm.setInterruptionFilter(filter) }.exceptionOrNull()?.let { "The phone refused: ${it.message}" }
    }

    override suspend fun setDisplay(setting: String, value: Int): String? = withContext(Dispatchers.Main) {
        if (!android.provider.Settings.System.canWrite(context)) {
            return@withContext "Allow \"Modify system settings\" for KaivoFlow in Android settings."
        }
        val cr = context.contentResolver
        runCatching {
            when (setting) {
                "brightness" -> {
                    android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, (value * 255 / 100).coerceIn(1, 255))
                }
                "auto_brightness" -> android.provider.Settings.System.putInt(
                    cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                    if (value == 1) android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                )
                "timeout" -> android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, value * 1000)
                "rotate" -> android.provider.Settings.System.putInt(cr, android.provider.Settings.System.ACCELEROMETER_ROTATION, value)
                else -> error("unknown setting $setting")
            }
        }.exceptionOrNull()?.let { "The phone refused: ${it.message}" }
    }

    override suspend fun openSettings(page: String): Boolean = withContext(Dispatchers.Main) {
        val action = when (page) {
            "wifi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) android.provider.Settings.Panel.ACTION_WIFI else android.provider.Settings.ACTION_WIFI_SETTINGS
            "internet" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY else android.provider.Settings.ACTION_WIRELESS_SETTINGS
            "bluetooth" -> android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
            "data" -> android.provider.Settings.ACTION_DATA_ROAMING_SETTINGS
            "location" -> android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "nfc" -> android.provider.Settings.ACTION_NFC_SETTINGS
            "battery_saver" -> android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS
            "display" -> android.provider.Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> android.provider.Settings.ACTION_SOUND_SETTINGS
            "dnd" -> android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
            "airplane" -> android.provider.Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot" -> android.provider.Settings.ACTION_WIRELESS_SETTINGS
            "app" -> android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            else -> return@withContext false
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (page == "app") intent.data = Uri.parse("package:" + context.packageName)
        runCatching { context.startActivity(intent) }.isSuccess
    }

    private var player: android.media.Ringtone? = null

    override suspend fun playSound(sound: String, seconds: Int): Boolean = withContext(Dispatchers.Main) {
        val type = when (sound) {
            "alarm" -> android.media.RingtoneManager.TYPE_ALARM
            "ringtone" -> android.media.RingtoneManager.TYPE_RINGTONE
            else -> android.media.RingtoneManager.TYPE_NOTIFICATION
        }
        val uri = android.media.RingtoneManager.getDefaultUri(type) ?: return@withContext false
        val ringtone = android.media.RingtoneManager.getRingtone(context, uri) ?: return@withContext false
        runCatching { player?.stop() }
        player = ringtone
        val ok = runCatching { ringtone.play() }.isSuccess
        if (ok) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { ringtone.stop() } }, seconds * 1000L)
        ok
    }

    override suspend fun readSensor(sensor: String): Map<String, Any?> {
        val type = when (sensor) {
            "proximity" -> android.hardware.Sensor.TYPE_PROXIMITY
            "pressure" -> android.hardware.Sensor.TYPE_PRESSURE
            "temperature" -> android.hardware.Sensor.TYPE_AMBIENT_TEMPERATURE
            "humidity" -> android.hardware.Sensor.TYPE_RELATIVE_HUMIDITY
            "steps" -> android.hardware.Sensor.TYPE_STEP_COUNTER
            else -> android.hardware.Sensor.TYPE_LIGHT
        }
        if (type == android.hardware.Sensor.TYPE_STEP_COUNTER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        ) return mapOf("error" to "Allow physical activity access for KaivoFlow to read steps.")
        val sm = context.getSystemService(android.hardware.SensorManager::class.java) ?: return mapOf("error" to "Sensors are unavailable.")
        val s = sm.getDefaultSensor(type) ?: return mapOf("error" to "This phone has no $sensor sensor.")
        val value = kotlinx.coroutines.withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine<Float?> { cont ->
                val listener = object : android.hardware.SensorEventListener {
                    override fun onSensorChanged(e: android.hardware.SensorEvent) {
                        sm.unregisterListener(this)
                        if (cont.isActive) cont.resume(e.values.firstOrNull())
                    }
                    override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) = Unit
                }
                cont.invokeOnCancellation { sm.unregisterListener(listener) }
                if (!sm.registerListener(listener, s, android.hardware.SensorManager.SENSOR_DELAY_NORMAL)) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        } ?: return mapOf("error" to "The $sensor sensor did not answer in time.")
        val unit = when (sensor) { "proximity" -> "cm"; "pressure" -> "hPa"; "temperature" -> "°C"; "humidity" -> "%"; "steps" -> "steps"; else -> "lux" }
        return mapOf("sensor" to sensor, "value" to (kotlin.math.round(value * 10.0) / 10.0), "unit" to unit, "name" to s.name)
    }

    override suspend fun appUsage(days: Int, top: Int): Map<String, Any?> = withContext(Dispatchers.IO) {
        val ops = context.getSystemService(android.app.AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
        }
        if (mode != android.app.AppOpsManager.MODE_ALLOWED) return@withContext mapOf("error" to "Allow usage access for KaivoFlow in Android settings.")
        val usm = context.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return@withContext mapOf("error" to "Usage stats are unavailable.")
        val end = System.currentTimeMillis()
        val start = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
            add(java.util.Calendar.DAY_OF_YEAR, -(days - 1))
        }.timeInMillis
        val pm = context.packageManager
        val totals = usm.queryAndAggregateUsageStats(start, end).values
            .filter { it.totalTimeInForeground > 60_000 }
            .sortedByDescending { it.totalTimeInForeground }
        val apps = totals.take(top).map { u ->
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(u.packageName, 0)).toString() }.getOrDefault(u.packageName)
            mapOf("app" to label, "packageName" to u.packageName, "minutes" to u.totalTimeInForeground / 60_000)
        }
        mapOf("totalMinutes" to totals.sumOf { it.totalTimeInForeground } / 60_000, "apps" to apps, "days" to days)
    }

    override suspend fun installedApps(): List<Map<String, Any?>> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(launcher, 0)
            .map { mapOf("name" to it.loadLabel(pm).toString(), "packageName" to it.activityInfo.packageName) }
            .distinctBy { it["packageName"] }
            .sortedBy { (it["name"] as String).lowercase() }
    }

    override suspend fun setWallpaper(source: String, target: String): String? = withContext(Dispatchers.IO) {
        val bytes: ByteArray = if (source.startsWith("https://")) {
            runCatching { java.net.URL(source).openStream().use { it.readBytes() } }.getOrNull()
                ?: return@withContext "The image could not be downloaded."
        } else {
            val file = runCatching { userFiles.resolve(source) }.getOrNull()?.takeIf { it.isFile }
                ?: return@withContext "No KaivoFlow file named \"$source\"."
            file.readBytes()
        }
        if (bytes.size > 25 * 1024 * 1024) return@withContext "The image is larger than 25 MB."
        val wm = android.app.WallpaperManager.getInstance(context)
        val which = when (target) {
            "home" -> android.app.WallpaperManager.FLAG_SYSTEM
            "lock" -> android.app.WallpaperManager.FLAG_LOCK
            else -> android.app.WallpaperManager.FLAG_SYSTEM or android.app.WallpaperManager.FLAG_LOCK
        }
        runCatching { wm.setStream(bytes.inputStream(), null, true, which) }.exceptionOrNull()?.let { "The phone refused the wallpaper: ${it.message}" }
    }

    /** File Step storage: files/user-files/, separate from the Flow mirror in files/flows/. */
    private val userFiles by lazy { UserFileStore(File(context.filesDir, "user-files")) }

    private companion object {
        const val CHANNEL_DEFAULT = "kaivo.results"
        const val CHANNEL_QUIET = "kaivo.results.quiet"
        const val CHANNEL_URGENT = "kaivo.results.urgent"
    }
}
