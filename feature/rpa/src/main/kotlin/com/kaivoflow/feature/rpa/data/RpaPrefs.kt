package com.kaivoflow.feature.rpa.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The RPA studio's own settings, shown on its home page. */
data class RpaSettings(
    /** The recorder keeps a picture of where each step happened (Android 11+). */
    val recordPictures: Boolean = true,
    /** A light tick as each step is recorded. */
    val recordHaptics: Boolean = true,
    /** The pause between actions of new flows, in milliseconds. */
    val newFlowDelayMs: Int = 100,
)

@Singleton
class RpaPrefs @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("rpa_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<RpaSettings> = _settings.asStateFlow()

    /** The settings as last saved (readable from any thread). */
    val current: RpaSettings get() = _settings.value

    fun update(change: (RpaSettings) -> RpaSettings) {
        val s = change(_settings.value)
        prefs.edit().putBoolean(PICTURES, s.recordPictures).putBoolean(HAPTICS, s.recordHaptics).putInt(DELAY, s.newFlowDelayMs).apply()
        _settings.value = s
    }

    private fun read() = RpaSettings(
        recordPictures = prefs.getBoolean(PICTURES, true),
        recordHaptics = prefs.getBoolean(HAPTICS, true),
        newFlowDelayMs = prefs.getInt(DELAY, 100),
    )

    private companion object {
        const val PICTURES = "record_pictures"
        const val HAPTICS = "record_haptics"
        const val DELAY = "new_flow_delay_ms"
    }
}
