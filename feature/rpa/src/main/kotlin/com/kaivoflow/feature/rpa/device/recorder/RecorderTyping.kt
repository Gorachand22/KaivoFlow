package com.kaivoflow.feature.rpa.device.recorder

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.kaivoflow.core.rpa.record.RecordedEvent
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiScreen
import com.kaivoflow.feature.rpa.device.ScreenService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Typing with the phone's own keyboard while recording, and the keyboard's Enter.
 *
 * What's typed is read from the field (never from the keyboard) and folds into one "Fill text field" step. Apps that
 * report typing send text events ([onTextChanged]); the rest are read while the keyboard is up ([onKeyboardPoll]).
 * Enter can't be seen directly: when the keyboard closes right after typing and the screen then moves on, the
 * keyboard's Enter/Search did it. Closing it with Back leaves the screen as it was, and records nothing.
 *
 * Runs on the main thread; slow reads go to the [Host]'s background thread.
 */
internal class KeyboardTyping(private val host: Host) {

    /** What the recorder lends: the service, its threads and pictures, and where events and messages go. */
    interface Host {
        val service: ScreenService?
        /** Recording and nothing in the way (not paused, not in the built-in browser, no sheet open). */
        val listening: Boolean
        val snapshots: Snapshots?
        fun show(message: String)
        fun add(event: RecordedEvent)
        /** Reads the screen on the screen-reading thread. */
        fun readScreen(): Future<UiScreen?>
        fun inBackground(block: () -> Unit)
    }

    private val main = Handler(Looper.getMainLooper())

    /** The field last typed into, and the screen's words as typing began (to notice Enter). */
    private class Typed(val app: String, val bounds: Bounds, val text: String, val words: Set<String>, val at: Long)

    private var typed: Typed? = null
    /** Typing that ended with the keyboard closing, not yet known to be Enter or Back. */
    private var pendingEnter: Typed? = null

    private var typingKey = ""
    private var typingFlush = Runnable {}
    private var typingStart: Future<UiScreen?>? = null
    /** Typing waits to be written (it's written when the typing pauses). */
    private var flushPending = false
    /** The keyboard closed while typing waited: check for Enter once it's written. */
    private var enterAfterFlush = false

    /** When a text field was last tapped. */
    private var fieldTappedAt = 0L
    /** The focused field and its text when last looked at. */
    private var lastFieldKey: String? = null
    private var lastFieldText: String? = null

    /** A text field was just tapped: for a moment its text is the app's (a search box showing the last search). */
    fun fieldTapped() { fieldTappedAt = SystemClock.uptimeMillis() }

    /** The person touched the screen: the typing before it is over (a later keyboard close isn't its Enter). */
    fun onTouch() { typed = null }

    /** Enter is being added by hand: nothing waits to be decided any more. */
    fun forgetEnter() { pendingEnter = null; typed = null }

    fun reset() {
        main.removeCallbacks(typingFlush)
        typed = null; pendingEnter = null
        flushPending = false; enterAfterFlush = false
        typingKey = ""; typingStart = null
        lastFieldKey = null; lastFieldText = null
    }

