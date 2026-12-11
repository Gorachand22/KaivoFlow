package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.Gesture
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.ImageFinder
import com.kaivoflow.core.rpa.ui.Picture
import com.kaivoflow.core.rpa.ui.RpaImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Phase 9 (part B): finding pictures on the screen. */
class Phase9ImagesTest {

    /** A noisy "screen" with a distinctive icon pasted at (x, y). */
    private fun screenWith(icon: Picture, x: Int, y: Int, w: Int = 540, h: Int = 1200, seed: Int = 1): Picture {
        val r = Random(seed)
        val px = IntArray(w * h) { (it % w / 7 + it / w / 9 + r.nextInt(20)) % 256 }
        for (j in 0 until icon.height) for (i in 0 until icon.width) px[(y + j) * w + x + i] = icon[i, j]
        return Picture(w, h, px)
    }

    private fun icon(size: Int = 48) = Picture(size, size, IntArray(size * size) { i -> val x = i % size; val y = i / size; if ((x / 8 + y / 8) % 2 == 0) 250 else if (x == y) 0 else 120 })

    @Test fun findsAnIconAndItsPosition() {
        val ic = icon()
        val m = ImageFinder.find(screenWith(ic, 301, 777), ic, 10.0)!!
        assertEquals(Bounds(301, 777, 349, 825), m.bounds)
        assertTrue(m.difference < 1.0)
    }

    @Test fun toleratesSmallChangesButNotADifferentPicture() {
        val ic = icon()
        // The same icon a little brighter, as after a theme change.
        val brighter = Picture(ic.width, ic.height, IntArray(ic.gray.size) { (ic.gray[it] + 12).coerceAtMost(255) })
        val screen = screenWith(brighter, 100, 200)
        assertEquals(Bounds(100, 200, 148, 248), ImageFinder.find(screen, ic, 10.0)!!.bounds)
        // Shapes are compared, so a brighter theme still matches closely.
        assertEquals(Bounds(100, 200, 148, 248), ImageFinder.find(screen, ic, 2.0)!!.bounds)
        val other = Picture(48, 48, IntArray(48 * 48) { if (it % 3 == 0) 0 else 255 })
        assertNull(ImageFinder.find(screen, other, 10.0))
    }

    @Test fun aButtonDoesNotMatchAFlatAreaOfTheSameColour() {
        // A dark button with a thin white "7", like a calculator key.
        val key = Picture(60, 60, IntArray(3600) { i -> val x = i % 60; val y = i / 60; if ((y in 14..17 && x in 15..45) || (x == 45 - (y - 14) / 2 && y in 14..46)) 240 else 45 })
        val darkScreen = Picture(400, 400, IntArray(160000) { 45 + (it % 3) })
        assertNull(ImageFinder.find(darkScreen, key, 10.0))
        val withKey = Picture(400, 400, darkScreen.gray.copyOf()).also { p -> for (j in 0 until 60) for (i in 0 until 60) p.gray[(200 + j) * 400 + 120 + i] = key[i, j] }
        assertEquals(Bounds(120, 200, 180, 260), ImageFinder.find(withKey, key, 10.0)!!.bounds)
    }

    @Test fun searchesOnlyThePartAskedFor() {
        val ic = icon()
        val screen = screenWith(ic, 400, 1000)
        assertNull(ImageFinder.find(screen, ic, 10.0, Bounds(0, 0, 540, 600)))
        assertEquals(400, ImageFinder.find(screen, ic, 10.0, Bounds(0, 600, 540, 1200))!!.bounds.left)
    }

    @Test fun actionsFindWaitForAndTapImages() {
        val ic = icon()
        var calls = 0
        val tapped = mutableListOf<String>()
        val phone = object : DevicePort {
            override fun installedApps() = emptyList<AppInfo>()
            override fun isInstalled(packageName: String) = true
            override fun appOnScreen(): String? = null
            override fun openApp(packageName: String, link: String?) = Unit
            override fun closeApp(packageName: String) = true
            override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
            override val savedValues = MemorySavedValues()
            var t = 0L
            override fun now() = t.also { t += 700 }
            override fun screenAccessOn() = true
            // The icon shows up from the third look on.
            override fun screenPicture() = if (++calls >= 3) screenWith(ic, 200, 500) else screenWith(Picture(1, 1, IntArray(1)), 0, 0)
            override fun loadPicture(path: String) = ic
            override fun gesture(gesture: Gesture): Boolean { tapped += "${gesture.kind}@${gesture.x},${gesture.y}"; return true }
        }
        val steps = listOf(
            RpaStep("a", "UI.WaitForImage", mapOf("Image" to "i1", "ImageName" to "Reward", "Timeout" to "10")),
            RpaStep("b", "Control.IfImage", mapOf("Image" to "i1")),
            RpaStep("c", "UI.TapImage", mapOf("Image" to "i1", "OffsetY" to "10")),
            RpaStep("d", "Control.End"),
        )
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps)), images = listOf(RpaImage("i1", "Reward", "reward.png", 48, 48))), device = phone)
        r.start(); var g = 0
        while (!r.isDone && g++ < 100) r.executeNext()
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        assertEquals(RpaValue.Num(224.0), r.variables["ImageX"])
        assertEquals(listOf("Tap@224,534"), tapped)
    }
}
