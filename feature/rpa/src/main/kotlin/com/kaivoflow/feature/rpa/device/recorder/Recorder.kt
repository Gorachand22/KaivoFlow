package com.kaivoflow.feature.rpa.device.recorder

import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import com.kaivoflow.core.rpa.actions.PhoneButton
import com.kaivoflow.core.rpa.record.RecordedEvent
import com.kaivoflow.core.rpa.record.RecordedItem
import com.kaivoflow.core.rpa.record.RecorderSession
import com.kaivoflow.core.rpa.record.RecordingResult
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.core.rpa.ui.UiFinder
import com.kaivoflow.core.rpa.ui.UiNode
import com.kaivoflow.core.rpa.ui.UiScreen
import com.kaivoflow.feature.rpa.device.ScreenService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * The recorder: the person does a task once, in phone apps and in the built-in browser, and every deliberate
 * action becomes a flow step on the spot, shown as a card with a picture of where it happened. It owns the capture
 * layer over apps (see [CaptureLayer]), the panel with the steps, and the sheets (element menu, typing); the web
 * page reports its own actions (see WebScripts.recorder). All state changes happen on the main thread.
 */
object Recorder {

    /** Starting a recording: where pictures go, and how to reach the built-in browser. */
    class Setup(
        val session: RecorderSession,
        val snapshotFolder: File,
        /** Keep a picture of where each step happened. */
        val pictures: Boolean = true,
        /** A light tick as each step is recorded. */
        val haptics: Boolean = true,
        /** Opens [url] in the built-in browser with the page recorder on; false when it can't. */
        val openWeb: (url: String) -> Boolean,
        /** Runs a script in the page being recorded. */
        val webCommand: (String) -> Unit,
        /** Ends the page recorder (the browser goes back). */
        val webStop: () -> Unit,
        /** The steps to add on Done, or null on Cancel. */
        val onDone: (RecordingResult?) -> Unit,
    )

    // region State the panel and sheets draw

    data class Ui(
        val items: List<RecordedItem> = emptyList(),
        /** Bumped on every new or changed step (the panel animates it). */
        val pulse: Int = 0,
        val lastChangedIndex: Int = -1,
        val paused: Boolean = false,
        val expanded: Boolean = false,
        val atTop: Boolean = false,
        /** The step whose settings are open in the panel, or -1. */
        val editing: Int = -1,
        /** Waiting for a tap that picks the element of this step again, or -1. */
        val repicking: Int = -1,
        /** The next tap opens the element menu (for people who'd rather not tap with two fingers). */
        val menuArmed: Boolean = false,
        val inBrowser: Boolean = false,
        val sheet: Sheet? = null,
        val message: String? = null,
        /** The name of the region the recorded steps go into (many recordings make many regions). */
        val region: String = DEFAULT_REGION,
    )

    sealed interface Sheet {
        /** A sheet with a text box: it takes the keyboard, so the panel and the capture layer step back. */
        val typing: Boolean get() = this is Type || this is Comment || this is Website || this is Selector || this is RegionName

        /** The element menu: what can be done with the element under the fingers, with its live values. */
        data class Menu(
            val name: String, val kind: String, val picture: Bitmap?, val web: Boolean, val editable: Boolean, val checkable: Boolean,
            val values: List<Value>, val canBigger: Boolean, val canSmaller: Boolean,
            /** It shows words to wait for; it holds rows (a list) that can be collected. */
            val words: String = "", val list: Boolean = false,
        ) : Sheet
        /** Typing into a field: our own box, so the step is one clean "Fill text field". */
        data class Type(val name: String, val current: String, val password: Boolean, val web: Boolean) : Sheet
        data object Comment : Sheet
        /** Naming the region the steps are added in. */
        data object RegionName : Sheet
        /** Editing how a step's element is found, as text. */
        data class Selector(val index: Int, val text: String, val web: Boolean) : Sheet
        data class Website(val url: String) : Sheet
        data object ConfirmCancel : Sheet
    }

    /** A value the element menu can read, as it is right now ([key] is the step's Attribute). */
    data class Value(val key: String, val label: String, val now: String)

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    // endregion

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    /** The touch's own screen read: never queued behind saving a step (which waits for its picture)… */
    private val reads = Executors.newSingleThreadExecutor()
    /** …nor behind a read ahead of time (see [preRead]). */
    private val preReads = Executors.newSingleThreadExecutor()
    private val shots = Executors.newSingleThreadExecutor()

    private var service: ScreenService? = null
    private var setup: Setup? = null
    private var overlays: Overlays? = null
    private var layer: CaptureLayer? = null
    private var layerParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var sheetView: View? = null
    private var snapshots: Snapshots? = null

    /** A screen as read, with its live elements (a node's handle indexes into [nodes]) and when it was read. */
    private class Read(val screen: UiScreen, val nodes: List<android.view.accessibility.AccessibilityNodeInfo>, val at: Long)

    /** The screen read when the current touch started. */
    private var screenTask: Future<Read?>? = null
    /**
     * The last screen read, kept fresh in the background after every change, so the red box shows at once on a
     * touch. It's only used while it's newer than the last change ([movedAt]); otherwise the box waits for the touch's own read.
     */
    @Volatile private var lastRead: Read? = null
    @Volatile private var movedAt = 0L
    private var frameTask: Future<Bitmap?>? = null

