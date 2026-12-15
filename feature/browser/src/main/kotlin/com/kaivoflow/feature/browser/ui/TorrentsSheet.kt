package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.torrent.TorrentItem
import com.kaivoflow.feature.browser.torrent.TorrentPhase

internal class TorrentActions(
    val add: (String) -> Unit,
    val pause: (String) -> Unit,
    val resume: (String) -> Unit,
    val remove: (hash: String, deleteFiles: Boolean) -> Unit,
    val pauseAll: () -> Unit,
    val installPlugin: () -> Unit,
)

/** Torrents: add a magnet link, follow each torrent's progress, pause, share or remove it. */
@Composable
internal fun TorrentsSheetContent(items: List<TorrentItem>, installed: Boolean, actions: TorrentActions) {
    val colors = KaivoTheme.colors
    val running = items.filter { it.phase.active }
    var link by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<TorrentItem?>(null) }
    val clipboard = LocalClipboardManager.current

    removing?.let { t -> RemoveTorrentDialog(t, onDismiss = { removing = null }) { files -> actions.remove(t.hash, files); removing = null } }

    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding()) {
        SheetTitle(
            "Torrents",
            if (running.isNotEmpty()) "${running.size} running · ↓ ${formatBytes(running.sumOf { it.downBps })}/s · ↑ ${formatBytes(running.sumOf { it.upBps })}/s"
            else if (items.size == 1) "1 torrent" else "${items.size} torrents",
        ) {
            if (running.isNotEmpty()) BrowserIconButton(Icons.Rounded.Pause, "Pause all", actions.pauseAll)
        }

        if (!installed) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(colors.surfaceCard.copy(alpha = 0.72f)).border(1.dp, colors.hairline, RoundedCornerShape(20.dp)).padding(16.dp),
            ) {
                Text("🧲  Torrent plugin", color = colors.inkPrimary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Downloads magnet links and .torrent files here in the browser. The engine (libtorrent, about 7 MB to download, 15 MB on the phone) comes from its official release when you install it.",
                    color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                )
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(colors.royalGold).clickable(onClick = actions.installPlugin).padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Icon(Icons.Rounded.Download, null, tint = androidx.compose.ui.graphics.Color.Black, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Install Torrent", color = androidx.compose.ui.graphics.Color.Black, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // Add a magnet link.
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(colors.surfaceElevated.copy(alpha = 0.7f)).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                if (link.isEmpty()) Text("Paste a magnet link", color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
                BasicTextField(
                    link, { link = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary),
                    cursorBrush = SolidColor(colors.royalGold), modifier = Modifier.fillMaxWidth(),
                )
            }
            if (link.isBlank()) BrowserIconButton(Icons.Rounded.ContentPaste, "Paste", { link = clipboard.getText()?.text?.trim().orEmpty() }, size = 40, tint = colors.inkSecondary)
            else BrowserIconButton(Icons.Rounded.Close, "Clear", { link = "" }, size = 40, tint = colors.inkSecondary)
            val ok = link.trim().startsWith("magnet:", true)
            Text(
                "Add", color = if (ok) androidx.compose.ui.graphics.Color.Black else colors.inkMuted, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(if (ok) colors.royalGold else colors.surfaceCard)
                    .clickable(enabled = ok) { actions.add(link.trim()); link = "" }.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        if (items.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                Text(
                    "No torrents yet. Tap a magnet link on any page, open a .torrent file, or paste a magnet link above.",
                    color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            return@Column
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.hash }) { t -> TorrentRow(t, actions, onRemove = { removing = t }) }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun TorrentRow(t: TorrentItem, actions: TorrentActions, onRemove: () -> Unit) {
    val colors = KaivoTheme.colors
    val tint = when (t.phase) {
        TorrentPhase.Failed -> colors.statusError
        TorrentPhase.Done, TorrentPhase.Sharing -> colors.statusSuccess
        TorrentPhase.Paused -> colors.inkMuted
        else -> colors.royalGold
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surfaceCard.copy(alpha = 0.72f))
            .border(1.dp, colors.hairline, RoundedCornerShape(18.dp)).padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.name, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    t.error ?: t.phase.label,
                    color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            when (t.phase) {
                TorrentPhase.Paused, TorrentPhase.Failed -> BrowserIconButton(Icons.Rounded.PlayArrow, if (t.phase == TorrentPhase.Failed) "Try again" else "Resume", { actions.resume(t.hash) }, size = 40)
                TorrentPhase.Done -> BrowserIconButton(Icons.Rounded.Share, "Share (seed)", { actions.resume(t.hash) }, size = 40, tint = colors.inkSecondary)
                else -> BrowserIconButton(Icons.Rounded.Pause, if (t.phase == TorrentPhase.Sharing) "Stop sharing" else "Pause", { actions.pause(t.hash) }, size = 40)
            }
            BrowserIconButton(Icons.Rounded.Close, "Remove", onRemove, size = 40, tint = colors.inkMuted)
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { t.progress.coerceIn(0f, 1f) },
            modifier = Modifier.padding(end = 8.dp).fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
            color = tint, trackColor = colors.surfaceElevated,
        )
        Spacer(Modifier.height(6.dp))
        val parts = buildList {
            add("${(t.progress * 100).toInt()}%")
            if (t.totalBytes > 0) add(if (t.progress >= 1f) formatBytes(t.totalBytes) else "${formatBytes(t.doneBytes)} of ${formatBytes(t.totalBytes)}")
            if (t.phase.active) {
                add("↓ ${formatBytes(t.downBps)}/s")
                if (t.upBps > 0) add("↑ ${formatBytes(t.upBps)}/s")
                add("${t.peers} peers")
                if (t.downBps > 0 && t.totalBytes > t.doneBytes) add(com.kaivoflow.core.browser.SpeedMeter.formatEta((t.totalBytes - t.doneBytes) / t.downBps) + " left")
            }
        }
        Text(parts.joinToString(" · "), color = colors.inkMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "Saved in " + t.savePath.substringAfter("/0/", t.savePath),
            color = colors.inkMuted.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RemoveTorrentDialog(t: TorrentItem, onDismiss: () -> Unit, onRemove: (deleteFiles: Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceCard,
        title = { Text("Remove torrent?", color = colors.inkPrimary) },
        text = {
            Column {
                Text(t.name, color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 10.dp).clickable { files = !files }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(files, { files = it }, colors = CheckboxDefaults.colors(checkedColor = colors.royalGold))
                    Text("Also delete the downloaded files", color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton({ onRemove(files) }) { Text(if (files) "Remove and delete" else "Remove", color = colors.statusError) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = colors.inkSecondary) } },
    )
}
