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
) {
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
        return AiPreferences(
            communicationStyle = style,
            autoFixOnFailure = autoFix,
            confirmDestructiveChanges = confirmDestructive,
            directives = directives,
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
            .apply()
    }
}
