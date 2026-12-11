package com.kaivoflow.core.nodes.device.system

import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.nodes.DeviceGateway
import com.kaivoflow.core.nodes.selectOptions
import kotlinx.collections.immutable.persistentListOf

/*
 * MacroDroid-style phone settings and readings: Do Not Disturb, display, settings pages, sounds, sensors, screen time,
 * installed apps and wallpaper. Each merges its result into every incoming item, or emits one item when nothing came in.
 */

private fun StepContext.emitAll(fields: Map<String, Any?>): StepResult =
    output(input.map { FlowData(it.json + fields) }.ifEmpty { listOf(FlowData(fields)) })

private fun StepContext.fail(message: String): Nothing = throw StepExecutionException(step.id, step.name, message)

/** Turn Do Not Disturb on (priority, alarms only, total silence) or off. Needs DND access, granted once in settings. */
class DndNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.dnd",
        title = "Do Not Disturb",
        category = StepCategory.Device,
        subtitle = "Turn Do Not Disturb on or off",
        iconKey = "dnd",
        params = persistentListOf(
            ParamSpec("mode", "Mode", ParamType.Select, default = "priority",
                options = selectOptions("off" to "Off", "priority" to "Priority only", "alarms" to "Alarms only", "silence" to "Total silence")),
        ),
        keywords = persistentListOf("do not disturb", "dnd", "focus", "quiet", "silence", "meeting"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val mode = Values.asString(ctx.params()["mode"], "priority")
        gateway.setDnd(mode)?.let { ctx.fail(it) }
        return ctx.emitAll(mapOf("dnd" to mode))
    }
}

/** Brightness, screen timeout and auto-rotate. Needs "Modify system settings", granted once. */
class DisplayNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.display",
        title = "Display settings",
        category = StepCategory.Device,
        subtitle = "Set brightness, screen timeout or auto-rotate",
        iconKey = "brightness",
        params = persistentListOf(
            ParamSpec("setting", "Change", ParamType.Select, default = "brightness",
                options = selectOptions("brightness" to "Brightness", "auto_brightness" to "Auto brightness", "timeout" to "Screen timeout", "rotate" to "Auto-rotate")),
            ParamSpec("brightness", "Brightness (%)", ParamType.Number, default = 50, showWhen = mapOf("setting" to listOf("brightness"))),
            ParamSpec("timeoutSeconds", "Turn off after (seconds)", ParamType.Number, default = 60, showWhen = mapOf("setting" to listOf("timeout"))),
            ParamSpec("enabled", "On", ParamType.Boolean, default = true, showWhen = mapOf("setting" to listOf("auto_brightness", "rotate"))),
        ),
        keywords = persistentListOf("brightness", "screen timeout", "auto rotate", "rotation", "display", "screen"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val setting = Values.asString(p["setting"], "brightness")
        val value = when (setting) {
            "brightness" -> (Values.asDouble(p["brightness"]) ?: 50.0).toInt().coerceIn(0, 100)
            "timeout" -> (Values.asDouble(p["timeoutSeconds"]) ?: 60.0).toInt().coerceIn(10, 30 * 60)
            else -> if (Values.asBoolean(p["enabled"] ?: true)) 1 else 0
        }
        gateway.setDisplay(setting, value)?.let { ctx.fail(it) }
        return ctx.emitAll(mapOf("display" to mapOf("setting" to setting, "value" to value)))
    }
}

/** Opens a system settings page: the safe way to toggle what Android no longer lets apps switch (Wi-Fi, Bluetooth, data). */
class SettingsPageNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.settings",
        title = "Open a settings page",
        category = StepCategory.Device,
        subtitle = "Open Wi-Fi, Bluetooth, mobile data or another settings page",
        iconKey = "settingsPage",
        params = persistentListOf(
            ParamSpec(
                "page", "Page", ParamType.Select, default = "wifi",
                options = selectOptions(
                    "wifi" to "Wi-Fi", "bluetooth" to "Bluetooth", "data" to "Mobile data", "internet" to "Internet panel", "location" to "Location",
                    "nfc" to "NFC", "battery_saver" to "Battery saver", "display" to "Display", "sound" to "Sound", "dnd" to "Do Not Disturb",
                    "airplane" to "Airplane mode", "hotspot" to "Hotspot", "app" to "This app's settings",
                ),
            ),
        ),
        keywords = persistentListOf("settings", "wifi", "bluetooth", "mobile data", "hotspot", "location", "open settings", "toggle"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val page = Values.asString(ctx.params()["page"], "wifi")
        if (!gateway.openSettings(page)) ctx.fail("this phone has no \"$page\" settings page")
        return ctx.emitAll(mapOf("opened" to page))
    }
}