    /** What the open element menu is about: an app element (with the parents walked through) or a web one. */
    private var menuScreen: UiScreen? = null
    private var menuStack: ArrayList<UiNode> = ArrayList()
    private var menuFrame: Bitmap? = null
    private var menuWeb: JSONObject? = null
    private var typeTarget: Pair<UiScreen, UiNode>? = null
    private var typeFrame: Bitmap? = null

    val isActive: Boolean get() = setup != null

    // region Start and finish

    fun start(s: ScreenService, setup: Setup) {
        if (isActive) finish(false)
        service = s
        this.setup = setup
        snapshots = if (setup.pictures) Snapshots(s, setup.snapshotFolder).also { sn ->
            sn.keepOut = {
                panel?.takeIf { it.isShown && it.height > 0 }?.let { v ->
                    val at = IntArray(2).also(v::getLocationOnScreen)
                    android.graphics.Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
                }
            }
        } else null
        _ui.value = Ui()
        val o = Overlays(s)
        overlays = o
        val l = CaptureLayer(s, captureListener)
        layer = l
        val lp = o.params(Overlays.FILL, Overlays.FILL, android.view.Gravity.TOP or android.view.Gravity.START)
        layerParams = lp
        o.add(l, lp)
        // Out of the way while a gesture goes to the app, then back as it should be (a sheet or pause may have changed it).
        s.gestureAside = { back -> if (back) applyLayer() else setLayerTouchable(false) }
        val p = o.params(Overlays.WRAP, Overlays.WRAP, Overlays.BOTTOM).apply { y = dp(28) }
        panelParams = p
        val view = o.compose { RecorderPanel(this) }
        panel = view
        o.add(view, p)
        onWindowChanged(null)
        shots.execute { snapshots?.grab() }
        main.postDelayed(keyboardWatch, 600)
        // Reading what's typed into fields (only while recording).
        main.post {
            runCatching {
                s.serviceInfo = s.serviceInfo.apply { savedEventTypes = eventTypes; eventTypes = eventTypes or android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED }
            }
        }
    }

    private var savedEventTypes = 0

    /** While the keyboard is up the panel sits just above it: it never covers keys, nor the field at the top. */
    private var keyboardTop = 0
    private val keyboardUp: Boolean get() = keyboardTop > 0
    private val keyboardWatch: Runnable = object : Runnable {
        override fun run() {
            val s = service ?: return
            val top = s.keyboardBounds()?.takeIf { !it.isEmpty }?.top ?: 0
            if (top > 0) typing.onKeyboardPoll()
            if (top != keyboardTop) {
                val closed = keyboardTop > 0 && top == 0
                keyboardTop = top; placePanel(top = _ui.value.atTop); fitLayer()
                if (closed) {
                    typing.onKeyboardClosed()
                }
            }
            main.postDelayed(this, 200)
        }
    }

    /** The capture layer stops above the keyboard, so keys go straight to it (what's typed is read from the field). */
    private fun fitLayer() {
        val l = layer ?: return
        val p = layerParams ?: return
        val h = if (keyboardUp) keyboardTop else Overlays.FILL
        if (p.height != h) { p.height = h; overlays?.update(l, p) }
    }

