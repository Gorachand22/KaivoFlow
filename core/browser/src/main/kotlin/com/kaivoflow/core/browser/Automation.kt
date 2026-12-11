package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

// region Site scripts

/**
 * A site script: JavaScript kept outside the app's code, so it can be fixed the day a website changes its layout.
 * It runs on pages whose address matches. Scripts written for Chrome extensions (content scripts using
 * `chrome.runtime` / `chrome.storage`) run unchanged through the browser's compatibility layer.
 */
@Serializable
data class SiteScript(
    val id: String,
    val name: String,
    val matches: List<String>,
    val excludes: List<String> = emptyList(),
    /** File names inside the script's folder, injected in order. */
    val js: List<String> = listOf("script.js"),
    val css: List<String> = emptyList(),
    val enabled: Boolean = true,
    val version: String = "1.0",
    val description: String = "",
    val author: String = "",
    /** Where it came from: "file", "zip", "url:<address>", "pack:<name>", "new". */
    val source: String = "new",
    /** Folder under Download/KaivoFlow its downloads go to. */
    val downloadFolder: String = "",
    val installedAt: Long = 0,
    val updatedAt: Long = 0,
    /** Group shown in the menu (for example the extension it came from). */
    val pack: String = "",
    /** Folder holding its files; scripts from one extension share one. Empty = its own id. */
    val folder: String = "",
) {
    val dir: String get() = folder.ifBlank { id }

    fun appliesTo(url: String): Boolean =
        enabled && matches.any { UrlPattern.matches(it, url) } && excludes.none { UrlPattern.matches(it, url) }
}

/** One content-script entry of a Chrome extension manifest. */
data class ExtensionEntry(val matches: List<String>, val excludes: List<String>, val js: List<String>, val css: List<String>)

/** What the browser needs from a Chrome extension's manifest.json to run its content scripts. */
data class ExtensionInfo(val name: String, val version: String, val description: String, val author: String, val entries: List<ExtensionEntry>)

object ExtensionManifest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): ExtensionInfo? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        fun str(k: String) = root[k]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
        fun list(o: JsonObject, k: String) = (o[k] as? JsonArray)?.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
        val entries = (root["content_scripts"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val js = list(o, "js")
            if (js.isEmpty()) return@mapNotNull null
            ExtensionEntry(list(o, "matches"), list(o, "exclude_matches"), js, list(o, "css"))
        }.orEmpty()
        if (entries.isEmpty()) return null
        val name = str("name").takeUnless { it.startsWith("__MSG_") } ?: "Extension"
        return ExtensionInfo(name, str("version").ifBlank { "1.0" }, str("description").takeUnless { it.startsWith("__MSG_") }.orEmpty(), str("author"), entries)
    }

    /** A short readable label for an entry, from its first match ("instagram.com"). */
    fun label(entry: ExtensionEntry): String {
        val m = entry.matches.firstOrNull().orEmpty()
        return Regex("^(?:\\*|https?)://(?:\\*\\.)?([^/]+)").find(m)?.groupValues?.get(1) ?: entry.js.first().substringAfterLast('/').substringBeforeLast('.')
    }
}

/** Reads a user-script style header (`// @name`, `@match`, `@include`, `@exclude`, `@version`, `@description`). */
object ScriptHeader {
    fun read(code: String, id: String, fallbackName: String): SiteScript {
        val header = Regex("//\\s*==UserScript==(.*?)//\\s*==/UserScript==", RegexOption.DOT_MATCHES_ALL).find(code)?.groupValues?.get(1).orEmpty()
        fun values(key: String) = Regex("//\\s*@$key\\s+(.+)").findAll(header).map { it.groupValues[1].trim() }.toList()
        return SiteScript(
            id = id,
            name = values("name").firstOrNull() ?: fallbackName,
            matches = (values("match") + values("include")).ifEmpty { listOf("*") },
            excludes = values("exclude"),
            version = values("version").firstOrNull() ?: "1.0",
            description = values("description").firstOrNull().orEmpty(),
            author = values("author").firstOrNull().orEmpty(),
        )
    }

