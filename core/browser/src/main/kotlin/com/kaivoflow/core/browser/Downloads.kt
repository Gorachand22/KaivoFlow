package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/** One byte range of a download, fetched by one connection. [end] is inclusive; -1 means "to the end". */
@Serializable
data class DownloadPart(val index: Int, val start: Long, val end: Long, val downloaded: Long = 0) {
    val length: Long get() = if (end < 0) -1 else end - start + 1
    val position: Long get() = start + downloaded
    val remaining: Long get() = if (end < 0) Long.MAX_VALUE else (end - position + 1).coerceAtLeast(0)
    val isDone: Boolean get() = end >= 0 && position > end
}

@Serializable
enum class DownloadStatus(val label: String) {
    Queued("Queued"), Connecting("Connecting"), Downloading("Downloading"), Paused("Paused"),
    Merging("Joining parts"), Completed("Completed"), Failed("Failed"),
    /** Queued but held back: no network, no Wi-Fi, low battery. Starts by itself when that changes. */
    Waiting("Waiting"),
    /** Queued to start at [DownloadTask.scheduledAt]. */
    Scheduled("Scheduled");

    val isActive: Boolean get() = this == Connecting || this == Downloading || this == Merging
    val isFinished: Boolean get() = this == Completed
    /** Will start by itself without the person doing anything. */
    val isPending: Boolean get() = this == Queued || this == Waiting || this == Scheduled
}

/** A stream download (HLS): which variant was picked and how far the segments got. */
@Serializable
data class StreamInfo(
    val playlistUrl: String,
    val segmentCount: Int = 0,
    val segmentsDone: Int = 0,
    val variantLabel: String = "",
)

/**
 * A download as data. Survives app restarts (persisted as JSON), so a resumable file continues from the
 * exact byte each part reached.
 */
@Serializable
data class DownloadTask(
    val id: String,
    val url: String,
    val fileName: String,
    val kind: MediaKind,
    val folder: String,
    val mime: String? = null,
    val totalBytes: Long = -1,
    val resumable: Boolean = false,
    val parts: List<DownloadPart> = emptyList(),
    val status: DownloadStatus = DownloadStatus.Queued,
    val error: String? = null,
    val createdAt: Long = 0,
    val finishedAt: Long = 0,
    val referer: String? = null,
    val userAgent: String? = null,
    val cookies: String? = null,
    val maxParts: Int = 8,
    val contentUri: String? = null,
    val filePath: String? = null,
    val retries: Int = 0,
    val stream: StreamInfo? = null,
    val pageUrl: String? = null,
    /** Epoch ms before which it must not start; 0 = now. */
    val scheduledAt: Long = 0,
    val wifiOnly: Boolean = false,
    /** Hash the person pasted to check the file against once it finishes. */
    val expectedChecksum: String? = null,
    /** "MD5 ✓", "SHA-256 ✗" after a check. */
    val checksumResult: String? = null,
    /** True when it failed for a network reason and should retry when the connection is back. */
    val autoRetry: Boolean = false,
    /** Extra request headers the site needs (Bear passes the ones yt-dlp found). */
    val headers: Map<String, String> = emptyMap(),
    /** The sound track when a site serves video and sound as two files: fetched too and joined into this file. */
    val audioUrl: String? = null,
    val audioHeaders: Map<String, String> = emptyMap(),
    /** What was done to the file after downloading ("Joined", "MKV → MP4 converted"), or what is being done now. */
    val note: String? = null,
) {
    val downloadedBytes: Long get() = parts.sumOf { it.downloaded }

    /** 0..1, or null while the size is unknown. */
    val progress: Float? get() = when {
        status == DownloadStatus.Completed -> 1f
        stream != null && stream.segmentCount > 0 -> stream.segmentsDone.toFloat() / stream.segmentCount
        totalBytes > 0 -> (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
        else -> null
    }
}

/**
 * Splitting a file into parts and re-balancing them while it downloads.
 *
 * "Smart split": when a connection finishes its part early, the part with the most bytes left is cut in half
 * and the free connection takes the second half. Slow parts never hold up the end of a download.
 */
object DownloadPlanner {
    /** The smallest piece a running part is cut down to when an idle connection takes half of it. */
    const val MIN_PART_BYTES = 512L * 1024
    /** The smallest piece a file is first split into: a smaller one spends more time on its handshake than on data. */
    const val MIN_INITIAL_PART_BYTES = 2L * 1024 * 1024
    /** A part that would finish within this time at its own speed is left alone instead of being cut. */
    const val SPLIT_HORIZON_MS = 12_000L

    fun initialParts(totalBytes: Long, resumable: Boolean, maxParts: Int, minPartBytes: Long = MIN_INITIAL_PART_BYTES): List<DownloadPart> {
        if (totalBytes <= 0 || !resumable) return listOf(DownloadPart(0, 0, if (totalBytes > 0) totalBytes - 1 else -1))
        val count = (totalBytes / minPartBytes).coerceIn(1, maxParts.coerceIn(1, 32).toLong()).toInt()
        val size = totalBytes / count
        return (0 until count).map { i ->
            val start = i * size
            val end = if (i == count - 1) totalBytes - 1 else start + size - 1
            DownloadPart(i, start, end)
        }
    }

    /**
     * Cuts the part with the most remaining bytes in two. [busy] are the indexes currently being fetched;
     * the cut keeps the first half with its connection. Returns null when nothing is worth splitting.
     * The returned pair is (parts with the shortened donor, the new part).
     */
    fun split(
        parts: List<DownloadPart>,
        minPartBytes: Long = MIN_PART_BYTES,
        worthCutting: (DownloadPart) -> Boolean = { true },
    ): Pair<List<DownloadPart>, DownloadPart>? {
        val donor = parts.filter { it.end >= 0 && !it.isDone && worthCutting(it) }.maxByOrNull { it.remaining } ?: return null
        if (donor.remaining < minPartBytes * 2) return null
        val mid = donor.position + donor.remaining / 2
        val newPart = DownloadPart(parts.maxOf { it.index } + 1, mid, donor.end)
        val updated = parts.map { if (it.index == donor.index) it.copy(end = mid - 1) else it } + newPart
        return updated to newPart
    }

    /**
     * True when cutting a running part pays off: at [bytesPerSecond] it would still need longer than
     * [SPLIT_HORIZON_MS] to finish [remaining] bytes. A part with no speed measured yet is always worth it.
     */
    fun shouldSplit(remaining: Long, bytesPerSecond: Long): Boolean =
        remaining >= MIN_PART_BYTES * 2 && (bytesPerSecond <= 0 || bytesPerSecond * SPLIT_HORIZON_MS / 1000 < remaining)

    /** Parts that still need bytes and are not being fetched right now. */
    fun pending(parts: List<DownloadPart>, busy: Set<Int>): List<DownloadPart> = parts.filter { !it.isDone && it.index !in busy }

    fun isComplete(task: DownloadTask): Boolean =
        task.parts.isNotEmpty() && task.parts.all { it.isDone || (it.end < 0 && it.downloaded > 0 && task.totalBytes in 1..it.downloaded) }

    /** Wait before retry [attempt] (0-based): 1s, 2s, 4s… capped at 30s. */
    fun backoffMs(attempt: Int): Long = (1000L shl attempt.coerceIn(0, 5)).coerceAtMost(30_000)
}

/** Download speed over a sliding window, for the speed and time-left shown on each download. */
class SpeedMeter(private val windowMs: Long = 3_000) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    @Synchronized
    fun add(nowMs: Long, totalBytes: Long) {
        samples.addLast(nowMs to totalBytes)
        while (samples.size > 2 && nowMs - samples.first().first > windowMs) samples.removeFirst()
    }

    @Synchronized
    fun bytesPerSecond(): Long {
        if (samples.size < 2) return 0
        val (t0, b0) = samples.first()
        val (t1, b1) = samples.last()
        val dt = t1 - t0
        return if (dt <= 0) 0 else ((b1 - b0) * 1000 / dt).coerceAtLeast(0)
    }

    @Synchronized
    fun reset() = samples.clear()

    companion object {
        fun etaSeconds(remainingBytes: Long, bytesPerSecond: Long): Long? =
            if (bytesPerSecond <= 0 || remainingBytes < 0) null else remainingBytes / bytesPerSecond

        fun formatEta(seconds: Long?): String = when {
            seconds == null -> "—"
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
            else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
        }
    }
}