    private fun placePanel(top: Boolean) {
        val p = panelParams ?: return
        val s = service ?: return
        if (placedByHand && !keyboardUp) {
            p.gravity = Overlays.BOTTOM; p.y = handY
            panel?.let { overlays?.update(it, p) }
            return
        }
        if (keyboardUp) {
            val h = s.getSystemService(WindowManager::class.java).let { wm ->
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) wm.maximumWindowMetrics.bounds.height() else s.resources.displayMetrics.heightPixels
            }
            p.gravity = Overlays.BOTTOM
            p.y = (h - keyboardTop + dp(6)).coerceAtLeast(dp(28))
        } else {
            p.gravity = if (top) Overlays.TOP else Overlays.BOTTOM
            p.y = if (top) dp(36) else dp(28)
        }
        panel?.let { overlays?.update(it, p) }
    }

    /** Done (true) adds the steps; Cancel (false) throws them away. */
    fun finish(save: Boolean) {
        val st = setup ?: return
        val result = if (save) st.session.result(region = _ui.value.region.trim().ifBlank { DEFAULT_REGION }) else null
        runCatching { st.webStop() }
        teardown()
        st.onDone(result)
    }

    /** The accessibility service went away: nothing can be recorded any more. */
    fun serviceGone() { if (isActive) { val st = setup; teardown(); st?.onDone(null) } }

    private fun teardown() {
        main.removeCallbacks(keyboardWatch)
        typing.reset()
        service?.let { s -> if (savedEventTypes != 0) runCatching { s.serviceInfo = s.serviceInfo.apply { eventTypes = savedEventTypes } } }
        savedEventTypes = 0
        keyboardTop = 0
        placedByHand = false
        service?.gestureAside = null
        overlays?.closeAll()
        overlays = null; layer = null; panel = null; sheetView = null; layerParams = null; panelParams = null
        setup = null; service = null; snapshots = null; menuFrame = null; typeFrame = null
        _ui.value = Ui()
    }

    // endregion

    // region What the capture layer reports

    private val captureListener = object : CaptureLayer.Listener {
        override fun onTouchStart(x: Int, y: Int): Boolean {
            val s = service ?: return false
            typing.onTouch()
            // Our own gesture landed on the layer (it hadn't stepped aside yet): send it again, waiting longer.
            injecting?.let { g ->
                injecting = null
                if (!retried) { retried = true; main.postDelayed({ inject(g, 400) }, 120) }
                return false
            }
            retried = false
            // A touch right next to the panel moves the panel out of the way, and still acts: the person's tap is
            // never lost (it lands outside the panel, so moving the panel changes nothing under the finger).
            moveAwayFrom(y)
            screenTask = reads.submit<Read?> { readNow(s) }
            frameTask = shots.submit<Bitmap?> { snapshots?.grab() }
            return true
        }

        override fun targetAt(x: Int, y: Int): CaptureLayer.Target? {
            // The screen read for this touch, or the last one while it's being read (the box shows at once).
            val read = screenTask?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() }
                ?: lastRead?.takeIf { it.at > movedAt } ?: return null
            val n = UiFinder.target(read.screen.root, x, y) ?: return null
            return CaptureLayer.Target(n.bounds, tagFor(n))
        }

        override fun onTap(x: Int, y: Int) {
            val ui = _ui.value
            when {
                ui.repicking >= 0 -> resolve(x, y) { screen, node, frame -> repick(ui.repicking, screen, node, frame) }
                ui.menuArmed -> { _ui.update { it.copy(menuArmed = false) }; openMenu(x, y) }
                else -> resolveFast(x, y) { read, node, frameLater -> act(x, y, read, node, frameLater) }
            }
        }

        override fun onMenu(x: Int, y: Int) = openMenu(x, y)

        override fun onPassThrough(strokes: List<List<PointF>>, durationMs: Long) {
            val s = service ?: return
            val b = GestureDescription.Builder()
            strokes.filter { it.isNotEmpty() }.take(GestureDescription.getMaxStrokeCount()).forEach { pts ->
                val path = Path().apply { moveTo(pts[0].x, pts[0].y); if (pts.size == 1) lineTo(pts[0].x + 1, pts[0].y) else pts.drop(1).forEach { lineTo(it.x, it.y) } }
                b.addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtMost(GestureDescription.getMaxGestureDuration())))
            }
            inject(b.build())
        }
    }

    /** Reads the element at (x, y) on the screen as it was when the touch started, then runs [then] on the main thread. */
    private fun resolve(x: Int, y: Int, then: (UiScreen?, UiNode?, Bitmap?) -> Unit) {
        val st = screenTask
        val ft = frameTask
        work.execute {
            val screen = runCatching { st?.get(2, TimeUnit.SECONDS) }.getOrNull()?.screen
            val frame = runCatching { ft?.get(2500, TimeUnit.MILLISECONDS) }.getOrNull() ?: snapshots?.last()
            val node = screen?.let { UiFinder.target(it.root, x, y) }
            main.post { typing.decideEnter(screen); then(screen, node, frame) }
        }
    }

    /**
     * Like [resolve] for a tap, which must happen at once: only the screen is waited for (it's read in a moment);
     * the picture is handed on still being taken, for the step to wait on in the background.
     */
    private fun resolveFast(x: Int, y: Int, then: (Read?, UiNode?, Future<Bitmap?>?) -> Unit) {
        val st = screenTask
        val ft = frameTask
        work.execute {
            val read = runCatching { st?.get(2, TimeUnit.SECONDS) }.getOrNull()
            val node = read?.let { UiFinder.target(it.screen.root, x, y) }
            main.post { typing.decideEnter(read?.screen); then(read, node, ft) }
        }
    }

    /** A tap: fields open the typing sheet; everything else is tapped for real and recorded. */
    private fun act(x: Int, y: Int, read: Read?, node: UiNode?, frameLater: Future<Bitmap?>?) {
        val s = service ?: return
        val screen = read?.screen
        if (screen == null || node == null) { tapThrough(x, y); return }
        val live = read.nodes.getOrNull(node.handle)
        val field = node.editable || node.role == "TextField"
        // A real touch where the finger was, exactly what the person did: every app and web page reacts to it as to
        // a finger (an accessibility click doesn't open the keyboard on a web page's field, and pages that listen
        // for touches ignore it). Only if the phone refuses the touch is the element clicked through accessibility.
        if (field) typing.fieldTapped()
        tapThrough(x, y) { if (live != null) s.tapNode(live, field) }
        // A text field gets the cursor and the phone's keyboard: what's typed is recorded live as one "Fill text
        // field" step (and Enter when the page moves on). Its tap is recorded too: typing into the same field folds it
        // away; when the tap opened another field (a search page's search box), the tap stays so a run opens it too.
        // The element menu's "Type text" covers variables and passwords.
        if (screen.packageName in s.launchers) return
        val kind = if (isToggle(node)) RecordedEvent.Kind.Check else RecordedEvent.Kind.Tap
        record(screen, node, null, x, y, frameLater) { el, pic ->
            RecordedEvent(kind, el, checked = if (kind == RecordedEvent.Kind.Check) !node.checked else null, app = screen.packageName, appName = el.appName, snapshot = pic, at = System.currentTimeMillis())
        }
    }

    /**
     * A real on/off control (check box, switch, radio button, toggle): its tap becomes "Set check box". A web page's
     * tab or chip ("5D", "News") also says it can be selected, but the person tapped it: it stays a tap.
     */
    private fun isToggle(node: UiNode): Boolean = node.checkable && node.role in setOf("CheckBox", "Switch", "RadioButton")

    /** A gesture on its way to the app, until it's done (see [inject]). */
    private var injecting: GestureDescription? = null
    private var retried = false

    /**
     * Sends a gesture to the app under the capture layer, which steps aside for it. If the layer was still in the
     * way (a busy phone applies the change late) the gesture lands on the layer itself: that touch is recognised
     * in onTouchStart and the gesture is sent again with a longer wait, so the person's tap is never lost.
     */
    private fun inject(g: GestureDescription, asideMs: Long = 160, refused: () -> Unit = {}) {
        val s = service ?: return
        injecting = g
        runCatching {
            s.sendGesture(g, asideMs) { done ->
                main.postDelayed({ if (injecting === g) injecting = null }, 80)
                if (!done) main.post(refused)
                settleLater()
            }
        }.onFailure { injecting = null; refused() }
    }

    /** A real touch at (x, y) for the app below; [refused] runs if the phone won't perform it. */
    private fun tapThrough(x: Int, y: Int, refused: () -> Unit = {}) {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        inject(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 50)).build(), refused = refused)
    }

    private fun gestureAt(kind: RecordedEvent.Kind, b: Bounds) {
        val s = service ?: return
        val x = b.centerX.toFloat(); val y = b.centerY.toFloat()
        val builder = GestureDescription.Builder()
        when (kind) {
            RecordedEvent.Kind.LongPress -> builder.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 700))
            RecordedEvent.Kind.DoubleTap -> {
                builder.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 50))
                builder.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 140, 50))
            }
            else -> builder.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 50))
        }
        inject(builder.build())
    }

    /** Saves the step's picture off the main thread, then adds the event the person made. */
    private fun record(screen: UiScreen, node: UiNode, frame: Bitmap?, x: Int, y: Int, frameLater: Future<Bitmap?>? = null, event: (UiElement, String) -> RecordedEvent) {
        val s = service ?: return
        work.execute {
            val el = s.elementOf(screen, node)
            val shot = frame ?: frameLater?.let { runCatching { it.get(2500, TimeUnit.MILLISECONDS) }.getOrNull() } ?: snapshots?.last()
            val pic = snapshots?.save(shot, node.bounds).orEmpty()
            val e = event(el, pic)
            // The ripple where the finger was, and the red box on what was recorded: even a quick tap on a page
            // still being read (no box while the finger was down) shows which element the step uses.
            main.post { add(e); if (x >= 0) { layer?.pulse(x, y); layer?.flash(CaptureLayer.Target(node.bounds, tagFor(node))) } }
        }
    }

    /** Adds an event to the session and shows it. */
    private fun add(e: RecordedEvent) {
        val st = setup ?: return
        val change = st.session.add(e)
        if (change == RecorderSession.Change.Ignored) return
        val items = st.session.items
        // A new step is the last one; a folded one (more typing, Enter) is the last one too.
        _ui.update { it.copy(items = items, pulse = it.pulse + 1, lastChangedIndex = items.lastIndex, message = null) }
        if (st.haptics) panel?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    /** The screen changes now; a fresh picture and a fresh read are taken once it settles, ready for the next touch. */
    private fun settleLater() {
        movedAt = SystemClock.uptimeMillis()
        snapshots?.changed()
        main.removeCallbacks(settleGrab)
        main.postDelayed(settleGrab, 1100)
        main.removeCallbacks(preRead)
        main.postDelayed(preRead, 450)
    }

    private val settleGrab = Runnable { shots.execute { snapshots?.grab() }; preRead.run() }

    /** Reads the screen in the background so the next touch's red box shows at once. */
    private val preRead = Runnable { val s = service; if (s != null && isActive) preReads.execute { readNow(s) } }

    /** Reads the screen; the newest read is kept as [lastRead] and the red box follows it. */
    private fun readNow(s: ScreenService): Read? {
        // Timed from before the read: a change during it leaves this read older than the change.
        val t = SystemClock.uptimeMillis()
        val read = runCatching { s.read().let { (sc, nodes) -> Read(sc, nodes, t) } }.getOrNull() ?: return null
        synchronized(this) { if ((lastRead?.at ?: 0L) < t) lastRead = read }
        main.post { layer?.refreshTarget() }
        return read
    }

    private fun tagFor(n: UiNode): String {
        val kind = UiFinder.kindName(n)
        val what = n.displayName.replace('\n', ' ').trim()
        return if (what.isBlank()) kind else "$kind · $what"
    }

    // endregion

    // region The element menu

    private fun openMenu(x: Int, y: Int) {
        resolve(x, y) { screen, node, frame ->
            if (screen == null || node == null) { message("Nothing to pick there. Try a little to the side."); return@resolve }
            menuScreen = screen; menuFrame = frame; menuWeb = null
            menuStack = arrayListOf(node)
            showMenu()
        }
    }

    private fun showMenu() {
        val screen = menuScreen ?: return
        val node = menuStack.lastOrNull() ?: return
        val pic = menuFrame?.let { snapshots?.crop(it, node.bounds) }
        val values = buildList {
            add(Value("Text", "Text", node.text.ifBlank { node.label }))
            if (node.label.isNotBlank() && node.label != node.text) add(Value("Label", "Label", node.label))
            if (node.hint.isNotBlank()) add(Value("Hint", "Hint", node.hint))
            if (node.id.isNotBlank()) add(Value("Id", "Id", node.id))
            add(Value("Class", "Kind", node.className.substringAfterLast('.')))
            add(Value("Exists", "On screen", "Yes"))
            add(Value("Enabled", "Enabled", if (node.enabled) "Yes" else "No"))
            if (node.checkable) add(Value("Checked", "Ticked", if (node.checked) "Yes" else "No"))
            add(Value("Bounds", "Where", "${node.bounds.left}, ${node.bounds.top} · ${node.bounds.width}×${node.bounds.height}"))
            add(Value("All", "Everything", "all of these as one object"))
        }
        val parent = UiFinder.ancestors(screen.root, node).lastOrNull { !it.bounds.isEmpty }
        layer?.hold(CaptureLayer.Target(node.bounds, tagFor(node)))
        openSheet(Sheet.Menu(UiFinder.nameFor(node, screen.width), UiFinder.kindName(node), pic, web = false, editable = node.editable || node.role == "TextField",
            checkable = node.checkable, values = values, canBigger = parent != null && parent !== screen.root, canSmaller = menuStack.size > 1,
            words = node.text.ifBlank { node.label }, list = node.scrollable || node.children.count { it.visible && it.allText().isNotEmpty() } >= 3))
    }

    fun menuBigger() {
        menuWeb?.let { setup?.webCommand?.invoke("window.__kfRec&&window.__kfRec.parent()"); return }
        val screen = menuScreen ?: return
        val node = menuStack.lastOrNull() ?: return
        val parent = UiFinder.ancestors(screen.root, node).lastOrNull { !it.bounds.isEmpty } ?: return
        menuStack += parent
        showMenu()
    }

    fun menuSmaller() {
        menuWeb?.let { setup?.webCommand?.invoke("window.__kfRec&&window.__kfRec.child()"); return }
        if (menuStack.size > 1) { menuStack.removeAt(menuStack.lastIndex); showMenu() }
    }

    /** A choice in the element menu: Tap, LongPress, DoubleTap, Type, Read:<Attribute>, WaitAppear, WaitDisappear, Screenshot. */
    fun menuChoose(choice: String) {
        val web = menuWeb
        if (web != null) return webMenuChoose(web, choice)
        val screen = menuScreen ?: return
        val node = menuStack.lastOrNull() ?: return
        val frame = menuFrame
        closeSheet()
        val kind = when {
            choice == "Tap" -> if (isToggle(node)) RecordedEvent.Kind.Check else RecordedEvent.Kind.Tap
            choice == "LongPress" -> RecordedEvent.Kind.LongPress
            choice == "DoubleTap" -> RecordedEvent.Kind.DoubleTap
            choice == "Type" -> { openType(screen, node, frame); return }
            choice.startsWith("Read:") -> RecordedEvent.Kind.GetText
            choice == "WaitAppear" -> RecordedEvent.Kind.WaitAppear
            choice == "WaitDisappear" -> RecordedEvent.Kind.WaitDisappear
            choice == "Screenshot" -> RecordedEvent.Kind.Screenshot
            choice == "WaitText" -> RecordedEvent.Kind.WaitText
            choice == "WaitEnabled" -> RecordedEvent.Kind.WaitEnabled
            choice == "Rows" -> RecordedEvent.Kind.ExtractList
            else -> return
        }
        if (kind in setOf(RecordedEvent.Kind.Tap, RecordedEvent.Kind.Check, RecordedEvent.Kind.LongPress, RecordedEvent.Kind.DoubleTap)) gestureAt(kind, node.bounds)
        record(screen, node, frame, node.bounds.centerX, node.bounds.centerY) { found, pic ->
            // A value being read changes from run to run: find it by its place, not by today's words.
            val el = if (kind == RecordedEvent.Kind.GetText) found.copy(selectors = UiFinder.forReading(found.selectors)) else found
            RecordedEvent(kind, el, value = if (kind == RecordedEvent.Kind.WaitText) node.text.ifBlank { node.label } else choice.substringAfter("Read:", ""), checked = if (kind == RecordedEvent.Kind.Check) !node.checked else null,
                app = screen.packageName, appName = el.appName, snapshot = pic, at = System.currentTimeMillis())
        }
    }

    // endregion

    // region Typing

    /** Typing with the phone's keyboard, and its Enter (see [KeyboardTyping]). */
    private val typing = KeyboardTyping(object : KeyboardTyping.Host {
        override val service get() = this@Recorder.service
        override val listening get() = isActive && _ui.value.let { !it.paused && !it.inBrowser && it.sheet == null }
        override val snapshots get() = this@Recorder.snapshots
        override fun show(message: String) = _ui.update { it.copy(message = message) }
        override fun add(event: RecordedEvent) = this@Recorder.add(event)
        override fun readScreen(): Future<UiScreen?> { val s = this@Recorder.service; return reads.submit<UiScreen?> { s?.let { readNow(it)?.screen } } }
        override fun inBackground(block: () -> Unit) = work.execute(block)
    })

    /** Text typed into a field (from the service's text events). */
    fun onTextChanged(source: android.view.accessibility.AccessibilityNodeInfo, password: Boolean) = typing.onTextChanged(source, password)

    /** What the region of recorded steps is called until the person names it. */
    const val DEFAULT_REGION = "Recorded steps"

    private fun openType(screen: UiScreen, node: UiNode, frame: Bitmap?) {
        typeTarget = screen to node; typeFrame = frame
        layer?.hold(CaptureLayer.Target(node.bounds, tagFor(node)))
        val current = if (node.text == node.hint) "" else node.text
        openSheet(Sheet.Type(UiFinder.nameFor(node, screen.width), if (node.password) "" else current, node.password, web = false))
    }

    /** Types [text] into the field now and records one "Fill text field" step. */
    fun type(text: String, hidden: Boolean, pressEnter: Boolean) {
        val (screen, node) = typeTarget ?: return closeSheet()
        val s = service ?: return
        val frame = typeFrame
        closeSheet()
        // A %variable% only has a value when the flow runs: the step keeps it, nothing is typed now.
        // The field as it is now (the screen may have been read again meanwhile), found by its place.
        if (!text.contains('%')) work.execute {
            val (now, nodes) = runCatching { s.read() }.getOrNull() ?: return@execute
            val same = now.root.walk().firstOrNull { it.editable && it.bounds == node.bounds } ?: return@execute
            nodes.getOrNull(same.handle)?.let { s.typeInto(it, text, pressEnter) }
        }
        record(screen, node, frame, node.bounds.centerX, node.bounds.centerY) { el, pic ->
            RecordedEvent(RecordedEvent.Kind.Type, el, value = if (hidden) "" else text, sensitive = hidden, pressEnter = pressEnter,
                app = screen.packageName, appName = el.appName, snapshot = pic, at = System.currentTimeMillis())
        }
        settleLater()
    }

    // endregion

    // region The panel's buttons

    fun togglePause() {
        _ui.update { it.copy(paused = !it.paused) }
        applyLayer()
    }

    fun setExpanded(on: Boolean) { _ui.update { it.copy(expanded = on, editing = -1) } }

    fun edit(index: Int) { _ui.update { it.copy(editing = if (it.editing == index) -1 else index) } }

    fun delete(index: Int) {
        val st = setup ?: return
        st.session.remove(index)
        _ui.update { it.copy(items = st.session.items, editing = -1) }
    }

    fun undo() {
        val st = setup ?: return
        if (st.session.undo()) _ui.update { it.copy(items = st.session.items, editing = -1, message = "Last step removed") }
    }

    fun change(index: Int, params: Map<String, String>) {
        val st = setup ?: return
        st.session.change(index, params)
        _ui.update { it.copy(items = st.session.items) }
    }

    /** The next tap on the screen picks this step's element again. */
    /** Opens the selector of step [index] as text. */
    fun editSelector(index: Int) {
        val el = _ui.value.items.getOrNull(index)?.element ?: return
        val sel = el.selectors.firstOrNull { it.enabled } ?: return
        openSheet(Sheet.Selector(index, com.kaivoflow.core.rpa.ui.SelectorText.format(sel), el.isWeb))
    }

    /** Saves an edited selector: it replaces the one that was tried first; the others stay as back-ups. */
    fun saveSelector(index: Int, text: String) {
        val st = setup ?: return
        val el = _ui.value.items.getOrNull(index)?.element ?: return closeSheet()
        val parsed = runCatching { com.kaivoflow.core.rpa.ui.SelectorText.parse(text, el.isWeb, "Edited") }.getOrNull() ?: return
        val firstOn = el.selectors.indexOfFirst { it.enabled }
        val sels = el.selectors.toMutableList().also { if (firstOn >= 0) it[firstOn] = parsed else it.add(0, parsed) }
        st.session.setSelectors(index, sels)
        closeSheet()
        _ui.update { it.copy(items = st.session.items, expanded = true, editing = index) }
    }

    /** Uses step [index]'s selector [which] first; the others stay after it, in their order, as next tries. */
    fun useSelector(index: Int, which: Int) {
        val st = setup ?: return
        val el = _ui.value.items.getOrNull(index)?.element ?: return
        val chosen = el.selectors.getOrNull(which) ?: return
        st.session.setSelectors(index, listOf(chosen.copy(enabled = true)) + el.selectors.filterIndexed { i, _ -> i != which })
        _ui.update { it.copy(items = st.session.items) }
    }

    fun startRepick(index: Int) { _ui.update { it.copy(repicking = index, expanded = false, editing = -1, message = "Tap the right element") } }

    fun cancelRepick() { _ui.update { it.copy(repicking = -1, message = null) } }

    private fun repick(index: Int, screen: UiScreen?, node: UiNode?, frame: Bitmap?) {
        val s = service ?: return
        if (screen == null || node == null) { message("Nothing there. Tap the element."); return }
        work.execute {
            val el = s.elementOf(screen, node)
            val pic = snapshots?.save(frame, node.bounds).orEmpty()
            main.post {
                val st = setup ?: return@post
                st.session.repick(index, el, pic)
                _ui.update { it.copy(items = st.session.items, repicking = -1, expanded = true, editing = index, pulse = it.pulse + 1, lastChangedIndex = index, message = null) }
                layer?.pulse(node.bounds.centerX, node.bounds.centerY)
            }
        }
    }

    fun armMenu() { _ui.update { it.copy(menuArmed = !it.menuArmed, expanded = false, message = if (!it.menuArmed) "Tap the element" else null) } }

    fun phoneButton(b: PhoneButton) {
        val s = service ?: return
        add(RecordedEvent(RecordedEvent.Kind.PhoneButton, value = b.name, at = System.currentTimeMillis()))
        s.phoneButton(b)
        settleLater()
    }

    fun askComment() = openSheet(Sheet.Comment)

    fun askRegionName() = openSheet(Sheet.RegionName)

    fun renameRegion(name: String) {
        closeSheet()
        _ui.update { it.copy(region = name.trim().ifBlank { DEFAULT_REGION }) }
    }

    /**
     * Adds "Press Enter" after the text just typed: for a keyboard whose Enter wasn't noticed, or to press it now.
     * With the keyboard still up it's pressed for real; otherwise (the page already moved on) it's only recorded.
     */
    fun pressEnter() {
        val s = service ?: return
        val last = _ui.value.items.lastOrNull()
        when {
            last?.step?.action == "Touch.PressKey" -> { _ui.update { it.copy(message = "Enter is already the last step") }; return }
            last?.step?.action != "UI.FillField" -> { _ui.update { it.copy(message = "Enter goes right after typing in a field") }; return }
        }
        typing.forgetEnter()
        val app = s.foregroundApp().orEmpty()
        if (keyboardUp) runCatching { s.pressKey(com.kaivoflow.core.rpa.actions.KeyAction.Enter) }
        add(KeyboardTyping.enterEvent(app))
        settleLater()
    }

    fun addComment(text: String) {
        closeSheet()
        if (text.isNotBlank()) add(RecordedEvent(RecordedEvent.Kind.Comment, value = text.trim(), at = System.currentTimeMillis()))
    }

    fun askWebsite() = openSheet(Sheet.Website("https://"))

    fun openWebsite(url: String) {
        closeSheet()
        val u = url.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        if (u.length < 12) return
        add(RecordedEvent(RecordedEvent.Kind.WebOpen, url = u, at = System.currentTimeMillis()))
        if (setup?.openWeb?.invoke(u) != true) message("The browser couldn't open")
    }

    fun askCancel() { if (_ui.value.items.isEmpty()) finish(false) else openSheet(Sheet.ConfirmCancel) }

    fun closeSheet() = closeSheet(clearPage = true)

    private fun closeSheet(clearPage: Boolean) {
        if (menuWeb != null && clearPage) setup?.webCommand?.invoke("window.__kfRec&&window.__kfRec.clear()")
        menuWeb = null
        overlays?.remove(sheetView)
        sheetView = null
        layer?.hold(null)
        _ui.update { it.copy(sheet = null) }
        applyLayer()
    }

    private fun openSheet(sheet: Sheet) {
        val o = overlays ?: return
        val typing = sheet.typing
        _ui.update { it.copy(sheet = sheet, expanded = false) }
        overlays?.remove(sheetView)
        val view = o.compose { RecorderSheet(this) }
        sheetView = view
        // Typing sheets sit at the top so the keyboard never covers them.
        o.add(view, o.params(Overlays.FILL, Overlays.WRAP, if (typing) Overlays.TOP else Overlays.BOTTOM, focusable = typing).apply { if (typing) y = dp(36) })
        applyLayer()
    }

    private fun message(text: String) {
        _ui.update { it.copy(message = text) }
        main.postDelayed({ _ui.update { if (it.message == text) it.copy(message = null) else it } }, 2600)
    }

    // endregion

    // region Which app is in front

    /** The app in front changed: the capture layer steps aside over KaivoFlow's own browser (the page records itself). */
    fun onWindowChanged(app: String?) {
        val s = service ?: return
        if (!isActive) return
        // The recorder's own panel and sheets opening don't change the app's screen (its last read stays good).
        if (app != s.packageName) {
            movedAt = SystemClock.uptimeMillis()
            main.removeCallbacks(preRead)
            main.postDelayed(preRead, 450)
        }
        main.post {
            val app = s.foregroundApp()
            val own = app == s.packageName
            if (own != _ui.value.inBrowser) _ui.update { it.copy(inBrowser = own) }
            applyLayer()
        }
    }

    private fun applyLayer() {
        val ui = _ui.value
        val typing = ui.sheet?.typing == true
        setLayerTouchable(!ui.paused && !ui.inBrowser && !typing)
        layer?.visibility = if (ui.paused || ui.inBrowser) View.GONE else View.VISIBLE
    }

    private fun setLayerTouchable(on: Boolean) {
        val o = overlays ?: return
        val l = layer ?: return
        val p = layerParams ?: return
        val want = on && !_ui.value.paused && !_ui.value.inBrowser && _ui.value.sheet?.typing != true
        val flags = if (want) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (flags != p.flags) { p.flags = flags; o.update(l, p) }
    }

    /** The panel moves to the other edge when a touch lands near it. */
    /**
     * The panel moves to the other edge only when a touch lands right next to it (it never jumps around otherwise);
     * true when it moved. A panel the person dragged into place stays there.
     */
    private fun moveAwayFrom(y: Int): Boolean {
        val v = panel ?: return false
        if (keyboardUp || v.height == 0 || placedByHand) return false
        val at = IntArray(2).also(v::getLocationOnScreen)
        val margin = dp(40)
        if (y < at[1] - margin || y > at[1] + v.height + margin) return false
        val toTop = !_ui.value.atTop
        _ui.update { it.copy(atTop = toTop) }
        placePanel(top = toTop)
        return true
    }

    /** Set once the person drags the panel: it stays where they put it. */
    private var placedByHand = false
    private var handY = 0

    /** Drags the panel up or down by [dy] pixels (the person's finger on it). */
    fun dragPanel(dy: Float) {
        val s = service ?: return
        val p = panelParams ?: return
        val v = panel ?: return
        val h = s.getSystemService(WindowManager::class.java).let { wm ->
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) wm.maximumWindowMetrics.bounds.height() else s.resources.displayMetrics.heightPixels
        }
        if (p.gravity != Overlays.BOTTOM) {
            // Measure from the bottom from now on, keeping it where it is.
            val at = IntArray(2).also(v::getLocationOnScreen)
            p.gravity = Overlays.BOTTOM
            p.y = h - at[1] - v.height
        }
        placedByHand = true
        p.y = (p.y - dy.toInt()).coerceIn(dp(8), (h - v.height - dp(24)).coerceAtLeast(dp(8)))
        handY = p.y
        overlays?.update(v, p)
        val top = p.y > h / 2
        if (top != _ui.value.atTop) _ui.update { it.copy(atTop = top) }
    }

    private fun dp(v: Int): Int = ((service?.resources?.displayMetrics?.density ?: 3f) * v).toInt()

    // endregion

    // region Web pages (the built-in browser)

    /**
     * An action the page recorder reported. "Aim" (a touch started) takes a fresh picture; "Menu" opens the element
     * menu for a web element; everything else is a step.
     */
    fun onWebEvent(json: String) {
        if (!isActive) return
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        when (o.optString("kind")) {
            "Aim" -> { frameTask = shots.submit<Bitmap?> { snapshots?.grab() }; return }
            "Moved" -> { settleLater(); return }
            "Menu" -> { openWebMenu(o); return }
        }
        val box = screenBox(o)
        val ft = frameTask
        work.execute {
            val frame = runCatching { ft?.get(2500, TimeUnit.MILLISECONDS) }.getOrNull() ?: snapshots?.last()
            val pic = if (box != null) snapshots?.save(frame, box).orEmpty() else ""
            val e = RecordedEvent.fromWeb(json, System.currentTimeMillis(), pic) ?: return@execute
            main.post { add(e); if (e.kind != RecordedEvent.Kind.GetText && e.kind != RecordedEvent.Kind.WaitAppear && e.kind != RecordedEvent.Kind.WaitDisappear && e.kind != RecordedEvent.Kind.Screenshot &&
                e.kind != RecordedEvent.Kind.WaitText && e.kind != RecordedEvent.Kind.WaitEnabled && e.kind != RecordedEvent.Kind.ExtractList) settleLater() }
        }
    }

    /** Where the element is on the phone's screen (the browser adds "screen" in pixels), or null. */
    private fun screenBox(o: JSONObject): Bounds? {
        val a = o.optJSONArray("screen") ?: return null
        if (a.length() < 4) return null
        return Bounds(a.optInt(0), a.optInt(1), a.optInt(2), a.optInt(3)).takeIf { !it.isEmpty }
    }

    private fun openWebMenu(o: JSONObject) {
        menuWeb = o; menuScreen = null; menuStack = ArrayList()
        val box = screenBox(o)
        val ft = frameTask
        work.execute {
            val frame = runCatching { ft?.get(2500, TimeUnit.MILLISECONDS) }.getOrNull() ?: snapshots?.last()
            val pic = if (frame != null && box != null) snapshots?.crop(frame, box) else null
            main.post {
                menuFrame = frame
                val el = o.optJSONObject("el")
                val tag = el?.optString("tag").orEmpty()
                val name = com.kaivoflow.core.rpa.web.WebSelectors.nameFor(tag, el?.optString("type").orEmpty(),
                    el?.optString("text").orEmpty().ifBlank { el?.optString("label").orEmpty() }.ifBlank { el?.optString("placeholder").orEmpty() })
                val v = o.optJSONObject("values") ?: JSONObject()
                val values = buildList {
                    add(Value("Text", "Text", v.optString("Text")))
                    if (v.optString("Value").isNotEmpty()) add(Value("Value", "Value", v.optString("Value")))
                    if (v.optString("Href").isNotEmpty()) add(Value("Href", "Link address", v.optString("Href")))
                    if (v.optString("Src").isNotEmpty()) add(Value("Src", "Picture address", v.optString("Src")))
                    if (v.optString("Title").isNotEmpty()) add(Value("Title", "Title", v.optString("Title")))
                    add(Value("Exists", "On the page", "Yes"))
                    add(Value("Disabled", "Disabled", if (v.optBoolean("Disabled")) "Yes" else "No"))
                }
                openSheet(Sheet.Menu(name, tag.ifBlank { "element" }, pic, web = true, editable = o.optBoolean("editable"), checkable = false,
                    values = values, canBigger = o.optBoolean("canParent"), canSmaller = o.optBoolean("canChild")))
            }
        }
    }

    private fun webMenuChoose(o: JSONObject, choice: String) {
        val st = setup ?: return
        if (choice == "Tap") { st.webCommand("window.__kfRec&&window.__kfRec.act('click')"); closeSheet(clearPage = false); return }
        closeSheet()
        val kind = when {
            choice.startsWith("Read:") -> "GetText"
            choice == "WaitAppear" -> "WaitAppear"
            choice == "WaitDisappear" -> "WaitDisappear"
            choice == "Screenshot" -> "Screenshot"
            else -> return
        }
        val json = JSONObject(o.toString()).put("kind", kind).put("value", choice.substringAfter("Read:", "")).toString()
        onWebEvent(json)
    }

    // endregion
}
