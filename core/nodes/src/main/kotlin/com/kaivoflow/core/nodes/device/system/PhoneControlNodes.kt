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
 * Phone controls that need no special access: device info, alarms and timers, the dialer, media keys, the ringer and an
 * email draft. Each Step merges what it did into every incoming item (or emits one item when nothing came in), so the next
 * Step can read the result.
 */

private fun StepContext.emit(fields: Map<String, Any?>): StepResult =
    output(input.map { FlowData(it.json + fields) }.ifEmpty { listOf(FlowData(fields)) })

/** Reads the phone: model, Android version, storage, memory, screen and uptime. Read-only. */
class DeviceInfoNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.info",
        title = "Device info",
        category = StepCategory.Device,
        subtitle = "Model, Android version, storage, memory and screen state",
        iconKey = "phone",
        params = persistentListOf(
            ParamSpec("outputField", "Save as", ParamType.Text, default = "device", hint = "The field the details go into"),
        ),
        keywords = persistentListOf("device", "phone info", "storage", "memory", "ram", "android version", "model", "screen on", "uptime"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val field = Values.asString(ctx.params()["outputField"], "device").ifBlank { "device" }
        return ctx.emit(mapOf(field to gateway.getDeviceInfo()))
    }
}

/** Sets an alarm or starts a countdown timer in the phone's clock app. */
class AlarmNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.alarm",
        title = "Alarm or timer",
        category = StepCategory.Device,
        subtitle = "Set an alarm or start a timer in the Clock app",
        iconKey = "alarm",
        params = persistentListOf(
            ParamSpec("mode", "What", ParamType.Select, default = "alarm", options = selectOptions("alarm" to "Set an alarm", "timer" to "Start a timer")),
            ParamSpec("time", "Alarm time", ParamType.Text, default = "07:00", hint = "24-hour time, e.g. 06:30", showWhen = mapOf("mode" to listOf("alarm"))),
            ParamSpec("minutes", "Timer length (minutes)", ParamType.Number, default = 5, showWhen = mapOf("mode" to listOf("timer"))),
            ParamSpec("label", "Label", ParamType.Text, default = "", hint = "Shown when it rings"),
        ),
        keywords = persistentListOf("alarm", "timer", "clock", "wake up", "countdown", "reminder"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val label = Values.asString(p["label"], "")
        return when (Values.asString(p["mode"], "alarm")) {
            "timer" -> {
                val minutes = (Values.asDouble(p["minutes"]) ?: 5.0)
                if (minutes <= 0 || minutes > 24 * 60) throw StepExecutionException(ctx.step.id, ctx.step.name, "the timer must be between 1 minute and 24 hours")
                val seconds = (minutes * 60).toInt()
                if (!gateway.startTimer(seconds, label)) throw StepExecutionException(ctx.step.id, ctx.step.name, "no clock app could start the timer")
                ctx.emit(mapOf("timer" to mapOf("seconds" to seconds, "label" to label)))
            }
            else -> {
                val (h, m) = parseTime(Values.asString(p["time"], "07:00"))
                    ?: throw StepExecutionException(ctx.step.id, ctx.step.name, "the alarm time must look like 07:30")
                if (!gateway.setAlarm(h, m, label)) throw StepExecutionException(ctx.step.id, ctx.step.name, "no clock app could set the alarm")
                ctx.emit(mapOf("alarm" to mapOf("hour" to h, "minute" to m, "label" to label)))
            }
        }
    }

    companion object {
        /** "7:05", "07:05" and "19.05" read the same; anything else is refused. */
        fun parseTime(text: String): Pair<Int, Int>? {
            val m = Regex("^\\s*(\\d{1,2})[:.](\\d{2})\\s*$").find(text) ?: return null
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            return if (h in 0..23 && min in 0..59) h to min else null
        }
    }
}

