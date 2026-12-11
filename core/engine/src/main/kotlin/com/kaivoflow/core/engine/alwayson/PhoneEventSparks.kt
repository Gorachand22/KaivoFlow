package com.kaivoflow.core.engine.alwayson

import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.StepNode
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Phone-event Sparks in the MacroDroid style: charger, screen, calls, airplane mode, apps installed or opened, ringer, Do Not
 * Disturb, dark mode, network, shake and NFC. Each one is pure data here (its Step spec, how an event is matched against the
 * Spark's settings, and a sample event for tests); the Android Engine only turns platform events into these payloads.
 * Matching is fail-closed: an event missing a field the Spark filters on never starts a Flow.
 */
object PhoneEventSparks {
    class Def(
        val spec: NodeSpec,
        /** Permission the person must grant, shown by the permission centre and publish checks. */
        val permission: String? = null,
        val match: (StepNode, Map<String, Any?>) -> Boolean,
        val sample: (StepNode, Long) -> Map<String, Any?>,
    ) {
        val id: String get() = spec.id
    }

    const val POWER = "spark.power"
    const val SCREEN = "spark.screen"
    const val CALL = "spark.call"
    const val AIRPLANE = "spark.airplane"
    const val APP_INSTALL = "spark.app_install"
    const val RINGER = "spark.ringer_changed"
    const val DND = "spark.dnd_changed"
    const val DARK_MODE = "spark.dark_mode"
    const val NETWORK = "spark.network"
    const val SHAKE = "spark.shake"
    const val APP_LAUNCH = "spark.app_launch"
    const val NFC = "spark.nfc"

    private fun options(vararg pairs: Pair<String, String>) = pairs.map { ParamOption(it.first, it.second) }.toImmutableList()

    private fun eventParam(default: String, vararg pairs: Pair<String, String>) =
        ParamSpec("event", "When", ParamType.Select, default = default, options = options(*pairs))

    private fun spec(id: String, title: String, subtitle: String, icon: String, keywords: List<String>, vararg params: ParamSpec, permission: String? = null) =
        NodeSpec(
            id = id,
            title = title,
            category = StepCategory.Trigger,
            subtitle = subtitle,
            iconKey = icon,
            kind = NodeKind.Trigger,
            canStartFlow = true,
            requiresSensitivePermission = permission,
            params = persistentListOf(*params),
            keywords = keywords.toImmutableList(),
        )

    /** The wanted event ("any" accepts every event) against the payload's event. */
    private fun eventOk(step: StepNode, payload: Map<String, Any?>, default: String): Boolean {
        val event = payload["event"] as? String ?: return false
        val wanted = step.paramString("event", default).ifBlank { default }
        return wanted == "any" || wanted == event
    }

    private fun contains(value: Any?, filter: String): Boolean {
        if (filter.isBlank()) return true
        return (value as? String)?.contains(filter.trim(), ignoreCase = true) == true
    }

    private fun anyOf(value: Any?, csv: String): Boolean {
        val wanted = csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return true
        val v = value as? String ?: return false
        return wanted.any { it.equals(v, ignoreCase = true) }
    }

    val all: List<Def> = listOf(
        Def(
            spec(
                POWER, "Charger", "Starts when the charger is plugged in or removed", "battery",
                listOf("charger", "charging", "power connected", "power disconnected", "plugged in", "usb power"),
                eventParam("connected", "connected" to "Charger plugged in", "disconnected" to "Charger removed", "any" to "Either"),
            ),
            match = { s, p -> eventOk(s, p, "connected") },
            sample = { _, now -> mapOf("event" to "connected", "level" to 64, "timestamp" to now) },
        ),
        Def(
            spec(
                SCREEN, "Screen on, off or unlocked", "Starts when the screen turns on, off, or the phone is unlocked", "phone",
                listOf("screen on", "screen off", "unlock", "display", "wake"),
                eventParam("unlocked", "on" to "Screen turned on", "off" to "Screen turned off", "unlocked" to "Phone unlocked", "any" to "Any of these"),
            ),
            match = { s, p -> eventOk(s, p, "unlocked") },
            sample = { _, now -> mapOf("event" to "unlocked", "timestamp" to now) },
        ),
        Def(
            spec(
                CALL, "Phone call", "Starts on an incoming, answered, ended, missed or outgoing call", "call",
                listOf("call", "incoming call", "missed call", "ringing", "phone", "caller"),
                eventParam(
                    "incoming", "incoming" to "Incoming call ringing", "answered" to "Call answered", "ended" to "Call ended",
                    "missed" to "Missed call", "outgoing" to "Outgoing call started", "any" to "Any call event",
                ),
                ParamSpec("numberContains", "Number contains", ParamType.Text, hint = "Optional, e.g. +9198. Needs call log access to see numbers."),
                permission = "android.permission.READ_PHONE_STATE",
            ),
            permission = "android.permission.READ_PHONE_STATE",
            match = { s, p -> eventOk(s, p, "incoming") && contains(p["number"], s.paramString("numberContains")) },
            sample = { _, now -> mapOf("event" to "incoming", "number" to "+919876543210", "timestamp" to now) },
        ),
        Def(
            spec(
                AIRPLANE, "Airplane mode", "Starts when airplane mode is turned on or off", "flight",
                listOf("airplane", "flight mode", "aeroplane"),
                eventParam("on", "on" to "Turned on", "off" to "Turned off", "any" to "Either"),
            ),
            match = { s, p -> eventOk(s, p, "on") },
            sample = { _, now -> mapOf("event" to "on", "enabled" to true, "timestamp" to now) },
        ),
        Def(
            spec(
                APP_INSTALL, "App installed or removed", "Starts when an app is installed, updated or removed", "download",
                listOf("app installed", "uninstalled", "app removed", "app updated", "package"),
                eventParam("installed", "installed" to "Installed", "updated" to "Updated", "removed" to "Removed", "any" to "Any"),
                ParamSpec("packageContains", "App package contains", ParamType.Text, hint = "Optional, e.g. com.whatsapp"),
            ),
            match = { s, p -> eventOk(s, p, "installed") && p["packageName"] is String && contains(p["packageName"], s.paramString("packageContains")) },
            sample = { _, now -> mapOf("event" to "installed", "packageName" to "com.example.app", "timestamp" to now) },
        ),
        Def(
            spec(
                RINGER, "Ringer mode changed", "Starts when the phone switches to ring, vibrate or silent", "ringer",
                listOf("ringer", "silent", "vibrate", "sound mode", "mute"),
                ParamSpec("mode", "Changes to", ParamType.Select, default = "any", options = options("normal" to "Ring", "vibrate" to "Vibrate", "silent" to "Silent", "any" to "Any mode")),
            ),
            match = { s, p ->
                val mode = p["mode"] as? String
                val wanted = s.paramString("mode", "any").ifBlank { "any" }
                mode != null && (wanted == "any" || wanted == mode)
            },
            sample = { _, now -> mapOf("mode" to "silent", "timestamp" to now) },
        ),
        Def(
            spec(
                DND, "Do Not Disturb changed", "Starts when Do Not Disturb turns on or off", "ringer",
                listOf("do not disturb", "dnd", "focus", "quiet hours"),
                eventParam("on", "on" to "Turned on", "off" to "Turned off", "any" to "Either"),
            ),
            match = { s, p -> eventOk(s, p, "on") },
            sample = { _, now -> mapOf("event" to "on", "filter" to "priority", "timestamp" to now) },
        ),
        Def(
            spec(
                DARK_MODE, "Dark mode changed", "Starts when the phone switches between dark and light theme", "visibility",
                listOf("dark mode", "night mode", "theme", "light mode"),
                eventParam("on", "on" to "Dark mode on", "off" to "Dark mode off", "any" to "Either"),
            ),
            match = { s, p -> eventOk(s, p, "on") },
            sample = { _, now -> mapOf("event" to "on", "timestamp" to now) },
        ),
        Def(
            spec(
                NETWORK, "Internet connection", "Starts when the phone goes online or offline, or switches network", "wifi",
                listOf("internet", "online", "offline", "mobile data", "network", "connectivity"),
                eventParam("online", "online" to "Goes online", "offline" to "Goes offline", "any" to "Either"),
                ParamSpec("type", "Network", ParamType.Select, default = "any", options = options("any" to "Any network", "wifi" to "Wi-Fi", "mobile" to "Mobile data")),
            ),
            match = { s, p ->
                val wantedType = s.paramString("type", "any").ifBlank { "any" }
                eventOk(s, p, "online") && (wantedType == "any" || p["event"] == "offline" || wantedType == p["type"])
            },
            sample = { _, now -> mapOf("event" to "online", "type" to "wifi", "metered" to false, "timestamp" to now) },
        ),
        Def(
            spec(
                SHAKE, "Shake the phone", "Starts when you shake the phone", "vibration",
                listOf("shake", "gesture", "motion", "accelerometer"),
                ParamSpec("sensitivity", "Sensitivity", ParamType.Select, default = "medium", options = options("low" to "Strong shake", "medium" to "Normal", "high" to "Light shake")),
            ),
            match = { s, p ->
                val force = (p["force"] as? Number)?.toDouble() ?: return@Def false
                val need = when (s.paramString("sensitivity", "medium")) { "low" -> 3.2; "high" -> 1.8; else -> 2.5 }
                force >= need
            },
            sample = { _, now -> mapOf("force" to 3.0, "timestamp" to now) },
        ),
        Def(
            spec(
                APP_LAUNCH, "App opened or closed", "Starts when a chosen app comes to the screen or leaves it", "apps",
                listOf("app opened", "app launched", "app closed", "foreground app", "open app"),
                eventParam("opened", "opened" to "App opened", "closed" to "App closed", "any" to "Either"),
                ParamSpec("packageNames", "Apps (package names)", ParamType.Text, required = true, hint = "e.g. com.whatsapp, com.instagram.android"),
                permission = "android.permission.PACKAGE_USAGE_STATS",
            ),
            permission = "android.permission.PACKAGE_USAGE_STATS",
            match = { s, p -> eventOk(s, p, "opened") && p["packageName"] is String && anyOf(p["packageName"], s.paramString("packageNames")) },
            sample = { _, now -> mapOf("event" to "opened", "packageName" to "com.whatsapp", "timestamp" to now) },
        ),
        Def(
            spec(
                NFC, "NFC tag scanned", "Starts when you tap the phone on an NFC tag", "nfc",
                listOf("nfc", "tag", "sticker", "tap", "rfid"),
                ParamSpec("tagIdContains", "Tag id contains", ParamType.Text, hint = "Optional: only this tag. Scan once and copy its id from the run."),
            ),
            match = { s, p -> p["tagId"] is String && contains(p["tagId"], s.paramString("tagIdContains")) },
            sample = { _, now -> mapOf("tagId" to "04A2B3C4D5E6F7", "techs" to listOf("NfcA", "Ndef"), "text" to "kitchen", "timestamp" to now) },
        ),
    )

    private val byId = all.associateBy { it.id }

    fun def(type: String): Def? = byId[type]

    fun isPhoneEvent(type: String): Boolean = type in byId

    fun matches(step: StepNode, kind: String, payload: Map<String, Any?>): Boolean =
        !step.disabled && step.type == kind && (byId[kind]?.match?.invoke(step, payload) ?: false)
}
