package com.kaivoflow.feature.rpa.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.kaivoflow.core.rpa.actions.KeyAction
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.kaivoflow.core.rpa.actions.Gesture
import com.kaivoflow.core.rpa.actions.PhoneButton
import com.kaivoflow.core.rpa.actions.UiAction
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.Picture
import com.kaivoflow.core.rpa.ui.UiFinder
import com.kaivoflow.core.rpa.ui.UiNode
import com.kaivoflow.core.rpa.ui.UiScreen
import com.kaivoflow.core.rpa.ui.UiElement
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * KaivoFlow's accessibility service: the RPA's eyes and hands in other apps. It reads the screen as a tree of
 * elements, acts on them (tap, type, tick, scroll), performs touch gestures and the phone's global buttons, takes
 * screenshots, and hosts the element picker's overlay. It does nothing on its own: it only acts when a flow runs
 * or the person is picking an element. It reads nothing in the background (it ignores accessibility events).
 */
class ScreenService : AccessibilityService() {

    /** The live elements of the last snapshot; a [UiNode.handle] indexes into it. */
    @Volatile private var nodes: List<AccessibilityNodeInfo> = emptyList()
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { instance = this }
    /**
     * An app's window coming to the front feeds "When an app opens" triggers and tells the recorder (while one
     * runs) which app is in front; while recording, text typed into fields is read for the recorded steps.
     * Nothing else is read or kept.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { app -> com.kaivoflow.feature.rpa.trigger.RpaTriggerEngine.current?.onAppOnScreen(app) }
        }
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) com.kaivoflow.feature.rpa.device.recorder.Recorder.onWindowChanged(event.packageName?.toString())
        if (event?.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) event.source?.takeIf { it.isEditable }?.let { com.kaivoflow.feature.rpa.device.recorder.Recorder.onTextChanged(it, event.isPassword || it.isPassword) }
    }
    override fun onInterrupt() = Unit
    override fun onDestroy() { if (instance === this) instance = null; ScreenPicker.stop(); com.kaivoflow.feature.rpa.device.recorder.Recorder.serviceGone(); blockTouches(false); super.onDestroy() }

    // region Reading the screen

    /** The window of the app in front (not the keyboard, the status bar or KaivoFlow's own picker overlay). */
    private fun appRoot(): AccessibilityNodeInfo? {
        val app = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            .filter { it.root?.packageName?.toString()?.let { p -> p != "com.android.systemui" } ?: false }
        return app.firstOrNull { it.isActive }?.root ?: app.firstOrNull { it.isFocused }?.root ?: rootInActiveWindow
    }

    /**
     * The screen as a tree of elements. [fresh] re-reads every element from its app (a run must see text the app
     * just changed); the recorder reads it as the phone already has it, which is many times faster on big pages.
     */
    fun snapshot(fresh: Boolean = true): UiScreen {
        val root = appRoot() ?: throw RpaError("ElementNotFoundError", "The screen can't be read right now (it may be locked or changing).")
        val list = ArrayList<AccessibilityNodeInfo>()
        val tree = tree(root, list, refresh = fresh)
        nodes = list
        val metrics = resources.displayMetrics
        return UiScreen(root.packageName?.toString().orEmpty(), root.window?.title?.toString().orEmpty(), tree, metrics.widthPixels, metrics.heightPixels)
    }

    /**
     * The element tree under [root]; each node's handle indexes into [list]. [refresh] re-reads every element from the
     * app first (a cached copy can still show text the app has since changed); the recorder skips it for speed.
     */
    private fun tree(root: AccessibilityNodeInfo, list: MutableList<AccessibilityNodeInfo>, refresh: Boolean): UiNode {
        fun build(n: AccessibilityNodeInfo, index: Int, depth: Int): UiNode {
            val handle = list.size
            list += n
            if (refresh) n.refresh()
            val r = Rect().also(n::getBoundsInScreen)
            val kids = if (depth > MAX_DEPTH || list.size > MAX_NODES) emptyList() else (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.let { build(it, i, depth + 1) } }
            val className = n.className?.toString().orEmpty()
            return UiNode(
                role = UiFinder.roleOf(className, n.isEditable, n.isCheckable, n.isScrollable),
                className = className,
                text = n.text?.toString().orEmpty(),
                label = n.contentDescription?.toString().orEmpty(),
                id = n.viewIdResourceName?.substringAfter(":id/").orEmpty(),
                hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.hintText?.toString().orEmpty() else "",
                packageName = n.packageName?.toString().orEmpty(),
                bounds = Bounds(r.left, r.top, r.right, r.bottom),
                enabled = n.isEnabled, clickable = n.isClickable, longClickable = n.isLongClickable,
                checkable = n.isCheckable, checked = n.isChecked, selected = n.isSelected, focused = n.isFocused,
                editable = n.isEditable, scrollable = n.isScrollable, visible = n.isVisibleToUser, password = n.isPassword,
                children = kids, index = index, handle = handle,
            )
        }
        return build(root, 0, 0)
    }

