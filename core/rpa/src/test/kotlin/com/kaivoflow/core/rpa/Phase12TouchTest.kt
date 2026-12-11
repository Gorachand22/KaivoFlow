package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.actions.DeviceNeeds
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.Gesture
import com.kaivoflow.core.rpa.actions.KeyAction
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.actions.RunCancellation
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiNode
import com.kaivoflow.core.rpa.ui.UiScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 12: Touch and keyboard — taps, swipes, pinches, tapping text, typing and keys on a 1000 × 2000 screen. */
class Phase12TouchTest {

    private class Phone(var focused: Boolean = true, var volume: String? = "Up") : DevicePort {
        val did = mutableListOf<String>()
        override fun installedApps() = emptyList<AppInfo>()
        override fun isInstalled(packageName: String) = true
        override fun appOnScreen(): String? = null
        override fun openApp(packageName: String, link: String?) = Unit
        override fun closeApp(packageName: String) = true
        override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
        override val savedValues = MemorySavedValues()
        var t = 0L
        override fun now() = t.also { t += 400 }
        override fun screenAccessOn() = true
        override fun screenSize() = 1000 to 2000
        override fun gesture(gesture: Gesture): Boolean { did += "${gesture.kind} ${gesture.x},${gesture.y}" + if (gesture.kind == Gesture.Kind.Swipe) "->${gesture.toX},${gesture.toY}" else ""; return true }
        override fun pinch(x: Int, y: Int, fromSpan: Int, toSpan: Int, durationMs: Long): Boolean { did += "Pinch $x,$y $fromSpan->$toSpan"; return true }
        override fun typeText(text: String, replace: Boolean): Boolean { if (focused) did += "type '$text' replace=$replace"; return focused }
        override fun pressKey(key: KeyAction): Boolean { if (focused) did += "key $key"; return focused }
        override fun blockTouches(on: Boolean) { did += "block $on" }
        override fun waitVolumeKey(timeoutMs: Long?, cancellation: RunCancellation?) = volume
        override fun screen() = UiScreen("app", "", UiNode("View", bounds = Bounds(0, 0, 1000, 2000), children = listOf(
            UiNode("Button", text = "Allow", bounds = Bounds(600, 1500, 900, 1600)),
            UiNode("Button", text = "Allow all the time", bounds = Bounds(100, 1700, 900, 1800)),
        )), 1000, 2000)
    }

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)
    private fun run(phone: Phone, vararg steps: RpaStep): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), device = phone)
        r.start(); var g = 0
        while (!r.isDone && g++ < 100) r.executeNext()
        return r
    }
    private fun ok(r: RpaRun) = assertEquals("run failed: ${r.lastError?.code} ${r.lastError?.message}", RunState.Finished, r.state)

    @Test fun tapsSwipesAndPinchesUsePercentOrPixels() {
        val p = Phone()
        ok(run(p,
            step("Touch.Tap", "X" to "50", "Y" to "90"),
            step("Touch.Tap", "Unit" to "Pixels", "X" to "10", "Y" to "20", "How" to "LongPress"),
            step("Touch.Swipe", "Direction" to "Up"),
            step("Touch.Swipe", "Mode" to "Points", "Unit" to "Pixels", "FromX" to "1", "FromY" to "2", "ToX" to "3", "ToY" to "4"),
            step("Touch.Pinch", "Zoom" to "In"),
        ))
        assertEquals(listOf("Tap 500,1800", "LongPress 10,20", "Swipe 500,1500->500,500", "Swipe 1,2->3,4", "Pinch 500,1000 80->480"), p.did)
    }

    @Test fun tapTextFindsExactWordsFirst() {
        val p = Phone()
        val r = run(p, step("Touch.TapText", "Text" to "allow"), step("Touch.TapText", "Text" to "the time", "Match" to "Contains", outputs = mapOf("Y" to "Y2")))
        ok(r)
        assertEquals(listOf("Tap 750,1550", "Tap 500,1750"), p.did)
        assertEquals(RpaValue.Num(1750.0), r.variables["Y2"])
        assertEquals("TextNotFoundError", run(Phone(), step("Touch.TapText", "Text" to "Deny", "Wait" to "1")).lastError!!.code)
    }

    @Test fun typingAndKeysNeedAFocusedField() {
        val p = Phone()
        ok(run(p, step("Touch.Type", "Text" to "Hello", "PressEnter" to "True"), step("Touch.PressKey", "Key" to "Backspace", "Times" to "2")))
        assertEquals(listOf("type 'Hello' replace=false", "key Enter", "key Backspace", "key Backspace"), p.did)
        assertEquals("NoFocusedFieldError", run(Phone(focused = false), step("Touch.Type", "Text" to "x")).lastError!!.code)
    }

    @Test fun volumeButtonsAndBlocking() {
        val r = run(Phone(), step("Touch.BlockTouches"), step("Touch.WaitVolumeKey"))
        ok(r)
        assertEquals(RpaValue.Text("Up"), r.variables["KeyPressed"])
        val none = run(Phone(volume = null), step("Touch.WaitVolumeKey", "FailAfter" to "True", "Timeout" to "1", "OnTimeout" to "Fail"))
        assertEquals("TimeoutError", none.lastError!!.code)
        assertTrue(DeviceNeed.ScreenAccess in DeviceNeeds.of(step("Touch.Tap")))
    }

    @Test fun summaries() {
        assertEquals("Tap at (50 %, 90 %)", StepSummary.plain(step("Touch.Tap", "X" to "50", "Y" to "90")))
        assertEquals("Swipe left", StepSummary.plain(step("Touch.Swipe", "Direction" to "Left")))
        assertEquals("Press Backspace 3 times", StepSummary.plain(step("Touch.PressKey", "Key" to "Backspace", "Times" to "3")))
    }
}
