package com.kaivoflow.feature.browser.mcp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * Renders Human-Touch-style Set-of-Marks (SOM) colored bounding boxes and numbered pill tags
 * onto WebView screenshots, and encodes screenshots within MCP byte budgets.
 */
object BrowserMcpVisualizer {
    data class MarkBox(
        val ref: String,
        val tag: String,
        val role: String,
        val type: String,
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
    )

    data class EncodedImage(
        val base64: String,
        val mimeType: String,
        val width: Int,
        val height: Int,
    )

    private const val COLOR_BUTTON = 0xFFF59E0B.toInt()   // Amber/Gold
    private const val COLOR_INPUT = 0xFF06B6D4.toInt()    // Cyan
    private const val COLOR_LINK = 0xFF10B981.toInt()     // Emerald
    private const val COLOR_TOGGLE = 0xFFEC4899.toInt()   // Pink
    private const val COLOR_OTHER = 0xFFF97316.toInt()    // Orange

    fun colorFor(tag: String, role: String, type: String): Int = when {
        tag == "a" || role == "link" -> COLOR_LINK
        type == "checkbox" || type == "radio" || role == "checkbox" || role == "radio" || role == "switch" -> COLOR_TOGGLE
        tag in setOf("input", "textarea", "select") || role in setOf("textbox", "combobox", "searchbox") -> COLOR_INPUT
        tag == "button" || role in setOf("button", "tab", "menuitem") || type in setOf("submit", "button") -> COLOR_BUTTON
        else -> COLOR_OTHER
    }

