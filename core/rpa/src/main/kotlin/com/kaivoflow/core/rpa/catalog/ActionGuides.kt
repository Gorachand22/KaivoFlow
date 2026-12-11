package com.kaivoflow.core.rpa.catalog

import com.kaivoflow.core.rpa.catalog.guides.VariablesGuides
import com.kaivoflow.core.rpa.catalog.guides.ConditionalsAndLoopsGuides
import com.kaivoflow.core.rpa.catalog.guides.FlowControlGuides
import com.kaivoflow.core.rpa.catalog.guides.SystemGuides
import com.kaivoflow.core.rpa.catalog.guides.DeviceGuides
import com.kaivoflow.core.rpa.catalog.guides.ScriptingGuides
import com.kaivoflow.core.rpa.catalog.guides.FileGuides
import com.kaivoflow.core.rpa.catalog.guides.FolderGuides
import com.kaivoflow.core.rpa.catalog.guides.CompressionGuides
import com.kaivoflow.core.rpa.catalog.guides.UiAutomationGuides
import com.kaivoflow.core.rpa.catalog.guides.ExcelGuides

/**
 * Plain-language help behind each action's (i) button, written for someone who has never automated anything:
 * a few short steps saying how to use it, one real example, and an optional tip. Every listed action must have
 * one (a test checks it), so new actions ship with their help.
 */
data class ActionGuide(val steps: List<String>, val example: String, val tip: String? = null)

object ActionGuides {
    fun of(actionId: String): ActionGuide? = guides[actionId]

    /** Each category's help lives in its own file (catalog/guides). */
    private val guides: Map<String, ActionGuide> = listOf(
        VariablesGuides,
        ConditionalsAndLoopsGuides,
        FlowControlGuides,
        SystemGuides,
        DeviceGuides,
        ScriptingGuides,
        FileGuides,
        FolderGuides,
        CompressionGuides,
        UiAutomationGuides,
        ExcelGuides,
    ).fold(emptyMap()) { all, book -> all + book.all }

    /** Ids that have help (for the test that every listed action has some). */
    val ids: Set<String> get() = guides.keys
}
