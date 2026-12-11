package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue

/**
 * What System actions need from the phone. The app implements it with Android APIs; tests use a fake. Every
 * method may block briefly (it is called off the main thread) and throws [com.kaivoflow.core.rpa.model.RpaError]
 * with a clear message when the phone can't do it.
 */
interface DevicePort {
    /** Apps that can be opened (they have a launcher icon), sorted by name. */
    fun installedApps(): List<AppInfo>

    fun isInstalled(packageName: String): Boolean

    /** The app on screen now. Throws [SystemErrors.usageAccess] when Usage access isn't allowed. */
    fun appOnScreen(): String?

    /** Opens an app, optionally on a link (web address or app link) it can handle. */
    fun openApp(packageName: String, link: String?)

    /**
     * Opens an app; [fresh] starts it on its first screen (what a recording started on), not where it was left.
     * Phones that can't tell the difference just open it.
     */
    fun openApp(packageName: String, link: String?, fresh: Boolean) = openApp(packageName, link)

    /** Shows the home screen and stops the app in the background. Returns false when Android refused. */
    fun closeApp(packageName: String): Boolean

    fun ping(host: String, timeoutMs: Int): PingReply

    val savedValues: SavedValueStore

    /** Milliseconds since some fixed point, for waits and timeouts (a fake clock in tests). */
    fun now(): Long

    // Device group. Defaults say "not available" so a port only implements what it supports.

    /** Shows the home screen. */
    fun goHome(): Unit = throw unsupported("Going to the home screen")

    /** Model, Android version, battery and screen facts, as named values. */
    fun deviceInfo(): Map<String, RpaValue> = throw unsupported("Device info")

    /** Plays a system sound or a sound file/web address; with [wait], returns when it has finished. */
    fun playSound(sound: PhoneSound, source: String?, wait: Boolean): Unit = throw unsupported("Playing sounds")

    fun vibrate(durationMs: Long): Unit = throw unsupported("Vibration")

    /** Sets a volume, 0–100 % of its range. */
    fun setVolume(stream: VolumeStream, percent: Int): Unit = throw unsupported("Volume")

    /** Turns the flashlight on or off (null = the other way round); returns whether it is on now. */
    fun setFlashlight(on: Boolean?): Boolean = throw unsupported("The flashlight")

    /** Keeps the screen on (or lets it turn off again). */
    fun keepScreenOn(on: Boolean): Unit = throw unsupported("Keeping the screen on")

    /** Whether "Modify system settings" is allowed (needed by [setScreenSetting]). */
    fun canModifySettings(): Boolean = false

    fun setScreenSetting(setting: ScreenSetting, value: Double): Unit = throw unsupported("Screen settings")

    /** Opens the system print screen for text/HTML or a PDF file. */
    fun print(jobName: String, html: String?, pdfPath: String?): Unit = throw unsupported("Printing")

    // Scripting group.

    /**
     * Runs [command] in the phone's shell, in [folder] (the app's own folder when null). Fails with
     * ScriptTimeoutError after [timeoutMs], ends at once when [cancellation] fires, and throws CommandError when
     * the shell can't start it. A non-zero exit code is a normal result.
     */
    fun runCommand(command: String, folder: String?, timeoutMs: Long?, cancellation: RunCancellation?): CommandResult = throw unsupported("The shell")

    // File, Folder and Compression groups. The work itself is plain file access in the actions; the phone only says
    // where things are and what KaivoFlow may touch.

    /** KaivoFlow's own folder (no permission needed); relative paths start here. */
    fun appFolder(): String = throw unsupported("Files")

    /** Where a phone folder is. */
    fun phoneFolder(folder: PhoneFolder): String = throw unsupported("Phone folders")

    /** False for a path outside KaivoFlow's own folders while All files access isn't allowed. */
    fun canUseFile(path: String): Boolean = true

    /** Tells the phone a file was added, changed or removed, so the gallery and file apps show it. */
    fun fileChanged(path: String): Unit = Unit

    // UI automation group: other apps' screens, through KaivoFlow's accessibility service.

    /** Whether KaivoFlow's accessibility service is switched on (needed to read and use other apps' screens). */
    fun screenAccessOn(): Boolean = false

    /** A fresh snapshot of what's on screen now. Throws ScreenAccessError when the service is off. */
    fun screen(): com.kaivoflow.core.rpa.ui.UiScreen = throw unsupported("Reading the screen")

    /** Asks the element with [handle] (from the last [screen]) to do [action]; false when it refused. */
    fun act(handle: Int, action: UiAction, text: String? = null): Boolean = throw unsupported("Using the screen")

    /** Touches the screen like a finger: taps, long presses, double taps and swipes. */
    fun gesture(gesture: Gesture): Boolean = throw unsupported("Touch gestures")

    /** Presses one of the phone's own buttons (Back, Recents, notifications, lock…). */
    fun phoneButton(button: PhoneButton): Boolean = throw unsupported("Phone buttons")

    /** Saves a picture of the screen (or the part in [area]) as a PNG at [path]. */
    fun screenshot(path: String, area: com.kaivoflow.core.rpa.ui.Bounds?): Unit = throw unsupported("Screenshots")

    /** What's on screen now, as grey pixels (for finding images). */
    fun screenPicture(): com.kaivoflow.core.rpa.ui.Picture = throw unsupported("Screenshots")

    // Touch and keyboard group.

    /** The screen's size in pixels (width, height). */
    fun screenSize(): Pair<Int, Int> = throw unsupported("The screen size")

    /** Two fingers pinching at (x, y): their distance goes from [fromSpan] to [toSpan] pixels (bigger = zoom in). */
    fun pinch(x: Int, y: Int, fromSpan: Int, toSpan: Int, durationMs: Long): Boolean = throw unsupported("Pinch gestures")

