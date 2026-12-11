package com.kaivoflow.core.nodes

import com.kaivoflow.core.engine.StepExecutionException

/**
 * Android capabilities, expressed as Steps.
 *
 * The executors are pure Kotlin and talk to [DeviceGateway]; the Android implementation lives in
 * `:core:work`. That keeps every Step unit-testable and keeps permission-handling code out of the
 * node definitions.
 */
interface DeviceGateway {
    suspend fun sendNotification(title: String, body: String, channel: String, deepLink: String?)
    suspend fun sendSms(to: String, body: String, simSlot: Int?)
    suspend fun copyToClipboard(text: String)
    suspend fun openUrlOrApp(uri: String, packageName: String?)
    suspend fun speak(text: String, language: String)
    suspend fun writeFile(fileName: String, content: String): String
    suspend fun readFile(fileName: String): String?
    suspend fun vibrate(pattern: List<Long>)
    suspend fun isNotificationAccessGranted(): Boolean
    suspend fun isSmsPermissionGranted(): Boolean
    suspend fun getBatteryStatus(): Map<String, Any?> = mapOf("level" to 100, "isCharging" to false, "status" to "ok")
    suspend fun getNetworkStatus(): Map<String, Any?> = mapOf("connected" to true, "type" to "wifi", "metered" to false)

    // ---- Binary attachments ------------------------------------------------------------
    // Default implementations keep test doubles and older gateways source-compatible while still
    // giving every pure-Kotlin executor a working, bounded data-URI store.

    /** Persists base64 bytes and returns a JSON-ish [com.kaivoflow.core.model.BinaryDataRef] map. */
    suspend fun storeBinary(fileName: String, mimeType: String, base64: String): Map<String, Any?>? =
        BinarySupport.storeAsDataUri(fileName, mimeType, base64)

    /** Returns base64 bytes for a ref, or null when the URI is not readable on this device. */
    suspend fun loadBinary(uri: String): String? = BinarySupport.readDataUri(uri)

    // ---- Extended phone capabilities ---------------------------------------------------

    suspend fun readClipboard(): String? = null

    /**
     * Shows a notification with up to three answer buttons and suspends until one is tapped or [timeoutMs] passes.
     * Returns the chosen option, or null when nobody answered in time. The default (no screen) never answers.
     */
    suspend fun askOnPhone(title: String, message: String, options: List<String>, timeoutMs: Long): String? = null
    suspend fun showToast(text: String) = Unit
    suspend fun shareText(text: String, title: String) = Unit
    suspend fun setTorch(enabled: Boolean): Boolean = false
    suspend fun setVolume(level: Int): Boolean = false
    suspend fun getLocation(): Map<String, Any?> = emptyMap()
    suspend fun getWifiInfo(): Map<String, Any?> = emptyMap()
    suspend fun lookupContact(query: String): Map<String, Any?> = emptyMap()
    suspend fun addCalendarEvent(
        title: String,
        startMillis: Long,
        endMillis: Long,
        description: String,
    ): String? = null

    // ---- Phone controls (no special access) ----
    /** Model, Android version, storage, memory, screen and uptime. */
    suspend fun getDeviceInfo(): Map<String, Any?> = emptyMap()
    suspend fun setAlarm(hour: Int, minute: Int, label: String): Boolean = false
    suspend fun startTimer(seconds: Int, label: String): Boolean = false
    /** Opens the dialer with [number] filled in; the person presses call. */
    suspend fun dial(number: String): Boolean = false
    /** play_pause, play, pause, next, previous or stop. */
    suspend fun mediaKey(action: String): Boolean = false
    /** normal, vibrate or silent. Null when done, otherwise why it could not. */
    suspend fun setRingerMode(mode: String): String? = "Ringer control is not available here."
    /** Opens a draft in the mail app; the person sends it. */
    suspend fun composeEmail(to: List<String>, subject: String, body: String): Boolean = false

    // ---- Phone settings and readings ----
    /** off, priority, alarms or silence. Null when done, otherwise why not. */
    suspend fun setDnd(mode: String): String? = "Do Not Disturb control is not available here."
    /** brightness (0-100), auto_brightness (0/1), timeout (seconds) or rotate (0/1). Null when done. */
    suspend fun setDisplay(setting: String, value: Int): String? = "Display control is not available here."
    suspend fun openSettings(page: String): Boolean = false
    /** notification, alarm or ringtone, for [seconds]. */
    suspend fun playSound(sound: String, seconds: Int): Boolean = false
    /** One reading; an "error" key says why there is none. */
    suspend fun readSensor(sensor: String): Map<String, Any?> = mapOf("error" to "Sensors are not available here.")
    /** Screen time per app; an "error" key says why there is none. */
    suspend fun appUsage(days: Int, top: Int): Map<String, Any?> = mapOf("error" to "Usage access is not available here.")
    suspend fun installedApps(): List<Map<String, Any?>> = emptyList()
    /** [source] is a KaivoFlow file name or an https link; [target] home, lock or both. Null when done. */
    suspend fun setWallpaper(source: String, target: String): String? = "Wallpaper control is not available here."
}

/** A gateway that refuses everything, used by tests and previews. */
object NoopDeviceGateway : DeviceGateway {
    override suspend fun sendNotification(title: String, body: String, channel: String, deepLink: String?) = Unit
    override suspend fun sendSms(to: String, body: String, simSlot: Int?) {
        throw StepExecutionException("", "", "sending SMS is not available in this build")
    }
    override suspend fun copyToClipboard(text: String) = Unit
    override suspend fun openUrlOrApp(uri: String, packageName: String?) = Unit
    override suspend fun speak(text: String, language: String) = Unit
    override suspend fun writeFile(fileName: String, content: String): String = fileName
    override suspend fun readFile(fileName: String): String? = null
    override suspend fun vibrate(pattern: List<Long>) = Unit
    override suspend fun isNotificationAccessGranted(): Boolean = false
    override suspend fun isSmsPermissionGranted(): Boolean = false
    override suspend fun getBatteryStatus(): Map<String, Any?> = mapOf("level" to 100, "isCharging" to false, "status" to "ok")
    override suspend fun getNetworkStatus(): Map<String, Any?> = mapOf("connected" to true, "type" to "wifi", "metered" to false)
}