/** Sort orders for the downloads list and the captured-files list. */
@Serializable
enum class CaptureSort(val label: String) {
    /** Like 1DM+: the biggest file (the real video) on top, the 1 KB pieces at the bottom. */
    Default("Largest first"), DetectedDesc("Newest found"), DetectedAsc("Oldest found"),
    SizeDesc("Size: largest"), SizeAsc("Size: smallest"), NameAsc("Name A–Z"), NameDesc("Name Z–A"),
    VideoFirst("Video first"), AudioFirst("Audio first");

    fun apply(items: List<CapturedMedia>): List<CapturedMedia> = when (this) {
        // Streams have no size but are the page's videos, so they lead; files still being measured come last.
        // Same size: the newest found first, so a fresh catch is easy to spot.
        Default -> items.sortedWith(compareBy<CapturedMedia>({ if (it.kind == MediaKind.Stream) 0 else if (it.sizeBytes != null) 1 else 2 }, { -(it.sizeBytes ?: 0) }, { -it.capturedAt }))
        DetectedDesc -> items.sortedByDescending { it.capturedAt }
        DetectedAsc -> items.sortedBy { it.capturedAt }
        SizeDesc -> items.sortedByDescending { it.sizeBytes ?: -1 }
        SizeAsc -> items.sortedBy { it.sizeBytes ?: Long.MAX_VALUE }
        NameAsc -> items.sortedBy { it.fileName.lowercase() }
        NameDesc -> items.sortedByDescending { it.fileName.lowercase() }
        VideoFirst -> items.sortedWith(compareBy({ if (it.kind == MediaKind.Video || it.kind == MediaKind.Stream) 0 else 1 }, { -it.capturedAt }))
        AudioFirst -> items.sortedWith(compareBy({ if (it.kind == MediaKind.Audio) 0 else 1 }, { -it.capturedAt }))
    }
}
