package com.kaivoflow.feature.browser.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.kaivoflow.core.browser.DownloadStatus
import com.kaivoflow.core.browser.DownloadTask
import com.kaivoflow.core.browser.SpeedMeter
import com.kaivoflow.core.browser.formatBytes
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Keeps downloads running with the screen off or the app in the background, with one live notification. */
@AndroidEntryPoint
class DownloadService : Service() {

    @Inject lateinit var engine: DownloadEngine
    @Inject lateinit var torrents: com.kaivoflow.feature.browser.torrent.TorrentEngine

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        DownloadNotifications.ensureChannels(this)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, DownloadNotifications.ONGOING_ID, DownloadNotifications.ongoing(this, emptyList(), emptyMap()), type)
        scope.launch {
            var idle = 0
            val shown = HashSet<String>()
            val nm = NotificationManagerCompat.from(this@DownloadService)
            while (isActive) {
                val tasks = engine.tasks.value
                val active = tasks.filter { it.status.isActive || it.status == DownloadStatus.Queued }
                // Torrents that are downloading or sharing keep the service (and their notification) alive too.
                val torrentsOn = torrents.items.value.filter { it.phase.active }
                if (active.isEmpty() && torrentsOn.isEmpty()) idle++ else idle = 0
                if (idle >= 3) { shown.forEach { nm.cancel(DownloadNotifications.idFor(it)) }; stopSelf(); break }
                runCatching {
                    nm.notify(
                        DownloadNotifications.ONGOING_ID,
                        if (active.isEmpty() && torrentsOn.isNotEmpty()) DownloadNotifications.torrents(this@DownloadService, torrentsOn)
                        else DownloadNotifications.ongoing(this@DownloadService, active, engine.speeds.value),
                    )
                    // One notification per running file, with its own progress and Pause / Stop, like a download manager.
                    active.forEach { t ->
                        nm.notify(DownloadNotifications.idFor(t.id), DownloadNotifications.perFile(this@DownloadService, t, engine.speeds.value[t.id] ?: 0))
                        shown += t.id
                    }
                    (shown - active.map { it.id }.toSet()).forEach { gone -> nm.cancel(DownloadNotifications.idFor(gone)); shown -= gone }
                }
                delay(1_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_ID)
        when (intent?.action) {
            ACTION_PAUSE_ALL -> { engine.pauseAll(); torrents.pauseAll() }
            ACTION_START_ALL -> engine.resumeAll()
            ACTION_PAUSE -> id?.let(engine::pause)
            ACTION_STOP -> id?.let { engine.pause(it); NotificationManagerCompat.from(this).cancel(DownloadNotifications.idFor(it)) }
            ACTION_EXIT -> { engine.pauseAll(); torrents.pauseAll(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile var running = false
        const val ACTION_PAUSE_ALL = "com.kaivoflow.browser.PAUSE_ALL"
        const val ACTION_START_ALL = "com.kaivoflow.browser.START_ALL"
        const val ACTION_PAUSE = "com.kaivoflow.browser.PAUSE_ONE"
        const val ACTION_STOP = "com.kaivoflow.browser.STOP_ONE"
        const val ACTION_EXIT = "com.kaivoflow.browser.EXIT_DOWNLOADS"
        const val EXTRA_ID = "id"
    }
}

internal object DownloadNotifications {
    private const val CHANNEL_ACTIVE = "browser_downloads"
    private const val CHANNEL_DONE = "browser_downloads_done"
    const val ONGOING_ID = 47_001

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ACTIVE, "Browser downloads", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun ongoing(context: Context, active: List<DownloadTask>, speeds: Map<String, Long>): Notification {
        val speed = active.sumOf { speeds[it.id] ?: 0 }
        val known = active.filter { it.totalBytes > 0 }
        val progress = if (known.isEmpty()) -1 else ((known.sumOf { it.downloadedBytes } * 100) / known.sumOf { it.totalBytes }.coerceAtLeast(1)).toInt()
        val title = when (active.size) {
            0 -> "Preparing downloads"
            1 -> active.first().fileName
            else -> "${active.size} downloads"
        }
        val text = if (active.isEmpty()) "" else "${formatBytes(speed)}/s · ${active.sumOf { it.downloadedBytes }.let(::formatBytes)}"
        val pause = action(context, DownloadService.ACTION_PAUSE_ALL, null, 1)
        return NotificationCompat.Builder(context, CHANNEL_ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(launchApp(context))
            .setProgress(100, progress.coerceIn(0, 100), progress < 0)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .addAction(0, "Start all", action(context, DownloadService.ACTION_START_ALL, null, 2))
            .addAction(0, "Stop all", pause)
            .addAction(0, "Exit", action(context, DownloadService.ACTION_EXIT, null, 3))
            .build()
    }

    private const val GROUP = "kaivo_downloads"

    /** The live notification while only torrents run. */
    fun torrents(context: Context, items: List<com.kaivoflow.feature.browser.torrent.TorrentItem>): Notification {
        val down = items.sumOf { it.downBps }
        val up = items.sumOf { it.upBps }
        val known = items.filter { it.totalBytes > 0 }
        val progress = if (known.isEmpty()) -1 else ((known.sumOf { it.doneBytes } * 100) / known.sumOf { it.totalBytes }.coerceAtLeast(1)).toInt()
        return NotificationCompat.Builder(context, CHANNEL_ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (items.size == 1) items.first().name else "${items.size} torrents")
            .setContentText("↓ ${formatBytes(down)}/s · ↑ ${formatBytes(up)}/s · ${items.sumOf { it.peers }} peers")
            .setOnlyAlertOnce(true).setSilent(true).setOngoing(true)
            .setContentIntent(launchApp(context))
            .setProgress(100, progress.coerceIn(0, 100), progress < 0)
            .addAction(0, "Stop all", action(context, DownloadService.ACTION_PAUSE_ALL, null, 1))
            .addAction(0, "Exit", action(context, DownloadService.ACTION_EXIT, null, 3))
            .build()
    }

    fun torrentDone(context: Context, name: String, bytes: Long) {
        runCatching {
            ensureChannels(context)
            val n = NotificationCompat.Builder(context, CHANNEL_DONE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(name)
                .setContentText("Torrent downloaded" + if (bytes > 0) " · ${formatBytes(bytes)}" else "")
                .setAutoCancel(true)
                .setContentIntent(launchApp(context))
                .build()
            NotificationManagerCompat.from(context).notify(("torrent:" + name).hashCode(), n)
        }
    }

    fun idFor(taskId: String) = 48_000 + (taskId.hashCode() and 0x3FFF)

    private fun action(context: Context, act: String, id: String?, code: Int): PendingIntent =
        PendingIntent.getService(context, code, Intent(context, DownloadService::class.java).setAction(act).apply { id?.let { putExtra(DownloadService.EXTRA_ID, it) } },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** "58% | 296.1 MB | 1.96 MB/s | 1m54s / 1m06s left" with Pause and Stop, one per running file. */
    fun perFile(context: Context, t: DownloadTask, speed: Long): Notification {
        val pct = t.progress?.let { (it * 100).toInt() }
        val elapsed = ((System.currentTimeMillis() - t.createdAt) / 1000).coerceAtLeast(0)
        val left = if (t.totalBytes > 0 && speed > 0) (t.totalBytes - t.downloadedBytes) / speed else null
        val text = listOfNotNull(
            pct?.let { "$it%" },
            if (t.totalBytes > 0) formatBytes(t.totalBytes) else formatBytes(t.downloadedBytes),
            if (speed > 0) "${formatBytes(speed)}/s" else t.status.label,
            com.kaivoflow.core.browser.SpeedMeter.formatEta(elapsed) + (left?.let { " / " + com.kaivoflow.core.browser.SpeedMeter.formatEta(it) } ?: ""),
        ).joinToString(" | ")
        val code = t.id.hashCode()
        return NotificationCompat.Builder(context, CHANNEL_ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(t.fileName)
            .setContentText(text)
            .setOnlyAlertOnce(true).setSilent(true).setOngoing(true)
            .setGroup(GROUP)
            .setContentIntent(launchApp(context))
            .setProgress(100, pct ?: 0, pct == null)
            .addAction(0, "Pause", action(context, DownloadService.ACTION_PAUSE, t.id, code))
            .addAction(0, "Stop", action(context, DownloadService.ACTION_STOP, t.id, code + 1))
            .build()
    }

    fun completed(context: Context, task: DownloadTask) {
        runCatching {
            ensureChannels(context)
            val open = task.contentUri?.let { uri ->
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), task.mime ?: "*/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                PendingIntent.getActivity(context, task.id.hashCode(), view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            } ?: launchApp(context)
            val n = NotificationCompat.Builder(context, CHANNEL_DONE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(task.fileName)
                .setContentText("Downloaded · ${formatBytes(task.totalBytes)}")
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            NotificationManagerCompat.from(context).notify(task.id.hashCode(), n)
        }
    }

    private fun launchApp(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

}
