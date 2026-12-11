package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Scripting actions. */
internal object ScriptingGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Scripting.RunJavaScript" to g(
        "Write a little JavaScript code in the box.",
        "Read flow variables as vars.Name. Make a new one with setVar('Name', value).",
        "End with return value (or just the value on the last line) to save it as ScriptResult.",
        example = "return vars.Prices.reduce((a, b) => a + b, 0)   → adds up the list %Prices%. For 4, 9, 2 ScriptResult is 15.",
        tip = "print('text') shows text in ScriptOutput. The buttons under the box type brackets and names for you.",
    ),
    "Scripting.RunCommand" to g(
        "Type a command for Android's built-in shell.",
        "What it prints goes into CommandOutput; 0 in CommandExitCode means it worked.",
        example = "getprop ro.product.model gives the phone's model, like RMX3461.",
        tip = "Write %% for a % sign, e.g. date +%%H:%%M shows the time.",
    ),
    )
}