    /**
     * Text typed into a field of the app being recorded: shown at once, written as a step when the typing pauses.
     * Passwords aren't kept.
     */
    fun onTextChanged(source: AccessibilityNodeInfo, password: Boolean) {
        val s = host.service ?: return
        if (!host.listening) return
        val pkg = source.packageName?.toString() ?: return
        if (pkg == s.packageName) return
        // Right after a field is tapped the app may fill it itself: that isn't typing. Nobody types that fast, and
        // later keystrokes carry the whole text anyway.
        if (SystemClock.uptimeMillis() - fieldTappedAt < FIELD_SETTLE_MS) return
        // Typing happens on the phone's keyboard: with no keyboard up, the app changed the text itself (a page
        // coming back fills its search box again).
        if (s.keyboardBounds()?.isEmpty != false) return
        val text = if (password) "" else source.text?.toString().orEmpty().let { t ->
            val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) source.hintText?.toString() else null
            if (hint != null && t == hint) "" else t
        }
        host.show(if (password) "Typing a password…" else "Typing “${text.takeLast(34)}”")
        val r = android.graphics.Rect().also(source::getBoundsInScreen)
        val key = "$pkg/${source.viewIdResourceName}/${r.left},${r.top}"
        // The screen as typing into this field began: the field is surely on it, even if Enter moves on in a flash.
        if (key != typingKey) typingStart = host.readScreen()
        typingKey = key
        val start = typingStart
        main.removeCallbacks(typingFlush)
        typingFlush = Runnable {
            flushPending = false
            if (key != typingKey) return@Runnable
            host.inBackground {
                fun fieldIn(sc: UiScreen?) = sc?.root?.walk()?.firstOrNull { it.editable && it.bounds.left == r.left && it.bounds.top == r.top }
                val early = runCatching { start?.get(1, TimeUnit.SECONDS) }.getOrNull()
                // The field as an element of the screen it's on (selectors against that screen): now, or as typing began.
                val now = runCatching { s.snapshot(fresh = false) }.getOrNull()
                val (screen, node) = fieldIn(now)?.let { now to it } ?: fieldIn(early)?.let { early to it } ?: (null to null)
                if (screen == null || node == null) { main.post { enterAfterFlush = false }; return@inBackground }
                val el = s.elementOf(screen, node)
                val shots = host.snapshots
                val frame = if (screen === now) shots?.grab() else shots?.last()
                val pic = shots?.save(frame, node.bounds).orEmpty()
                val e = RecordedEvent(RecordedEvent.Kind.Type, el, value = text, sensitive = password, app = pkg, appName = el.appName, snapshot = pic, at = System.currentTimeMillis())
                val words = (early ?: screen).root.allText().toSet()
                main.post {
                    host.add(e); typed = Typed(pkg, node.bounds, text, words, System.currentTimeMillis())
                    // The keyboard closed before this was written: now it can be told whether that was Enter.
                    if (enterAfterFlush) { enterAfterFlush = false; checkEnter() }
                }
            }
        }
        flushPending = true
        main.postDelayed(typingFlush, FLUSH_MS)
    }

    /**
     * While the keyboard is up: reads the field that has it, for apps that don't report typing. A field seen for the
     * first time only sets what it starts with: text an app puts in a field isn't typing.
     */
    fun onKeyboardPoll() {
        val s = host.service ?: return
        val f = runCatching { s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return
        if (!f.isEditable || f.packageName?.toString() == s.packageName) return
        val text = f.text?.toString().orEmpty()
        val r = android.graphics.Rect().also(f::getBoundsInScreen)
        val key = "${f.packageName}/${f.viewIdResourceName}/${r.left},${r.top}"
        val sameField = key == lastFieldKey
        val old = lastFieldText
        lastFieldKey = key; lastFieldText = text
        if (!sameField || SystemClock.uptimeMillis() - fieldTappedAt < FIELD_SETTLE_MS) return
        if (old != null && old != text) onTextChanged(f, f.isPassword)
    }

    /** The keyboard went away: was it Enter? (Typed and closed at once: the typing is written first.) */
    fun onKeyboardClosed() {
        lastFieldKey = null; lastFieldText = null
        if (flushPending) { enterAfterFlush = true; main.removeCallbacks(typingFlush); typingFlush.run() } else checkEnter()
    }

    /**
     * The keyboard closed right after typing, with no tap in between. A search loads before the page changes, so
     * the screen is looked at a few times; if it's still loading when the person touches the screen, that touch
     * decides it ([decideEnter]), so a slow page never loses Enter.
     */
    private fun checkEnter() {
        val t = typed ?: return
        typed = null
        if (System.currentTimeMillis() - t.at > 8000) return
        val s = host.service ?: return
        pendingEnter = t
        fun look(tries: List<Long>) {
            if (tries.isEmpty()) return
            main.postDelayed({
                if (pendingEnter !== t || host.service == null) return@postDelayed
                host.inBackground {
                    val screen = runCatching { s.snapshot(fresh = false) }.getOrNull()
                    val moved = screen != null && movedOn(screen, t)
                    main.post { if (pendingEnter === t) { if (moved) { pendingEnter = null; addEnter(t.app) } else look(tries.drop(1)) } }
                }
            }, tries.first())
        }
        look(listOf(700, 800, 1000, 1500))
    }

    /** The screen at the next touch settles a pending Enter: moved on means the keyboard's Enter/Search did it. */
    fun decideEnter(screen: UiScreen?) {
        val t = pendingEnter ?: return
        pendingEnter = null
        if (screen != null && System.currentTimeMillis() - t.at < 60_000 && movedOn(screen, t)) addEnter(t.app)
    }

    /** The field is gone, shows something else than what was typed, or most of the screen's words changed. */
    private fun movedOn(screen: UiScreen, t: Typed): Boolean {
        if (screen.packageName != t.app) return true
        val field = screen.root.walk().firstOrNull { it.editable && it.bounds == t.bounds } ?: return true
        if (t.text.isNotEmpty() && field.text != t.text) return true
        val words = screen.root.allText().toSet()
        val kept = if (t.words.isEmpty()) 1.0 else t.words.count { it in words }.toDouble() / t.words.size
        return kept < 0.6
    }

    private fun addEnter(app: String) = host.add(enterEvent(app))

    companion object {
        /** How long after a field is tapped its text is the app's, not typing. */
        private const val FIELD_SETTLE_MS = 700L
        /** Typing is written as a step once it pauses this long. */
        private const val FLUSH_MS = 300L

        fun enterEvent(app: String) = RecordedEvent(RecordedEvent.Kind.Key, value = "Enter", app = app, at = System.currentTimeMillis())
    }
}
