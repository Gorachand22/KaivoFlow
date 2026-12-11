package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Device actions. */
internal object DeviceGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Device.GoHome" to g(
        "Add the step; the phone goes to its home screen.",
        example = "At the end of a flow, Go to home screen leaves the phone tidy.",
    ),
    "Device.GetDeviceInfo" to g(
        "Add the step; facts go into DeviceInfo.",
        "Read a part with a dot, like %DeviceInfo.BatteryLevel%.",
        example = "If %DeviceInfo.BatteryLevel% Less than 15 → Play sound alarm.",
        tip = "Other parts: Model, Maker, AndroidVersion, Charging, ScreenWidth, ScreenHeight, Orientation, Language.",
    ),
    "Device.PlaySound" to g(
        "Choose notification, ringtone, alarm, or a sound file / web address.",
        "Switch on \"Wait until it ends\" to pause the flow while it plays.",
        example = "Play the notification sound when a long flow is finished.",
    ),
    "Device.Vibrate" to g(
        "Type how long to vibrate, in milliseconds (1000 = one second).",
        example = "Vibrate 300 for a short buzz when a step needs your attention.",
    ),
    "Device.SetVolume" to g(
        "Choose which volume: media, ringtone, notifications or alarm.",
        "Type the level from 0 to 100.",
        example = "Set ringtone volume to 0 before a meeting, and back to 70 after.",
    ),
    "Device.Flashlight" to g(
        "Choose on, off, or switch.",
        "FlashlightOn tells whether it's on afterwards.",
        example = "Flashlight on → Wait 1 → Flashlight off makes a quick flash.",
    ),
    "Device.KeepScreenOn" to g(
        "Switch on to stop the screen turning off while the flow runs.",
        example = "Keep screen on at the start of a long flow; it switches back by itself when the flow ends.",
    ),
    "Device.SetScreenSetting" to g(
        "Choose brightness, auto-rotate or screen timeout.",
        "Type or pick the new value.",
        example = "Set brightness to 20 at night.",
        tip = "Needs \"Modify system settings\"; the step shows an Allow button if it's missing.",
    ),
    "Device.Print" to g(
        "Choose text or a PDF file.",
        "Type the text (or pick the file) and give the print job a name.",
        "Android's print screen opens so you can pick a printer or save as PDF.",
        example = "Print %CSVText% to get a paper copy of a report.",
    ),
    )
}
