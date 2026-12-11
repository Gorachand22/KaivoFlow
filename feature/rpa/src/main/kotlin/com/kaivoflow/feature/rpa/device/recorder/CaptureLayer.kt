package com.kaivoflow.feature.rpa.device.recorder

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import com.kaivoflow.core.rpa.ui.Bounds
import kotlin.math.hypot

/**
 * The recorder's see-through layer over the app being recorded. It reads every touch first and decides what it
 * means, so only deliberate actions become steps:
 *  - a tap: the red box shows what's under the finger the moment it lands; lifting taps it (recorded);
 *  - any movement: a swipe, scroll or pinch, passed on to the app as it was made (never a tap, never recorded);
 *  - holding still for half a second, or a second finger tapping: the element menu, like a mouse's right click.
 * It draws the red box with the element's kind and a ripple where a step was recorded.
 */
@SuppressLint("ViewConstructor")
internal class CaptureLayer(context: Context, private val listener: Listener) : View(context) {

    /** What the box shows: where the element is and its tag ("Button · Search"). */
    data class Target(val bounds: Bounds, val tag: String)

    interface Listener {
        /**
         * A touch started at (x, y): read the screen as it is now, before the app reacts. False when the touch was
         * only meant to move the recorder's panel out of the way: then it does nothing else.
         */
        fun onTouchStart(x: Int, y: Int): Boolean
        /** The element under (x, y) on the screen read at touch start, or null while it's still being read. */
        fun targetAt(x: Int, y: Int): Target?
        fun onTap(x: Int, y: Int)
        fun onMenu(x: Int, y: Int)
        /** A swipe, scroll or pinch to pass on: each finger's points (screen pixels) and how long it took. */
        fun onPassThrough(strokes: List<List<PointF>>, durationMs: Long)
    }

    private enum class Mode { Idle, Pending, Swipe, Second, Done }

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 1.4f
    private var mode = Mode.Idle
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private val strokes = HashMap<Int, ArrayList<PointF>>()
    private var target: Target? = null
    /** The box stays on an element while its menu is open. */
    private var held: Target? = null
    private var ripple: PointF? = null
    private var rippleT = 0f
    private val loc = IntArray(2)

    /** Holding still: the element menu. */
    private val hold = Runnable {
        if (mode == Mode.Pending) {
            mode = Mode.Done
            target = null; invalidate()
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            listener.onMenu(downX.toInt(), downY.toInt())
        }
    }

