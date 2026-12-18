package com.kaivoflow.feature.browser.plugins

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class FrpRuntimeState(
    val running: Boolean = false,
    val connected: Boolean = false,
    val status: String = "Stopped",
    val logs: List<String> = emptyList(),
)

@Singleton
class FrpRuntimeStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("browser_frp_runtime", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        FrpRuntimeState(
            running = false,
            connected = false,
            status = "Stopped",
            logs = prefs.getString(KEY_LOGS, "").orEmpty().lines().filter { it.isNotBlank() }.takeLast(MAX_LINES),
        ),
    )
    val state: StateFlow<FrpRuntimeState> = _state.asStateFlow()

    @Synchronized
    fun update(running: Boolean, connected: Boolean, status: String) {
        _state.value = _state.value.copy(running = running, connected = connected, status = status)
    }

    @Synchronized
    fun log(message: String) {
        val safe = message.take(320).replace(Regex("(?i)(token\\s*[=:]\\s*)[^\\s,]+"), "$1[redacted]")
        val lines = (_state.value.logs + safe).takeLast(MAX_LINES)
        prefs.edit().putString(KEY_LOGS, lines.joinToString("\n")).apply()
        _state.value = _state.value.copy(logs = lines)
    }

    @Synchronized
    fun clearLogs() {
        prefs.edit().remove(KEY_LOGS).apply()
        _state.value = _state.value.copy(logs = emptyList())
    }

    companion object {
        private const val KEY_LOGS = "logs"
        private const val MAX_LINES = 120
    }
}
