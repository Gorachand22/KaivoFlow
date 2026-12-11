package com.kaivoflow.feature.rpa.device.recorder

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.kaivoflow.core.rpa.ui.Bounds

/**
 * Shows, for a moment, where a selector's matches are on the screen: each boxed in red with its number, and a
 * line saying how many there are. Used by the element editor's Test.
 */
object ScreenFlash {
    fun show(context: Context, boxes: List<Bounds>, message: String, millis: Long, done: () -> Unit) {
        val wm = context.getSystemService(WindowManager::class.java)
        val view = Boxes(context, boxes, message)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        if (runCatching { wm.addView(view, p) }.isFailure) return done()
        view.postDelayed({ runCatching { wm.removeView(view) }; done() }, millis)
    }

    @SuppressLint("ViewConstructor")
    private class Boxes(context: Context, private val boxes: List<Bounds>, private val message: String) : View(context) {
        private val d = resources.displayMetrics.density
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; color = Snapshots.RED }
        private val fill = Paint().apply { color = 0x26E5484D }
        private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Snapshots.RED }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 13f * d; typeface = Typeface.DEFAULT_BOLD }
        private val banner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE615131C.toInt() }

        override fun onDraw(canvas: Canvas) {
            val at = IntArray(2).also(::getLocationOnScreen)
            canvas.translate(-at[0].toFloat(), -at[1].toFloat())
            boxes.forEachIndexed { i, b ->
                val r = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                canvas.drawRoundRect(r, 4 * d, 4 * d, fill)
                canvas.drawRoundRect(r, 4 * d, 4 * d, stroke)
                if (boxes.size > 1) {
                    val label = "${i + 1}"
                    val w = text.measureText(label) + 12 * d
                    canvas.drawRoundRect(RectF(r.left, r.top - 22 * d, r.left + w, r.top), 6 * d, 6 * d, chip)
                    canvas.drawText(label, r.left + 6 * d, r.top - 6 * d, text)
                }
            }
            val w = text.measureText(message) + 28 * d
            val left = (width - w) / 2
            val top = 64 * d
            canvas.drawRoundRect(RectF(left, top, left + w, top + 36 * d), 18 * d, 18 * d, banner)
            canvas.drawText(message, left + 14 * d, top + 23 * d, text)
        }
    }
}