    // endregion

    // region Recording support

    /**
     * Home-screen apps and the notification shade (a tap there only opens an app; the "Open app" step says it). Settings' stand-by home
     * screen (shown only while the phone starts) doesn't make Settings a home screen.
     */
    val launchers: Set<String> by lazy {
        val home = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
        packageManager.queryIntentActivities(home, 0)
            .filterNot { it.activityInfo?.name.orEmpty().contains("FallbackHome") || it.activityInfo?.packageName == "com.android.settings" || it.activityInfo?.packageName == packageName }
            .mapNotNull { it.activityInfo?.packageName }.toSet() +
            // The phone's own notification shade and quick settings: pulling it down mid-recording isn't an app to
            // open in a flow ("Open System UI"); an app a notification opens gets its "Open app" step as usual.
            "com.android.systemui"
    }

    /** Where the keyboard is on screen, or null when it's not up. */
    fun keyboardBounds(): Rect? = runCatching {
        windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { w -> Rect().also(w::getBoundsInScreen) }
    }.getOrNull()

    fun appName(pkg: String): String = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    /** The app in front now (not the keyboard, the status bar or KaivoFlow's overlays), or null. */
    fun foregroundApp(): String? = runCatching { appRoot()?.packageName?.toString() }.getOrNull()

    /** An element of the last [snapshot] as a flow element, with selectors written against that screen. */
    fun elementOf(screen: UiScreen, node: UiNode): UiElement =
        UiElement("rec", UiFinder.nameFor(node, screen.width), app = screen.packageName, appName = appName(screen.packageName), selectors = UiFinder.selectorsFor(screen.root, node), pickedBounds = node.bounds)

    /**
     * The screen and its live elements, kept by the caller (the recorder): a later [snapshot] can't change which
     * element a handle means. [UiNode.handle] indexes into the list.
     */
    fun read(): Pair<UiScreen, List<AccessibilityNodeInfo>> {
        val root = appRoot() ?: throw RpaError("ElementNotFoundError", "The screen can't be read right now.")
        val list = ArrayList<AccessibilityNodeInfo>()
        val tree = tree(root, list, refresh = false)
        val m = resources.displayMetrics
        return UiScreen(root.packageName?.toString().orEmpty(), root.window?.title?.toString().orEmpty(), tree, m.widthPixels, m.heightPixels) to list
    }

