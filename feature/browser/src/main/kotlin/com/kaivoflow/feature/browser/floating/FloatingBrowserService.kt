package com.kaivoflow.feature.browser.floating

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.kaivoflow.feature.browser.engine.BrowserEngine
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface FloatingEntryPoint { fun engine(): BrowserEngine }

/**
 * The browser in a small window over other apps: the same tab keeps running (pages, scripts, "Download all",
 * videos), and it stays fully usable — tap, scroll, type. Drag the title bar to move it, the corner to resize it,
 * shrink it to a bubble, open the full app, or close it with ✕.
 *
 * Android's picture-in-picture cannot be touched, so this uses an overlay window ("display over other apps").
 */
/**
 * The window's frame: two fingers anywhere on it resize the window (the page itself keeps one-finger taps,
 * scrolling and typing).
 */
private class PinchFrame(context: Context, val onPinch: (scale: Float) -> Unit, val onPinchEnd: () -> Unit) : FrameLayout(context) {
    private var pinching = false
    private val detector = android.view.ScaleGestureDetector(context, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: android.view.ScaleGestureDetector): Boolean { onPinch(d.scaleFactor); return true }
        override fun onScaleEnd(d: android.view.ScaleGestureDetector) { onPinchEnd() }
    })
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.pointerCount >= 2) { pinching = true; detector.onTouchEvent(ev); return true }
        return false
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (pinching) {
            detector.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) pinching = false
            return true
        }
        return super.onTouchEvent(ev)
    }
}

