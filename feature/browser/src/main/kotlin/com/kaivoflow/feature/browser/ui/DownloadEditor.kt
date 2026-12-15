package com.kaivoflow.feature.browser.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.DownloadConditions
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.DownloadDraft
import com.kaivoflow.feature.browser.engine.MediaProbe

/**
 * The download editor: everything about a file before it starts, laid out so nothing wraps or hides.
 * Name (with page-title switch) and extension, link tools, real size and resume support (checked live), free
 * space, network / schedule / retry, connections and checksum. "Later" adds it to the list without starting.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadSheetContent(
    draft: DownloadDraft,
    folder: String,
    wifiOnly: Boolean,
    onStart: (DownloadDraft) -> Unit,
    onCancel: () -> Unit,
    defaultParts: Int = 8,
    probe: MediaProbe.Full? = null,
    probing: Boolean = false,
    autoRetry: Boolean = true,
    onPreview: ((String) -> Unit)? = null,
    onCopy: (String) -> Unit = {},
    onShare: (String) -> Unit = {},
) {
    val colors = KaivoTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val accent = draft.kind.accent()
    var useTitle by remember(draft.url) { mutableStateOf(draft.titleName != null && draft.fileName == draft.titleName) }
    var stem by remember(draft.url, draft.fileName) { mutableStateOf(draft.fileName.substringBeforeLast('.')) }
    var ext by remember(draft.url, draft.fileName) { mutableStateOf(draft.fileName.substringAfterLast('.', "")) }
    var link by remember(draft.url) { mutableStateOf(draft.url) }
    var editingLink by remember { mutableStateOf(false) }
    var advanced by remember(draft.url) { mutableStateOf(false) }
    var parts by remember(draft.url) { mutableStateOf((draft.parts ?: defaultParts).toFloat()) }
    var wifi by remember(draft.url) { mutableStateOf(draft.wifiOnly || wifiOnly) }
    var at by remember(draft.url) { mutableStateOf(draft.scheduledAt) }
    var hash by remember(draft.url) { mutableStateOf(draft.checksum.orEmpty()) }
    val stat = remember { runCatching { android.os.StatFs(android.os.Environment.getExternalStorageDirectory().path) }.getOrNull() }
    val free = stat?.availableBytes
    val size = draft.sizeBytes ?: probe?.size
    val tooBig = size != null && free != null && size > free

    fun switchName(title: Boolean) {
        useTitle = title
        val n = (if (title) draft.titleName else draft.urlName) ?: return
        stem = n.substringBeforeLast('.'); ext = n.substringAfterLast('.', ext)
    }
    fun result(paused: Boolean = false) = draft.copy(
        url = link.trim().ifBlank { draft.url },
        fileName = (stem.trim().ifBlank { "download" }) + if (ext.isNotBlank()) "." + ext.trim().trimStart('.') else "",
        parts = parts.toInt(), wifiOnly = wifi, scheduledAt = at, checksum = hash.trim().ifBlank { null }, startPaused = paused,
    )

    val resume: Pair<String, Color> = when {
        draft.isBlob -> "from the page" to colors.inkSecondary
        probing -> "checking…" to colors.inkMuted
        probe?.resumable == true -> "Resume: Yes" to colors.statusSuccess
        probe != null -> "Resume: No" to colors.statusWarning
        else -> "" to colors.inkMuted
    }
    val otherName = (if (useTitle) draft.urlName else draft.titleName)?.takeIf { draft.titleName != null && draft.urlName != null && draft.titleName != draft.urlName }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 2.dp)) {
        // Header: what it is, how big, whether it resumes. One line, like 1DM+.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(draft.kind.icon(), null, tint = accent, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Download file", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(size?.let { formatBytes(it) } ?: if (probing) "checking size…" else "size unknown", style = MaterialTheme.typography.bodySmall, color = accent, fontWeight = FontWeight.SemiBold)
                    if (resume.first.isNotEmpty()) {
                        Text("  ·  ", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
                        Text(resume.first, style = MaterialTheme.typography.bodySmall, color = resume.second)
                    }
                }
            }
            if (probing) androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.inkMuted)
        }

        // Link: one line with its tools; the pencil opens it for editing.
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (editingLink) Box(Modifier.weight(1f)) { Field(link, "https://…", mono = true, singleLine = false) { link = it } }
            else Text(link, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            BrowserIconButton(Icons.Rounded.Edit, "Edit link", { editingLink = !editingLink }, size = 34, tint = if (editingLink) colors.royalGold else colors.inkSecondary)
            BrowserIconButton(Icons.Rounded.ContentCopy, "Copy link", { onCopy(link) }, size = 34, tint = colors.inkSecondary)
            if (onPreview != null && (draft.kind == MediaKind.Video || draft.kind == MediaKind.Audio)) BrowserIconButton(Icons.Rounded.PlayCircle, "Play before downloading", { onPreview(link) }, size = 34, tint = accent)
            BrowserIconButton(Icons.Rounded.Share, "Share link", { onShare(link) }, size = 34, tint = colors.inkSecondary)
        }

        // Name + extension. The name is already the best one; a small line offers the other name when there is one.
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Field(stem, "File name", singleLine = false) { stem = it } }
            Box(Modifier.width(72.dp)) { Field(ext, "ext", accentText = true) { ext = it.filter { c -> c.isLetterOrDigit() }.take(8) } }
        }
        // A video's type can be changed for real: MP4 is made after the download (copied, or converted when needed).
        val sourceExt = remember(draft.url) { draft.fileName.substringAfterLast('.', "").lowercase() }
        if (sourceExt in setOf("mkv", "webm", "ts", "flv", "avi", "mp4", "mov")) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Save as", style = MaterialTheme.typography.labelMedium, color = colors.inkMuted)
                Pill(sourceExt.uppercase() + " (as sent)", ext.equals(sourceExt, true), { ext = sourceExt })
                if (sourceExt != "mp4") Pill("MP4", ext.equals("mp4", true), { ext = "mp4" })
                else Pill("MKV", ext.equals("mkv", true), { ext = "mkv" })
            }
            val target = ext.lowercase()
            if (target != sourceExt && target.isNotBlank()) {
                Text(
                    when {
                        target == "mp4" -> "Real conversion to MP4 after the download: tracks are copied when they fit, re-encoded when they don't. Not just a new name."
                        target in setOf("mkv", "webm") -> "Made with the FFmpeg plugin after the download; without it the file keeps its real type."
                        else -> "Only the name changes: the file stays ${sourceExt.uppercase()} inside."
                    },
                    style = MaterialTheme.typography.labelSmall, color = colors.inkSecondary, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        if (otherName != null) {
            Text(
                (if (useTitle) "Use original name: " else "Use page title: ") + otherName.substringBeforeLast('.'),
                style = MaterialTheme.typography.labelMedium, color = colors.royalGold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable { switchName(!useTitle) }.padding(vertical = 4.dp),
            )
        }

        // Folder and free space on one line.
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceCard).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Folder, null, tint = colors.royalGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(folder, style = MaterialTheme.typography.bodySmall, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (free != null) Text("${formatBytes(free)} free", style = MaterialTheme.typography.bodySmall, color = if (tooBig) colors.statusError else colors.inkMuted)
        }
        if (tooBig) Text("Not enough space for this file", color = colors.statusError, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))

        // Options: only things that can be changed.
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Wi-Fi only", wifi, { wifi = !wifi }, icon = Icons.Rounded.Wifi)
            Pill(if (at > 0) "At " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at)) else "Schedule", at > 0, {
                if (at > 0) at = 0 else {
                    val now = java.util.Calendar.getInstance()
                    android.app.TimePickerDialog(context, { _, h, m -> at = DownloadConditions.nextAt(h, m, System.currentTimeMillis()) },
                        now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(context)).show()
                }
            }, icon = Icons.Rounded.Schedule)
            Pill("${parts.toInt()} parts" + if (hash.isNotBlank()) " · checksum" else "", advanced, { advanced = !advanced }, icon = Icons.Rounded.ExpandMore)
        }
        AnimatedVisibility(advanced) {
            Column(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceCard).padding(12.dp)) {
                Text(if (probe?.resumable == false) "Connections: 1 (this server can't resume)" else "Connections: ${parts.toInt()}", style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                Slider(
                    value = parts, onValueChange = { parts = it }, valueRange = 1f..32f, steps = 30, enabled = probe?.resumable != false,
                    colors = SliderDefaults.colors(thumbColor = colors.royalGold, activeTrackColor = colors.royalGold, inactiveTrackColor = colors.surfaceElevated, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
                )
                Field(hash, "Checksum (MD5 / SHA-1 / SHA-256), optional", mono = true) { hash = it }
            }
        }

        // Actions
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(Icons.Rounded.PlaylistAdd, "Later", Modifier.weight(1f), filled = false) { onStart(result(paused = true)) }
            ActionButton(null, "Cancel", Modifier.weight(1f), filled = false, onClick = onCancel)
            ActionButton(if (at > 0) Icons.Rounded.Schedule else Icons.Rounded.Download, if (at > 0) "Schedule" else "Start", Modifier.weight(1.3f), filled = true) { onStart(result()) }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun Badge(icon: ImageVector, label: String, tint: Color) {
    Row(Modifier.clip(RoundedCornerShape(50)).background(tint.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Field(value: String, hint: String, mono: Boolean = false, singleLine: Boolean = true, accentText: Boolean = false, onChange: (String) -> Unit) {
    val colors = KaivoTheme.colors
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = singleLine, maxLines = if (singleLine) 1 else 3,
        textStyle = TextStyle(color = if (accentText) colors.royalGold else colors.inkPrimary, fontSize = if (mono) 13.sp else 16.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default),
        cursorBrush = SolidColor(colors.royalGold),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(14.dp)).padding(13.dp),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = colors.inkMuted, fontSize = 13.sp); inner() } },
    )
}

@Composable
private fun ActionButton(icon: ImageVector?, label: String, modifier: Modifier, filled: Boolean, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        modifier.height(50.dp).clip(RoundedCornerShape(25.dp))
            .then(if (filled) Modifier.background(colors.royalGold) else Modifier.border(1.dp, colors.hairline, RoundedCornerShape(25.dp)))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { Icon(icon, null, tint = if (filled) Color.Black else colors.inkPrimary, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)) }
        Text(label, color = if (filled) Color.Black else colors.inkPrimary, fontWeight = if (filled) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}


/** "File already exists": numbered copy, overwrite, overwrite and drop the old entry, update the old link, cancel, or rename. */
@Composable
internal fun DuplicateDialog(fileName: String, onChoice: (com.kaivoflow.feature.browser.DuplicateChoice?) -> Unit) {
    val colors = KaivoTheme.colors
    var choice by remember { mutableStateOf(com.kaivoflow.feature.browser.DuplicateChoice.Numbered) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onChoice(com.kaivoflow.feature.browser.DuplicateChoice.Cancel) },
        containerColor = colors.surfaceElevated,
        title = { Text("File already exists", color = colors.inkPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("File name: $fileName", color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                com.kaivoflow.feature.browser.DuplicateChoice.entries.forEach { c ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { choice = c }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(choice == c, { choice = c }, colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = colors.royalGold))
                        Text(c.label, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onChoice(choice) }) { Text("OK", color = colors.royalGold, fontWeight = FontWeight.Bold) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { onChoice(null) }) { Text("Rename", color = colors.inkSecondary) } },
    )
}
