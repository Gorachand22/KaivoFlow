package com.kaivoflow.feature.rpa.device

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.MediaScannerConnection
import android.os.Environment
import com.kaivoflow.core.rpa.actions.PhoneFolder
import java.util.concurrent.CountDownLatch
import com.kaivoflow.core.rpa.actions.VolumeStream
import com.kaivoflow.core.rpa.actions.ScreenSetting
import com.kaivoflow.core.rpa.actions.PhoneSound
import com.kaivoflow.core.rpa.actions.DeviceActions
import android.os.VibratorManager
import android.os.Vibrator
import android.os.VibrationEffect
import android.os.PowerManager
import android.os.Build
import android.os.BatteryManager
import android.media.RingtoneManager
import android.media.MediaPlayer
import android.media.AudioManager
import android.media.AudioAttributes
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraCharacteristics
import android.content.res.Configuration
import android.content.IntentFilter
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.Gesture
import com.kaivoflow.core.rpa.actions.PhoneButton
import com.kaivoflow.core.rpa.actions.UiAction
import com.kaivoflow.core.rpa.actions.UiAutomationActions
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiScreen
import com.kaivoflow.core.rpa.ui.Picture
import com.kaivoflow.core.rpa.actions.CommandResult
import com.kaivoflow.core.rpa.actions.RunCancellation
import com.kaivoflow.core.rpa.actions.ScriptingActions
import java.io.File
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.actions.SavedScope
import com.kaivoflow.core.rpa.actions.SavedValueStore
import com.kaivoflow.core.rpa.actions.SystemErrors
import com.kaivoflow.core.rpa.data.ValueCodec
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phone for System actions, with Android APIs. Methods block briefly and are called off the main thread by
 * the run. Which app is on screen comes from usage events, so it needs Usage access ([hasUsageAccess]).
 */