    /**
     * Taps an element the way the phone's accessibility does, with no touch on the screen: a text field gets the
     * cursor (and its keyboard), anything else is clicked itself or through the parent of about its size that
     * takes clicks. False when nothing took it (the caller then touches the screen).
     */
    fun tapNode(n: AccessibilityNodeInfo, field: Boolean): Boolean {
        n.refresh()
        if (field) {
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return n.performAction(AccessibilityNodeInfo.ACTION_CLICK) || n.isFocused
        }
        return near(n) { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    /** Types into a field the caller holds (see [read]), then presses Enter when asked. */
    fun typeInto(n: AccessibilityNodeInfo, text: String, enter: Boolean): Boolean {
        n.refresh()
        val ok = setText(n, text) || run { n.performAction(AccessibilityNodeInfo.ACTION_CLICK); setText(n, text) }
        if (ok && enter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return ok
    }



    /**
     * Steps an overlay aside while a gesture is sent (main thread): the recorder's capture layer lets its replayed
     * touches reach the app below.
     */
    @Volatile var gestureAside: ((Boolean) -> Unit)? = null

    /** Sends a gesture without waiting (main thread); [done] gets whether the phone performed it. */
    fun sendGesture(gesture: GestureDescription, asideMs: Long = 160, done: (Boolean) -> Unit = {}) {
        val aside = gestureAside
        val send = Runnable {
            val sent = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { aside?.invoke(true); done(true) }
                override fun onCancelled(d: GestureDescription?) { aside?.invoke(true); done(false) }
            }, null)
            if (!sent) { aside?.invoke(true); done(false) }
        }
        // The "let touches through" change reaches the window system a moment later.
        if (aside != null) { aside(false); main.postDelayed(send, asideMs) } else send.run()
    }

    // endregion

    // region Acting

    fun act(handle: Int, action: UiAction, text: String?): Boolean {
        val node = nodes.getOrNull(handle) ?: return false
        node.refresh()
        return when (action) {
            // Only the element itself, or a parent of about its size (a row around its text), takes the tap. Otherwise
            // false, and the run touches its centre like a finger: a far-off parent may "accept" a tap and do nothing.
            UiAction.Click -> near(node) { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            UiAction.LongClick -> near(node) { it.isLongClickable }?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true
            UiAction.Focus -> node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) || node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            UiAction.SetText -> node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text.orEmpty())
            })
            UiAction.ScrollForward -> scrollable(node)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
            UiAction.ScrollBackward -> scrollable(node)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
            UiAction.Expand -> node.performAction(AccessibilityNodeInfo.ACTION_EXPAND)
            UiAction.Collapse -> node.performAction(AccessibilityNodeInfo.ACTION_COLLAPSE)
            UiAction.Select -> node.performAction(AccessibilityNodeInfo.ACTION_SELECT)
        }
    }

    /**
     * The element when [accepts] it, else the nearest parent that does and isn't much bigger (at most 3 times its
     * area, like a list row around a title or a button around its icon).
     */
    private fun near(n: AccessibilityNodeInfo, accepts: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (accepts(n)) return n
        val own = Rect().also(n::getBoundsInScreen).let { it.width().toLong() * it.height() }.coerceAtLeast(1)
        return generateSequence(n.parent) { it.parent }.firstOrNull(accepts)
            ?.takeIf { p -> Rect().also(p::getBoundsInScreen).let { it.width().toLong() * it.height() } <= own * 3 }
    }
    private fun scrollable(n: AccessibilityNodeInfo) = generateSequence(n) { it.parent }.firstOrNull { it.isScrollable }
        ?: (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.takeIf { it.isScrollable } }

    /** Performs a touch gesture and waits until the phone reports it done. */
    fun gesture(g: Gesture): Boolean {
        fun stroke(path: Path, start: Long, duration: Long) = GestureDescription.StrokeDescription(path, start, duration.coerceAtLeast(1))
        val point = Path().apply { moveTo(g.x.toFloat(), g.y.toFloat()) }
        val builder = GestureDescription.Builder()
        when (g.kind) {
            Gesture.Kind.Tap -> builder.addStroke(stroke(point, 0, 60))
            Gesture.Kind.LongPress -> builder.addStroke(stroke(point, 0, g.durationMs.coerceAtLeast(600)))
            Gesture.Kind.DoubleTap -> { builder.addStroke(stroke(point, 0, 50)); builder.addStroke(stroke(Path().apply { moveTo(g.x.toFloat(), g.y.toFloat()) }, 150, 50)) }
            Gesture.Kind.Swipe -> builder.addStroke(stroke(Path().apply { moveTo(g.x.toFloat(), g.y.toFloat()); lineTo(g.toX.toFloat(), g.toY.toFloat()) }, 0, g.durationMs.coerceAtLeast(150)))
        }
        return dispatch(builder.build())
    }

    /** Sends a gesture and waits until the phone reports it done. The touch blocker steps aside for it. */
    private fun dispatch(gesture: GestureDescription): Boolean {
        val done = CountDownLatch(1)
        var ok = false
        val send = Runnable {
            val sent = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { ok = true; setBlockerTouchable(true); done.countDown() }
                override fun onCancelled(d: GestureDescription?) { setBlockerTouchable(true); done.countDown() }
            }, null)
            if (!sent) { setBlockerTouchable(true); done.countDown() }
        }
        main.post {
            // The blocker's "let touches through" change reaches the window system a moment later.
            if (blocker != null) { setBlockerTouchable(false); main.postDelayed(send, 150) } else send.run()
        }
        done.await(15, TimeUnit.SECONDS)
        return ok
    }

    /** Two fingers moving apart (zoom in) or together (zoom out), centred on (x, y). */
    fun pinch(x: Int, y: Int, fromSpan: Int, toSpan: Int, durationMs: Long): Boolean {
        fun finger(sign: Int) = Path().apply {
            moveTo((x + sign * fromSpan / 2f), y.toFloat())
            lineTo((x + sign * toSpan / 2f), y.toFloat())
        }
        val builder = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(finger(-1), 0, durationMs))
            .addStroke(GestureDescription.StrokeDescription(finger(1), 0, durationMs))
        return dispatch(builder.build())
    }

    // region Typing

    /** The text field that has the cursor, in any app. */
    private fun focusedField(): AccessibilityNodeInfo? =
        (findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))?.takeIf { it.isEditable }

    /** A field's real text (some phones report the grey hint as the text of an empty field). */
    private fun textOf(f: AccessibilityNodeInfo): String {
        val t = f.text?.toString().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) f.hintText?.toString() else null
        return if (f.isShowingHintText(t, hint)) "" else t
    }

    private fun AccessibilityNodeInfo.isShowingHintText(t: String, hint: String?): Boolean =
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isShowingHintText) || (hint != null && t == hint)

    private fun setText(f: AccessibilityNodeInfo, text: String): Boolean {
        val ok = f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
        if (ok) select(f, text.length, text.length)
        return ok
    }

    private fun select(f: AccessibilityNodeInfo, start: Int, end: Int) = f.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
    })

    fun typeText(text: String, replace: Boolean): Boolean {
        val f = focusedField() ?: return false
        return setText(f, if (replace) text else textOf(f) + text)
    }

    fun pressKey(key: KeyAction): Boolean {
        val f = focusedField() ?: return false
        val text = textOf(f)
        fun selectAllIfNone() { if (f.textSelectionStart == f.textSelectionEnd) select(f, 0, text.length) }
        return when (key) {
            KeyAction.Enter -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) else setText(f, text + "\n")
            KeyAction.Backspace -> text.isEmpty() || setText(f, text.dropLast(1))
            KeyAction.Clear -> setText(f, "")
            KeyAction.SelectAll -> select(f, 0, text.length)
            KeyAction.Copy -> { selectAllIfNone(); f.performAction(AccessibilityNodeInfo.ACTION_COPY) }
            KeyAction.Cut -> { selectAllIfNone(); f.performAction(AccessibilityNodeInfo.ACTION_CUT) }
            KeyAction.Paste -> f.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
    }

    // endregion

    // region Blocking touches

    private var blocker: View? = null

    /** A see-through layer over everything that swallows the person's touches (the flow's own gestures pass). */
    fun blockTouches(on: Boolean) {
        val done = CountDownLatch(1)
        main.post {
            try { applyBlocker(on) } finally { done.countDown() }
        }
        // Wait until the window system has the layer, so the next gesture sees it (and steps it aside) correctly.
        if (Looper.myLooper() != Looper.getMainLooper()) { done.await(3, TimeUnit.SECONDS); if (on) Thread.sleep(250) }
    }

    private fun applyBlocker(on: Boolean) {
        run {
            val wm = getSystemService(WindowManager::class.java)
            if (!on) { blocker?.let { runCatching { wm.removeView(it) } }; blocker = null; return }
            if (blocker != null) return
            val label = TextView(this).apply {
                text = "KaivoFlow is working · touches are paused"
                setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER
                setPadding(0, (resources.displayMetrics.density * 6).toInt(), 0, (resources.displayMetrics.density * 6).toInt())
                setBackgroundColor(0xCC15131C.toInt())
            }
            val layer = FrameLayout(this).apply {
                setBackgroundColor(0x11000000)
                addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
                setOnTouchListener { _, _ -> true }
            }
            wm.addView(layer, blockerParams(touchable = true))
            blocker = layer
        }
    }

    private fun blockerParams(touchable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    )

    /** Lets the flow's own gesture through the blocker (main thread). */
    private fun setBlockerTouchable(touchable: Boolean) {
        val b = blocker ?: return
        runCatching { getSystemService(WindowManager::class.java).updateViewLayout(b, blockerParams(touchable)) }
    }

    // endregion

    // region Volume buttons

    @Volatile private var volumeWaiter: java.util.concurrent.ArrayBlockingQueue<String>? = null

    /** Waits for Volume up/down (consumed while waiting; every other key passes). Null on timeout or Stop. */
    fun waitVolumeKey(timeoutMs: Long?, cancellation: com.kaivoflow.core.rpa.actions.RunCancellation?): String? {
        val queue = java.util.concurrent.ArrayBlockingQueue<String>(1)
        volumeWaiter = queue
        main.post { serviceInfo = serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS } }
        val hook = cancellation?.onCancel { queue.offer("") }
        try {
            val key = if (timeoutMs == null) queue.take() else queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
            return key?.takeIf { it.isNotEmpty() }
        } finally {
            hook?.close()
            volumeWaiter = null
            main.post { serviceInfo = serviceInfo.apply { flags = flags and android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv() } }
        }
    }

    override fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        val waiter = volumeWaiter ?: return false
        val key = when (event.keyCode) { android.view.KeyEvent.KEYCODE_VOLUME_UP -> "Up"; android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> "Down"; else -> return false }
        if (event.action == android.view.KeyEvent.ACTION_UP) waiter.offer(key)
        return true
    }

    // endregion

    fun phoneButton(b: PhoneButton): Boolean {
        val action = when (b) {
            PhoneButton.Back -> GLOBAL_ACTION_BACK
            PhoneButton.Home -> GLOBAL_ACTION_HOME
            PhoneButton.Recents -> GLOBAL_ACTION_RECENTS
            PhoneButton.Notifications -> GLOBAL_ACTION_NOTIFICATIONS
            PhoneButton.QuickSettings -> GLOBAL_ACTION_QUICK_SETTINGS
            PhoneButton.PowerMenu -> GLOBAL_ACTION_POWER_DIALOG
            PhoneButton.LockScreen -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            PhoneButton.Screenshot -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            PhoneButton.SplitScreen -> GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
        }
        return performGlobalAction(action)
    }

    // endregion

    /**
     * The screen as a bitmap (Android 11+). The phone allows about one screenshot per second, so a refused one is
     * tried again after a moment. Call off the main thread.
     */
    fun capture(): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw RpaError("DeviceFeatureError", "Screenshots need Android 11 or newer.")
        return captureOnce() ?: run { Thread.sleep(1100); captureOnce() } ?: throw RpaError("ScreenshotError", "Couldn't take the screenshot (the phone refused).")
    }

    /** One screenshot now, or null (refused: the phone allows about one a second; Android 11+). Off the main thread. */
    fun captureFrame(): Bitmap? = captureOnce()

    private fun captureOnce(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val done = CountDownLatch(1)
        var bitmap: Bitmap? = null
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                bitmap = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                result.hardwareBuffer.close(); done.countDown()
            }
            override fun onFailure(errorCode: Int) { done.countDown() }
        })
        done.await(10, TimeUnit.SECONDS)
        return bitmap
    }

    /** A screenshot cropped to [area], saved as PNG. */
    fun screenshot(path: String, area: Bounds?) {
        val full = capture()
        val out = if (area == null) full else crop(full, area)
        File(path).parentFile?.mkdirs()
        FileOutputStream(path).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The screen now as grey pixels, for finding images. */
    fun picture(): Picture = toPicture(capture())

    private fun crop(full: Bitmap, area: Bounds): Bitmap {
        val l = area.left.coerceIn(0, full.width - 1); val t = area.top.coerceIn(0, full.height - 1)
        return Bitmap.createBitmap(full, l, t, area.width.coerceIn(1, full.width - l), area.height.coerceIn(1, full.height - t))
    }

    companion object {
        /** A bitmap as grey pixels. */
        fun toPicture(b: Bitmap): Picture {
            val px = IntArray(b.width * b.height)
            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            return Picture.fromArgb(b.width, b.height, px)
        }

        private const val MAX_NODES = 4000
        private const val MAX_DEPTH = 60
        @Volatile var instance: ScreenService? = null
            private set
    }
}
