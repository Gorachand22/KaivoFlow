package com.kaivoflow.feature.rpa.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.kaivoflow.core.design.KaivoTheme
import java.io.File

/** What the Browse button needs from the phone: where to start, quick jumps, and whether a folder can be listed. */
data class FileBrowsing(
    /** Quick jumps shown as chips: label to folder path (KaivoFlow's folder, Download, Pictures…). */
    val shortcuts: List<Pair<String, String>>,
    /** Where browsing starts when the field is empty. */
    val start: String,
    /** False for folders KaivoFlow may not use yet (no All files access). */
    val canUse: (String) -> Boolean,
    /** Opens the settings screen that allows All files access. */
    val onAllow: () -> Unit,
)

/**
 * A simple file manager for picking a path: chips jump to the usual folders, tap a folder to open it, the back
 * arrow goes up. Picking a folder uses "Use this folder"; picking a file is a tap on it, or typing a new name at the
 * bottom (for files the flow will create).
 */
@Composable
fun FileBrowserDialog(browsing: FileBrowsing, pickFolder: Boolean, current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val c = KaivoTheme.colors
    val initial = remember(current) {
        val f = current.takeIf { it.isNotBlank() && !it.contains('%') }?.let(::File)
        when {
            f == null -> browsing.start
            f.isDirectory -> f.path
            f.parentFile?.isDirectory == true -> f.parent!!
            else -> browsing.start
        }
    }
    var dir by remember { mutableStateOf(File(initial)) }
    var newName by remember { mutableStateOf(if (!pickFolder) current.takeIf { it.isNotBlank() && !it.contains('%') }?.let { File(it).name }.orEmpty() else "") }
    val allowed = browsing.canUse(dir.path)
    val entries = remember(dir, allowed) {
        if (!allowed) emptyList() else dir.listFiles().orEmpty()
            .filter { !it.name.startsWith(".") && (it.isDirectory || !pickFolder) }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
    }

    RpaDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.canvasVoid).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                val parent = dir.parentFile
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Up one folder", tint = if (parent != null) c.inkPrimary else c.inkMuted,
                    modifier = Modifier.size(42.dp).clip(CircleShape).clickable(enabled = parent != null) { parent?.let { dir = it } }.padding(9.dp))
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(if (pickFolder) "Choose a folder" else "Choose a file", style = RpaType.title, color = c.inkPrimary)
                    Text(dir.path.let { if (it.length > 48) "…" + it.takeLast(47) else it }, style = RpaType.caption, color = c.inkMuted, maxLines = 1)
                }
                Icon(Icons.Rounded.Close, "Close", tint = c.inkSecondary, modifier = Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onDismiss).padding(9.dp))
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                browsing.shortcuts.forEach { (label, path) ->
                    val here = dir.path == path
                    Text(label, style = RpaType.caption, color = if (here) c.royalGold else c.inkSecondary,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(if (here) c.royalGold.copy(alpha = 0.16f) else c.surfaceCard)
                            .border(1.dp, if (here) c.royalGold.copy(alpha = 0.6f) else c.hairline, RoundedCornerShape(20.dp))
                            .clickable { dir = File(path).apply { if (!exists()) mkdirs() } }.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    !allowed -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("KaivoFlow isn't allowed to open this folder yet.", style = RpaType.body, color = c.inkPrimary)
                        Spacer(Modifier.height(6.dp))
                        Text("Allow All files access to use Download, Documents, Pictures and other folders. KaivoFlow's own folder works without it.",
                            style = RpaType.secondary, color = c.inkSecondary)
                        Spacer(Modifier.height(14.dp))
                        RpaButton("Allow", browsing.onAllow, primary = true)
                    }
                    entries.isEmpty() -> Text(if (pickFolder) "No folders inside. Use this folder, or go up." else "This folder is empty.",
                        style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(24.dp))
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(entries, key = { it.path }) { f ->
                            Row(
                                Modifier.fillMaxWidth().clickable { if (f.isDirectory) dir = f else onPick(f.path) }.padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(if (f.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description, null, tint = if (f.isDirectory) c.royalGold else c.inkSecondary, modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = RpaType.body, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (f.isFile) Text(sizeText(f.length()), style = RpaType.caption, color = c.inkMuted)
                                }
                            }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            if (pickFolder) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
                    RpaButton("Use this folder", { onPick(dir.path) }, primary = true)
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
                        if (newName.isEmpty()) Text("Or type a new file name", style = RpaType.body, color = c.inkMuted)
                        BasicTextField(newName, { newName = it.replace("/", "") }, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold), modifier = Modifier.fillMaxWidth())
                    }
                    RpaButton("Use", { if (newName.isNotBlank() && allowed) onPick(File(dir, newName.trim()).path) }, primary = newName.isNotBlank())
                }
            }
        }
    }
}

private fun sizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.1f MB".format(bytes / 1024.0 / 1024)
}
