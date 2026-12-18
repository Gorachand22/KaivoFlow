package com.kaivoflow.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.kaivoflow.core.work.alwayson.WakeLockManager
import com.kaivoflow.feature.browser.mcp.BrowserMcpServer
import com.kaivoflow.feature.browser.plugins.FrpConfigStore
import com.kaivoflow.feature.browser.plugins.FrpRuntimeStore
import com.kaivoflow.core.browser.PluginId
import com.kaivoflow.feature.browser.plugins.PluginManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** User-controlled, foreground FRPC runtime. It never exposes the browser listener beyond loopback itself. */
@AndroidEntryPoint
class BrowserFrpService : Service() {
    @Inject lateinit var plugins: PluginManager
    @Inject lateinit var configStore: FrpConfigStore
    @Inject lateinit var runtime: FrpRuntimeStore
    @Inject lateinit var browserMcp: BrowserMcpServer
    @Inject lateinit var wakeLocks: WakeLockManager

    private val serviceJob = SupervisorJob()
    private val scope = CoroutineScope(serviceJob + Dispatchers.IO)
    @Volatile private var frpc: Process? = null
    private var runJob: Job? = null
    private var wakeRenewJob: Job? = null
    private var wakeHold: WakeLockManager.Hold? = null
    @Volatile private var stopping = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopping = true
                runJob?.cancel()
                stopRuntime()
                stopSelf(startId)
            }
            else -> {
                stopping = false
                startAsForeground("Preparing secure browser tunnel…")
                if (runJob?.isActive != true) runJob = scope.launch { runTunnelLoop() }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runTunnelLoop() {
        var backoff = 2_000L
        try {
            if (!plugins.isInstalled(PluginId.Frp)) throw IllegalStateException("Install the FRP Tunnel plugin first.")
            val config = configStore.read()
            if (!config.configured) throw IllegalStateException("Complete the FRP setup first.")
            val local = browserMcp.startAndAwait()
            if (!local.running) {
                throw IllegalStateException(local.error ?: "Create a Universal BrowserMCP token below before starting Remote BrowserMCP.")
            }
            if (local.enabledGroups == 0) {
                runtime.log("No tab groups enabled yet — enable Browser MCP from any tab group's ⋮ menu.")
            }
            val configFile = File(filesDir, "browser-mcp/frp/frpc.toml")
            configStore.writeToml(config, configFile)
            wakeHold = wakeLocks.acquireService("browser-frp")
            wakeRenewJob = scope.launch {
                while (isActive) {
                    delay(WAKE_RENEW_MS)
                    wakeHold?.close()
                    wakeHold = wakeLocks.acquireService("browser-frp")
                }
            }
            runtime.log("Starting FRP tunnel to ${config.serverAddress}:${config.serverPort}.")
            while (serviceJob.isActive && !stopping) {
                try {
                    if (!plugins.frpcFile.exists() || plugins.frpcFile.length() < 5_000_000) {
                        throw IllegalStateException("FRP plugin binary is missing. Reinstall the plugin.")
                    }
                    val process = ProcessBuilder(
                        plugins.linker, plugins.frpcFile.absolutePath,
                        "-c", configFile.absolutePath,
                    ).redirectErrorStream(true).start()
                    frpc = process
                    runtime.update(true, false, "Connecting…")
                    updateNotification("Connecting to your FRP server…")
                    val exit = coroutineScope {
                        val reader = launch(Dispatchers.IO) {
                            try {
                                process.inputStream.bufferedReader().useLines { lines ->
                                    lines.forEach { raw ->
                                        if (!isActive || stopping) return@forEach
                                        val line = raw.replace(ANSI_ESCAPE, "").trim().take(300)
                                        val connected = line.contains("login to server success", true) ||
                                            line.contains("start proxy success", true) ||
                                            line.contains("proxy added", true)
                                        if (connected) {
                                            runtime.update(true, true, "Connected")
                                            updateNotification("Browser tunnel connected")
                                        }
                                        if (line.isNotBlank()) runtime.log(line)
                                    }
                                }
                            } catch (_: IOException) {
                                // Expected when destroyForcibly() closes the pipe during stop().
                            }
                        }
                        val code = withContext(Dispatchers.IO) { process.waitFor() }
                        reader.join()
                        code
                    }
                    frpc = null
                    if (!stopping && serviceJob.isActive) {
                        runtime.update(true, false, "Reconnecting…")
                        runtime.log("FRP client exited (code $exit); retrying automatically.")
                        delay(backoff)
                        backoff = (backoff * 2).coerceAtMost(60_000L)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    frpc?.destroyForcibly()
                    frpc = null
                    runtime.update(true, false, "Connection issue · retrying")
                    runtime.log(error.message ?: "FRP connection failed")
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(60_000L)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runtime.log(error.message ?: "Could not start FRP tunnel")
            runtime.update(false, false, "Setup needs attention")
            stopRuntime("Setup needs attention")
            stopSelf()
        }
    }

    private fun stopRuntime(status: String = "Stopped") {
        val process = frpc
        val hadResources = process != null || wakeHold != null || wakeRenewJob != null
        frpc = null
        runCatching { process?.destroyForcibly() }
        runCatching { File(filesDir, "browser-mcp/frp/frpc.toml").delete() }
        wakeRenewJob?.cancel()
        wakeRenewJob = null
        runCatching { wakeHold?.close() }
        wakeHold = null
        if (hadResources || runtime.state.value.status != status) {
            runtime.update(false, false, status)
            runtime.log(if (status == "Stopped") "Browser tunnel stopped." else "Browser tunnel stopped: $status.")
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun startAsForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("KaivoFlow · Browser tunnel")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Browser tunnel", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows when BrowserMCP is securely connected through your FRP server."
                },
            )
        }
    }

    override fun onDestroy() {
        stopping = true
        runJob?.cancel()
        stopRuntime()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.kaivoflow.app.action.START_BROWSER_FRP"
        const val ACTION_STOP = "com.kaivoflow.app.action.STOP_BROWSER_FRP"
        private const val CHANNEL_ID = "browser_frp_tunnel"
        private const val NOTIFICATION_ID = 7402
        private const val WAKE_RENEW_MS = 9 * 60_000L
        private val ANSI_ESCAPE = Regex("\u001B\\[[0-9;]*[A-Za-z]")
    }
}
