package com.kaivoflow.feature.browser.download

import android.content.Context
import com.google.android.gms.net.CronetProviderInstaller
import com.google.net.cronet.okhttptransport.CronetInterceptor
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.suspendCancellableCoroutine
import org.chromium.net.CronetEngine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Where the Cronet network engine stands, for the settings page. */
sealed interface CronetState {
    data object Off : CronetState
    data object Starting : CronetState
    data class On(val version: String) : CronetState
    /** Not on this phone (no Google Play services, or it failed): downloads use the standard engine. */
    data class Unavailable(val why: String) : CronetState
}

/**
 * Turns Cronet on or off for downloads as the setting changes. Cronet comes from Google Play services (nothing big
 * in the app). If it cannot start, downloads simply stay on the standard engine.
 */
@Singleton
class CronetSetup @Inject constructor(
    @ApplicationContext private val context: Context,
    settingsStore: BrowserSettingsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<CronetState>(CronetState.Off)
    val state: StateFlow<CronetState> = _state
    private var engine: CronetEngine? = null

    init {
        settingsStore.settings.map { it.cronetDownloads }.distinctUntilChanged().onEach { on ->
            if (on) start() else { Http.useCronet(null); _state.value = CronetState.Off }
        }.launchIn(scope)
    }

    private suspend fun start() {
        _state.value = CronetState.Starting
        val ready = suspendCancellableCoroutine { c ->
            runCatching {
                CronetProviderInstaller.installProvider(context)
                    .addOnSuccessListener { if (c.isActive) c.resume(null) }
                    .addOnFailureListener { e -> if (c.isActive) c.resume(e.message ?: "Google Play services could not provide it") }
            }.onFailure { e -> if (c.isActive) c.resume(e.message ?: "Google Play services are missing") }
        }
        if (ready != null) { fail(ready); return }
        runCatching {
            val e = engine ?: CronetEngine.Builder(context)
                .enableQuic(true)
                .enableHttp2(true)
                .enableBrotli(true)
                .build().also { engine = it }
            Http.useCronet(CronetInterceptor.newBuilder(e).build())
            _state.value = CronetState.On(e.versionString.removePrefix("Cronet/").substringBefore("@"))
        }.onFailure { fail(it.message ?: "Cronet could not start") }
    }

    private fun fail(why: String) {
        Http.useCronet(null)
        _state.value = CronetState.Unavailable(why)
    }
}