@Singleton
class AndroidDevicePort @Inject constructor(
    @ApplicationContext val context: Context,
    /** The built-in browser (provided by the app module), created only when a flow first uses it. */
    private val browserPort: dagger.Lazy<com.kaivoflow.core.rpa.web.BrowserPort>,
) : DevicePort {

    override val browser: com.kaivoflow.core.rpa.web.BrowserPort get() = browserPort.get()


    private val pm: PackageManager get() = context.packageManager

    override fun installedApps(): List<AppInfo> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .map { AppInfo(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    override fun isInstalled(packageName: String): Boolean =
        runCatching { pm.getPackageInfo(packageName, 0); true }.getOrDefault(false)

    /** True when the user has allowed Usage access for this app (Settings › Special access). */
    fun hasUsageAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Opens the Usage access screen so the user can allow it. */
    fun openUsageAccessSettings() {
        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun appOnScreen(): String? {
        if (!hasUsageAccess()) throw SystemErrors.usageAccess()
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: throw SystemErrors.usageAccess()
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - TimeUnit.HOURS.toMillis(6), now)
        val e = UsageEvents.Event()
        var top: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) top = e.packageName
        }
        return top
    }

    override fun openApp(packageName: String, link: String?) = openApp(packageName, link, fresh = false)

    override fun openApp(packageName: String, link: String?, fresh: Boolean) {
        val intent = link?.takeIf { it.isNotBlank() }?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(packageName) }
            ?.takeIf { it.resolveActivity(pm) != null }
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: throw RpaError(SystemErrors.OPEN_FAILED.code, "'$packageName' has nothing to open.")
        try {
            // Fresh: the app's own screens from last time are closed, so it starts where a recording started.
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or (if (fresh) Intent.FLAG_ACTIVITY_CLEAR_TASK else 0)))
        } catch (e: Exception) {
            throw RpaError(SystemErrors.OPEN_FAILED.code, "Android didn't let the app open: ${e.message}")
        }
    }

    override fun closeApp(packageName: String): Boolean = runCatching {
        // Leave the app first: Android only stops apps that are in the background.
        context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(400)
        context.getSystemService(ActivityManager::class.java)?.killBackgroundProcesses(packageName)
        true
    }.getOrDefault(false)

    override fun ping(host: String, timeoutMs: Int): PingReply {
        try { InetAddress.getByName(host) } catch (e: UnknownHostException) { throw RpaError(SystemErrors.PING_FAILED.code, "'$host' couldn't be found.") }
        val seconds = ((timeoutMs + 999) / 1000).coerceAtLeast(1)
        return try {
            val started = SystemClock.elapsedRealtime()
            val proc = ProcessBuilder("/system/bin/ping", "-c", "1", "-W", "$seconds", host).redirectErrorStream(true).start()
            val finished = proc.waitFor(timeoutMs.toLong() + 1500, TimeUnit.MILLISECONDS)
            if (!finished) { proc.destroy(); return PingReply(false, 0) }
            val out = proc.inputStream.bufferedReader().readText()
            val time = Regex("time=([0-9.]+) ms").find(out)?.groupValues?.get(1)?.toDoubleOrNull()
            if (proc.exitValue() == 0) PingReply(true, time?.toLong() ?: (SystemClock.elapsedRealtime() - started)) else PingReply(false, 0)
        } catch (e: Exception) {
            // No ping tool: fall back to a reachability check.
            val started = SystemClock.elapsedRealtime()
            val ok = runCatching { InetAddress.getByName(host).isReachable(timeoutMs) }.getOrDefault(false)
            PingReply(ok, if (ok) SystemClock.elapsedRealtime() - started else 0)
        }
    }

    override val savedValues: SavedValueStore = PreferenceSavedValues(context)

    // region Device group

    override fun goHome() {
        context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun deviceInfo(): Map<String, RpaValue> {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.let { b -> val l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100); if (l >= 0) l * 100 / sc else -1 } ?: -1
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val metrics = context.resources.displayMetrics
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return linkedMapOf(
            "Manufacturer" to RpaValue.Text(Build.MANUFACTURER.replaceFirstChar { it.uppercase() }),
            "Model" to RpaValue.Text(Build.MODEL),
            "AndroidVersion" to RpaValue.Text(Build.VERSION.RELEASE),
            "ApiLevel" to RpaValue.Num(Build.VERSION.SDK_INT.toDouble()),
            "BatteryLevel" to RpaValue.Num(level.toDouble()),
            "Charging" to RpaValue.Bool(charging),
            "ScreenWidth" to RpaValue.Num(metrics.widthPixels.toDouble()),
            "ScreenHeight" to RpaValue.Num(metrics.heightPixels.toDouble()),
            "Density" to RpaValue.Num(metrics.densityDpi.toDouble()),
            "Orientation" to RpaValue.Text(if (landscape) "Landscape" else "Portrait"),
            "Language" to RpaValue.Text(java.util.Locale.getDefault().toLanguageTag()),
        )
    }

    override fun playSound(sound: PhoneSound, source: String?, wait: Boolean) {
        val (uri, usage) = when (sound) {
            PhoneSound.Notification -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) to AudioAttributes.USAGE_NOTIFICATION
            PhoneSound.Ringtone -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) to AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            PhoneSound.Alarm -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) to AudioAttributes.USAGE_ALARM
            PhoneSound.File -> (if (source!!.contains("://")) Uri.parse(source) else Uri.fromFile(java.io.File(source))) to AudioAttributes.USAGE_MEDIA
        }
        val done = CountDownLatch(1)
        val player = try {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(usage).build())
                setDataSource(context, uri ?: throw RpaError(DeviceActions.SOUND_FAILED.code, "This phone has no ${sound.name.lowercase()} sound set."))
                setOnCompletionListener { it.release(); done.countDown() }
                setOnErrorListener { mp, _, _ -> mp.release(); done.countDown(); true }
                prepare()
                start()
            }
        } catch (e: RpaError) { throw e } catch (e: Exception) {
            throw RpaError(DeviceActions.SOUND_FAILED.code, "The sound couldn't be played: ${e.message ?: "unknown error"}")
        }
        if (wait) done.await(10, TimeUnit.MINUTES).also { if (!it) runCatching { player.release() } }
    }

    override fun vibrate(durationMs: Long) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
        if (vibrator == null || !vibrator.hasVibrator()) throw RpaError(DeviceActions.FEATURE.code, "This phone can't vibrate.")
        vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    override fun setVolume(stream: VolumeStream, percent: Int) {
        val audio = context.getSystemService(AudioManager::class.java) ?: throw RpaError(DeviceActions.FEATURE.code, "Volume can't be changed on this phone.")
        val type = when (stream) {
            VolumeStream.Media -> AudioManager.STREAM_MUSIC; VolumeStream.Ring -> AudioManager.STREAM_RING
            VolumeStream.Notification -> AudioManager.STREAM_NOTIFICATION; VolumeStream.Alarm -> AudioManager.STREAM_ALARM
        }
        val max = audio.getStreamMaxVolume(type)
        try {
            audio.setStreamVolume(type, (max * percent + 50) / 100, 0)
        } catch (e: SecurityException) {
            throw RpaError(DeviceActions.FEATURE.code, "Android blocks this volume while Do Not Disturb is on.")
        }
    }

    @Volatile private var torchOn = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { torchOn = enabled }
    }
    private val cameras: CameraManager? by lazy {
        context.getSystemService(CameraManager::class.java)?.also { it.registerTorchCallback(torchCallback, android.os.Handler(android.os.Looper.getMainLooper())) }
    }

    override fun setFlashlight(on: Boolean?): Boolean {
        val cm = cameras ?: throw RpaError(DeviceActions.FEATURE.code, "This phone has no flashlight.")
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: throw RpaError(DeviceActions.FEATURE.code, "This phone has no flashlight.")
        val target = on ?: !torchOn
        try { cm.setTorchMode(id, target) } catch (e: Exception) { throw RpaError(DeviceActions.FEATURE.code, "The flashlight is busy (the camera may be in use).") }
        torchOn = target
        return target
    }

    private var screenLock: PowerManager.WakeLock? = null

    @Suppress("DEPRECATION")
    override fun keepScreenOn(on: Boolean) {
        if (!on) { screenLock?.takeIf { it.isHeld }?.release(); screenLock = null; return }
        if (screenLock?.isHeld == true) return
        val pm = context.getSystemService(PowerManager::class.java) ?: throw RpaError(DeviceActions.FEATURE.code, "The screen can't be kept on.")
        // Screen wake locks are the only way to keep the screen on from outside an activity.
        screenLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "KaivoFlow:RpaKeepScreenOn").apply { acquire(TimeUnit.HOURS.toMillis(4)) }
    }

    override fun canModifySettings(): Boolean = Settings.System.canWrite(context)

    /** Opens the "Modify system settings" screen for this app. */
    fun openModifySettings() {
        context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun setScreenSetting(setting: ScreenSetting, value: Double) {
        val cr = context.contentResolver
        try {
            when (setting) {
                ScreenSetting.Brightness -> {
                    Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (value * 255 / 100).toInt().coerceIn(1, 255))
                }
                ScreenSetting.AutoRotate -> Settings.System.putInt(cr, Settings.System.ACCELEROMETER_ROTATION, if (value != 0.0) 1 else 0)
                ScreenSetting.Timeout -> Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, (value * 1000).toInt())
            }
        } catch (e: SecurityException) {
            throw RpaError(DeviceActions.SETTINGS_ACCESS.code, "Allow KaivoFlow to modify system settings first.")
        }
    }

    override fun print(jobName: String, html: String?, pdfPath: String?) {
        if (pdfPath != null && !java.io.File(pdfPath).canRead()) throw RpaError(DeviceActions.PRINT_FAILED.code, "The PDF '$pdfPath' can't be read.")
        try {
            context.startActivity(PrintActivity.intent(context, jobName, html, pdfPath).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            throw RpaError(DeviceActions.PRINT_FAILED.code, "The print screen couldn't open: ${e.message}")
        }
    }

    // endregion

    // region Scripting

    /**
     * Runs the command with `sh -c` in [folder] (the app's files folder when null). Output and error output are
     * read on their own threads so a chatty command never blocks on a full pipe; the process is killed on
     * timeout or when the run is stopped.
     */
    override fun runCommand(command: String, folder: String?, timeoutMs: Long?, cancellation: RunCancellation?): CommandResult {
        val dir = folder?.let(::File) ?: context.filesDir
        if (!dir.isDirectory) throw RpaError(ScriptingActions.COMMAND_FAILED.code, "The folder '${dir.path}' doesn't exist.")
        val process = try {
            ProcessBuilder("/system/bin/sh", "-c", command).directory(dir).start()
        } catch (e: Exception) {
            throw RpaError(ScriptingActions.COMMAND_FAILED.code, "The shell couldn't start the command: ${e.message}")
        }
        process.outputStream.close()
        var stopped = false
        val hook = cancellation?.onCancel { stopped = true; process.destroyForcibly() }
        try {
            val out = StreamCollector(process.inputStream).also { it.start() }
            val err = StreamCollector(process.errorStream).also { it.start() }
            val finished = if (timeoutMs != null) process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) else { process.waitFor(); true }
            if (!finished) {
                process.destroyForcibly()
                throw RpaError(ScriptingActions.TIMED_OUT.code, "The command didn't finish within ${(timeoutMs!! / 1000.0).let { if (it % 1 == 0.0) it.toLong().toString() else it.toString() }} seconds.")
            }
            out.join(2000); err.join(2000)
            if (stopped) throw RpaError("RunStoppedError", "The run was stopped.")
            return CommandResult(out.text(), err.text(), process.exitValue())
        } finally {
            hook?.close()
            if (process.isAlive) process.destroyForcibly()
        }
    }

    /** Reads a stream to the end on its own thread (at most 1 MB is kept, so a runaway command can't fill memory). */
    private class StreamCollector(private val stream: java.io.InputStream) : Thread("rpa-shell-reader") {
        private val buffer = java.io.ByteArrayOutputStream()
        init { isDaemon = true }
        override fun run() {
            val chunk = ByteArray(8192)
            runCatching {
                stream.use { s ->
                    while (true) {
                        val n = s.read(chunk)
                        if (n < 0) break
                        synchronized(buffer) { if (buffer.size() < LIMIT) buffer.write(chunk, 0, minOf(n, LIMIT - buffer.size())) }
                    }
                }
            }
        }
        fun text(): String = synchronized(buffer) { buffer.toString(Charsets.UTF_8.name()) }
        private companion object { const val LIMIT = 1 shl 20 }
    }

    // endregion

    // region Files

    override fun appFolder(): String = context.filesDir.path

    override fun phoneFolder(folder: PhoneFolder): String {
        fun public(type: String) = @Suppress("DEPRECATION") Environment.getExternalStoragePublicDirectory(type).path
        return when (folder) {
            PhoneFolder.Download -> public(Environment.DIRECTORY_DOWNLOADS)
            PhoneFolder.Documents -> public(Environment.DIRECTORY_DOCUMENTS)
            PhoneFolder.Pictures -> public(Environment.DIRECTORY_PICTURES)
            PhoneFolder.Camera -> File(public(Environment.DIRECTORY_DCIM), "Camera").path
            PhoneFolder.Screenshots -> listOf(File(public(Environment.DIRECTORY_PICTURES), "Screenshots"), File(public(Environment.DIRECTORY_DCIM), "Screenshots"))
                .firstOrNull { it.isDirectory }?.path ?: File(public(Environment.DIRECTORY_PICTURES), "Screenshots").path
            PhoneFolder.Movies -> public(Environment.DIRECTORY_MOVIES)
            PhoneFolder.Music -> public(Environment.DIRECTORY_MUSIC)
            PhoneFolder.PhoneStorage -> @Suppress("DEPRECATION") Environment.getExternalStorageDirectory().path
            PhoneFolder.AppFolder -> context.filesDir.path
            PhoneFolder.Temporary -> File(context.cacheDir, "rpa-temp").apply { mkdirs() }.path
        }
    }

    /** KaivoFlow's own folders are always fine; everything else needs All files access (or, before Android 11, storage permission). */
    override fun canUseFile(path: String): Boolean {
        // /data/user/0/… and /data/data/… are the same folder, so both the path and the app folders are compared in
        // their written and their canonical form.
        fun forms(f: File) = setOf(f.absolutePath, runCatching { f.canonicalPath }.getOrDefault(f.absolutePath))
        val own = listOfNotNull(context.filesDir, context.cacheDir, context.getExternalFilesDir(null)?.parentFile, context.externalCacheDir).flatMap(::forms)
        val asked = forms(File(path))
        if (asked.any { p -> own.any { p == it || p.startsWith(it + File.separator) } }) return true
        return hasAllFilesAccess()
    }

    fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Opens the screen where the user allows All files access (before Android 11: the app's permission page). */
    fun openAllFilesSettings() {
        val pkg = Uri.parse("package:${context.packageName}")
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** New, changed and deleted files show up in the gallery and file apps without waiting for a rescan. */
    override fun fileChanged(path: String) {
        runCatching { MediaScannerConnection.scanFile(context, arrayOf(path), null, null) }
    }

    // endregion

    // region UI automation (through ScreenService)

    private fun service(): ScreenService = ScreenService.instance
        ?: throw RpaError(UiAutomationActions.SCREEN_ACCESS.code, "Switch on KaivoFlow's accessibility service (Settings › Accessibility › KaivoFlow RPA).")

    override fun screenAccessOn(): Boolean = ScreenService.instance != null
    override fun screen(): UiScreen = service().snapshot()
    override fun act(handle: Int, action: UiAction, text: String?): Boolean = service().act(handle, action, text)
    override fun gesture(gesture: Gesture): Boolean = service().gesture(gesture)
    override fun phoneButton(button: PhoneButton): Boolean = service().phoneButton(button)
    override fun screenshot(path: String, area: Bounds?) = service().screenshot(path, area)
    override fun screenPicture(): Picture = service().picture()

    override fun notificationAccessOn(): Boolean = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    override fun notificationsSince(sinceWallMs: Long) = com.kaivoflow.feature.rpa.trigger.NotificationBuffer.since(sinceWallMs)

    /** Apps that open web pages (web browsers), as packages. */
    fun browserPackages(): Set<String> = runCatching {
        val web = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        context.packageManager.queryIntentActivities(web, android.content.pm.PackageManager.MATCH_ALL).map { it.activityInfo.packageName }.toSet() - context.packageName
    }.getOrDefault(emptySet())

    /** Whether schedules can start at the exact minute (Android 12+ asks for it). */
    fun exactAlarmsAllowed(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()

    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Whether the phone lets KaivoFlow run in the background without battery limits (triggers stay on time). */
    fun batteryUnrestricted(): Boolean = context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    fun openBatterySettings() {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Opens Notification access for the app's notification listener (shared with the rest of KaivoFlow). */
    fun openNotificationAccessSettings() {
        val component = android.content.ComponentName(context.packageName, "com.kaivoflow.feature.permissions.KaivoNotificationListener")
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
        else Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { context.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun smsAllowed(): Boolean = context.checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    /** SMS is a runtime permission: the app's permission page lets the person allow it. */
    fun openAppPermissions() {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun screenSize(): Pair<Int, Int> {
        val wm = context.getSystemService(android.view.WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
    }
    override fun pinch(x: Int, y: Int, fromSpan: Int, toSpan: Int, durationMs: Long) = service().pinch(x, y, fromSpan, toSpan, durationMs)
    override fun typeText(text: String, replace: Boolean) = service().typeText(text, replace)
    override fun pressKey(key: com.kaivoflow.core.rpa.actions.KeyAction) = service().pressKey(key)
    /** Unblocking never needs the service to be on (a run ending must always succeed). */
    override fun blockTouches(on: Boolean) { if (on) service().blockTouches(true) else ScreenService.instance?.blockTouches(false) }
    override fun waitVolumeKey(timeoutMs: Long?, cancellation: RunCancellation?) = service().waitVolumeKey(timeoutMs, cancellation)

    /** Saved images, decoded once (they don't change while a flow runs). */
    private val pictures = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Picture>>()

    override fun loadPicture(path: String): Picture {
        val f = File(path)
        if (!f.isFile) throw RpaError(UiAutomationActions.IMAGE_NOT_FOUND.code, "The image file '${f.name}' is missing.")
        pictures[path]?.takeIf { it.first == f.lastModified() }?.let { return it.second }
        val bmp = android.graphics.BitmapFactory.decodeFile(path) ?: throw RpaError(UiAutomationActions.IMAGE_NOT_FOUND.code, "The image file '${f.name}' can't be read.")
        return ScreenService.toPicture(bmp).also { pictures[path] = f.lastModified() to it }
    }

    /**
     * Captures a new image from another app's screen: opens [app] (or the home screen), the person drags a box around
     * the picture, and the box is saved as a PNG at [path]. [onDone] gets the box (null when cancelled).
     */
    fun captureImage(app: String?, path: String, onDone: (Bounds?) -> Unit) {
        val s = service()
        if (app != null) openApp(app, null) else s.phoneButton(PhoneButton.Home)
        ScreenPicker.startBox(s) { box ->
            Thread {
                Thread.sleep(300)
                val saved = box?.let { b -> runCatching { s.screenshot(path, b); b }.getOrNull() }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    onDone(saved)
                    context.packageManager.getLaunchIntentForPackage(context.packageName)
                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)?.let(context::startActivity)
                }
            }.start()
        }
    }

    /** Opens the Accessibility settings, where the person switches on "KaivoFlow RPA". */
    fun openAccessibilitySettings() {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Starts the element picker over another app: opens [app] (or goes to the home screen so the person can open
     * one), then shows the picker bar. [onPicked] gets the result (and, on Android 11+, a small picture of the
     * element saved at [imagePath]), or null when cancelled; KaivoFlow comes back to the front either way.
     */
    fun pickElement(app: String?, imagePath: String, onPicked: (PickResult?, String?) -> Unit) {
        val s = service()
        if (app != null) openApp(app, null) else s.phoneButton(PhoneButton.Home)
        ScreenPicker.start(s) { result ->
            // The picture is taken off the main thread (the screenshot answers on it) before KaivoFlow returns.
            Thread {
                Thread.sleep(250)
                val image = result?.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !it.node.bounds.isEmpty }
                    ?.let { r -> runCatching { s.screenshot(imagePath, r.node.bounds); imagePath }.getOrNull() }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    onPicked(result, image)
                    context.packageManager.getLaunchIntentForPackage(context.packageName)
                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)?.let(context::startActivity)
                }
            }.start()
        }
    }

    /**
     * Records the person doing a task in phone apps and the built-in browser (see [Recorder]): starts in [app], on
     * [url], or on the home screen. [onDone] gets the steps to add on Done (null on Cancel), back in KaivoFlow.
     */
    fun record(
        existing: List<com.kaivoflow.core.rpa.ui.UiElement>, variables: Set<String>, app: String?, url: String?,
        pictures: Boolean = true, haptics: Boolean = true, onDone: (com.kaivoflow.core.rpa.record.RecordingResult?) -> Unit,
    ) {
        val s = service()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val session = com.kaivoflow.core.rpa.record.RecorderSession(existing, s.launchers, takenVariables = variables)
        com.kaivoflow.feature.rpa.device.recorder.Recorder.start(s, com.kaivoflow.feature.rpa.device.recorder.Recorder.Setup(
            session = session,
            snapshotFolder = java.io.File(appFolder(), "rpa/snapshots"),
            pictures = pictures,
            haptics = haptics,
            openWeb = { u -> runCatching { browser.record(u, false, onEvent = com.kaivoflow.feature.rpa.device.recorder.Recorder::onWebEvent, onEnd = {}) }.getOrDefault(false) },
            webCommand = { js -> runCatching { browser.recordCommand(js) } },
            webStop = { runCatching { browser.recordStop() } },
            onDone = { result ->
                main.post {
                    onDone(result)
                    context.packageManager.getLaunchIntentForPackage(context.packageName)
                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)?.let(context::startActivity)
                }
            },
        ))
        when {
            url != null -> com.kaivoflow.feature.rpa.device.recorder.Recorder.openWebsite(url)
            // On its first screen, as the recorded flow's Open app step will start it on each run.
            app != null -> openApp(app, null, fresh = true)
            else -> s.phoneButton(PhoneButton.Home)
        }
    }

    /**
     * Tests an app element's selectors on its app's screen: opens the app, counts what each selector finds (−1 for
     * an unticked one), boxes the first working selector's matches in red for a moment, then comes back.
     */
    fun testElement(el: com.kaivoflow.core.rpa.ui.UiElement, onResult: (List<Int>?) -> Unit) {
        val s = service()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        fun back(result: List<Int>?) {
            main.post {
                onResult(result)
                context.packageManager.getLaunchIntentForPackage(context.packageName)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)?.let(context::startActivity)
            }
        }
        if (el.app.isNotBlank()) openApp(el.app, null)
        Thread {
            Thread.sleep(1800)
            val screen = runCatching { s.snapshot() }.getOrNull() ?: return@Thread back(null)
            val found = el.selectors.map { sel -> if (!sel.enabled) null else runCatching { com.kaivoflow.core.rpa.ui.UiFinder.findAll(screen.root, sel) }.getOrDefault(emptyList()) }
            val counts = found.map { it?.size ?: -1 }
            val shown = found.firstOrNull { !it.isNullOrEmpty() }.orEmpty()
            val message = when (shown.size) { 0 -> "No selector finds it on this screen"; 1 -> "Found it"; else -> "Finds ${shown.size}: add a condition to pick one" }
            main.post { com.kaivoflow.feature.rpa.device.recorder.ScreenFlash.show(s, shown.map { it.bounds }, message, 1800) { back(counts) } }
        }.start()
    }

    /** Records the person using [url] in the built-in browser (see BrowserPort.record). False when it can't. */
    fun recordWeb(url: String, pickOnly: Boolean, onEvent: (String) -> Unit, onEnd: (Boolean) -> Unit): Boolean =
        runCatching { browser.record(url, pickOnly, onEvent, onEnd) }.getOrDefault(false)

    /** The name people see for an app ("Messages"), or its package when it has none. */
    fun appLabel(packageName: String): String = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString() }.getOrDefault(packageName)

    // endregion

    override fun now(): Long = SystemClock.elapsedRealtime()
}