    /** A starter for "New script", showing the Kaivo helpers. */
    fun template(host: String?): String = """
        // ==UserScript==
        // @name        My ${host ?: "site"} script
        // @match       *://${host?.let { "*.$it" } ?: "*"}/*
        // @version     1.0
        // ==/UserScript==
        //
        // Runs on every matching page. Helpers:
        //   Kaivo.download(url, fileName, folder)  -> Promise (resolves when the file is saved)
        //   Kaivo.downloadAll([{url, name}], folder, onEach) -> Promise, one by one
        //   Kaivo.toast(text)        Kaivo.storage.get(key) / set(key, value)
        //   Kaivo.button(label, onClick)  adds a floating button to the page
        //   Kaivo.fetchText(url) -> Promise<string> (no CORS limits, uses the site's cookies)

        Kaivo.button('Save all images', async () => {
          const imgs = [...document.images].map(i => i.currentSrc || i.src).filter(u => u.startsWith('http'));
          await Kaivo.downloadAll(imgs.map((u, i) => ({ url: u, name: 'image-' + (i + 1) })), location.hostname);
          Kaivo.toast('Saved ' + imgs.length + ' images');
        });
    """.trimIndent()
}

// endregion

// region RPA (recorded automations)

@Serializable
enum class RpaAction(val label: String) {
    Open("Open address"), Click("Tap"), Type("Type text"), Select("Choose option"), Key("Press key"), Scroll("Scroll"),
    Wait("Wait"), WaitFor("Wait for element"), Back("Go back"), Reload("Reload"), Extract("Read text"), RunJs("Run JavaScript"), Download("Download link"),
}

/**
 * One step of a recording. Elements are found by [selector] first, then [xpath], then visible [text]; all three
 * can be edited after recording.
 */
@Serializable
data class RpaStep(
    val action: RpaAction,
    val selector: String = "",
    val xpath: String = "",
    val text: String = "",
    val value: String = "",
    val url: String = "",
    val waitMs: Long = 0,
    /** Password fields: filled from the password vault at run time, never stored in the recording. */
    val fromVault: Boolean = false,
    /** A failed optional step does not stop the run. */
    val optional: Boolean = false,
    val label: String = "",
) {
    val title: String get() = label.ifBlank {
        when (action) {
            RpaAction.Open -> "Open ${UrlResolver.hostOf(url) ?: url}"
            RpaAction.Click -> "Tap " + (text.take(40).ifBlank { selector.take(40) }).let { "\"$it\"" }
            RpaAction.Type -> if (fromVault) "Type saved password" else "Type \"${value.take(30)}\""
            RpaAction.Select -> "Choose \"${value.take(30)}\""
            RpaAction.Key -> "Press $value"
            RpaAction.Scroll -> "Scroll to ${value.ifBlank { "0" }}"
            RpaAction.Wait -> "Wait ${waitMs / 1000.0} s"
            RpaAction.WaitFor -> "Wait for ${selector.take(40)}"
            RpaAction.Back -> "Go back"
            RpaAction.Reload -> "Reload page"
            RpaAction.Extract -> "Read text of ${selector.take(40)}"
            RpaAction.RunJs -> "Run script"
            RpaAction.Download -> "Download ${url.take(40)}"
        }
    }
    val needsElement: Boolean get() = action in setOf(RpaAction.Click, RpaAction.Type, RpaAction.Select, RpaAction.WaitFor, RpaAction.Extract)
}

@Serializable
enum class ScheduleKind(val label: String) { Off("Not scheduled"), Once("Once"), Interval("Every few minutes"), Daily("Every day"), Weekly("Some days of the week") }

