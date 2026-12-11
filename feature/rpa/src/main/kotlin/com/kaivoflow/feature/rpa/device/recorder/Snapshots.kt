package com.kaivoflow.feature.rpa.device.recorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.feature.rpa.device.ScreenService
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Pictures of where each recorded step happened. The phone allows about one screenshot a second, so the last
 * frame is kept and reused in between; a fresh one is taken when a touch starts (before the app reacts) and once
 * the screen has settled after each step. A step's picture is the part of the screen around its element, with the
 * element boxed in red. Android 11+; older phones record without pictures.
 */
internal class Snapshots(private val service: ScreenService, private val folder: File) {
    /** Where the recorder's own panel is on screen (real pixels), kept out of the pictures; null when hidden. */
    var keepOut: () -> Rect? = { null }

    @Volatile private var frame: Bitmap? = null
    @Volatile private var frameAt = 0L
    private val lock = Any()

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** When the screen last changed because of the person (a tap, a swipe, typing, a page scroll). */
    @Volatile private var changedAt = 0L

    /** The screen is changing (an action was just performed): frames taken before it are stale. */
    fun changed() { changedAt = System.currentTimeMillis() }

    /**
     * The screen as it is now (off the main thread); null when pictures aren't possible. The last frame is reused
     * only when it was taken after the screen settled from the last change; otherwise this waits for the phone's
     * one-a-second limit and takes a new one, so a step's picture always shows the screen it happened on.
     */
    fun grab(): Bitmap? {
        if (!supported) return null
        synchronized(lock) {
            val age = System.currentTimeMillis() - frameAt
            val settled = frame != null && frameAt > changedAt + SETTLE_MS
            if (age < MIN_GAP_MS) {
                if (settled) return frame
                Thread.sleep(MIN_GAP_MS - age)
            }
            service.captureFrame()?.let { frame = it; frameAt = System.currentTimeMillis() }
            return frame
        }
    }

    /** The last frame without taking a new one. */
    fun last(): Bitmap? = frame

    /** Saves the part of [screen] around [box] (screen pixels) with the box drawn in red; the file's path, or "". */
    fun save(screen: Bitmap?, box: Bounds): String {
        val bmp = crop(screen ?: return "", box) ?: return ""
        return runCatching {
            folder.mkdirs()
            val f = File(folder, UUID.randomUUID().toString().take(12) + ".jpg")
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            f.path
        }.getOrDefault("")
    }

    /** The crop with the red box, kept in memory (the element menu's header). */
    fun crop(screen: Bitmap, box: Bounds): Bitmap? {
        if (box.isEmpty || screen.isRecycled) return null
        // Element bounds are in the display's real pixels (status and navigation bars included), like the frame;
        // a frame of another size is scaled.
        val (realW, realH) = realSize()
        val sx = screen.width.toFloat() / realW.coerceAtLeast(1)
        val sy = screen.height.toFloat() / realH.coerceAtLeast(1)
        val b = RectF(box.left * sx, box.top * sy, box.right * sx, box.bottom * sy)
        // Some room around the element so it's recognisable, wider than tall like a card.
        val pad = (maxOf(b.width(), b.height()) * 0.45f).coerceIn(40f * sx, 220f * sx)
        val area = RectF(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
        val minW = area.height() * 1.6f
        if (area.width() < minW) { val d = (minW - area.width()) / 2; area.left -= d; area.right += d }
        val minH = area.width() / 2.2f
        if (area.height() < minH) { val d = (minH - area.height()) / 2; area.top -= d; area.bottom += d }
        // The recorder's panel is on screen too: stop the picture at its edge so the step shows the app, not us.
        keepOut()?.let { k ->
            val p = RectF(k.left * sx, k.top * sy, k.right * sx, k.bottom * sy)
            if (p.top >= b.bottom && area.bottom > p.top) area.bottom = p.top
            else if (p.bottom <= b.top && area.top < p.bottom) area.top = p.bottom
        }
        val clip = Rect(
            area.left.toInt().coerceIn(0, screen.width - 1), area.top.toInt().coerceIn(0, screen.height - 1),
            area.right.toInt().coerceIn(1, screen.width), area.bottom.toInt().coerceIn(1, screen.height),
        )
        if (clip.width() < 8 || clip.height() < 8) return null
        val scale = (MAX_WIDTH / clip.width()).coerceAtMost(1f)
        val out = Bitmap.createBitmap((clip.width() * scale).toInt().coerceAtLeast(1), (clip.height() * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(screen, clip, Rect(0, 0, out.width, out.height), Paint(Paint.FILTER_BITMAP_FLAG))
        val r = RectF((b.left - clip.left) * scale, (b.top - clip.top) * scale, (b.right - clip.left) * scale, (b.bottom - clip.top) * scale)
        val stroke = (out.width / 120f).coerceIn(3f, 6f)
        c.drawRoundRect(r, stroke * 1.5f, stroke * 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke + 3f; color = 0x99FFFFFF.toInt() })
        c.drawRoundRect(r, stroke * 1.5f, stroke * 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; color = RED })
        return out
    }

    private fun realSize(): Pair<Int, Int> {
        val wm = service.getSystemService(android.view.WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
    }

    companion object {
        const val RED = 0xFFE5484D.toInt()
        private const val MIN_GAP_MS = 1050L
        /** How long after a change the screen counts as settled (animations, page loads). */
        private const val SETTLE_MS = 650L
        private const val MAX_WIDTH = 560f
    }
}
