package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaValue

/** Special access a step needs before it can run; the editor shows a banner with an Allow button. */
enum class DeviceNeed(val title: String, val explanation: String) {
    UsageAccess("Usage access needed", "To see which app is open, allow Usage access for KaivoFlow."),
    ModifySettings("Settings access needed", "To change screen settings, allow KaivoFlow to modify system settings."),
    NotificationAccess("Notification access needed", "To react to notifications (payments, messages, OTPs), allow KaivoFlow to read notifications."),
    Sms("SMS permission needed", "To react to text messages, allow KaivoFlow to receive SMS."),
    ScreenAccess("Accessibility needed", "To read and use other apps' screens, switch on KaivoFlow's accessibility service."),
    AllFiles("File access needed", "To use folders like Download, Documents or Pictures, allow All files access. KaivoFlow's own folder works without it."),
}

/** Which special access a step needs with the options it has now. */
object DeviceNeeds {
    fun of(step: RpaStep): Set<DeviceNeed> = buildSet {
        when (step.action) {
            SystemActions.ifApp.spec.id -> if ((step.params["Condition"] ?: "OnScreen") in setOf("OnScreen", "NotOnScreen")) add(DeviceNeed.UsageAccess)
            SystemActions.waitForApp.spec.id -> add(DeviceNeed.UsageAccess)
            SystemActions.openApp.spec.id -> if ((step.params["After"] ?: "Continue") != "Continue") add(DeviceNeed.UsageAccess)
            DeviceActions.setScreenSetting.spec.id -> add(DeviceNeed.ModifySettings)
        }
        if (RpaCatalog.spec(step.action)?.group in setOf(UiAutomationActions.GROUP, TouchActions.GROUP)) add(DeviceNeed.ScreenAccess)
        when (step.action) {
            TriggerActions.notification.spec.id, TriggerActions.waitForNotification.spec.id -> add(DeviceNeed.NotificationAccess)
            TriggerActions.sms.spec.id -> add(DeviceNeed.Sms)
            TriggerActions.appOpened.spec.id -> add(DeviceNeed.ScreenAccess)
        }
        if (RpaCatalog.spec(step.action)?.group in FILE_GROUPS && step.action !in NO_SHARED_STORAGE) add(DeviceNeed.AllFiles)
        // Excel steps that open or save a file on the phone.
        if (step.action in setOf("Excel.Open", "Excel.Save", "Excel.Close") && (step.params["Mode"] ?: "") !in setOf("New", "DoNotSave")) add(DeviceNeed.AllFiles)
    }

    private val FILE_GROUPS = setOf(FileActions.GROUP, FolderActions.GROUP, CompressionActions.GROUP)
    /** File actions that never touch shared folders, so they never need All files access. */
    private val NO_SHARED_STORAGE = setOf("File.GetPathPart", "File.GetTempFile", "Folder.GetPhoneFolder")
}

/**
 * Phase 6: the **Device** group — what a phone has instead of a workstation: the home screen, device and battery
 * facts, sounds, vibration, volume, the flashlight, keeping the screen awake, screen settings and printing.
 */
object DeviceActions {
    const val GROUP = "Device"

    val FEATURE = ErrorSpec("DeviceFeatureError", "Not available", "This phone doesn't support it.")
    val SETTINGS_ACCESS = ErrorSpec("ModifySettingsError", "Can't change settings", "Modify system settings isn't allowed for KaivoFlow.")
    val SOUND_FAILED = ErrorSpec("PlaySoundError", "Couldn't play the sound", "The sound couldn't be found or played.")
    val PRINT_FAILED = ErrorSpec("PrintError", "Couldn't print", "The print screen couldn't open, or the file can't be read.")

    val goHome = action(ActionSpec(
        id = "Device.GoHome", name = "Go to home screen", group = GROUP, icon = "back",
        description = "Leaves whatever app is open and shows the home screen.",
        summary = { "Go to the home screen" },
    )) { device().goHome() }

    val getDeviceInfo = action(ActionSpec(
        id = "Device.GetDeviceInfo", name = "Get device info", group = GROUP, icon = "phone",
        description = "Reads facts about the phone: maker, model, Android version, battery level and charging, screen size and orientation.",
        outputs = listOf(OutputSpec("DeviceInfo", "DeviceInfo", "Custom object", "Read parts like %DeviceInfo.BatteryLevel% or %DeviceInfo.Model%")),
        errors = listOf(FEATURE),
        summary = { s -> "Read the phone's details" + s.store("DeviceInfo") },
    )) { output("DeviceInfo", RpaValue.Obj(LinkedHashMap(device().deviceInfo()))) }