/** Opens the dialer with a number filled in; the person presses call (nothing is dialled on its own). */
class DialNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.dial",
        title = "Call a number",
        category = StepCategory.Device,
        subtitle = "Open the dialer with a number ready to call",
        iconKey = "call",
        params = persistentListOf(
            ParamSpec("number", "Phone number", ParamType.Text, required = true, hint = "e.g. +91 98765 43210 or {{ \$json.phone }}"),
        ),
        keywords = persistentListOf("call", "dial", "phone", "dialer", "ring"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val number = Values.asString(ctx.params()["number"], "").filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (number.length < 3) throw StepExecutionException(ctx.step.id, ctx.step.name, "the phone number is empty or invalid")
        if (!gateway.dial(number)) throw StepExecutionException(ctx.step.id, ctx.step.name, "no dialer app is available")
        return ctx.emit(mapOf("dialed" to number))
    }
}

/** Play, pause, skip: the same keys a headset button sends to whatever is playing. */
class MediaControlNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.media",
        title = "Media control",
        category = StepCategory.Device,
        subtitle = "Play, pause or skip whatever is playing",
        iconKey = "music",
        params = persistentListOf(
            ParamSpec(
                "action", "Action", ParamType.Select, default = "play_pause",
                options = selectOptions("play_pause" to "Play / pause", "play" to "Play", "pause" to "Pause", "next" to "Next track", "previous" to "Previous track", "stop" to "Stop"),
            ),
        ),
        keywords = persistentListOf("music", "media", "play", "pause", "next", "song", "spotify", "youtube music"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val action = Values.asString(ctx.params()["action"], "play_pause")
        if (!gateway.mediaKey(action)) throw StepExecutionException(ctx.step.id, ctx.step.name, "the media key could not be sent")
        return ctx.emit(mapOf("media" to action))
    }
}

/** Ring, vibrate or silent. Silent needs Do Not Disturb access, which the person grants once in Android settings. */
class RingerModeNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.ringer",
        title = "Ringer mode",
        category = StepCategory.Device,
        subtitle = "Switch the phone to ring, vibrate or silent",
        iconKey = "ringer",
        params = persistentListOf(
            ParamSpec("mode", "Mode", ParamType.Select, default = "vibrate", options = selectOptions("normal" to "Ring", "vibrate" to "Vibrate", "silent" to "Silent")),
        ),
        keywords = persistentListOf("silent", "vibrate", "ringer", "mute", "meeting mode", "sound profile"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val mode = Values.asString(ctx.params()["mode"], "vibrate")
        gateway.setRingerMode(mode)?.let { throw StepExecutionException(ctx.step.id, ctx.step.name, it) }
        return ctx.emit(mapOf("ringer" to mode))
    }
}

/** Opens an email draft in the person's mail app; they review and send it. */
class EmailDraftNode(private val gateway: DeviceGateway) : StepExecutor {
    override val spec = NodeSpec(
        id = "device.email",
        title = "Email draft",
        category = StepCategory.Device,
        subtitle = "Open a ready-to-send email in your mail app",
        iconKey = "mail",
        params = persistentListOf(
            ParamSpec("to", "To", ParamType.Text, required = true, hint = "Comma separated addresses"),
            ParamSpec("subject", "Subject", ParamType.Text, default = ""),
            ParamSpec("body", "Message", ParamType.Text, default = ""),
        ),
        keywords = persistentListOf("email", "mail", "gmail", "compose", "draft", "send email"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val to = Values.asString(p["to"], "").split(',', ';').map { it.trim() }.filter { it.contains('@') }
        if (to.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "add at least one email address")
        val subject = Values.asString(p["subject"], "")
        if (!gateway.composeEmail(to, subject, Values.asString(p["body"], ""))) {
            throw StepExecutionException(ctx.step.id, ctx.step.name, "no mail app is available")
        }
        return ctx.emit(mapOf("email" to mapOf("to" to to, "subject" to subject)))
    }
}
