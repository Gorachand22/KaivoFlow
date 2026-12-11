package com.kaivoflow.feature.flows.ai

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

enum class CommunicationStyle {
    Concise,
    Explanatory,
}

data class AiPreferences(
    val communicationStyle: CommunicationStyle = CommunicationStyle.Concise,
    val autoFixOnFailure: Boolean = true,
    val confirmDestructiveChanges: Boolean = true,
    val directives: List<String> = defaultDirectives,
    /** Built-in skills the person switched off. */
    val disabledSkillIds: Set<String> = emptySet(),
    /** Skills the person wrote. */
    val customSkills: List<com.kaivoflow.core.ai.skills.AiSkill> = emptyList(),
) {
    /** Every skill Ask AI may load, with the person's on/off choice applied. */
    val skills: List<com.kaivoflow.core.ai.skills.AiSkill>
        get() = (com.kaivoflow.core.ai.skills.BuiltInSkills.defaultSkills + customSkills)
            .map { it.copy(isEnabled = it.id !in disabledSkillIds) }

    /**
     * The switches as instructions for the assistant. A switch that changes nothing is a broken promise, so each one becomes a
     * rule the assistant follows.
     */
    val effectiveDirectives: List<String>
        get() = directives + listOfNotNull(
            when (communicationStyle) {
                CommunicationStyle.Concise -> "Keep visible answers short: the outcome first, then only what the person needs to act."
                CommunicationStyle.Explanatory -> "Explain in plain words what each Step does and why, so a beginner understands the Flow."
            },
            if (autoFixOnFailure) "When a test or check fails, fix the cause yourself and test again before answering." else "When a test or check fails, report it and ask before changing anything.",
            if (confirmDestructiveChanges) "Before removing a Step or a connection from an existing Flow, ask the person with submit_questions." else null,
        )

    companion object {
        val defaultDirectives = listOf(
            "Always use descriptive step labels and clear parameter comments.",
            "Ask user confirmation before modifying sensitive device capabilities or deleting steps.",
            "Lead with the outcome and keep responses concise.",
        )
    }
}

@Singleton
class AiPreferencesStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs = context.getSharedPreferences("ai_assistant_preferences", Context.MODE_PRIVATE)

    private val _preferences = MutableStateFlow(load())
    val preferences: StateFlow<AiPreferences> = _preferences.asStateFlow()

    fun update(transform: (AiPreferences) -> AiPreferences) {
        val current = _preferences.value
        val updated = transform(current)
        save(updated)
        _preferences.value = updated
    }

    private fun load(): AiPreferences {
        val styleName = prefs.getString("communication_style", CommunicationStyle.Concise.name)
        val style = runCatching { CommunicationStyle.valueOf(styleName ?: CommunicationStyle.Concise.name) }
            .getOrDefault(CommunicationStyle.Concise)
        val autoFix = prefs.getBoolean("auto_fix_on_failure", true)
        val confirmDestructive = prefs.getBoolean("confirm_destructive_changes", true)
        val directivesJson = prefs.getString("directives", null)
        val directives = if (directivesJson != null) {
            runCatching {
                val array = JSONArray(directivesJson)
                (0 until array.length()).map { array.getString(it) }
            }.getOrDefault(AiPreferences.defaultDirectives)
        } else {
            AiPreferences.defaultDirectives
        }
        val disabled = runCatching {
            val a = JSONArray(prefs.getString("disabled_skills", "[]"))
            (0 until a.length()).map { a.getString(it) }.toSet()
        }.getOrDefault(emptySet())
        val custom = runCatching {
            val a = JSONArray(prefs.getString("custom_skills", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                com.kaivoflow.core.ai.skills.AiSkill(
                    id = o.getString("id"), name = o.optString("name", o.getString("id")),
                    description = o.optString("description"), instructions = o.optString("instructions"), isBuiltIn = false,
                )
            }
        }.getOrDefault(emptyList())
        return AiPreferences(
            communicationStyle = style,
            autoFixOnFailure = autoFix,
            confirmDestructiveChanges = confirmDestructive,
            directives = directives,
            disabledSkillIds = disabled,
            customSkills = custom,
        )
    }

    private fun save(prefsToSave: AiPreferences) {
        val array = JSONArray()
        prefsToSave.directives.forEach { array.put(it) }
        prefs.edit()
            .putString("communication_style", prefsToSave.communicationStyle.name)
            .putBoolean("auto_fix_on_failure", prefsToSave.autoFixOnFailure)
            .putBoolean("confirm_destructive_changes", prefsToSave.confirmDestructiveChanges)
            .putString("directives", array.toString())
            .putString("disabled_skills", JSONArray(prefsToSave.disabledSkillIds.toList()).toString())
            .putString(
                "custom_skills",
                JSONArray(prefsToSave.customSkills.map {
                    org.json.JSONObject().put("id", it.id).put("name", it.name).put("description", it.description).put("instructions", it.instructions)
                }).toString(),
            )
            .apply()
    }
}
