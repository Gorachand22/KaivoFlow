package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the System actions. */
internal object SystemGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Control.IfApp" to g(
        "Choose what to check: on screen, or installed.",
        "Pick the app.",
        "Put the steps for that case between If app and End.",
        example = "If app Messages isn't installed → Stop flow with \"Install Messages first\".",
        tip = "\"On screen\" needs Usage access; the step shows an Allow button if it's missing.",
    ),
    "System.WaitForApp" to g(
        "Pick the app and choose: wait until it opens, or until it closes.",
        "Switch on \"Give up after a while\" so the flow doesn't wait forever.",
        example = "Open app Camera → Wait for app Camera to close → then continue once the photo is taken.",
    ),
    "System.OpenApp" to g(
        "Pick the app.",
        "Optionally give a link for it to open, like a web page or a map place.",
        "Choose whether to wait until it's on screen.",
        example = "Open Maps on geo:0,0?q=coffee shows coffee shops nearby.",
    ),
    "System.CloseApp" to g(
        "Pick the app.",
        example = "Close app Music at the end of the flow so it doesn't keep playing.",
    ),
    "System.Ping" to g(
        "Type a website or address, like example.com.",
        "PingResult says whether it answered; RoundTripTime says how fast.",
        example = "Ping example.com → If %PingResult% = False → Stop flow \"No internet\".",
    ),
    "System.SaveValue" to g(
        "Give the value a name and the value to keep.",
        "Choose: for this flow only, or shared with all flows.",
        "It stays on the phone even after the flow ends.",
        example = "Save value BestScore = %Score%. Next run, Get saved value BestScore gives it back.",
    ),
    "System.GetSavedValue" to g(
        "Type the name used in Save value.",
        "The value comes back in SavedValue, with its type.",
        example = "Get saved value Counter → Increase it by 1 → Save value Counter: counts how many times the flow ran.",
    ),
    "System.DeleteSavedValue" to g(
        "Type the name of the saved value to forget.",
        example = "Delete saved value Counter to start counting from zero.",
    ),
    )
}