    val playSound = action(ActionSpec(
        id = "Device.PlaySound", name = "Play sound", group = GROUP, icon = "speaker",
        description = "Plays the phone's notification, ringtone or alarm sound, or a sound file or web address.",
        params = listOf(
            ParamSpec("Sound", "Sound", ParamType.Choice, "Which sound to play", default = "Notification", options = listOf(
                Option("Notification", "Notification sound"), Option("Ringtone", "Ringtone"), Option("Alarm", "Alarm sound"), Option("File", "A file or web address"),
            )),
            ParamSpec("Source", "File or address", ParamType.Text, "A file path on the phone, or an https:// address", visibleWhen = mapOf("Sound" to setOf("File"))),
            ParamSpec("Wait", "Wait until it ends", ParamType.Bool, "Go on only after the sound has finished", default = "False"),
        ),
        errors = listOf(SOUND_FAILED, FEATURE),
        summary = { s -> "Play " + (if (s["Sound"] == "File") s.p("Source") else "the ${s.label("Sound").lowercase()}") + if (s.bool("Wait")) " and wait until it ends" else "" },
    )) {
        val sound = PhoneSound.valueOf(raw("Sound").ifBlank { "Notification" })
        val source = if (sound == PhoneSound.File) text("Source").trim().ifEmpty { throw RpaError.invalidInput("File or address: enter where the sound is.") } else null
        device().playSound(sound, source, bool("Wait"))
    }

    val vibrate = action(ActionSpec(
        id = "Device.Vibrate", name = "Vibrate", group = GROUP, icon = "vibrate",
        description = "Makes the phone vibrate for a moment.",
        params = listOf(ParamSpec("Duration", "Duration", ParamType.Number, "How many milliseconds to vibrate", default = "500")),
        errors = listOf(FEATURE),
        summary = { s -> "Vibrate for ${s.p("Duration")} ms" },
    )) {
        val ms = int("Duration")
        if (ms !in 1..10_000) throw RpaError.invalidInput("Duration: use 1 to 10000 milliseconds.")
        device().vibrate(ms.toLong())
    }

    val setVolume = action(ActionSpec(
        id = "Device.SetVolume", name = "Set volume", group = GROUP, icon = "sound",
        description = "Sets the volume for media, calls, notifications or alarms.",
        params = listOf(
            ParamSpec("Stream", "Volume of", ParamType.Choice, "Which volume to change", default = "Media", options = listOf(
                Option("Media", "Media"), Option("Ring", "Ringtone"), Option("Notification", "Notifications"), Option("Alarm", "Alarms"),
            )),
            ParamSpec("Level", "Level (%)", ParamType.Number, "0 is silent, 100 is loudest", default = "50"),
        ),
        errors = listOf(FEATURE),
        summary = { s -> "Set the ${s.label("Stream").lowercase()} volume to ${s.p("Level")} %" },
    )) {
        val level = int("Level")
        if (level !in 0..100) throw RpaError.invalidInput("Level: use 0 to 100.")
        device().setVolume(VolumeStream.valueOf(raw("Stream").ifBlank { "Media" }), level)
    }

    val flashlight = action(ActionSpec(
        id = "Device.Flashlight", name = "Flashlight", group = GROUP, icon = "bolt",
        description = "Turns the flashlight on or off.",
        params = listOf(ParamSpec("Mode", "Turn it", ParamType.Choice, "On, off, or the other way round", default = "On", options = listOf(
            Option("On", "On"), Option("Off", "Off"), Option("Toggle", "The other way round"),
        ))),
        outputs = listOf(OutputSpec("FlashlightOn", "FlashlightOn", "Boolean value", "True when the flashlight is on afterwards")),
        errors = listOf(FEATURE),
        summary = { s -> when (s["Mode"]) { "Off" -> "Turn the flashlight off"; "Toggle" -> "Switch the flashlight"; else -> "Turn the flashlight on" } },
    )) {
        val on = when (raw("Mode")) { "Off" -> false; "Toggle" -> null; else -> true }
        output("FlashlightOn", RpaValue.Bool(device().setFlashlight(on)))
    }

