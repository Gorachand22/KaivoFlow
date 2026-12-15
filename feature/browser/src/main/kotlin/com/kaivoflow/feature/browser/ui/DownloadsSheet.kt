package com.kaivoflow.feature.browser.ui

import androidx.compose.material.icons.rounded.Hub
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.DownloadStatus
import com.kaivoflow.core.browser.DownloadTask
import com.kaivoflow.core.browser.SpeedMeter
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import java.text.DateFormat
import java.util.Date

internal class DownloadActions(
    val pause: (String) -> Unit,
    val resume: (String) -> Unit,
    val retry: (String) -> Unit,
    val remove: (String, Boolean) -> Unit,
    val open: (DownloadTask) -> Unit,
    val share: (DownloadTask) -> Unit,
    val copyLink: (DownloadTask) -> Unit,
    val redownload: (String) -> Unit,
    val pauseAll: () -> Unit,
    val resumeAll: () -> Unit,
    val clearFinished: () -> Unit,
    val startNow: (String) -> Unit = {},
    val schedule: (String, Long) -> Unit = { _, _ -> },
    val setWifiOnly: (String, Boolean) -> Unit = { _, _ -> },
    val rename: (String, String) -> Unit = { _, _ -> },
    val verify: (String, String) -> Unit = { _, _ -> },
    val copyHash: (String) -> Unit = {},
    val extract: (String) -> Unit = {},
    val openTorrents: (() -> Unit)? = null,
    /** Re-encode a finished video with Media3 into a new file. */
    val convert: (String, com.kaivoflow.feature.browser.media.ConvertPreset) -> Unit = { _, _ -> },
)

private enum class DownloadFilter(val label: String) { All("All"), Active("Downloading"), Done("Finished"), Failed("Failed") }

private enum class DownloadSort(val label: String) { Newest("Newest"), Oldest("Oldest"), Name("Name"), Largest("Largest"), Smallest("Smallest") }

/** A small dialog the downloads list opens for one file. */
private sealed interface DownloadDialog {
    data class Rename(val task: DownloadTask) : DownloadDialog
    data class Verify(val task: DownloadTask) : DownloadDialog
    data class Schedule(val task: DownloadTask) : DownloadDialog
    data class Convert(val task: DownloadTask) : DownloadDialog
}

@Composable
internal fun DownloadsSheetContent(tasks: List<DownloadTask>, speeds: Map<String, Long>, actions: DownloadActions) {
    val colors = KaivoTheme.colors
    var filter by rememberSaveable { mutableStateOf(DownloadFilter.All) }
    var sort by rememberSaveable { mutableStateOf(DownloadSort.Newest) }
    var query by rememberSaveable { mutableStateOf("") }
    var dialog by remember { mutableStateOf<DownloadDialog?>(null) }
    val shown = tasks.filter {
        when (filter) {
            DownloadFilter.All -> true
            DownloadFilter.Active -> it.status != DownloadStatus.Completed && it.status != DownloadStatus.Failed
            DownloadFilter.Done -> it.status == DownloadStatus.Completed
            DownloadFilter.Failed -> it.status == DownloadStatus.Failed
        } && (query.isBlank() || it.fileName.contains(query, true) || it.url.contains(query, true))
    }.let { list ->
        when (sort) {
            DownloadSort.Newest -> list.sortedByDescending { it.createdAt }
            DownloadSort.Oldest -> list.sortedBy { it.createdAt }
            DownloadSort.Name -> list.sortedBy { it.fileName.lowercase() }
            DownloadSort.Largest -> list.sortedByDescending { it.totalBytes }
            DownloadSort.Smallest -> list.sortedBy { if (it.totalBytes > 0) it.totalBytes else Long.MAX_VALUE }
        }
    }
    dialog?.let { d -> DownloadToolDialog(d, actions) { dialog = null } }
    val totalSpeed = speeds.values.sum()
    val active = tasks.count { it.status.isActive || it.status == DownloadStatus.Queued }

    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding()) {
        SheetTitle(
            "Downloads",
            if (active > 0) "$active running · ${formatBytes(totalSpeed)}/s" else "${tasks.size} downloads",
        ) {
            if (active > 0) BrowserIconButton(Icons.Rounded.Pause, "Pause all", actions.pauseAll)
            else if (tasks.any { it.status == DownloadStatus.Paused || it.status == DownloadStatus.Failed }) BrowserIconButton(Icons.Rounded.PlayArrow, "Resume all", actions.resumeAll)
            BrowserIconButton(Icons.Rounded.DeleteSweep, "Clear finished", actions.clearFinished, enabled = tasks.any { it.status == DownloadStatus.Completed })
            actions.openTorrents?.let { BrowserIconButton(Icons.Rounded.Hub, "Torrents", it) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DownloadFilter.entries.forEach { f ->
                val count = when (f) {
                    DownloadFilter.All -> tasks.size
                    DownloadFilter.Active -> tasks.count { it.status != DownloadStatus.Completed && it.status != DownloadStatus.Failed }
                    DownloadFilter.Done -> tasks.count { it.status == DownloadStatus.Completed }
                    DownloadFilter.Failed -> tasks.count { it.status == DownloadStatus.Failed }
                }
                Pill("${f.label} ($count)", filter == f, { filter = f })
            }
        }
        if (tasks.size > 3) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.text.BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = colors.inkPrimary, fontSize = 14.sp),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.royalGold),
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(50)).background(colors.surfaceCard).padding(horizontal = 14.dp, vertical = 9.dp),
                    decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search downloads", color = colors.inkMuted, fontSize = 14.sp); inner() } },
                )
                Spacer(Modifier.width(8.dp))
                Pill(sort.label, true, { sort = DownloadSort.entries[(sort.ordinal + 1) % DownloadSort.entries.size] }, icon = Icons.Rounded.Speed)
            }
        }
        if (shown.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Download, null, tint = colors.inkMuted, modifier = Modifier.size(52.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("Nothing here yet", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
                    Text("Files you download in the browser appear here", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(shown, key = { it.id }) { task -> Box(Modifier.animateItem()) { DownloadRow(task, speeds[task.id] ?: 0, actions) { dialog = it } } }
            }
        }
    }
}