    private val red = 0xFFE5484D.toInt()
    private val boxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = red }
    private val boxHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f * density; color = 0x55FFFFFF }
    private val boxFill = Paint().apply { color = 0x1FE5484D }
    private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red }
    private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 12.5f * density; typeface = Typeface.DEFAULT_BOLD }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFE9C46A.toInt() }

    /** Re-reads the element under the finger (the screen finished reading after the touch started). */
    fun refreshTarget() {
        if (mode == Mode.Pending || mode == Mode.Second) { target = listener.targetAt(downX.toInt(), downY.toInt()); invalidate() }
    }

    /** Keeps the box on [t] (an open element menu), or clears it. */
    fun hold(t: Target?) { held = t; invalidate() }

    /** The box shown for a moment on the element a step was just recorded on. */
    private var flashed: Target? = null
    private val unflash = Runnable { flashed = null; invalidate() }

    /** Shows the red box on [t] for a moment (the element of the step just recorded). */
    fun flash(t: Target) {
        if (t.bounds.isEmpty) return
        flashed = t
        removeCallbacks(unflash)
        postDelayed(unflash, FLASH_MS)
        invalidate()
    }

    /** The gold ripple where a step was just recorded. */
    fun pulse(x: Int, y: Int) {
        ripple = PointF(x.toFloat(), y.toFloat())
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420; interpolator = DecelerateInterpolator()
            addUpdateListener { rippleT = it.animatedValue as Float; invalidate() }
            doOnEnd { ripple = null; invalidate() }
            start()
        }
    }

    private fun ValueAnimator.doOnEnd(block: () -> Unit) = addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) = block()
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        getLocationOnScreen(loc)
        val x = e.getX(0) + loc[0]
        val y = e.getY(0) + loc[1]
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.Pending
                removeCallbacks(unflash); flashed = null
                downAt = SystemClock.uptimeMillis(); downX = x; downY = y
                strokes.clear(); strokes[e.getPointerId(0)] = arrayListOf(PointF(x, y))
                target = null
                if (!listener.onTouchStart(x.toInt(), y.toInt())) { mode = Mode.Done; return true }
                // The box shows at once when the screen is already read (refreshTarget shows it when it is).
                target = listener.targetAt(x.toInt(), y.toInt())
                invalidate()
                postDelayed(hold, HOLD_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                track(e)
                // A second finger while the first is still: the element menu (unless the fingers then move).
                mode = if (mode == Mode.Pending) Mode.Second else if (mode == Mode.Done) Mode.Done else Mode.Swipe
                removeCallbacks(hold)
            }
            MotionEvent.ACTION_MOVE -> {
                track(e)
                val moved = hypot(x - downX, y - downY) > slop
                when (mode) {
                    // Any movement is a scroll: it never turns into a tap.
                    Mode.Pending -> if (moved) { mode = Mode.Swipe; removeCallbacks(hold); target = null; invalidate() }
                    Mode.Second -> if (strokes.values.any { s -> s.size > 1 && hypot(s.last().x - s.first().x, s.last().y - s.first().y) > slop * 2 }) { mode = Mode.Swipe; target = null; invalidate() }
                    else -> {}
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                track(e)
                if (mode == Mode.Second) { mode = Mode.Done; target = null; invalidate(); listener.onMenu(downX.toInt(), downY.toInt()) }
            }
            MotionEvent.ACTION_UP -> {
                track(e)
                removeCallbacks(hold)
                val m = mode
                mode = Mode.Idle
                target = null
                when (m) {
                    Mode.Pending -> listener.onTap(downX.toInt(), downY.toInt())
                    Mode.Swipe -> listener.onPassThrough(strokes.values.map { it.toList() }, (SystemClock.uptimeMillis() - downAt).coerceIn(60, 2500))
                    else -> {}
                }
                strokes.clear()
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(hold); mode = Mode.Idle; target = null; strokes.clear(); invalidate() }
        }
        return true
    }

    private fun track(e: MotionEvent) {
        for (i in 0 until e.pointerCount) {
            val id = e.getPointerId(i)
            val p = PointF(e.getX(i) + loc[0], e.getY(i) + loc[1])
            val list = strokes.getOrPut(id) { ArrayList() }
            if (list.isEmpty() || hypot(list.last().x - p.x, list.last().y - p.y) > 2f) list += p
        }
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        (target ?: held ?: flashed)?.let { drawBox(canvas, it) }
        ripple?.let { p ->
            ring.strokeWidth = (1f - rippleT) * 5f * density + 1f
            ring.alpha = ((1f - rippleT) * 255).toInt()
            canvas.drawCircle(p.x, p.y, 14f * density + rippleT * 34f * density, ring)
        }
    }

    private fun drawBox(canvas: Canvas, t: Target) {
        val r = RectF(t.bounds.left.toFloat(), t.bounds.top.toFloat(), t.bounds.right.toFloat(), t.bounds.bottom.toFloat())
        val corner = 4f * density
        canvas.drawRoundRect(r, corner, corner, boxFill)
        canvas.drawRoundRect(r, corner, corner, boxHalo)
        canvas.drawRoundRect(r, corner, corner, boxStroke)
        val label = if (t.tag.length > 34) t.tag.take(33) + "…" else t.tag
        val padH = 8f * density
        val h = 24f * density
        val w = tagText.measureText(label) + padH * 2
        val left = r.left.coerceIn(4f * density, (width - w - 4f * density).coerceAtLeast(4f * density))
        // Above the box; below it when the box touches the top of the screen.
        val top = if (r.top - h - 4f * density > 24f * density) r.top - h - 4f * density else r.bottom + 4f * density
        canvas.drawRoundRect(RectF(left, top, left + w, top + h), 6f * density, 6f * density, tagBg)
        canvas.drawText(label, left + padH, top + h / 2 - (tagText.descent() + tagText.ascent()) / 2, tagText)
    }

    companion object {
        /** How long a finger holds still before the element menu opens. */
        private const val HOLD_MS = 550L
        /** How long the box stays on a just-recorded element. */
        private const val FLASH_MS = 650L
    }
}
