package com.kaivoflow.feature.browser.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

/**
 * Where media buttons go: the notification, a headset, the lock screen and picture-in-picture all send
 * "play", "pause", "toggle", "back", "forward" or "stop" here, and the browser engine runs them in the page.
 */
object BrowserMediaBridge {
    @Volatile var handler: ((String) -> Unit)? = null
    fun send(command: String) { handler?.invoke(command) }
}

/**
 * Keeps a page's video or music playing while KaivoFlow is in the background ("background play"), with a
 * media notification and lock-screen controls. Started only when that setting is on and something plays.
 */
class MediaPlaybackService : Service() {
    private var session: MediaSession? = null
    private var playing = true
    private var title = "Playing in Kaivo Browser"
    private var site = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        instance = this
        session = MediaSession(this, "KaivoBrowser").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { command("play") }
                override fun onPause() { command("pause") }
                override fun onStop() { command("stop") }
                override fun onSkipToPrevious() { command("back") }
                override fun onSkipToNext() { command("forward") }
                override fun onRewind() { command("back") }
                override fun onFastForward() { command("forward") }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { command("stop"); return START_NOT_STICKY }
            ACTION_TOGGLE -> { command(if (playing) "pause" else "play"); return START_NOT_STICKY }
            ACTION_BACK -> BrowserMediaBridge.send("back")
            ACTION_FORWARD -> BrowserMediaBridge.send("forward")
            else -> {
                title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: title
                site = intent?.getStringExtra(EXTRA_SITE).orEmpty()
                playing = intent?.getBooleanExtra(EXTRA_PLAYING, true) ?: true
            }
        }
        show()
        return START_NOT_STICKY
    }

    private fun command(c: String) {
        when (c) {
            "stop" -> { BrowserMediaBridge.send("pause"); stopSelf(); return }
            "play" -> playing = true
            "pause" -> playing = false
        }
        BrowserMediaBridge.send(c)
        show()
    }

    private fun show() {
        val s = session ?: return
        s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, site).build())
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Browser media", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        fun action(icon: Int, label: String, act: String) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), label,
            PendingIntent.getService(this, act.hashCode(), Intent(this, MediaPlaybackService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        ).build()
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE) }
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(site.ifBlank { "Kaivo Browser" })
            .setContentIntent(open)
            .setOngoing(playing)
            .setDeleteIntent(PendingIntent.getService(this, 9, Intent(this, MediaPlaybackService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action(android.R.drawable.ic_media_rew, "Back 10 s", ACTION_BACK))
            .addAction(action(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, if (playing) "Pause" else "Play", ACTION_TOGGLE))
            .addAction(action(android.R.drawable.ic_media_ff, "Forward 10 s", ACTION_FORWARD))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Stop", ACTION_STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
    }

    /** New title or play state, without going through startForegroundService (not allowed from the background). */
    fun update(newTitle: String, newSite: String, isPlaying: Boolean) {
        if (newTitle.isNotBlank()) title = newTitle
        site = newSite
        playing = isPlaying
        show()
    }

    override fun onDestroy() {
        running = false
        instance = null
        session?.release()
        session = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "kaivo_browser_media"
        private const val ID = 4711
        private const val ACTION_STOP = "kaivo.browser.media.STOP"
        private const val ACTION_TOGGLE = "kaivo.browser.media.TOGGLE"
        private const val ACTION_BACK = "kaivo.browser.media.BACK"
        private const val ACTION_FORWARD = "kaivo.browser.media.FORWARD"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SITE = "site"
        private const val EXTRA_PLAYING = "playing"
        @Volatile var running = false; private set
        @Volatile private var instance: MediaPlaybackService? = null

        fun start(context: Context, title: String, site: String, playing: Boolean = true) {
            instance?.let { it.update(title, site, playing); return }
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, MediaPlaybackService::class.java).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_SITE, site).putExtra(EXTRA_PLAYING, playing))
            }
        }

        fun stop(context: Context) { if (running) context.stopService(Intent(context, MediaPlaybackService::class.java)) }
    }
}