/** Saved values kept in the app's private preferences, encoded with [ValueCodec] so they keep their kind. */
private class PreferenceSavedValues(context: Context) : SavedValueStore {
    private val prefs = context.getSharedPreferences("rpa_saved_values", Context.MODE_PRIVATE)
    private fun key(scope: SavedScope, flowId: String, name: String) = if (scope == SavedScope.Flow) "flow:$flowId:$name" else "all:$name"

    override fun get(scope: SavedScope, flowId: String, name: String): RpaValue? =
        prefs.getString(key(scope, flowId, name), null)?.let { runCatching { ValueCodec.decode(it) }.getOrNull() }

    override fun set(scope: SavedScope, flowId: String, name: String, value: RpaValue) {
        if (!prefs.edit().putString(key(scope, flowId, name), ValueCodec.encode(value)).commit()) throw RpaError(SystemErrors.SAVE_FAILED.code, "The phone couldn't store '$name'.")
    }

    override fun delete(scope: SavedScope, flowId: String, name: String): Boolean {
        val k = key(scope, flowId, name)
        if (!prefs.contains(k)) return false
        prefs.edit().remove(k).apply()
        return true
    }

    override fun names(scope: SavedScope, flowId: String): List<String> {
        val prefix = if (scope == SavedScope.Flow) "flow:$flowId:" else "all:"
        return prefs.all.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.sorted()
    }
}
