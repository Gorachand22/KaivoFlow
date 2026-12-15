package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/** One downloadable thing the page loaded or linked to. */
@Serializable
data class CapturedMedia(
    val url: String,
    val kind: MediaKind,
    val fileName: String,
    val mime: String? = null,
    val sizeBytes: Long? = null,
    val pageUrl: String? = null,
    val pageTitle: String? = null,
    val referer: String? = null,
    val capturedAt: Long = 0L,
)

/**
 * The captured list for one tab: de-duplicated by URL (ignoring the fragment), newest first, bounded so a page
 * that streams forever cannot grow it without limit. Immutable; every change returns a new list.
 */
@Serializable
data class CaptureList(val items: List<CapturedMedia> = emptyList()) {

    val count: Int get() = items.size

    fun add(media: CapturedMedia, max: Int = MAX_ITEMS): CaptureList {
        val key = keyOf(media.url)
        val existing = items.indexOfFirst { keyOf(it.url) == key }
        if (existing >= 0) {
            // Keep the first sighting but fill in what we learned since (size, mime).
            val merged = items[existing].let { old ->
                // A video player loading the same .ogg/.webm settles that it is video, not audio.
                val kind = if (old.kind == MediaKind.Audio && media.kind == MediaKind.Video) MediaKind.Video else old.kind
                old.copy(sizeBytes = old.sizeBytes ?: media.sizeBytes, mime = old.mime ?: media.mime, kind = kind)
            }
            if (merged == items[existing]) return this
            return CaptureList(items.toMutableList().also { it[existing] = merged })
        }
        // A stream's pieces are noise once its playlist is known: offer the whole stream, not one ".ts" chunk.
        if (isPiece(media) && items.any { it.kind == MediaKind.Stream }) return this
        val rest = if (media.kind == MediaKind.Stream) items.filterNot(::isPiece) else items
        return CaptureList((listOf(media) + rest).take(max))
    }

    private fun isPiece(m: CapturedMedia) = m.kind == MediaKind.Video && MediaSniffer.extensionOf(m.url) in setOf("ts", "m4s")

    fun remove(url: String): CaptureList = CaptureList(items.filterNot { keyOf(it.url) == keyOf(url) })

    fun filter(filter: CaptureFilter): List<CapturedMedia> = items.filter(filter::accepts)

    companion object {
        const val MAX_ITEMS = 300
        fun keyOf(url: String) = MediaSniffer.wholeFile(url.substringBefore('#'))
    }
}

/** The filter in the captured-files sheet. */
@Serializable
data class CaptureFilter(
    val kinds: Set<MediaKind> = MediaKind.entries.toSet(),
    val nameContains: String = "",
    val minSizeKb: Long = 0,
    val maxSizeKb: Long = 0,
) {
    fun accepts(media: CapturedMedia): Boolean {
        if (media.kind !in kinds) return false
        if (nameContains.isNotBlank() && !media.fileName.contains(nameContains, ignoreCase = true) && !media.url.contains(nameContains, ignoreCase = true)) return false
        val size = media.sizeBytes
        if (size != null) {
            if (minSizeKb > 0 && size < minSizeKb * 1024) return false
            if (maxSizeKb > 0 && size > maxSizeKb * 1024) return false
        }
        return true
    }

    val isActive: Boolean get() = kinds.size != MediaKind.entries.size || nameContains.isNotBlank() || minSizeKb > 0 || maxSizeKb > 0
}

/** Human-readable size, used by every list that shows one. */
fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes < 0) return "Unknown size"
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
    return if (value >= 100) "%.0f %s".format(value, units[unit]) else "%.1f %s".format(value, units[unit])
}
