package com.kaivoflow.core.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Optional add-ons. The app carries only their structure; the heavy parts (Python, yt-dlp, FFmpeg) are fetched
 * from their official releases when the person installs the plugin, and can be updated or removed again.
 */
enum class PluginId(val title: String, val emoji: String, val summary: String, val needs: List<PluginPart>) {
    Bear(
        "Bear", "🐻",
        "Finds the real video on 1000+ sites (YouTube, Instagram, X, Reddit, Vimeo…) when the grabber sees nothing. Powered by yt-dlp.",
        listOf(PluginPart.Python, PluginPart.YtDlp),
    ),
    FFmpeg(
        "FFmpeg", "🎞️",
        "Converts to any format (MKV, MP3, WebM…) and joins tracks the built-in converter cannot. Used by Bear and Hawk when present.",
        listOf(PluginPart.FFmpeg),
    ),
    Torrent(
        "Torrent", "🧲",
        "Downloads magnet links and .torrent files right in the browser, with pause, resume and a save folder. Powered by libtorrent.",
        listOf(PluginPart.Torrent),
    ),
    Frp(
        "FRP Tunnel", "🌐",
        "Securely connects this browser's MCP endpoint to your own FRP server. Configure once, then start or stop with one tap.",
        listOf(PluginPart.Frpc),
    ),
}

/** One downloadable piece of a plugin. [approxMb] is shown before installing. */
enum class PluginPart(val label: String, val approxMb: Int) {
    Python("Python 3.12 runtime", 15),
    YtDlp("yt-dlp", 3),
    FFmpeg("FFmpeg", 36),
    Torrent("Torrent engine (libtorrent)", 7),
    Frpc("FRP client (Android ARM64)", 13),
}

/** What Bear found behind a link. */
data class BearInfo(
    val title: String,
    val pageUrl: String,
    val extractor: String,
    val durationSec: Long?,
    val thumbnail: String?,
    val choices: List<BearChoice>,
    /** Present when the link is a playlist: one entry per video. */
    val entries: List<BearEntry> = emptyList(),
    val uploader: String? = null,
    /** Every raw format yt-dlp listed, for picking a video and a sound by hand. */
    val formats: List<BearFormat> = emptyList(),
    val subtitles: List<BearSub> = emptyList(),
    /** The link is a file itself (no page): one choice, fetched as is. */
    val direct: Boolean = false,
) {
    val videoChoices get() = choices.filter { !it.audioOnly }
    val audioChoices get() = choices.filter { it.audioOnly }
    val suggested get() = choices.firstOrNull { it.suggested } ?: videoChoices.firstOrNull() ?: choices.firstOrNull()
}

data class BearEntry(val title: String, val url: String)

/** A subtitle track: [auto] ones are machine captions. */
data class BearSub(val lang: String, val name: String, val url: String, val ext: String, val auto: Boolean, val translated: Boolean = false)

/** How two downloaded tracks become one file. */
enum class BearJoin {
    /** One file already, nothing to do. */
    None,
    /** Tracks copied into one file as they are: fast, no quality lost. */
    Copy,
    /** The picture is re-encoded to H.264 on the phone (the codec cannot go into MP4 without FFmpeg): slower. */
    Convert,
}