@Composable
private fun DownloadRow(task: DownloadTask, speed: Long, actions: DownloadActions, onDialog: (DownloadDialog) -> Unit) {
    val colors = KaivoTheme.colors
    val accent = task.kind.accent()
    var menu by remember { mutableStateOf(false) }
    val done = task.status == DownloadStatus.Completed
    val failed = task.status == DownloadStatus.Failed
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceCard)
            .border(1.dp, if (task.status.isActive) accent.copy(alpha = 0.6f) else colors.hairline, RoundedCornerShape(20.dp))
            .clickable { if (done) actions.open(task) }
            .animateContentSize()
            .padding(start = 12.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(
                    when { done -> Icons.Rounded.CheckCircle; failed -> Icons.Rounded.ErrorOutline; else -> task.kind.icon() },
                    null,
                    tint = when { done -> colors.statusSuccess; failed -> colors.statusError; else -> accent },
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(task.fileName, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(subtitle(task, speed), style = MaterialTheme.typography.labelMedium, color = if (failed) colors.statusError else colors.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            when {
                task.status.isActive || task.status == DownloadStatus.Queued -> BrowserIconButton(Icons.Rounded.Pause, "Pause", { actions.pause(task.id) }, tint = accent, size = 42)
                task.status == DownloadStatus.Scheduled || task.status == DownloadStatus.Waiting -> BrowserIconButton(Icons.Rounded.PlayArrow, "Start now", { actions.startNow(task.id) }, tint = accent, size = 42)
                task.status == DownloadStatus.Paused -> BrowserIconButton(Icons.Rounded.PlayArrow, "Resume", { actions.resume(task.id) }, tint = accent, size = 42)
                failed -> BrowserIconButton(Icons.Rounded.Replay, "Retry", { actions.retry(task.id) }, tint = colors.velvetRose, size = 42)
                done -> BrowserIconButton(Icons.AutoMirrored.Rounded.OpenInNew, "Open", { actions.open(task) }, tint = colors.statusSuccess, size = 42)
            }
            Box {
                BrowserIconButton(Icons.Rounded.MoreVert, "More", { menu = true }, size = 40, tint = colors.inkSecondary)
                DropdownMenu(menu, { menu = false }, modifier = Modifier.background(colors.surfaceElevated)) {
                    if (done) {
                        MenuItem("Open", Icons.AutoMirrored.Rounded.OpenInNew) { menu = false; actions.open(task) }
                        MenuItem("Share", Icons.Rounded.Share) { menu = false; actions.share(task) }
                    }
                    if (done) {
                        MenuItem("Rename", Icons.Rounded.Edit) { menu = false; onDialog(DownloadDialog.Rename(task)) }
                        MenuItem("Verify checksum", Icons.Rounded.VerifiedUser) { menu = false; onDialog(DownloadDialog.Verify(task)) }
                        MenuItem("Copy SHA-256", Icons.Rounded.Tag) { menu = false; actions.copyHash(task.id) }
                        if (task.fileName.endsWith(".zip", true)) MenuItem("Extract here", Icons.Rounded.FolderZip) { menu = false; actions.extract(task.id) }
                        if (task.kind == com.kaivoflow.core.browser.MediaKind.Video || task.mime?.startsWith("video/") == true) MenuItem("Convert…", Icons.Rounded.Refresh) { menu = false; onDialog(DownloadDialog.Convert(task)) }
                    } else {
                        MenuItem(if (task.scheduledAt > System.currentTimeMillis()) "Change schedule" else "Schedule", Icons.Rounded.Schedule) { menu = false; onDialog(DownloadDialog.Schedule(task)) }
                        MenuItem(if (task.wifiOnly) "Allow mobile data" else "Wi-Fi only", Icons.Rounded.Wifi) { menu = false; actions.setWifiOnly(task.id, !task.wifiOnly) }
                    }
                    MenuItem("Copy link", Icons.Rounded.ContentCopy) { menu = false; actions.copyLink(task) }
                    MenuItem("Download again", Icons.Rounded.Refresh) { menu = false; actions.redownload(task.id) }
                    if (done) MenuItem("Remove from list", Icons.Rounded.Delete) { menu = false; actions.remove(task.id, false) }
                    MenuItem(if (done) "Delete file" else "Cancel and delete", Icons.Rounded.Delete) { menu = false; actions.remove(task.id, true) }
                }
            }
        }
        if (!done) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(end = 8.dp)) { SegmentedProgress(task, accent) }
            if (task.status.isActive && speed > 0) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Speed, null, tint = accent, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("${formatBytes(speed)}/s", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    val activeParts = task.parts.count { !it.isDone }
                    if (task.stream == null && task.parts.size > 1) Text("$activeParts/${task.parts.size} connections", color = colors.inkMuted, fontSize = 11.sp)
                    task.stream?.let { st -> Text("${st.segmentsDone}/${st.segmentCount} pieces", color = colors.inkMuted, fontSize = 11.sp) }
                }
            }
        }
    }
}