    /** Types into the field that has the cursor (adds at the end, or replaces its text). False when no field has it. */
    fun typeText(text: String, replace: Boolean): Boolean = throw unsupported("Typing")

    /** Presses a key in the field that has the cursor. False when no field has it or the key isn't possible. */
    fun pressKey(key: KeyAction): Boolean = throw unsupported("Keys")

    /** Blocks (or unblocks) the person's touches while the flow works; always unblocked when a run ends. */
    fun blockTouches(on: Boolean): Unit = throw unsupported("Blocking touches")

    /** Waits for a volume button press; "Up", "Down", or null after [timeoutMs] (null = no limit) or a Stop. */
    fun waitVolumeKey(timeoutMs: Long?, cancellation: RunCancellation?): String? = throw unsupported("Volume buttons")

    // Triggers group.

    /** Whether KaivoFlow may read notifications (Notification access). */
    fun notificationAccessOn(): Boolean = false

    /** Notifications that arrived at or after [sinceWallMs] (wall-clock milliseconds), oldest first. */
    fun notificationsSince(sinceWallMs: Long): List<com.kaivoflow.core.rpa.trigger.TriggerEvent.Notification> = throw unsupported("Reading notifications")

    /** KaivoFlow's built-in browser, for Browser automation (null where there is none). */
    val browser: com.kaivoflow.core.rpa.web.BrowserPort? get() = null

    /** A saved image file as grey pixels. */
    fun loadPicture(path: String): com.kaivoflow.core.rpa.ui.Picture = throw unsupported("Reading images")
}

/** Keys Press key can press in the field that has the cursor. */
enum class KeyAction(val label: String) {
    Enter("Enter (send / search / next line)"), Backspace("Backspace (delete one letter)"), Clear("Clear the field"),
    SelectAll("Select all"), Copy("Copy"), Cut("Cut"), Paste("Paste"),
}

/** What an element on screen can be asked to do. */
enum class UiAction { Click, LongClick, Focus, SetText, ScrollForward, ScrollBackward, Expand, Collapse, Select }

/** A touch on the screen. Points are in screen pixels; a swipe goes from (x, y) to (toX, toY). */
data class Gesture(val kind: Kind, val x: Int, val y: Int, val toX: Int = x, val toY: Int = y, val durationMs: Long = 0) {
    enum class Kind { Tap, LongPress, DoubleTap, Swipe }
}

/** The phone's own buttons and shortcuts. */
enum class PhoneButton(val label: String) {
    Back("Back"), Home("Home"), Recents("Recent apps"), Notifications("Open notifications"), QuickSettings("Open quick settings"),
    PowerMenu("Power menu"), LockScreen("Lock the screen"), Screenshot("Take a screenshot (like the buttons)"), SplitScreen("Split screen"),
}

/** Folders every phone has, for "Get phone folder". */
enum class PhoneFolder(val label: String) {
    Download("Download"), Documents("Documents"), Pictures("Pictures"), Camera("Camera photos (DCIM)"), Screenshots("Screenshots"),
    Movies("Movies"), Music("Music"), PhoneStorage("Phone storage (top folder)"), AppFolder("KaivoFlow's own folder"), Temporary("KaivoFlow's temporary folder"),
}

/** What a shell command printed, and how it ended (0 = success). */
data class CommandResult(val output: String, val errorOutput: String, val exitCode: Int)

/** Built-in sounds Play sound offers (or a file / web address). */
enum class PhoneSound { Notification, Ringtone, Alarm, File }

enum class VolumeStream { Media, Ring, Notification, Alarm }

/** Screen settings Set screen setting can change. */
enum class ScreenSetting { Brightness, AutoRotate, Timeout }

private fun unsupported(what: String) = RpaError("DeviceFeatureError", "$what isn't available on this phone.")

/** An app the phone can open. */
data class AppInfo(val packageName: String, val label: String)

/** A ping's answer: whether the host replied, and how long it took. */
data class PingReply(val reachable: Boolean, val roundTripMs: Long)

/** Where a saved value lives: only for one flow, or shared by every flow. */
enum class SavedScope { Flow, All }

/** Values that stay on the phone between runs (the System group's Save value / Get saved value). */
interface SavedValueStore {
    fun get(scope: SavedScope, flowId: String, name: String): RpaValue?
    fun set(scope: SavedScope, flowId: String, name: String, value: RpaValue)
    /** False when there was nothing to delete. */
    fun delete(scope: SavedScope, flowId: String, name: String): Boolean
    fun names(scope: SavedScope, flowId: String): List<String>
}

/** A [SavedValueStore] kept in memory (tests, and the playground). */
class MemorySavedValues : SavedValueStore {
    private val values = LinkedHashMap<String, RpaValue>()
    private fun key(scope: SavedScope, flowId: String, name: String) = if (scope == SavedScope.Flow) "flow:$flowId:$name" else "all:$name"
    override fun get(scope: SavedScope, flowId: String, name: String) = values[key(scope, flowId, name)]
    override fun set(scope: SavedScope, flowId: String, name: String, value: RpaValue) { values[key(scope, flowId, name)] = value }
    override fun delete(scope: SavedScope, flowId: String, name: String) = values.remove(key(scope, flowId, name)) != null
    override fun names(scope: SavedScope, flowId: String): List<String> {
        val prefix = if (scope == SavedScope.Flow) "flow:$flowId:" else "all:"
        return values.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
    }
}

/**
 * Thrown by an action that has to wait for something on the phone (an app to open or close). The run keeps the
 * step and asks the caller to call again after [afterMs]; [ActionContext.pollUntil] raises it.
 */
class PollAgain(val afterMs: Long) : RuntimeException("waiting")
