package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.actions.DeviceNeeds
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PhoneSound
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.actions.ScreenSetting
import com.kaivoflow.core.rpa.actions.VolumeStream
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 6: Device — home screen, device info, sound, vibration, volume, flashlight, screen, printing. */
class Phase6DeviceTest {

    /** Records what the actions asked the phone to do. */
    private class RecordingPhone : DevicePort {
        val did = mutableListOf<String>()
        var torch = false
        var settingsAllowed = true
        override fun installedApps() = emptyList<AppInfo>()
        override fun isInstalled(packageName: String) = false
        override fun appOnScreen(): String? = null
        override fun openApp(packageName: String, link: String?) = Unit
        override fun closeApp(packageName: String) = true
        override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
        override val savedValues = MemorySavedValues()
        override fun now() = 0L
        override fun goHome() { did += "home" }
        override fun deviceInfo() = mapOf("Model" to RpaValue.Text("Pixel"), "BatteryLevel" to Num(80.0), "Charging" to RpaValue.Bool(true))
        override fun playSound(sound: PhoneSound, source: String?, wait: Boolean) { did += "sound:$sound:$source:$wait" }
        override fun vibrate(durationMs: Long) { did += "vibrate:$durationMs" }
        override fun setVolume(stream: VolumeStream, percent: Int) { did += "volume:$stream:$percent" }
        override fun setFlashlight(on: Boolean?): Boolean { torch = on ?: !torch; return torch }
        override fun keepScreenOn(on: Boolean) { did += "awake:$on" }
        override fun canModifySettings() = settingsAllowed
        override fun setScreenSetting(setting: ScreenSetting, value: Double) { did += "screen:$setting:$value" }
        override fun print(jobName: String, html: String?, pdfPath: String?) { did += "print:$jobName:${html ?: pdfPath}" }
    }

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)
    private fun run(phone: DevicePort, vararg steps: RpaStep): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), device = phone)
        r.start(); while (!r.isDone) r.executeNext()
        return r
    }

    @Test fun eachActionAsksThePhone() {
        val phone = RecordingPhone()
        val r = run(phone,
            step("Device.GoHome"),
            step("Device.PlaySound", "Sound" to "Alarm", "Wait" to "True"),
            step("Device.PlaySound", "Sound" to "File", "Source" to "https://example.com/a.mp3"),
            step("Device.Vibrate", "Duration" to "300"),
            step("Device.SetVolume", "Stream" to "Ring", "Level" to "70"),
            step("Device.KeepScreenOn", "Keep" to "True"),
            step("Device.SetScreenSetting", "Setting" to "Brightness", "Brightness" to "40"),
            step("Device.SetScreenSetting", "Setting" to "AutoRotate", "AutoRotate" to "False"),
            step("Device.Print", "What" to "Text", "Text" to "Hello", "JobName" to "Note"),
        )
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        assertEquals(listOf("home", "sound:Alarm:null:true", "sound:File:https://example.com/a.mp3:false", "vibrate:300", "volume:Ring:70", "awake:true",
            "screen:Brightness:40.0", "screen:AutoRotate:0.0", "print:Note:Hello"), phone.did)
    }

    @Test fun deviceInfoIsAnObjectWithItsParts() {
        val r = run(RecordingPhone(), step("Device.GetDeviceInfo"), step("Variables.SetVariable", "Value" to "%DeviceInfo.BatteryLevel%", outputs = mapOf("Variable" to "Battery")))
        assertEquals(Num(80.0), r.variables["Battery"])
    }

    @Test fun flashlightReportsItsState() {
        val phone = RecordingPhone()
        val r = run(phone, step("Device.Flashlight", "Mode" to "On"), step("Device.Flashlight", "Mode" to "Toggle", outputs = mapOf("FlashlightOn" to "After")))
        assertEquals(RpaValue.Bool(false), r.variables["After"])
    }

    @Test fun limitsAndMissingAccessAreClear() {
        assertEquals("InvalidInputError", run(RecordingPhone(), step("Device.SetVolume", "Level" to "150")).lastError!!.code)
        assertEquals("InvalidInputError", run(RecordingPhone(), step("Device.Vibrate", "Duration" to "0")).lastError!!.code)
        val locked = RecordingPhone().apply { settingsAllowed = false }
        assertEquals("ModifySettingsError", run(locked, step("Device.SetScreenSetting", "Setting" to "Timeout", "Timeout" to "60")).lastError!!.code)
        assertTrue(DeviceNeed.ModifySettings in DeviceNeeds.of(step("Device.SetScreenSetting")))
        assertFalse(DeviceNeeds.of(step("Device.Vibrate")).isNotEmpty())
    }

    @Test fun aPortWithoutAFeatureSaysSo() {
        val bare = object : DevicePort by RecordingPhone() {
            override fun vibrate(durationMs: Long) = throw com.kaivoflow.core.rpa.model.RpaError("DeviceFeatureError", "Vibration isn't available on this phone.")
        }
        assertEquals("DeviceFeatureError", run(bare, step("Device.Vibrate", "Duration" to "100")).lastError!!.code)
    }

    @Test fun summariesReadWell() {
        assertEquals("Set the ringtone volume to 70 %", StepSummary.plain(step("Device.SetVolume", "Stream" to "Ring", "Level" to "70")))
        assertEquals("Play the alarm sound and wait until it ends", StepSummary.plain(step("Device.PlaySound", "Sound" to "Alarm", "Wait" to "True")))
        assertEquals("Turn auto-rotate off", StepSummary.plain(step("Device.SetScreenSetting", "Setting" to "AutoRotate", "AutoRotate" to "False")))
        assertEquals("Read the phone's details and save it as DeviceInfo", StepSummary.plain(step("Device.GetDeviceInfo")))
    }
}