private fun subtitle(task: DownloadTask, speed: Long): String {
    val size = if (task.totalBytes > 0) "${formatBytes(task.downloadedBytes)} / ${formatBytes(task.totalBytes)}" else formatBytes(task.downloadedBytes)
    return when (task.status) {
        DownloadStatus.Completed -> listOfNotNull("${formatBytes(task.totalBytes)} · ${task.folder} · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.finishedAt)), task.note?.takeIf { it.isNotBlank() }, task.checksumResult).joinToString(" · ")
        DownloadStatus.Waiting -> "${task.error ?: "Waiting"} · $size" + if (task.wifiOnly) " · Wi-Fi only" else ""
        DownloadStatus.Scheduled -> "Starts " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.scheduledAt)) + if (task.wifiOnly) " · Wi-Fi only" else ""
        DownloadStatus.Failed -> "Failed: ${task.error ?: "unknown error"}"
        DownloadStatus.Paused -> "Paused · $size"
        DownloadStatus.Queued -> "Waiting in queue · $size"
        DownloadStatus.Connecting -> "Connecting…"
        DownloadStatus.Merging -> task.note ?: "Joining ${task.stream?.segmentCount ?: task.parts.size} pieces…"
        DownloadStatus.Downloading -> {
            val eta = if (task.totalBytes > 0) SpeedMeter.formatEta(SpeedMeter.etaSeconds(task.totalBytes - task.downloadedBytes, speed)) else null
            listOfNotNull(task.progress?.let { "${(it * 100).toInt()}%" }, size, eta?.let { "$it left" }, task.stream?.variantLabel?.takeIf { it.isNotBlank() }).joinToString(" · ")
        }
    }
}

/**
 * One bar per download showing every part: each connection's slice fills independently, which is how
 * multi-part downloading looks when it is working.
 */
