package com.kaivoflow.feature.browser.download

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.MediaStore
import com.kaivoflow.core.browser.Checksums
import com.kaivoflow.core.browser.DeviceState
import com.kaivoflow.core.browser.ZipPaths
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Network and battery as the download queue needs them, with a callback when either changes. */
internal class DeviceMonitor(private val context: Context, private val onChange: () -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    fun start() {
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onChange()
                override fun onLost(network: Network) = onChange()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onChange()
            })
        }
        runCatching {
            val receiver = object : BroadcastReceiver() {
                private var lastLevel = -1
                override fun onReceive(c: Context, i: Intent) {
                    val level = batteryPercent(i)
                    // Only care about crossing whole steps, not every tick.
                    if (i.action != Intent.ACTION_BATTERY_CHANGED || level / 5 != lastLevel / 5) { lastLevel = level; onChange() }
                }
            }
            val filter = IntentFilter().apply { addAction(Intent.ACTION_BATTERY_CHANGED); addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) }
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED) else context.registerReceiver(receiver, filter)
        }
    }

    fun state(): DeviceState {
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val unmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true || caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val battery = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return DeviceState(System.currentTimeMillis(), online, unmetered, battery?.let(::batteryPercent) ?: 100, plugged)
    }

    private fun batteryPercent(i: Intent): Int {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (level < 0 || scale <= 0) 100 else level * 100 / scale
    }
}

/** One alarm for the earliest scheduled download, so it starts even when the app was closed. */
internal object DownloadAlarm {
    private const val ACTION = "com.kaivoflow.browser.DOWNLOAD_DUE"

    fun set(context: Context, at: Long?) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(context, 77, Intent(context, DownloadAlarmReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (at == null) { am.cancel(pi); return }
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface DownloadEntryPoint {
    fun downloadEngine(): DownloadEngine
}

/** Wakes the download queue when a scheduled download is due. */
class DownloadAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { EntryPointAccessors.fromApplication(context.applicationContext, DownloadEntryPoint::class.java).downloadEngine().wake() }
    }
}

/** Things done to a finished file: rename, hash, unzip. */
internal object DownloadFiles {

    private fun open(context: Context, contentUri: String?, path: String?): InputStream? = when {
        contentUri != null -> context.contentResolver.openInputStream(Uri.parse(contentUri))
        path != null -> File(path).inputStream()
        else -> null
    }

    /** Returns the new display name and (before Android 10) the new path. */
    fun rename(context: Context, contentUri: String?, path: String?, name: String): Pair<String, String?>? = runCatching {
        if (contentUri != null) {
            val uri = Uri.parse(contentUri)
            // A new extension needs its type too, or MediaStore keeps the old one and adds its extension back ("x.mp4.mkv").
            val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); type?.let { put(MediaStore.MediaColumns.MIME_TYPE, it) } }, null, null)
            val actual = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: name
            actual to null
        } else {
            val f = File(path ?: return null)
            val target = File(f.parentFile, name)
            if (target.exists() || !f.renameTo(target)) return null
            target.name to target.absolutePath
        }
    }.getOrNull()

    fun hash(context: Context, contentUri: String?, path: String?, algorithm: String): String? = runCatching {
        val md = MessageDigest.getInstance(algorithm)
        open(context, contentUri, path)?.use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        } ?: return null
        Checksums.toHex(md.digest())
    }.getOrNull()

    /** Unpacks into Download/[folder]/…; entries that try to escape the folder are skipped. */
    fun unzip(context: Context, contentUri: String?, path: String?, folder: String): Pair<String, Int> {
        var count = 0
        val input = open(context, contentUri, path) ?: error("Couldn't read the file")
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val safe = ZipPaths.safe(entry.name) ?: continue
                val sub = safe.substringBeforeLast('/', "")
                val name = safe.substringAfterLast('/')
                val (uri, filePath, _) = DownloadOutput.create(context, if (sub.isEmpty()) folder else "$folder/$sub", name, android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()))
                val out = DownloadOutput.open(context, uri, filePath)
                try {
                    val buf = ByteArray(128 * 1024)
                    var pos = 0L
                    while (true) { val n = zip.read(buf); if (n < 0) break; out.write(pos, buf, n); pos += n }
                } finally { out.close() }
                DownloadOutput.publish(context, uri)
                count++
            }
        }
        if (count == 0) error("Nothing to extract (not a ZIP, or it is encrypted)")
        return "Download/$folder" to count
    }
}
