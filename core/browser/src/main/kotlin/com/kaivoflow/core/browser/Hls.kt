package com.kaivoflow.core.browser

import java.net.URI

/**
 * Parser for HLS playlists (.m3u8), enough to download a stream as one file:
 * master playlists (pick a variant), media playlists (segments), AES-128 keys and fMP4 init sections.
 */
object HlsParser {

    data class Variant(val url: String, val bandwidth: Long, val resolution: String?, val name: String?) {
        val label: String get() = listOfNotNull(resolution?.substringAfter('x')?.let { "${it}p" }, name, formatBytes(bandwidth / 8).replace(" ", "") + "/s").joinToString(" · ")
    }

    data class Key(val method: String, val uri: String?, val iv: ByteArray?)

    data class Segment(val url: String, val duration: Double, val sequence: Long, val key: Key?, val byteRange: LongRange? = null)

    sealed interface Playlist
    data class Master(val variants: List<Variant>) : Playlist
    data class Media(val segments: List<Segment>, val initUrl: String?, val totalDuration: Double, val isLive: Boolean) : Playlist

    fun parse(text: String, baseUrl: String): Playlist {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val variants = ArrayList<Variant>()
            var pending: Map<String, String>? = null
            for (line in lines) {
                when {
                    line.startsWith("#EXT-X-STREAM-INF:") -> pending = attributes(line.substringAfter(':'))
                    !line.startsWith("#") && pending != null -> {
                        variants += Variant(resolve(baseUrl, line), pending["BANDWIDTH"]?.toLongOrNull() ?: 0, pending["RESOLUTION"], pending["NAME"])
                        pending = null
                    }
                }
            }
            return Master(variants.sortedByDescending { it.bandwidth })
        }
        val segments = ArrayList<Segment>()
        var sequence = 0L
        var duration = 0.0
        var key: Key? = null
        var initUrl: String? = null
        var range: LongRange? = null
        var lastRangeEnd = 0L
        var live = true
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').toLongOrNull() ?: 0
                line.startsWith("#EXTINF:") -> duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
                line.startsWith("#EXT-X-KEY:") -> {
                    val a = attributes(line.substringAfter(':'))
                    val method = a["METHOD"] ?: "NONE"
                    key = if (method == "NONE") null else Key(method, a["URI"]?.let { resolve(baseUrl, it) }, a["IV"]?.let(::hexToBytes))
                }
                line.startsWith("#EXT-X-MAP:") -> initUrl = attributes(line.substringAfter(':'))["URI"]?.let { resolve(baseUrl, it) }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.substringAfter(':')
                    val len = spec.substringBefore('@').toLongOrNull() ?: 0
                    val off = spec.substringAfter('@', "").toLongOrNull() ?: lastRangeEnd
                    range = off until off + len
                    lastRangeEnd = off + len
                }
                line.startsWith("#EXT-X-ENDLIST") -> live = false
                !line.startsWith("#") -> {
                    segments += Segment(resolve(baseUrl, line), duration, sequence, key, range)
                    sequence++
                    range = null
                }
            }
        }
        return Media(segments, initUrl, segments.sumOf { it.duration }, live)
    }

    /** The IV for a segment: the explicit one, else the sequence number as 16 big-endian bytes (HLS spec). */
    fun ivFor(segment: Segment): ByteArray = segment.key?.iv ?: ByteArray(16).also { iv ->
        var s = segment.sequence
        for (i in 15 downTo 8) { iv[i] = (s and 0xff).toByte(); s = s shr 8 }
    }

    fun outputExtension(media: Media): String = if (media.initUrl != null || media.segments.firstOrNull()?.url?.substringBefore('?')?.endsWith(".m4s") == true) "mp4" else "ts"

    internal fun attributes(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        while (i < text.length) {
            val eq = text.indexOf('=', i).takeIf { it >= 0 } ?: break
            val name = text.substring(i, eq).trim().trimStart(',')
            var j = eq + 1
            val value: String
            if (j < text.length && text[j] == '"') {
                val close = text.indexOf('"', j + 1).takeIf { it >= 0 } ?: text.length
                value = text.substring(j + 1, close)
                j = close + 1
            } else {
                val comma = text.indexOf(',', j).takeIf { it >= 0 } ?: text.length
                value = text.substring(j, comma)
                j = comma
            }
            out[name.trim()] = value
            i = j + 1
        }
        return out
    }

    internal fun resolve(base: String, ref: String): String = runCatching { URI(base).resolve(ref.replace(" ", "%20")).toString() }.getOrDefault(ref)

    private fun hexToBytes(hex: String): ByteArray? {
        val h = hex.removePrefix("0x").removePrefix("0X")
        if (h.length % 2 != 0) return null
        return runCatching { ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
    }
}
