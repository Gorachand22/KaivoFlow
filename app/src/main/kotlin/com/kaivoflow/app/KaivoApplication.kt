package com.kaivoflow.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.kaivoflow.core.work.FlowScheduler
import com.kaivoflow.core.work.SparkRuntime
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Application entry point.
 *
 * WorkManager is initialised on demand (the manifest removes the automatic startup initializer and
 * this class is the [Configuration.Provider] that supplies it), so Runs can be constructed with
 * injected repositories instead of being `new`-ed inside a Worker.
 *
 * Scheduling is re-registered on every cold start: that repairs the queue after an app update, a
 * timezone change, or an OEM force-stop that silently wiped it.
 */
@HiltAndroidApp
class KaivoApplication : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var scheduler: FlowScheduler
    @Inject lateinit var flowEngine: com.kaivoflow.core.work.FlowEngine
    @Inject lateinit var sparkRuntime: SparkRuntime
    @Inject lateinit var mcpServer: com.kaivoflow.core.work.McpServer
    @Inject lateinit var rpaTriggers: com.kaivoflow.feature.rpa.trigger.RpaTriggerEngine

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) android.util.Log.DEBUG else android.util.Log.INFO)
            .build()

    override fun onCreate() {
        super.onCreate()
        appScope.launch { runCatching { flowEngine.recoverAndPrune() } }
        appScope.launch { runCatching { scheduler.rescheduleAll() } }
        runCatching { sparkRuntime.start() }
        // The MCP server only starts when the person turned it on in Settings.
        runCatching { mcpServer.apply() }
        // RPA studio triggers: notifications and SMS come through the Engine's read-only tap (one listener for the
        // whole app); the engine also arms schedules and phone-event listening for flows that have triggers.
        runCatching {
            rpaTriggers.start()
            com.kaivoflow.core.work.alwayson.PhoneEventTap.addNotificationListener { app, title, text, at, ongoing -> rpaTriggers.onNotification(app, title, text, at, ongoing) }
            com.kaivoflow.core.work.alwayson.PhoneEventTap.addSmsListener { sender, body, at -> rpaTriggers.onSms(sender, body, at) }
        }
    }
}