/** One format exactly as the site offers it. */
data class BearFormat(
    val id: String,
    val url: String,
    val ext: String,
    val vcodec: String?,
    val acodec: String?,
    val width: Int?,
    val height: Int?,
    val fps: Double?,
    val tbr: Double?,
    val abr: Double?,
    val sizeBytes: Long?,
    val protocol: String,
    val headers: Map<String, String>,
    val note: String?,
) {
    val hasVideo get() = vcodec != null && vcodec != "none"
    val hasAudio get() = acodec != null && acodec != "none"
    val videoCodec get() = codecName(vcodec)
    val audioCodec get() = codecName(acodec)

    /** "1080×1920 · VP9 · 2.7 Mbps" style summary. */
    val summary: String
        get() = listOfNotNull(
            if (width != null && height != null) "${width}×$height" else height?.let { "${it}p" },
            fps?.takeIf { hasVideo && it > 30.5 }?.let { "${it.toInt()}fps" },
            listOfNotNull(videoCodec.takeIf { hasVideo }, audioCodec.takeIf { hasAudio }).filter { it != "?" }.joinToString(" + ").ifBlank { null },
            (tbr ?: abr)?.let { if (it >= 1000) "%.1f Mbps".format(it / 1000) else "${it.toInt()} kbps" },
        ).joinToString(" · ")

    companion object {
        fun codecName(c: String?): String? = when {
            c == null || c == "none" -> null
            c == "unknown" -> "?"
            c.startsWith("avc") || c.startsWith("h264") -> "H.264"
            c.startsWith("hvc") || c.startsWith("hev") || c.startsWith("h265") -> "H.265"
            c.startsWith("av01") -> "AV1"
            c.startsWith("vp09") || c.startsWith("vp9") -> "VP9"
            c.startsWith("vp8") -> "VP8"
            c.startsWith("mp4a") || c == "aac" -> "AAC"
            c.startsWith("opus") -> "Opus"
            c.startsWith("vorbis") -> "Vorbis"
            c.startsWith("ac-3") || c == "ac3" -> "AC-3"
            c.startsWith("ec-3") || c == "eac3" -> "E-AC-3"
            c.startsWith("mp3") -> "MP3"
            else -> c.substringBefore('.').uppercase()
        }
    }
}

/**
 * One way to save the video. [audioUrl] is set when video and sound come as two files that are joined after
 * downloading ([join] says how). [protocol] "m3u8" means a stream playlist rather than a file.
 */
data class BearChoice(
    val label: String,
    val detail: String,
    val url: String,
    val ext: String,
    val sizeBytes: Long?,
    val headers: Map<String, String>,
    val audioUrl: String? = null,
    val audioHeaders: Map<String, String> = emptyMap(),
    val audioOnly: Boolean = false,
    val protocol: String = "https",
    val height: Int? = null,
    val join: BearJoin = BearJoin.None,
    val suggested: Boolean = false,
    /** Stable key: the format ids it is made of. */
    val key: String = url,
)