@Serializable
data class RpaSchedule(
    val kind: ScheduleKind = ScheduleKind.Off,
    /** Once: epoch ms. */
    val at: Long = 0,
    val hour: Int = 9,
    val minute: Int = 0,
    /** Weekly: 1 = Monday … 7 = Sunday. */
    val days: Set<Int> = emptySet(),
    val everyMinutes: Int = 60,
    /** Run without showing the browser (in the background). */
    val background: Boolean = true,
) {
    /** The next run after [now], or null when there is none. */
    fun nextRun(now: Long, lastRun: Long = 0, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? = when (kind) {
        ScheduleKind.Off -> null
        ScheduleKind.Once -> at.takeIf { it > now && lastRun < at }
        ScheduleKind.Interval -> {
            val step = everyMinutes.coerceAtLeast(5) * 60_000L
            // Anchored to the last run, or to when the schedule was set ([at]), so restarts don't push it back.
            val base = maxOf(lastRun, at)
            if (base <= 0) now + step else maxOf(base + step, now + 1_000)
        }
        ScheduleKind.Daily -> DownloadConditions.nextAt(hour, minute, now, zone)
        ScheduleKind.Weekly -> {
            if (days.isEmpty()) null else {
                var t = DownloadConditions.nextAt(hour, minute, now, zone)
                var guard = 0
                while (java.time.Instant.ofEpochMilli(t).atZone(zone).dayOfWeek.value !in days && guard++ < 8) t += 24L * 3600_000
                t
            }
        }
    }

    fun describe(): String = when (kind) {
        ScheduleKind.Off -> "Not scheduled"
        ScheduleKind.Once -> "Once"
        ScheduleKind.Interval -> "Every $everyMinutes min"
        ScheduleKind.Daily -> "Daily at %02d:%02d".format(hour, minute)
        ScheduleKind.Weekly -> days.sorted().joinToString(" ") { listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[it - 1] } + " at %02d:%02d".format(hour, minute)
    } + if (kind != ScheduleKind.Off && background) " · in background" else ""
}

@Serializable
data class RpaRunLog(val at: Long, val ok: Boolean, val message: String, val extracted: List<String> = emptyList(), val durationMs: Long = 0)

@Serializable
data class Recording(
    val id: String,
    val name: String,
    val startUrl: String,
    val steps: List<RpaStep> = emptyList(),
    val createdAt: Long = 0,
    val schedule: RpaSchedule = RpaSchedule(),
    val lastRun: Long = 0,
    val runs: List<RpaRunLog> = emptyList(),
    /** Seconds to wait for an element before a step fails. */
    val timeoutSec: Int = 15,
    /** Pause between steps, so pages keep up. */
    val stepDelayMs: Long = 600,
    val repeat: Int = 1,
) {
    fun withRun(log: RpaRunLog): Recording = copy(lastRun = log.at, runs = (listOf(log) + runs).take(20))
}

/** Cleans up what the recorder captured: merges typing in one field, drops duplicate taps and repeated opens. */
object RecordingRules {
    fun add(steps: List<RpaStep>, step: RpaStep): List<RpaStep> {
        val last = steps.lastOrNull() ?: return listOf(step)
        return when {
            // Typing in the same field again replaces the earlier value.
            step.action == RpaAction.Type && last.action == RpaAction.Type && last.selector == step.selector -> steps.dropLast(1) + step
            // A tap on a field right before typing in it adds nothing.
            step.action == RpaAction.Type && last.action == RpaAction.Click && last.selector == step.selector -> steps.dropLast(1) + step
            // The page opening after a tap is the tap's doing, not a separate "open".
            step.action == RpaAction.Open && (last.action == RpaAction.Click || last.action == RpaAction.Key) -> steps
            step.action == RpaAction.Open && last.action == RpaAction.Open -> steps.dropLast(1) + step
            step.action == RpaAction.Scroll && last.action == RpaAction.Scroll -> steps.dropLast(1) + step
            step == last -> steps
            else -> steps + step
        }
    }

    fun move(steps: List<RpaStep>, from: Int, to: Int): List<RpaStep> {
        if (from !in steps.indices || to !in steps.indices) return steps
        return steps.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Earliest scheduled run across [recordings], for the one alarm the app keeps. */
    fun nextAlarm(recordings: List<Recording>, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Pair<String, Long>? =
        recordings.mapNotNull { r -> r.schedule.nextRun(now, r.lastRun, zone)?.let { r.id to it } }.minByOrNull { it.second }
}

// endregion
