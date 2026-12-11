package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Conditionals and loops actions. */
internal object ConditionalsAndLoopsGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Control.If" to g(
        "Fill in the first value, the comparison, and the second value.",
        "Put the steps that should run only when it's true between If and End.",
        "Add Else if or Else inside for the other cases.",
        example = "If %Battery% Less than 20 → Play sound. The sound plays only when the battery is low.",
    ),
    "Control.ElseIf" to g(
        "Place it inside an If, before its End.",
        "Give it its own condition.",
        example = "If Score ≥ 90 → \"A\"; Else if Score ≥ 75 → \"B\". A score of 80 gives B.",
    ),
    "Control.Else" to g(
        "Place it inside an If, after the other branches.",
        "Its steps run when nothing above was true.",
        example = "If Paid = True → \"Thanks\"; Else → \"Please pay\".",
    ),
    "Control.Switch" to g(
        "Give the value to check (often a variable).",
        "Add a Case for each possible value, and a Default case for the rest.",
        example = "Switch on %Day%: Case Saturday → relax; Case Monday → work; Default case → normal day.",
    ),
    "Control.Case" to g(
        "Place it inside a Switch.",
        "Type the value it should match.",
        example = "Case \"Saturday\" runs its steps when the Switch value is Saturday.",
    ),
    "Control.DefaultCase" to g(
        "Place it last inside a Switch.",
        example = "Runs when no Case matched, like \"anything else\".",
    ),
    "Control.Loop" to g(
        "Type where the counter starts, where it ends, and the step size.",
        "Put the steps to repeat between Loop and End.",
        "Use %LoopIndex% inside to know which round it is.",
        example = "Start 1, end 5, step 1 repeats 5 times: LoopIndex is 1, 2, 3, 4, 5.",
    ),
    "Control.ForEach" to g(
        "Pick a list or data table.",
        "Put the steps to repeat between For each and End.",
        "Inside, %CurrentItem% is the item of this round.",
        example = "For each name in %Names% → print \"Hi %CurrentItem%\". With Ana, Raj it says Hi Ana, then Hi Raj.",
    ),
    "Control.LoopCondition" to g(
        "Fill in a condition.",
        "The steps inside repeat while it stays true; make sure something inside changes it.",
        example = "While %Count% Less than 3 → Increase Count by 1. It stops when Count reaches 3.",
    ),
    "Control.ExitLoop" to g(
        "Place it inside a loop, usually inside an If.",
        example = "If %CurrentItem% = \"STOP\" → Exit loop. The loop ends early.",
    ),
    "Control.NextLoop" to g(
        "Place it inside a loop, usually inside an If.",
        example = "If %CurrentItem% is empty → Next loop. Empty items are skipped.",
    ),
    "Control.End" to g(
        "Every If, Switch, loop and On block error needs one End.",
        example = "If … (steps) End. The steps between are inside the If.",
        tip = "New blocks add their End for you.",
    ),
    )
}
