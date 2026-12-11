package com.kaivoflow.core.rpa.model

/**
 * Action ids of steps saved by earlier builds, mapped to today's ids. Flows are migrated when they are read, so
 * old files keep opening and the rest of the code only ever sees current ids.
 */
object ActionIds {
    private val legacy: Map<String, String> = mapOf(
        "LanguageConstructs.Assign" to "Variables.SetVariable",
        "LanguageConstructs.If" to "Control.If",
        "LanguageConstructs.ElseIf" to "Control.ElseIf",
        "LanguageConstructs.Else" to "Control.Else",
        "LanguageConstructs.Switch" to "Control.Switch",
        "LanguageConstructs.Case" to "Control.Case",
        "LanguageConstructs.CaseDefault" to "Control.DefaultCase",
        "LanguageConstructs.Loop" to "Control.Loop",
        "LanguageConstructs.Foreach" to "Control.ForEach",
        "LanguageConstructs.While" to "Control.LoopCondition",
        "LanguageConstructs.Break" to "Control.ExitLoop",
        "LanguageConstructs.Continue" to "Control.NextLoop",
        "LanguageConstructs.End" to "Control.End",
        "LanguageConstructs.Comment" to "Control.Comment",
        "LanguageConstructs.Region" to "Control.Region",
        "LanguageConstructs.EndRegion" to "Control.EndRegion",
        "LanguageConstructs.Label" to "Control.Label",
        "LanguageConstructs.GoTo" to "Control.GoTo",
        "LanguageConstructs.CallFunction" to "Control.RunSubflow",
        "LanguageConstructs.ExitFunction" to "Control.ExitSubflow",
        "LanguageConstructs.Exit" to "Control.StopFlow",
        "LanguageConstructs.Wait" to "Control.Wait",
        "LanguageConstructs.GetLastError" to "Control.GetLastError",
        "LanguageConstructs.Block" to "Control.ErrorBlock",
        "LanguageConstructs.RunFlow" to "Control.RunFlow",
        "If.FlowControl.IfSafeStop" to "Control.IfStopRequested",
        "FlowControl.ThrowCustomError" to "Control.ThrowCustomError",
    )

    /** Today's id for [id] (unchanged when it is already current). */
    fun canonical(id: String): String = legacy[id] ?: id

    /** [flow] with every step's action id brought up to date. */
    fun migrate(flow: RpaFlow): RpaFlow {
        if (flow.subflows.none { sf -> sf.steps.any { it.action in legacy } }) return flow
        return flow.copy(subflows = flow.subflows.map { sf -> sf.copy(steps = sf.steps.map { st -> st.copy(action = canonical(st.action)) }) })
    }

    /** Pairs of (old id, new id), for tools that rewrite source or data. */
    val all: Map<String, String> get() = legacy
}