/** Plays the phone's notification, alarm or ringtone sound for a few seconds. */
class PlaySoundNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.sound",
        title = "Play a sound",
        category = StepCategory.Device,
        subtitle = "Play the notification, alarm or ringtone sound",
        iconKey = "sound",
        params = persistentListOf(
            ParamSpec("sound", "Sound", ParamType.Select, default = "notification",
                options = selectOptions("notification" to "Notification", "alarm" to "Alarm", "ringtone" to "Ringtone")),
            ParamSpec("seconds", "For (seconds)", ParamType.Number, default = 5),
        ),
        keywords = persistentListOf("sound", "beep", "ring", "alarm sound", "play", "alert sound", "find my phone"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val sound = Values.asString(p["sound"], "notification")
        val seconds = (Values.asDouble(p["seconds"]) ?: 5.0).toInt().coerceIn(1, 60)
        if (!gateway.playSound(sound, seconds)) ctx.fail("the sound could not be played")
        return ctx.emitAll(mapOf("played" to sound))
    }
}

/** One reading from a phone sensor: light, proximity, pressure, temperature, humidity or the step counter. */
class SensorReadNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.sensor",
        title = "Read a sensor",
        category = StepCategory.Device,
        subtitle = "Light, proximity, pressure, temperature, humidity or steps",
        iconKey = "sensor",
        params = persistentListOf(
            ParamSpec("sensor", "Sensor", ParamType.Select, default = "light",
                options = selectOptions("light" to "Light (lux)", "proximity" to "Proximity (cm)", "pressure" to "Air pressure (hPa)",
                    "temperature" to "Room temperature (°C)", "humidity" to "Humidity (%)", "steps" to "Steps since reboot")),
            ParamSpec("outputField", "Save as", ParamType.Text, default = "sensor"),
        ),
        keywords = persistentListOf("sensor", "light", "lux", "proximity", "pressure", "barometer", "temperature", "humidity", "steps", "pedometer"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val reading = gateway.readSensor(Values.asString(p["sensor"], "light"))
        (reading["error"] as? String)?.let { ctx.fail(it) }
        return ctx.emitAll(mapOf(Values.asString(p["outputField"], "sensor").ifBlank { "sensor" } to reading))
    }
}

/** Screen time per app from Android's usage stats. Needs usage access, granted once. */
class AppUsageNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.app_usage",
        title = "Screen time",
        category = StepCategory.Device,
        subtitle = "How long each app was used today or this week",
        iconKey = "apps",
        params = persistentListOf(
            ParamSpec("period", "Period", ParamType.Select, default = "today", options = selectOptions("today" to "Today", "week" to "Last 7 days")),
            ParamSpec("top", "How many apps", ParamType.Number, default = 10),
        ),
        keywords = persistentListOf("screen time", "app usage", "digital wellbeing", "usage stats", "time spent"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val days = if (Values.asString(p["period"], "today") == "week") 7 else 1
        val usage = gateway.appUsage(days, (Values.asDouble(p["top"]) ?: 10.0).toInt().coerceIn(1, 100))
        (usage["error"] as? String)?.let { ctx.fail(it) }
        return ctx.emitAll(mapOf("usage" to usage))
    }
}

/** The apps with a launcher icon: name and package, for menus or to pick an app to open. */
class InstalledAppsNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.apps",
        title = "Installed apps",
        category = StepCategory.Device,
        subtitle = "List the apps on this phone (name and package)",
        iconKey = "apps",
        params = persistentListOf(
            ParamSpec("nameContains", "Name contains", ParamType.Text, hint = "Optional filter"),
            ParamSpec("asItems", "One item per app", ParamType.Boolean, default = true),
        ),
        keywords = persistentListOf("apps", "installed apps", "package name", "app list"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val filter = Values.asString(p["nameContains"]).trim()
        val apps = gateway.installedApps().filter { filter.isEmpty() || Values.asString(it["name"]).contains(filter, ignoreCase = true) }
        return if (Values.asBoolean(p["asItems"] ?: true)) ctx.output(apps.map { FlowData(it) })
        else ctx.emitAll(mapOf("apps" to apps))
    }
}

/** Sets the wallpaper from an image file saved by KaivoFlow (File Step) or from a web address. */
class WallpaperNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.wallpaper",
        title = "Set wallpaper",
        category = StepCategory.Device,
        subtitle = "Change the home or lock screen wallpaper",
        iconKey = "wallpaper",
        params = persistentListOf(
            ParamSpec("source", "Image", ParamType.Text, required = true, hint = "A KaivoFlow file name (from the File Step) or an https:// image link"),
            ParamSpec("target", "Screen", ParamType.Select, default = "both", options = selectOptions("home" to "Home screen", "lock" to "Lock screen", "both" to "Both")),
        ),
        keywords = persistentListOf("wallpaper", "background", "lock screen", "home screen", "theme"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val source = Values.asString(p["source"]).trim()
        if (source.isEmpty()) ctx.fail("choose an image")
        if (source.startsWith("http://")) ctx.fail("use an https:// link")
        val target = Values.asString(p["target"], "both")
        gateway.setWallpaper(source, target)?.let { ctx.fail(it) }
        return ctx.emitAll(mapOf("wallpaper" to mapOf("source" to source, "target" to target)))
    }
}
