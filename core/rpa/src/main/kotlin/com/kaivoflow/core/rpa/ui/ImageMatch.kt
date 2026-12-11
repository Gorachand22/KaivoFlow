package com.kaivoflow.core.rpa.ui

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/** A picture as grey levels (0–255), row by row. The phone turns screenshots and saved images into these. */
class Picture(val width: Int, val height: Int, val gray: IntArray) {
    init { require(gray.size == width * height) { "picture size doesn't match its pixels" } }
    operator fun get(x: Int, y: Int) = gray[y * width + x]

    companion object {
        /** From ARGB pixels (Android's Bitmap.getPixels), using the usual brightness weights. */
        fun fromArgb(width: Int, height: Int, argb: IntArray) = Picture(width, height, IntArray(argb.size) { i ->
            val p = argb[i]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        })
    }
}

/** An image saved in a flow (the Images pane): a name, its file, and its size in pixels. */
@Serializable
data class RpaImage(val id: String, val name: String, val file: String, val width: Int = 0, val height: Int = 0)

/** Where an image was found: its box on screen and how different it looked (0 = identical, 100 = nothing alike). */
data class ImageMatch(val bounds: Bounds, val difference: Double)

/**
 * Finds a small picture inside a bigger one (a button's image on a screenshot).
 *
 * It compares *shapes*, not plain brightness: the score is the correlation between the picture and each spot
 * (1 = same pattern), so a flat area can't pass for a button, and a slightly brighter or darker theme still
 * matches. Difference = (1 − correlation) × 100, so a tolerance of 10 asks for a 90 % match.
 *
 * Coarse to fine: both are shrunk so the picture is about 16 pixels across; every spot is scored there, the best
 * few are then checked at full size around where they were found.
 */
object ImageFinder {
    private const val KEEP = 8

    fun find(screen: Picture, image: Picture, tolerance: Double, area: Bounds? = null): ImageMatch? {
        if (image.width > screen.width || image.height > screen.height || image.width == 0 || image.height == 0) return null
        val region = (area ?: Bounds(0, 0, screen.width, screen.height)).let {
            Bounds(it.left.coerceIn(0, screen.width), it.top.coerceIn(0, screen.height), it.right.coerceIn(0, screen.width), it.bottom.coerceIn(0, screen.height))
        }
        if (region.width < image.width || region.height < image.height) return null
        val step = (minOf(image.width, image.height) / 16).coerceIn(1, 8)
        val s = shrink(screen, step)
        val t = shrink(image, step)
        val tStats = Stats.of(t)

        // Best coarse spots by correlation, kept sorted best first (score, x, y).
        val spots = ArrayList<Triple<Double, Int, Int>>(KEEP + 1)
        val x1 = (region.right / step) - t.width; val y1 = (region.bottom / step) - t.height
        for (y in region.top / step..y1) for (x in region.left / step..x1) {
            val score = correlation(s, t, tStats, x, y)
            if (spots.size == KEEP && score <= spots.last().first) continue
            val at = spots.indexOfFirst { it.first < score }.let { if (it < 0) spots.size else it }
            spots.add(at, Triple(score, x, y))
            if (spots.size > KEEP) spots.removeAt(spots.size - 1)
        }
        if (spots.isEmpty()) return null

        val full = Stats.of(image)
        var best: ImageMatch? = null
        for ((_, sx, sy) in spots) {
            val cx = sx * step; val cy = sy * step
            for (y in (cy - step).coerceAtLeast(region.top)..(cy + step).coerceAtMost(region.bottom - image.height))
                for (x in (cx - step).coerceAtLeast(region.left)..(cx + step).coerceAtMost(region.right - image.width)) {
                    val d = (1 - correlation(screen, image, full, x, y)) * 100
                    if (best == null || d < best.difference) best = ImageMatch(Bounds(x, y, x + image.width, y + image.height), d)
                }
        }
        return best?.takeIf { it.difference <= tolerance.coerceIn(0.0, 100.0) }
    }

    /** Mean and spread of a picture's grey levels. */
    private class Stats(val mean: Double, val norm: Double) {
        companion object {
            fun of(p: Picture): Stats {
                val n = p.gray.size
                val mean = p.gray.sum().toDouble() / n
                var sq = 0.0
                for (g in p.gray) { val d = g - mean; sq += d * d }
                return Stats(mean, sqrt(sq))
            }
        }
    }

    /**
     * Correlation (−1…1) of [image] with the spot at (x, y) on [screen]. A picture with no pattern at all (one flat
     * colour) is compared by brightness instead, scaled to the same range.
     */
    private fun correlation(screen: Picture, image: Picture, st: Stats, x: Int, y: Int): Double {
        val n = image.width * image.height
        var sum = 0L; var sumSq = 0L
        for (j in 0 until image.height) {
            val row = (y + j) * screen.width + x
            for (i in 0 until image.width) { val v = screen.gray[row + i]; sum += v; sumSq += v.toLong() * v }
        }
        val mean = sum.toDouble() / n
        val spotNorm = sqrt((sumSq - sum.toDouble() * mean).coerceAtLeast(0.0))
        if (st.norm < 1e-6) return 1 - kotlin.math.abs(mean - st.mean) / 255.0
        if (spotNorm < 1e-6) return 0.0
        var cross = 0.0
        for (j in 0 until image.height) {
            val row = (y + j) * screen.width + x
            val irow = j * image.width
            for (i in 0 until image.width) cross += (screen.gray[row + i] - mean) * (image.gray[irow + i] - st.mean)
        }
        return cross / (spotNorm * st.norm)
    }

    /** Box-averages [p] down by [step]. */
    fun shrink(p: Picture, step: Int): Picture {
        if (step <= 1) return p
        val w = p.width / step; val h = p.height / step
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0
            for (j in 0 until step) { val row = (y * step + j) * p.width + x * step; for (i in 0 until step) sum += p.gray[row + i] }
            out[y * w + x] = sum / (step * step)
        }
        return Picture(w, h, out)
    }
}