@Composable
private fun SegmentedProgress(task: DownloadTask, accent: Color) {
    val colors = KaivoTheme.colors
    val progress = task.progress
    val shimmer = rememberInfiniteTransition(label = "dl")
    val phase by shimmer.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "dl-phase")
    val overall by animateFloatAsState(progress ?: 0f, tween(400), label = "dl-overall")
    val active = task.status.isActive
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(colors.surfaceElevated, cornerRadius = r)
        val total = task.totalBytes
        if (total > 0 && task.parts.size > 1 && task.stream == null) {
            task.parts.forEach { p ->
                val x0 = size.width * p.start / total
                val w = size.width * p.downloaded.coerceAtMost(p.length.coerceAtLeast(0)) / total
                if (w > 0) drawRoundRect(accent, topLeft = Offset(x0, 0f), size = Size(w.coerceAtLeast(2f), size.height), cornerRadius = CornerRadius(3f))
            }
        } else if (progress != null) {
            drawRoundRect(Brush.horizontalGradient(listOf(accent.copy(alpha = 0.7f), accent)), size = Size(size.width * overall, size.height), cornerRadius = r)
        } else if (active) {
            val w = size.width * 0.3f
            drawRoundRect(accent, topLeft = Offset((size.width + w) * phase - w, 0f), size = Size(w, size.height), cornerRadius = r)
        }
        if (active) {
            val x = size.width * phase
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.18f), Color.Transparent), startX = x - 60f, endX = x + 60f), size = size)
        }
    }
}


@Composable
private fun DownloadToolDialog(dialog: DownloadDialog, actions: DownloadActions, onClose: () -> Unit) {
    val colors = KaivoTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    when (dialog) {
        is DownloadDialog.Rename -> TextAskDialog("Rename file", dialog.task.fileName, "New name", "Rename", onClose) { actions.rename(dialog.task.id, it); onClose() }
        is DownloadDialog.Convert -> androidx.compose.material3.AlertDialog(
            onDismissRequest = onClose,
            containerColor = KaivoTheme.colors.surfaceElevated,
            title = { Text("Convert ${dialog.task.fileName}", color = KaivoTheme.colors.inkPrimary, maxLines = 2) },
            text = {
                Column {
                    Text("A new file is made next to it; the original stays.", color = KaivoTheme.colors.inkMuted, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(8.dp))
                    com.kaivoflow.feature.browser.media.ConvertPreset.entries.forEach { p ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { actions.convert(dialog.task.id, p); onClose() }.padding(vertical = 10.dp, horizontal = 8.dp)) {
                            Text(p.label, color = KaivoTheme.colors.inkPrimary, fontWeight = FontWeight.SemiBold)
                            Text(p.detail, color = KaivoTheme.colors.inkMuted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = onClose) { Text("Close", color = KaivoTheme.colors.royalGold) } },
        )
        is DownloadDialog.Verify -> TextAskDialog("Verify checksum", dialog.task.expectedChecksum.orEmpty(), "Paste the MD5, SHA-1 or SHA-256 from the website", "Check", onClose) { actions.verify(dialog.task.id, it); onClose() }
        is DownloadDialog.Schedule -> {
            val presets = listOf("In 30 minutes" to 30 * 60_000L, "In 1 hour" to 3_600_000L, "In 3 hours" to 3 * 3_600_000L)
            androidx.compose.material3.AlertDialog(
                onDismissRequest = onClose,
                containerColor = colors.surfaceElevated,
                title = { Text("Start this download later", color = colors.inkPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        presets.forEach { (label, ms) -> Pill(label, false, { actions.schedule(dialog.task.id, System.currentTimeMillis() + ms); onClose() }) }
                        Pill("Tonight at 2:00 (night data)", false, { actions.schedule(dialog.task.id, com.kaivoflow.core.browser.DownloadConditions.nextAt(2, 0, System.currentTimeMillis())); onClose() })
                        Pill("Pick a time…", false, {
                            val now = java.util.Calendar.getInstance()
                            android.app.TimePickerDialog(context, { _, h, m -> actions.schedule(dialog.task.id, com.kaivoflow.core.browser.DownloadConditions.nextAt(h, m, System.currentTimeMillis())); onClose() },
                                now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(context)).show()
                        })
                        if (dialog.task.scheduledAt > 0) Pill("Start now", true, { actions.startNow(dialog.task.id); onClose() })
                    }
                },
                confirmButton = {},
                dismissButton = { androidx.compose.material3.TextButton(onClick = onClose) { Text("Cancel", color = colors.inkSecondary) } },
            )
        }
    }
}

@Composable
internal fun TextAskDialog(title: String, initial: String, hint: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val colors = KaivoTheme.colors
    var text by remember { mutableStateOf(initial) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = { Text(title, color = colors.inkPrimary) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text(hint, color = colors.inkMuted) },
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedTextColor = colors.inkPrimary, unfocusedTextColor = colors.inkPrimary, focusedBorderColor = colors.royalGold, cursorColor = colors.royalGold),
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { if (text.isNotBlank()) onConfirm(text.trim()) }) { Text(confirm, color = colors.royalGold) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) } },
    )
}
