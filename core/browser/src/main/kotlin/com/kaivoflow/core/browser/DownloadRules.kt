package com.kaivoflow.core.browser

/** Why a queued download is not allowed to run right now. */
sealed interface DownloadBlocker {
    val label: String
    data class Scheduled(val at: Long) : DownloadBlocker { override val label = "Scheduled" }
    data object NoNetwork : DownloadBlocker { override val label = "Waiting for network" }
    data object NeedsWifi : DownloadBlocker { override val label = "Waiting for Wi-Fi" }
    data class LowBattery(val percent: Int, val min: Int) : DownloadBlocker { override val label = "Paused: battery below $min%" }
}

/** The phone's state as the download engine sees it. */
data class DeviceState(
    val now: Long,
    val online: Boolean = true,
    val unmetered: Boolean = true,
    val batteryPercent: Int = 100,
    val charging: Boolean = false,
)

/** When a download may run. Pure, so the queue's rules are unit-tested. */
object DownloadConditions {
    fun blocker(task: DownloadTask, device: DeviceState, globalWifiOnly: Boolean, minBatteryPercent: Int): DownloadBlocker? = when {
        task.scheduledAt > device.now -> DownloadBlocker.Scheduled(task.scheduledAt)
        !device.online -> DownloadBlocker.NoNetwork
        (task.wifiOnly || globalWifiOnly) && !device.unmetered -> DownloadBlocker.NeedsWifi
        minBatteryPercent > 0 && !device.charging && device.batteryPercent < minBatteryPercent -> DownloadBlocker.LowBattery(device.batteryPercent, minBatteryPercent)
        else -> null
    }

    /** The next time today (or tomorrow) the clock shows [hour]:[minute], as epoch ms in the phone's zone. */
    fun nextAt(hour: Int, minute: Int, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long {
        val now = java.time.Instant.ofEpochMilli(nowMs).atZone(zone)
        var at = now.withHour(hour.coerceIn(0, 23)).withMinute(minute.coerceIn(0, 59)).withSecond(0).withNano(0)
        if (!at.isAfter(now)) at = at.plusDays(1)
        return at.toInstant().toEpochMilli()
    }

    /** Failures worth retrying by themselves once the network is back (as opposed to "file not found"). */
    fun isNetworkError(message: String?): Boolean {
        val m = message?.lowercase() ?: return true
        if (Regex("http (4\\d\\d)").containsMatchIn(m) && !m.contains("http 408") && !m.contains("http 429")) return false
        return listOf("timeout", "timed out", "unable to resolve", "connection", "network", "socket", "reset", "unreachable", "closed early", "failed to connect", "eof", "http 5", "http 408", "http 429")
            .any { it in m }
    }
}

/** Checking a finished file against the hash its website publishes. */
object Checksums {
    /** The algorithm a hex digest of this length comes from, or null when it is not a known hash. */
    fun algorithmFor(expected: String): String? {
        val hex = clean(expected)
        if (hex.isEmpty() || !hex.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return when (hex.length) { 32 -> "MD5"; 40 -> "SHA-1"; 64 -> "SHA-256"; 128 -> "SHA-512"; else -> null }
    }

    fun clean(s: String): String = s.trim().lowercase().substringAfterLast(':').substringBefore(' ').filter { !it.isWhitespace() }

    fun matches(expected: String, actualHex: String): Boolean = clean(expected) == actualHex.lowercase()

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

/** Safe names for files pulled out of a ZIP: no "../" escapes, no absolute paths. */
object ZipPaths {
    fun safe(entryName: String): String? {
        val parts = entryName.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/") { MediaSniffer.sanitize(it) }
    }
}
