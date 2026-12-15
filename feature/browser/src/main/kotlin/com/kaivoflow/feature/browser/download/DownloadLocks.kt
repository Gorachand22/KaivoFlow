package com.kaivoflow.feature.browser.download

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager

/**
 * Keeps Wi-Fi at full speed and the CPU awake while any download runs, and lets both go the moment the last one
 * stops. Without them the phone drops Wi-Fi into power save and dozes the CPU once the screen turns off, and a
 * download slows to a crawl in the background.
 */
internal class DownloadLocks(context: Context) {
    private val wifi: WifiManager.WifiLock? = runCatching {
        @Suppress("DEPRECATION")
        (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "KaivoFlow:downloads")
            .apply { setReferenceCounted(false) }
    }.getOrNull()

    private val cpu: PowerManager.WakeLock? = runCatching {
        (context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KaivoFlow:downloads")
            .apply { setReferenceCounted(false) }
    }.getOrNull()

    /** Holds both locks while [active], releases them otherwise. Safe to call as often as needed. */
    @SuppressLint("WakelockTimeout")
    @Synchronized
    fun hold(active: Boolean) {
        runCatching {
            if (active) {
                if (wifi?.isHeld == false) wifi.acquire()
                if (cpu?.isHeld == false) cpu.acquire()
            } else {
                if (wifi?.isHeld == true) wifi.release()
                if (cpu?.isHeld == true) cpu.release()
            }
        }
    }
}