/** Turns yt-dlp's `-J` answer into the few choices a person actually wants. */
object BearParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val MP4_VIDEO = listOf("avc", "h264", "hvc", "hev", "h265")
    private val WEBM_VIDEO = listOf("vp8", "vp09", "vp9")
    private val WEBM_AUDIO = listOf("opus", "vorbis")

    /** How [v] and [a] become one file: copied by the phone (MP4: H.264/H.265 + AAC, WebM: VP8/9 + Opus), by FFmpeg, or converted. */
    fun joinOf(v: BearFormat, a: BearFormat, ffmpeg: Boolean): BearJoin {
        val vc = v.vcodec.orEmpty(); val ac = a.acodec.orEmpty()
        val mp4 = MP4_VIDEO.any { vc.startsWith(it) } && (ac.startsWith("mp4a") || ac == "aac")
        val webm = WEBM_VIDEO.any { vc.startsWith(it) } && WEBM_AUDIO.any { ac.startsWith(it) }
        return if (mp4 || webm || ffmpeg) BearJoin.Copy else BearJoin.Convert
    }

    /** The file type a joined pair is saved as. */
    fun joinedExt(v: BearFormat, a: BearFormat, ffmpeg: Boolean): String {
        val vc = v.vcodec.orEmpty(); val ac = a.acodec.orEmpty()
        val webm = WEBM_VIDEO.any { vc.startsWith(it) } && WEBM_AUDIO.any { ac.startsWith(it) }
        return if (webm && !ffmpeg) "webm" else "mp4"
    }

    fun parse(text: String, ffmpeg: Boolean = false): BearInfo {
        // yt-dlp prints one JSON line; anything before it (notices) is skipped. A whole JSON document also works.
        val body = text.trim()
        val root = json.parseToJsonElement(if (body.startsWith("{")) body else body.lineSequence().lastOrNull { it.startsWith("{") } ?: body).jsonObject
        val title = root.str("title") ?: root.str("id") ?: "video"
        val entries = (root["entries"] as? JsonArray)?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val u = o.str("webpage_url") ?: o.str("url") ?: return@mapNotNull null
            BearEntry(o.str("title") ?: u, u)
        }.orEmpty()
        val formats = (root["formats"] as? JsonArray)?.mapNotNull { fmt(it) }.orEmpty()
            .ifEmpty { listOfNotNull(fmt(root)) } // single-format sites put the URL on the root
        val duration = (root["duration"] as? JsonPrimitive)?.doubleOrNull
        return BearInfo(
            title = title,
            pageUrl = root.str("webpage_url") ?: root.str("original_url") ?: "",
            extractor = root.str("extractor_key") ?: root.str("extractor") ?: "",
            durationSec = duration?.toLong(),
            thumbnail = root.str("thumbnail"),
            choices = choices(formats, duration, ffmpeg),
            entries = entries,
            uploader = root.str("uploader") ?: root.str("channel") ?: root.str("uploader_id"),
            formats = formats.sortedWith(compareByDescending<BearFormat> { it.hasVideo }.thenByDescending { it.height ?: 0 }.thenByDescending { it.tbr ?: it.abr ?: 0.0 }),
            subtitles = subtitles(root),
        )
    }

    /**
     * Subtitles made by people first, then the site's own machine captions. YouTube lists one machine track ("en-orig")
     * and its translation into every language (150+): those are kept, marked translated, and sorted last.
     */
    private fun subtitles(root: JsonObject): List<BearSub> {
        val real = subs(root["subtitles"] as? JsonObject, false)
        val auto = subs(root["automatic_captions"] as? JsonObject, true)
        val origs = auto.filter { it.lang.endsWith("-orig") }.map { it.lang.removeSuffix("-orig") }.toSet()
        val spoken = root.str("language")
        val marked = auto.map { s ->
            val own = s.lang.endsWith("-orig") || s.lang == spoken || (origs.isEmpty() && auto.size <= 10)
            if (own) s else s.copy(translated = true)
        }.filterNot { s -> !s.translated && !s.lang.endsWith("-orig") && "${s.lang}-orig" in auto.map { it.lang } }
        return real.sortedBy { it.name } + marked.filter { !it.translated } + marked.filter { it.translated }.sortedBy { it.name }
    }

    private fun subs(o: JsonObject?, auto: Boolean): List<BearSub> = o?.entries?.mapNotNull { (lang, v) ->
        val list = (v as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        // SRT opens everywhere; VTT next.
        val pick = listOf("srt", "vtt").firstNotNullOfOrNull { e -> list.firstOrNull { it.str("ext") == e } } ?: return@mapNotNull null
        BearSub(lang, pick.str("name") ?: lang, pick.str("url") ?: return@mapNotNull null, pick.str("ext")!!, auto)
    }.orEmpty().filterNot { it.lang == "live_chat" }

    private fun fmt(e: JsonElement): BearFormat? {
        val o = e as? JsonObject ?: return null
        val url = o.str("url") ?: return null
        if (!url.startsWith("http")) return null
        val protocol = o.str("protocol") ?: "https"
        // Storyboards and DASH manifests are not media we can fetch directly.
        if (protocol.contains("mhtml") || protocol == "http_dash_segments" || o.str("format_note") == "storyboard") return null
        val headers = (o["http_headers"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()
        return BearFormat(
            id = o.str("format_id") ?: "", url = url, ext = o.str("ext") ?: "mp4",
            vcodec = o.str("vcodec"), acodec = o.str("acodec"),
            width = (o["width"] as? JsonPrimitive)?.doubleOrNull?.toInt(),
            height = (o["height"] as? JsonPrimitive)?.doubleOrNull?.toInt(),
            fps = (o["fps"] as? JsonPrimitive)?.doubleOrNull,
            tbr = (o["tbr"] as? JsonPrimitive)?.doubleOrNull,
            abr = (o["abr"] as? JsonPrimitive)?.doubleOrNull,
            sizeBytes = (o["filesize"] as? JsonPrimitive)?.longOrNull ?: (o["filesize_approx"] as? JsonPrimitive)?.longOrNull,
            protocol = if (protocol.startsWith("m3u8")) "m3u8" else "https",
            headers = headers,
            note = o.str("format_note"),
        ).let { f ->
            // Some sites leave codecs out: treat an unknown as present so the format is not thrown away.
            if (f.vcodec == null && f.acodec == null) f.copy(vcodec = if (f.ext in setOf("m4a", "mp3", "opus", "aac")) "none" else "unknown", acodec = "unknown") else f
        }
    }

    private fun estimate(f: BearFormat, duration: Double?): Long? = f.sizeBytes ?: run {
        val kbps = f.tbr ?: f.abr ?: return@run null
        duration?.let { (kbps * 1000 / 8 * it).toLong() }
    }

    /** The choice for a video track and a sound track picked by hand (or by [choices]). */
    fun combine(v: BearFormat, a: BearFormat?, duration: Double?, ffmpeg: Boolean, label: String? = null): BearChoice {
        if (a == null || v.hasAudio) {
            val stream = v.protocol == "m3u8"
            return BearChoice(
                label ?: v.height?.let { label(v) } ?: "Original",
                listOfNotNull(if (stream) "Stream · saved as MP4" else v.ext.uppercase(), v.summary.ifBlank { null }, "1 file").joinToString(" · "),
                v.url, if (stream) "mp4" else v.ext, estimate(v, duration), v.headers, protocol = v.protocol, height = v.height, key = v.id,
            )
        }
        val join = joinOf(v, a, ffmpeg)
        val ext = joinedExt(v, a, ffmpeg)
        val how = when (join) {
            BearJoin.Convert -> "${v.videoCodec} → H.264 on the phone (slower)"
            else -> "joined, no quality lost"
        }
        val size = estimate(v, duration)?.let { s -> s + (estimate(a, duration) ?: 0) }
        return BearChoice(
            label ?: v.height?.let { label(v) } ?: "Video",
            "${ext.uppercase()} · ${listOfNotNull(v.videoCodec, a.audioCodec).joinToString(" + ")} · $how",
            v.url, ext, size, v.headers, a.url, a.headers, height = v.height, join = join, key = "${v.id}+${a.id}",
        )
    }

    private fun choices(all: List<BearFormat>, duration: Double?, ffmpeg: Boolean): List<BearChoice> {
        val out = ArrayList<BearChoice>()
        // "DRC" tracks are the same sound squashed for small speakers: never the better pick.
        val audio = all.filter { it.hasAudio && !it.hasVideo && it.protocol == "https" && it.note?.contains("DRC") != true }
        // AAC first: every phone plays it and goes into MP4 without converting (Dolby tracks are skipped).
        val bestM4a = audio.filter { it.acodec?.startsWith("mp4a") == true }.maxByOrNull { it.abr ?: it.tbr ?: 0.0 }
        val bestOpus = audio.filter { it.acodec?.startsWith("opus") == true }.maxByOrNull { it.abr ?: it.tbr ?: 0.0 }
        val bestAudio = bestM4a ?: audio.maxByOrNull { it.abr ?: it.tbr ?: 0.0 }
        fun soundFor(v: BearFormat) = if (WEBM_VIDEO.any { v.vcodec.orEmpty().startsWith(it) } && bestM4a == null) bestOpus ?: bestAudio else bestM4a ?: bestAudio

        val heights = all.filter { it.hasVideo }.mapNotNull { it.height }.distinct().sortedDescending()
        for (h in heights) {
            val atH = all.filter { it.hasVideo && it.height == h }
            // A file that already has sound is simplest; otherwise video + the best sound, joined after.
            val muxed = atH.filter { it.hasAudio }.maxWithOrNull(compareBy<BearFormat>({ it.protocol == "https" }, { MP4_VIDEO.any { p -> it.vcodec.orEmpty().startsWith(p) } }, { it.tbr ?: 0.0 }))
            // Tracks that join without converting win; then H.264, smoothness and bitrate.
            val videoOnly = atH.filter { !it.hasAudio && it.protocol == "https" }.maxWithOrNull(
                compareBy<BearFormat>(
                    { soundFor(it)?.let { a -> joinOf(it, a, ffmpeg) } == BearJoin.Copy },
                    { it.vcodec?.startsWith("avc") == true }, { it.fps ?: 0.0 }, { it.tbr ?: 0.0 },
                ),
            )
            val sound = videoOnly?.let(::soundFor)
            val pickSplit = videoOnly != null && sound != null && (muxed == null || (videoOnly.tbr ?: 0.0) > (muxed.tbr ?: 0.0) * 1.2)
            out += when {
                pickSplit -> combine(videoOnly!!, sound, duration, ffmpeg)
                muxed != null -> combine(muxed, null, duration, ffmpeg)
                else -> continue
            }
        }
        // Files with sound but no stated size (Instagram's "as posted" copies): one, the biggest, as "Original".
        val unsized = all.filter { it.hasVideo && it.hasAudio && it.height == null }
            .distinctBy { it.sizeBytes ?: it.tbr ?: it.id }
            .maxByOrNull { it.sizeBytes ?: it.tbr?.toLong() ?: 0L }
        unsized?.let { out += combine(it, null, duration, ffmpeg, label = if (out.isEmpty()) "Best" else "Original").copy(detail = "${it.ext.uppercase()} · video + sound as posted · 1 file") }
        // Sites with one unlabeled video-only file still get a choice.
        if (out.isEmpty()) all.filter { it.hasVideo }.maxByOrNull { it.tbr ?: 0.0 }?.let { out += combine(it, null, duration, ffmpeg, label = "Best") }

        // Suggested: the best that needs no converting; a converted one only when nothing else is there.
        val pick = out.firstOrNull { it.join != BearJoin.Convert } ?: out.firstOrNull()
        val withPick = out.map { if (it === pick) it.copy(suggested = true) else it }.toMutableList()

        bestM4a?.let { a -> withPick += audioChoice(a, duration) }
        bestOpus?.takeIf { bestM4a == null || (it.abr ?: 0.0) > (bestM4a.abr ?: 0.0) * 1.15 }?.let { a -> withPick += audioChoice(a, duration) }
        if (bestM4a == null && bestOpus == null) bestAudio?.let { a -> withPick += audioChoice(a, duration) }
        return withPick
    }

    private fun audioChoice(a: BearFormat, duration: Double?): BearChoice {
        val ext = when {
            a.acodec?.startsWith("opus") == true -> "webm"
            a.acodec?.startsWith("mp4a") == true -> "m4a"
            else -> a.ext
        }
        return BearChoice(
            "Audio only", "${a.audioCodec ?: a.ext.uppercase()} · ${(a.abr ?: a.tbr)?.toInt() ?: "?"} kbps · .$ext", a.url, ext,
            estimate(a, duration), a.headers, audioOnly = true, key = a.id,
        )
    }

    /** "1080p" from the short side, so an upright phone video (1080×1920) is 1080p, not 1920p. */
    private fun label(f: BearFormat): String = label(listOfNotNull(f.width, f.height).minOrNull() ?: f.height ?: 0, f.fps)

    private fun label(h: Int, fps: Double?): String = when {
        h >= 2160 -> "4K"
        h >= 1440 -> "1440p"
        else -> "${h}p"
    } + (fps?.takeIf { it > 30.5 }?.let { " ${it.toInt()}fps" } ?: "")

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    /** Netscape cookie file lines for yt-dlp, from a WebView cookie header for [host]. */
    fun cookieFile(host: String, cookieHeader: String): String = buildString {
        append("# Netscape HTTP Cookie File\n")
        val domain = "." + host.removePrefix("www.")
        cookieHeader.split(';').map { it.trim() }.filter { it.contains('=') }.forEach {
            val name = it.substringBefore('=').trim()
            val value = it.substringAfter('=').trim()
            append("$domain\tTRUE\t/\tTRUE\t0\t$name\t$value\n")
        }
    }
}