class FloatingBrowserService : Service() {
    private lateinit var wm: WindowManager
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var tabId: String? = null
    private var web: WebView? = null
    private var bubble = false
    private var savedW = 0
    private var savedH = 0
    private var title: TextView? = null
    private var actionsView: View? = null
    private var gripView: View? = null
    private val titleTicker = object : Runnable {
        override fun run() { web?.let { title?.text = it.title?.takeIf { t -> t.isNotBlank() } ?: it.url.orEmpty() }; root?.postDelayed(this, 1_000) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) { stopSelf(); return START_NOT_STICKY }
        val id = intent?.getStringExtra(EXTRA_TAB) ?: return START_NOT_STICKY.also { stopSelf() }
        startAsForeground()
        if (root != null && id == tabId) return START_NOT_STICKY
        removeWindow()
        tabId = id
        showWindow(id)
        return START_NOT_STICKY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun showWindow(id: String) {
        wm = getSystemService(WindowManager::class.java)
        val engine = EntryPointAccessors.fromApplication(applicationContext, FloatingEntryPoint::class.java).engine()
        val view = engine.peek(id) ?: run { stopSelf(); return }
        engine.rehome(id, this)
        (view.parent as? ViewGroup)?.removeView(view)
        web = view
        _floatingTab.value = id

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val p = WindowManager.LayoutParams(
            (screenW * 0.86f).toInt(), (screenH * 0.45f).toInt(),
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            // NOT_TOUCH_MODAL: even while it has focus (for typing) the window takes only touches inside it; a touch
            // anywhere else goes to the app below and arrives here as ACTION_OUTSIDE, which hands focus back.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            x = prefs.getInt("x", (screenW * 0.07f).toInt()).coerceIn(0, screenW - dp(120))
            y = prefs.getInt("y", (screenH * 0.42f).toInt()).coerceIn(0, screenH - dp(80))
            width = prefs.getInt("w", width).coerceIn(dp(220), screenW)
            height = prefs.getInt("h", height).coerceIn(dp(160), screenH)
        }
        params = p

        val card = PinchFrame(this, onPinch = { f ->
            if (!bubble) {
                val cx = p.x + p.width / 2; val cy = p.y + p.height / 2
                p.width = (p.width * f).toInt().coerceIn(dp(220), screenW)
                p.height = (p.height * f).toInt().coerceIn(dp(160), screenH)
                p.x = (cx - p.width / 2).coerceIn(-p.width / 2, screenW - p.width / 2)
                p.y = (cy - p.height / 2).coerceIn(0, screenH - dp(60))
                safeUpdate()
            }
        }, onPinchEnd = { saveBounds() }).apply {
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.parseColor("#14121C")); setStroke(dp(1), Color.parseColor("#55F3C978")) }
            clipToOutline = true
            elevation = dp(12).toFloat()
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Title bar: drag to move.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.parseColor("#2A2238"), Color.parseColor("#1C1828")))
        }
        val dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#F3C978")) } }
        bar.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        title = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; text = view.title ?: view.url }
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun icon(glyph: String, desc: String, tint: Int = Color.WHITE, onClick: () -> Unit) = TextView(this).apply {
            text = glyph; setTextColor(tint); textSize = 17f; gravity = Gravity.CENTER; contentDescription = desc
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#22FFFFFF")) }
            setOnClickListener { animate().scaleX(0.85f).scaleY(0.85f).setDuration(80).withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(80).start() }.start(); onClick() }
        }
        val lp = { LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginStart = dp(4) } }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        actions.addView(icon("‹", "Back") { if (view.canGoBack()) view.goBack() }, lp())
        actions.addView(icon("⟳", "Reload") { view.reload() }, lp())
        actions.addView(icon("–", "Make it a bubble") { toggleBubble() }, lp())
        actions.addView(icon("⤢", "Open the full app") { openApp() }, lp())
        actions.addView(icon("✕", "Close", Color.parseColor("#FF8A8A")) { stopSelf() }, lp())
        bar.addView(actions)
        actionsView = actions
        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)))
        val content = FrameLayout(this)
        content.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        card.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Resize grip in the corner.
        val grip = View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(Color.parseColor("#AAF3C978")) }
        }
        card.addView(grip, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(3), dp(3)) })
        gripView = grip

        var sx = 0f; var sy = 0f; var px = 0; var py = 0; var moved = false
        bar.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; px = p.x; py = p.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (abs(dx) + abs(dy) > dp(4)) moved = true
                    p.x = (px + dx).toInt(); p.y = (py + dy).toInt(); safeUpdate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (!moved && bubble) toggleBubble(); if (moved) saveBounds() }
            }
            true
        }
        var sw = 0; var sh = 0
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; sw = p.width; sh = p.height }
                MotionEvent.ACTION_MOVE -> {
                    p.width = (sw + (e.rawX - sx)).toInt().coerceIn(dp(220), screenW)
                    p.height = (sh + (e.rawY - sy)).toInt().coerceIn(dp(160), screenH)
                    safeUpdate()
                }
                MotionEvent.ACTION_UP -> saveBounds()
            }
            true
        }
        // Typing needs focus: take it while the page is touched, give it back when you tap outside the window.
        card.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) setFocusable(false); false }
        view.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) setFocusable(true); false }

        root = card
        runCatching { wm.addView(card, p) }.onFailure { stopSelf() }
        card.alpha = 0f; card.scaleX = 0.9f; card.scaleY = 0.9f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).start()
        card.post(titleTicker)
    }

    private fun saveBounds() {
        val p = params ?: return
        if (bubble) return
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("x", p.x).putInt("y", p.y).putInt("w", p.width).putInt("h", p.height).apply()
    }

    private fun setFocusable(on: Boolean) {
        val p = params ?: return
        val f = if (on) p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (f != p.flags) { p.flags = f; safeUpdate() }
    }

    /** Shrinks to a small draggable bubble (the page keeps working), or grows back. */
    private fun toggleBubble() {
        val p = params ?: return
        bubble = !bubble
        // The bubble is a small pill with the page title: drag it anywhere, tap it to bring the window back.
        if (bubble) { savedW = p.width; savedH = p.height; p.width = dp(190); p.height = dp(42) }
        else { p.width = savedW; p.height = savedH }
        actionsView?.visibility = if (bubble) View.GONE else View.VISIBLE
        gripView?.visibility = if (bubble) View.GONE else View.VISIBLE
        root?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(150)?.start()
        safeUpdate()
    }

    private fun safeUpdate() { runCatching { root?.let { wm.updateViewLayout(it, params) } } }

    private fun openApp() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        stopSelf()
    }

    private fun removeWindow() {
        root?.removeCallbacks(titleTicker)
        web?.setOnTouchListener(null)
        (web?.parent as? ViewGroup)?.removeView(web)
        root?.let { runCatching { wm.removeView(it) } }
        root = null
        tabId?.let { id -> runCatching { EntryPointAccessors.fromApplication(applicationContext, FloatingEntryPoint::class.java).engine().rehome(id, null) } }
        web = null
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Floating browser", NotificationManager.IMPORTANCE_MIN))
        val close = PendingIntent.getService(this, 5, Intent(this, FloatingBrowserService::class.java).setAction(ACTION_CLOSE), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Browser is floating")
            .setContentText("Tap ✕ on the window, or here, to close it").setContentIntent(close).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTE_ID, n)
    }

    override fun onDestroy() {
        removeWindow()
        _floatingTab.value = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "kaivo_floating"
        private const val PREFS = "kaivo_floating_window"
        private const val NOTE_ID = 4720
        private const val EXTRA_TAB = "tab"
        private const val ACTION_CLOSE = "kaivo.floating.CLOSE"
        private val _floatingTab = MutableStateFlow<String?>(null)
        /** The tab shown in the floating window, or null. */
        val floatingTab: StateFlow<String?> = _floatingTab.asStateFlow()

        fun canFloat(context: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)

        fun overlaySettings(context: Context): Intent =
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun start(context: Context, tabId: String) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, FloatingBrowserService::class.java).putExtra(EXTRA_TAB, tabId)) }
        }

        fun stop(context: Context) { if (_floatingTab.value != null) context.stopService(Intent(context, FloatingBrowserService::class.java)) }
    }
}
