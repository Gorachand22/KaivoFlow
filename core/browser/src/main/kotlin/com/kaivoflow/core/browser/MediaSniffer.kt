package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable
import java.net.URLDecoder

/** What kind of file a captured link points at. Drives the icon, the folder and the capture filter. */
@Serializable
enum class MediaKind(val label: String, val folder: String) {
    Video("Video", "Videos"),
    Audio("Audio", "Music"),
    Stream("Stream (HLS/DASH)", "Videos"),
    Image("Image", "Images"),
    Subtitle("Subtitle", "Subtitles"),
    Document("Document", "Documents"),
    Archive("Archive", "Archives"),
    App("App", "Apps"),
    Other("Other", "Other"),
}

/**
 * Decides whether a URL the page loads is something worth offering to download, and names the file.
 *
 * Inputs are what a WebView can see without extra network calls: the URL, the MIME type when the response
 * declares one, and Content-Disposition for real downloads. Pure and deterministic.
 */
object MediaSniffer {

    private val byExtension: Map<String, MediaKind> = buildMap {
        listOf("mp4", "m4v", "webm", "mkv", "mov", "avi", "flv", "3gp", "wmv", "ts", "ogv", "mpg", "mpeg").forEach { put(it, MediaKind.Video) }
        listOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "wma", "amr").forEach { put(it, MediaKind.Audio) }
        listOf("m3u8", "mpd").forEach { put(it, MediaKind.Stream) }
        listOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "avif", "heic").forEach { put(it, MediaKind.Image) }
        listOf("srt", "vtt", "ass", "ssa", "sub").forEach { put(it, MediaKind.Subtitle) }
        listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "csv", "odt", "rtf").forEach { put(it, MediaKind.Document) }
        listOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "torrent").forEach { put(it, MediaKind.Archive) }
        listOf("apk", "xapk", "apks", "aab").forEach { put(it, MediaKind.App) }
    }

    private val mimeToExtension = mapOf(
        "video/mp4" to "mp4", "video/webm" to "webm", "video/x-matroska" to "mkv", "video/quicktime" to "mov",
        "video/3gpp" to "3gp", "video/mp2t" to "ts", "video/ogg" to "ogv",
        "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/aac" to "aac", "audio/ogg" to "ogg", "audio/opus" to "opus",
        "audio/wav" to "wav", "audio/x-wav" to "wav", "audio/flac" to "flac",
        "application/vnd.apple.mpegurl" to "m3u8", "application/x-mpegurl" to "m3u8", "audio/mpegurl" to "m3u8",
        "application/dash+xml" to "mpd",
        "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp", "image/svg+xml" to "svg",
        "text/vtt" to "vtt", "application/x-subrip" to "srt",
        "application/pdf" to "pdf", "application/zip" to "zip", "application/x-rar-compressed" to "rar",
        "application/vnd.rar" to "rar", "application/x-7z-compressed" to "7z", "application/gzip" to "gz",
        "application/vnd.android.package-archive" to "apk", "application/epub+zip" to "epub",
        "application/msword" to "doc", "text/plain" to "txt", "text/csv" to "csv",
    )

    /** Segments of adaptive streams are noise: the playlist is the thing to offer, not 400 ".ts" chunks. */
    private val segmentPattern = Regex("(seg|segment|chunk|frag|fragment)[-_]?\\d+", RegexOption.IGNORE_CASE)

    const val URL_LENGTH_MAX = 4096

    /**
     * The whole file behind a piece request. Players ask for a file in slices by putting the byte range in the
     * address (Instagram/Facebook: bytestart/byteend; YouTube: range=0-12345); without it the server sends it all.
     */
    fun wholeFile(url: String): String {
        val q = url.indexOf('?').takeIf { it >= 0 } ?: return url
        val kept = url.substring(q + 1).substringBefore('#').split('&').filterNot { p ->
            val k = p.substringBefore('=').lowercase()
            k == "bytestart" || k == "byteend" || (k == "range" && p.substringAfter('=').matches(Regex("\\d+-\\d*")))
        }
        val base = url.substring(0, q)
        return if (kept.isEmpty() || kept.all { it.isEmpty() }) base else base + "?" + kept.joinToString("&")
    }

    /**
     * A page title that can name a file. A media file opened on its own gets its address as the title
     * ("site.com/vids/a.mkv"): that is no title, and would make "site.com_vids_a.mkv.mkv".
     */
    fun usableTitle(title: String?): String? = title?.trim()?.takeIf { t ->
        t.isNotBlank() && !t.startsWith("http", true) && !(' ' !in t && ('/' in t || Regex("^[\\w-]+(\\.[\\w-]+)+$").matches(t)))
    }

    /** Hosts that send picture and sound as separate tracks (DASH): one file with sound needs Bear. */
    fun splitTracksHost(url: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').lowercase()
        return host.endsWith("fbcdn.net") || host.endsWith("googlevideo.com") || host.endsWith("cdninstagram.com")
    }

    private val ambiguous = setOf("ogg", "webm")

    fun extensionOf(url: String): String? {
        // "…/12345.mp4/?rnd=…" (a trailing slash) still names its file.
        val noQuery = url.substringBefore('#').substringBefore('?')
        val pathOnly = noQuery.substringAfter("://", noQuery).let { if (it.contains('/')) it.substringAfter('/') else "" }
        val path = pathOnly.trimEnd('/').substringAfterLast('/')
        val decoded = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
        val ext = decoded.substringAfterLast('.', "").lowercase()
        return ext.takeIf { it.isNotEmpty() && it.length <= 5 && it.all { c -> c.isLetterOrDigit() } }
    }

    /**
     * [name] with a real extension: a ".bin" or missing one is replaced from the server's type ([mime]) or, failing
     * that, what the file was caught as ([kind]: a video is saved as .mp4, music as .mp3).
     */
    fun withRealExtension(name: String, mime: String?, kind: MediaKind?): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty() && ext != "bin" && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) return name
        val better = extensionForMime(mime) ?: when (kind) {
            MediaKind.Video -> "mp4"
            MediaKind.Audio -> "mp3"
            else -> null
        } ?: return name
        val stem = if (ext == "bin") name.substringBeforeLast('.') else name
        return "$stem.$better"
    }

    fun extensionForMime(mime: String?): String? = mime?.substringBefore(';')?.trim()?.lowercase()?.let { mimeToExtension[it] }

    fun kindOf(url: String, mime: String? = null, custom: CustomExtensions = CustomExtensions.NONE): MediaKind? {
        val ext = extensionOf(url)
        if (ext != null && custom.ignores(ext)) return null
        if (ext != null && custom.includes(ext)) return byExtension[ext] ?: MediaKind.Other
        val cleanMime = mime?.substringBefore(';')?.trim()?.lowercase()
        // .ogg and .webm hold either audio or video; the player that loads them decides.
        if (ext in ambiguous && cleanMime != null) {
            if (cleanMime.startsWith("video/")) return MediaKind.Video
            if (cleanMime.startsWith("audio/")) return MediaKind.Audio
        }
        ext?.let { byExtension[it] }?.let { return it }
        if (cleanMime == null) return null
        extensionForMime(cleanMime)?.let { byExtension[it] }?.let { return it }
        return when {
            cleanMime.startsWith("video/") -> MediaKind.Video
            cleanMime.startsWith("audio/") -> MediaKind.Audio
            cleanMime.startsWith("image/") -> MediaKind.Image
            else -> null
        }
    }

    /**
     * Whether a request the page made should appear in the captured list.
     * Rejects data/blob URLs, over-long URLs, stream segments, and kinds the person switched off.
     */
    fun shouldCapture(
        url: String,
        mime: String?,
        enabledKinds: Set<MediaKind>,
        custom: CustomExtensions = CustomExtensions.NONE,
    ): MediaKind? {
        if (url.length > URL_LENGTH_MAX) return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val kind = kindOf(url, mime, custom) ?: return null
        if (kind == MediaKind.Video && extensionOf(url) == "ts" && segmentPattern.containsMatchIn(url)) return null
        if (kind == MediaKind.Video && extensionOf(url) == "ts" && url.contains(".m3u8", ignoreCase = true)) return null
        val forced = extensionOf(url)?.let(custom::includes) == true
        return kind.takeIf { forced || it in enabledKinds }
    }

    /**
     * The file name to save as, best source first: Content-Disposition, then the URL's last segment, then the
     * page title. The extension is repaired from the MIME type when missing.
     */
    fun fileName(url: String, contentDisposition: String? = null, mime: String? = null, pageTitle: String? = null, preferTitle: Boolean = false): String {
        val fromHeader = contentDisposition?.let(::parseContentDisposition)
        val urlSegment = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
            .let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            .takeIf { it.isNotBlank() && it.contains('.') }
        val ext = fromHeader?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() }
            ?: extensionOf(url) ?: extensionForMime(mime) ?: "bin"
        val titleName = pageTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") }?.let { "${cleanTitle(it, url)}.$ext" }
        // A real name from the server or address wins, unless it is a hash or id ("bea995f437fbd351c502.mp4").
        val named = fromHeader?.takeUnless(::isMeaninglessName) ?: urlSegment?.takeUnless(::isMeaninglessName)
        val base = when {
            preferTitle && titleName != null && (fromHeader == null || isMeaninglessName(fromHeader)) -> titleName
            named != null -> named
            titleName != null -> titleName
            fromHeader != null -> fromHeader
            urlSegment != null -> urlSegment
            else -> "download.$ext"
        }
        return sanitize(base)
    }

    private val genericStems = setOf("video", "file", "download", "get_file", "getfile", "index", "media", "stream", "play", "watch", "content", "audio", "movie", "clip", "master", "playlist", "remote_control", "videoplayback", "default", "untitled")

    /** True for names that say nothing: hashes, long ids, numbers, "video.mp4", "get_file.php". */
    fun isMeaninglessName(name: String): Boolean {
        val stem = name.substringBeforeLast('.').trim().lowercase()
        if (stem.isEmpty() || stem in genericStems) return true
        if (stem.all { it.isDigit() || it == '_' || it == '-' }) return true
        val compact = stem.filter { it.isLetterOrDigit() }
        if (compact.length >= 12 && compact.all { it in '0'..'9' || it in 'a'..'f' }) return true // hex hash
        if (compact.length >= 16 && !stem.contains(' ') && compact.count { it.isDigit() } * 3 >= compact.length) return true // random id
        return false
    }

    /** Drops a trailing " - Site name" / " | Site" that only repeats the website, and squeezes spaces. */
    fun cleanTitle(title: String, url: String? = null): String {
        var t = title.replace(Regex("""\s+"""), " ").trim()
        val site = UrlResolver.hostOf(url)?.let { AdBlocker.baseDomain(it).substringBefore('.') }?.lowercase()
        val parts = t.split(Regex("""\s+[|\-–—•·]\s+"""))
        if (parts.size > 1 && site != null) {
            val last = parts.last().lowercase().filter { it.isLetterOrDigit() }
            if (last.contains(site) || site.contains(last) && last.length >= 3) t = parts.dropLast(1).joinToString(" - ")
        }
        return t.take(150).trim()
    }

    /** Handles `filename*=UTF-8''name.mp4` (RFC 5987) and `filename="name.mp4"`. */
    fun parseContentDisposition(header: String): String? {
        val star = Regex("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(header)
        if (star != null) {
            val charset = star.groupValues[1].ifBlank { "UTF-8" }
            return runCatching { URLDecoder.decode(star.groupValues[2].trim(), charset) }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        val plain = Regex("filename\\s*=\\s*(\"([^\"]*)\"|([^;]+))", RegexOption.IGNORE_CASE).find(header) ?: return null
        val value = plain.groupValues[2].ifEmpty { plain.groupValues[3] }.trim()
        return value.takeIf { it.isNotBlank() }
    }

    fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.')
        if (cleaned.isEmpty()) return "download.bin"
        if (cleaned.length <= 120) return cleaned
        val ext = cleaned.substringAfterLast('.', "")
        val stem = cleaned.substringBeforeLast('.').take(120 - ext.length - 1)
        return if (ext.isEmpty()) cleaned.take(120) else "$stem.$ext"
    }
}

/**
 * Extra extensions from the "custom capture" setting. Written like `mp4, mkv !gif`: separated by comma, space,
 * tab or new line, with `!` meaning ignore. Dots are optional.
 */
class CustomExtensions private constructor(private val include: Set<String>, private val exclude: Set<String>) {
    fun includes(ext: String) = ext.lowercase() in include
    fun ignores(ext: String) = ext.lowercase() in exclude

    companion object {
        val NONE = CustomExtensions(emptySet(), emptySet())

        fun parse(text: String): CustomExtensions {
            val tokens = text.split(',', ' ', '\t', '\n', '\r').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val exclude = tokens.filter { it.startsWith("!") }.map { it.removePrefix("!").removePrefix(".") }.filter { it.isNotEmpty() }.toSet()
            val include = tokens.filterNot { it.startsWith("!") }.map { it.removePrefix(".") }.filter { it.isNotEmpty() }.toSet()
            return CustomExtensions(include, exclude)
        }
    }
}
