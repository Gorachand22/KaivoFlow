package com.kaivoflow.core.rpa.catalog

import com.kaivoflow.core.rpa.actions.RpaAction
import com.kaivoflow.core.rpa.actions.ControlActions
import com.kaivoflow.core.rpa.actions.DeviceActions
import com.kaivoflow.core.rpa.actions.FlowActions
import com.kaivoflow.core.rpa.actions.RunFlowActions
import com.kaivoflow.core.rpa.actions.CompressionActions
import com.kaivoflow.core.rpa.actions.FileActions
import com.kaivoflow.core.rpa.actions.FolderActions
import com.kaivoflow.core.rpa.actions.BrowserActions
import com.kaivoflow.core.rpa.actions.ExcelActions
import com.kaivoflow.core.rpa.actions.HttpActions
import com.kaivoflow.core.rpa.actions.TouchActions
import com.kaivoflow.core.rpa.actions.TriggerActions
import com.kaivoflow.core.rpa.actions.ScriptingActions
import com.kaivoflow.core.rpa.actions.UiAutomationActions
import com.kaivoflow.core.rpa.actions.SystemActions
import com.kaivoflow.core.rpa.actions.VariablesActions

/**
 * Every action the RPA designer offers, grouped like Actions pane. Each phase adds one group;
 * the rest are listed (so the pane shows the full map) and marked as coming.
 */
object RpaCatalog {
    val actions: List<RpaAction> = VariablesActions.all + ControlActions.all + FlowActions.all + RunFlowActions.all + SystemActions.all + DeviceActions.all + ScriptingActions.all +
        FileActions.all + FolderActions.all + CompressionActions.all + UiAutomationActions.all + HttpActions.all + BrowserActions.all + TouchActions.all + TriggerActions.all + ExcelActions.all
    private val byId = actions.associateBy { it.spec.id }

    fun action(id: String): RpaAction? = byId[id]
    fun spec(id: String): ActionSpec? = byId[id]?.spec

    /** groups in its order; [ready] ones have actions in this build. */
    data class Group(val name: String, val icon: String, val ready: Boolean)

    val groups: List<Group> = listOf(
        "Variables" to "variable", "Conditionals" to "if", "Loops" to "loop", "Flow control" to "flow", "Run flow" to "play",
        "System" to "settings", "Device" to "phone", "Scripting" to "code", "File" to "file", "Folder" to "group",
        "Compression" to "grid", "UI automation" to "center", "HTTP" to "globe", "Browser automation" to "language", "Triggers" to "bell",
        "Excel" to "sheets", "Email" to "mail", "Message boxes" to "note", "Touch and keyboard" to "touch",
        "Clipboard" to "clipboard", "Text" to "text", "Date time" to "clock", "PDF" to "file", "OCR" to "visibility",
        "Cryptography" to "key", "XML" to "code", "FTP" to "cloud", "Database" to "grid", "AI" to "sparkles",
    ).map { (n, i) -> Group(n, i, actions.any { a -> a.spec.group == n && a.spec.listed }) }

    fun inGroup(group: String) = actions.filter { it.spec.group == group && it.spec.listed }

    /**
     * The actions that match what the person typed, best first: every word must appear somewhere in the action's
     * name, category, subgroup or description ("write excel" finds "Write to worksheet" in Excel). Small joining
     * words are ignored. Names that match win over descriptions; a name that starts with the query wins most.
     */
    fun search(query: String): List<RpaAction> {
        val listed = actions.filter { it.spec.listed }
        val words = query.lowercase().split(Regex("[^a-z0-9%]+")).filter { it.isNotBlank() && it !in STOP_WORDS }
        if (words.isEmpty()) return listed
        val q = query.trim().lowercase()
        return listed.mapNotNull { a ->
            val name = a.spec.name.lowercase()
            val place = (a.spec.group + " " + a.spec.subgroup.orEmpty()).lowercase()
            val text = a.spec.description.lowercase()
            if (!words.all { w -> name.contains(w) || place.contains(w) || text.contains(w) }) return@mapNotNull null
            val score = (if (name.startsWith(q)) 100 else 0) + (if (name.contains(q)) 40 else 0) +
                words.count { name.contains(it) } * 10 + words.count { place.contains(it) } * 4
            a to score
        }.sortedByDescending { it.second }.map { it.first }
    }

    private val STOP_WORDS = setOf("a", "an", "the", "to", "of", "in", "on", "for", "and", "or", "into", "from", "with")
}