    /**
     * Returns a new annotated bitmap (does not mutate or recycle [source]).
     * CSS coordinates in [marks] are mapped using [viewportWidth] x [viewportHeight].
     */
    fun drawSetOfMarks(
        source: Bitmap,
        marks: List<MarkBox>,
        viewportWidth: Float,
        viewportHeight: Float,
    ): Bitmap {
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        if (marks.isEmpty() || viewportWidth <= 0f || viewportHeight <= 0f) return out

        val canvas = Canvas(out)
        val sx = out.width.toFloat() / viewportWidth
        val sy = out.height.toFloat() / viewportHeight
        val density = (minOf(out.width, out.height) / 360f).coerceIn(1f, 3.5f)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.6f * density).coerceAtLeast(2f)
        }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = (10.5f * density).coerceIn(16f, 32f)
            isFakeBoldText = true
        }
        val textBounds = android.graphics.Rect()
        val placedTags = ArrayList<RectF>(marks.size)

        for (mark in marks) {
            val left = (mark.x * sx).coerceIn(0f, out.width.toFloat() - 2f)
            val top = (mark.y * sy).coerceIn(0f, out.height.toFloat() - 2f)
            val right = ((mark.x + mark.w) * sx).coerceIn(left + 2f, out.width.toFloat())
            val bottom = ((mark.y + mark.h) * sy).coerceIn(top + 2f, out.height.toFloat())
            if (right - left < 3f || bottom - top < 3f) continue

            val color = colorFor(mark.tag, mark.role, mark.type)
            borderPaint.color = color
            canvas.drawRect(left, top, right, bottom, borderPaint)

            val label = mark.ref
            textPaint.getTextBounds(label, 0, label.length, textBounds)
            val padX = 4f * density
            val padY = 2.5f * density
            val tagW = textBounds.width() + padX * 2f
            val tagH = textBounds.height() + padY * 2f

            val tagRect = findFreeTagSpot(left, top, right, bottom, tagW, tagH, out.width.toFloat(), out.height.toFloat(), placedTags)
            placedTags += tagRect
            pillPaint.color = color
            canvas.drawRoundRect(tagRect, 3f * density, 3f * density, pillPaint)
            textPaint.color = if (isDarkColor(color)) Color.WHITE else Color.BLACK
            canvas.drawText(label, tagRect.left + padX, tagRect.bottom - padY, textPaint)
        }
        return out
    }

    /** Tries top-left outside, top-left inside, top-right, bottom-left, bottom-right to reduce overlapping badges. */
    private fun findFreeTagSpot(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        tagW: Float,
        tagH: Float,
        maxW: Float,
        maxH: Float,
        placed: List<RectF>,
    ): RectF {
        val candidates = listOf(
            RectF(left, (top - tagH).coerceAtLeast(0f), (left + tagW).coerceAtMost(maxW), ((top - tagH).coerceAtLeast(0f) + tagH).coerceAtMost(maxH)),
            RectF(left, top, (left + tagW).coerceAtMost(maxW), (top + tagH).coerceAtMost(maxH)),
            RectF((right - tagW).coerceAtLeast(0f), top, right, (top + tagH).coerceAtMost(maxH)),
            RectF(left, (bottom - tagH).coerceAtLeast(0f), (left + tagW).coerceAtMost(maxW), bottom),
            RectF((right - tagW).coerceAtLeast(0f), (bottom - tagH).coerceAtLeast(0f), right, bottom),
        )
        return candidates.firstOrNull { cand -> placed.none { RectF.intersects(it, cand) } } ?: candidates.first()
    }

    private fun isDarkColor(color: Int): Boolean {
        val lum = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return lum < 0.55
    }

    fun cropRegion(
        source: Bitmap,
        box: MarkBox,
        viewportWidth: Float,
        viewportHeight: Float,
        paddingCss: Float = 24f,
    ): Bitmap {
        if (viewportWidth <= 0f || viewportHeight <= 0f) return source.copy(Bitmap.Config.ARGB_8888, false)
        val sx = source.width.toFloat() / viewportWidth
        val sy = source.height.toFloat() / viewportHeight
        val left = ((box.x - paddingCss) * sx).toInt().coerceIn(0, source.width - 1)
        val top = ((box.y - paddingCss) * sy).toInt().coerceIn(0, source.height - 1)
        val right = ((box.x + box.w + paddingCss) * sx).toInt().coerceIn(left + 1, source.width)
        val bottom = ((box.y + box.h + paddingCss) * sy).toInt().coerceIn(top + 1, source.height)
        return Bitmap.createBitmap(source, left, top, right - left, bottom - top)
    }

    fun encode(
        source: Bitmap,
        format: String = "jpeg",
        quality: Int = 65,
        maxDimension: Int = 1440,
        maxBytes: Int = 1_500_000,
    ): EncodedImage? {
        val scale = minOf(1f, maxDimension.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else source

        return try {
            val fmt = format.lowercase()
            val (compressFmt, mime) = when (fmt) {
                "png" -> Bitmap.CompressFormat.PNG to "image/png"
                "webp" -> {
                    @Suppress("DEPRECATION")
                    val webpFmt = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                    webpFmt to "image/webp"
                }
                else -> Bitmap.CompressFormat.JPEG to "image/jpeg"
            }
            val q = quality.coerceIn(35, 90)
            var bytes = compress(scaled, compressFmt, q)
            if (bytes.size > maxBytes && compressFmt != Bitmap.CompressFormat.PNG) {
                bytes = compress(scaled, compressFmt, 40)
            }
            if (bytes.size > maxBytes && compressFmt == Bitmap.CompressFormat.PNG) {
                // Fall back to JPEG when lossless PNG blows past MCP payload budget.
                bytes = compress(scaled, Bitmap.CompressFormat.JPEG, 60)
                if (bytes.size > maxBytes) return null
                return EncodedImage(Base64.encodeToString(bytes, Base64.NO_WRAP), "image/jpeg", scaled.width, scaled.height)
            }
            if (bytes.size > maxBytes) return null
            EncodedImage(Base64.encodeToString(bytes, Base64.NO_WRAP), mime, scaled.width, scaled.height)
        } finally {
            if (scaled !== source) scaled.recycle()
        }
    }

    private fun compress(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray =
        ByteArrayOutputStream().use { out ->
            bitmap.compress(format, quality, out)
            out.toByteArray()
        }
}