    val keepScreenOn = action(ActionSpec(
        id = "Device.KeepScreenOn", name = "Keep screen on", group = GROUP, icon = "brightness",
        description = "Stops the screen from turning off while the flow runs, or lets it turn off again.",
        params = listOf(ParamSpec("Keep", "Keep the screen on", ParamType.Bool, "On keeps the screen awake until you turn this off or the flow ends", default = "True")),
        errors = listOf(FEATURE),
        summary = { s -> if (s.bool("Keep")) "Keep the screen on" else "Let the screen turn off" },
    )) { device().keepScreenOn(bool("Keep")) }

    val setScreenSetting = action(ActionSpec(
        id = "Device.SetScreenSetting", name = "Set screen setting", group = GROUP, icon = "settings",
        description = "Changes the screen brightness, auto-rotate or how long the screen stays on.",
        params = listOf(
            ParamSpec("Setting", "Setting", ParamType.Choice, "What to change", default = "Brightness", options = listOf(
                Option("Brightness", "Brightness"), Option("AutoRotate", "Auto-rotate"), Option("Timeout", "Screen timeout"),
            )),
            ParamSpec("Brightness", "Brightness (%)", ParamType.Number, "0 is darkest, 100 is brightest (turns automatic brightness off)", default = "50", visibleWhen = mapOf("Setting" to setOf("Brightness"))),
            ParamSpec("AutoRotate", "Auto-rotate", ParamType.Bool, "Let the screen turn with the phone", default = "True", visibleWhen = mapOf("Setting" to setOf("AutoRotate"))),
            ParamSpec("Timeout", "Turn off after (seconds)", ParamType.Number, "How long the screen stays on without a touch", default = "30", visibleWhen = mapOf("Setting" to setOf("Timeout"))),
        ),
        errors = listOf(SETTINGS_ACCESS, FEATURE),
        summary = { s -> when (s["Setting"]) {
            "AutoRotate" -> if (s.bool("AutoRotate")) "Turn auto-rotate on" else "Turn auto-rotate off"
            "Timeout" -> "Turn the screen off after ${s.p("Timeout")} seconds"
            else -> "Set the brightness to ${s.p("Brightness")} %"
        } },
    )) {
        val device = device()
        if (!device.canModifySettings()) throw RpaError(SETTINGS_ACCESS.code, "Allow KaivoFlow to modify system settings (Settings › Apps › Special access › Modify system settings).")
        when (raw("Setting")) {
            "AutoRotate" -> device.setScreenSetting(ScreenSetting.AutoRotate, if (bool("AutoRotate")) 1.0 else 0.0)
            "Timeout" -> number("Timeout").also { if (it < 5) throw RpaError.invalidInput("Turn off after: use 5 seconds or more.") }.let { device.setScreenSetting(ScreenSetting.Timeout, it) }
            else -> number("Brightness").also { if (it !in 0.0..100.0) throw RpaError.invalidInput("Brightness: use 0 to 100.") }.let { device.setScreenSetting(ScreenSetting.Brightness, it) }
        }
    }

    val print = action(ActionSpec(
        id = "Device.Print", name = "Print", group = GROUP, icon = "file",
        description = "Opens the phone's print screen for some text or a PDF file, to print or save as PDF.",
        params = listOf(
            ParamSpec("What", "Print", ParamType.Choice, "Text you write here, or a PDF file", default = "Text", options = listOf(Option("Text", "Text"), Option("Pdf", "A PDF file"))),
            ParamSpec("Text", "Text", ParamType.Text, "What to print (simple HTML works too)", visibleWhen = mapOf("What" to setOf("Text"))),
            ParamSpec("File", "PDF file", ParamType.Text, "The PDF's path on the phone", visibleWhen = mapOf("What" to setOf("Pdf"))),
            ParamSpec("JobName", "Document name", ParamType.Text, "The name shown on the print screen", default = "KaivoFlow document"),
        ),
        errors = listOf(PRINT_FAILED, FEATURE),
        summary = { s -> if (s["What"] == "Pdf") "Print the PDF ${s.p("File")}" else "Print ${s.p("Text")}" },
    )) {
        val name = text("JobName").ifBlank { "KaivoFlow document" }
        if (raw("What") == "Pdf") device().print(name, null, text("File").trim().ifEmpty { throw RpaError.invalidInput("PDF file: enter the file's path.") })
        else device().print(name, text("Text").ifEmpty { throw RpaError.invalidInput("Text: write what to print.") }, null)
    }

    /** In the Actions pane's order. */
    val all: List<RpaAction> = listOf(goHome, getDeviceInfo, playSound, vibrate, setVolume, flashlight, keepScreenOn, setScreenSetting, print)
}
