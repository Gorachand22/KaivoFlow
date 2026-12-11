package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Flow control actions. */
internal object FlowControlGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Control.IfStopRequested" to g(
        "Put the steps that tidy up inside it (save progress, close the app).",
        "When someone presses Stop, the flow first runs these steps.",
        example = "Inside a long loop: If stop requested → Save value Progress → Stop flow.",
    ),
    "Control.ThrowCustomError" to g(
        "Give the error a short name and a message.",
        "An On error rule or On block error can catch it by that name.",
        example = "If %Amount% Less than 0 → Throw custom error \"BadAmount\", \"Amount can't be negative\".",
    ),
    "Control.Comment" to g(
        "Type a note.",
        example = "\"This part logs in to the shop app.\" The note helps whoever reads the flow later.",
    ),
    "Control.EndRegion" to g(
        "Closes the Region above it; everything between belongs to that region.",
        example = "Region \"Login\" … End region.",
    ),
    "Control.ExitSubflow" to g(
        "Use it inside a subflow to go back early.",
        example = "In subflow CheckStock: If %Stock% = 0 → Exit subflow. The rest of the subflow is skipped.",
    ),
    "Control.GetLastError" to g(
        "Add it after a step whose error was handled (On error → go on).",
        "Read %LastError.Message% to see what went wrong.",
        example = "After a failed Ping: Get last error, then Set variable Problem to %LastError.Message%.",
    ),
    "Control.GoTo" to g(
        "First add a Label somewhere in the same subflow.",
        "Pick that label here; the flow jumps to it.",
        example = "Label \"Retry\" … If not done → Go to \"Retry\".",
    ),
    "Control.Label" to g(
        "Give the place a name.",
        "Go to steps (and On error) can jump here.",
        example = "Label \"Start\" at the top lets the flow start over with Go to \"Start\".",
    ),
    "Control.ErrorBlock" to g(
        "Put risky steps inside it (between it and End).",
        "Tap On error to choose what happens when one of them fails.",
        example = "On block error around Open app + Wait for app: if the app won't open, the flow goes on instead of failing.",
    ),
    "Control.Region" to g(
        "Give the group a name and a colour.",
        "Put steps between Region and End region; tap its header to fold it.",
        example = "Region \"Collect data\" keeps 10 steps tidy under one heading.",
    ),
    "Control.RunSubflow" to g(
        "Add a subflow first with + Subflow.",
        "Pick it here; it runs, then the flow goes on with the next step.",
        example = "Subflow SendReport used in three places, written only once.",
    ),
    "Control.StopFlow" to g(
        "Choose to end normally or with an error message.",
        example = "If %Internet% = False → Stop flow with error \"No internet\".",
    ),
    "Control.Wait" to g(
        "Type how many seconds to pause.",
        example = "Open app → Wait 3 seconds → next step. Gives the app time to load.",
    ),
    "Control.RunFlow" to g(
        "Pick another of your RPA flows.",
        "Fill in its inputs, if it has any.",
        "Keep \"Wait for flow to complete\" on to get its outputs back.",
        example = "Flow \"Add numbers\" with inputs A=40 and B=2 gives back Total=42.",
    ),
    )
}
