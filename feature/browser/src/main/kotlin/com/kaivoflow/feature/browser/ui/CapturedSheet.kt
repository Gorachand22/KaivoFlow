package com.kaivoflow.feature.browser.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.automirrored.rounded.Sort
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.CaptureFilter
import com.kaivoflow.core.browser.CapturedMedia
import com.kaivoflow.core.browser.MediaSniffer
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.staggeredEntrance

/**
 * Files found on the page. One tap downloads (through the editor unless skipped in settings); the three-dot
 * menu previews, copies, shares or removes. Filter by kind, name and size.
 */
@Composable
internal fun CapturedSheetContent(
    items: List<CapturedMedia>,
    totalCount: Int,
    filter: CaptureFilter,
    allResources: Boolean,
    sort: com.kaivoflow.core.browser.CaptureSort,
    onSort: (com.kaivoflow.core.browser.CaptureSort) -> Unit,
    onGrabPage: () -> Unit,
    onFilter: (CaptureFilter) -> Unit,
    onDownload: (CapturedMedia) -> Unit,
    onDownloadAll: (List<CapturedMedia>) -> Unit,
    onPreview: (CapturedMedia) -> Unit,
    onCopy: (CapturedMedia) -> Unit,
    onShare: (CapturedMedia) -> Unit,
    onRemove: (CapturedMedia) -> Unit,
    onClearAll: () -> Unit,
    onBear: () -> Unit = {},
    onHawk: () -> Unit = {},
) {
    val colors = KaivoTheme.colors
    var showFilter by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val selected = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val selecting = selected.isNotEmpty()
    val sorted = sort.apply(items)

    Column(Modifier.fillMaxWidth().fillMaxHeight(0.86f).navigationBarsPadding()) {
        SheetTitle(
            if (allResources) "Page resources" else "Files found",
            if (totalCount == 0) "Play a video or open a file on the page and it shows up here" else "$totalCount on this page" + if (items.size != totalCount) " · ${items.size} shown" else "",
        ) {
            BrowserIconButton(Icons.Rounded.Radar, "Find all files on this page", onGrabPage)
            Box {
                BrowserIconButton(Icons.AutoMirrored.Rounded.Sort, "Sort: ${sort.label}", { sortMenu = true }, tint = if (sort != com.kaivoflow.core.browser.CaptureSort.Default) colors.royalGold else colors.inkPrimary)
                DropdownMenu(sortMenu, { sortMenu = false }, modifier = Modifier.background(colors.surfaceElevated)) {
                    com.kaivoflow.core.browser.CaptureSort.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label, color = if (s == sort) colors.royalGold else colors.inkPrimary, fontWeight = if (s == sort) FontWeight.Bold else FontWeight.Normal) },
                            onClick = { sortMenu = false; onSort(s) },
                        )
                    }
                }
            }
            BrowserIconButton(Icons.Rounded.FilterList, "Filter", { showFilter = !showFilter }, tint = if (filter.isActive) colors.royalGold else colors.inkPrimary)
        }
        // When the list misses the video: Bear asks yt-dlp, Hawk records what the player plays.
        if (!allResources) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HelperChip("🐻", "Bear", "Find with yt-dlp", onBear, Modifier.weight(1f))
            HelperChip("🦅", "Hawk", "Record the playing video", onHawk, Modifier.weight(1f))
        }
        // Instagram, Facebook and YouTube send the picture and the sound as separate files: say so before a silent download.
        if (!allResources && items.any { MediaSniffer.splitTracksHost(it.url) }) {
            Text(
                "This site sends picture and sound as separate files, so these may be silent or sound only. For one file with sound, tap 🐻 Bear.",
                color = colors.inkSecondary, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                    .background(colors.imperialAmethyst.copy(alpha = 0.15f)).clickable(onClick = onBear).padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        AnimatedVisibility(items.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Checkbox(
                    checked = selecting && selected.size == items.size,
                    onCheckedChange = { all -> selected.clear(); if (all) selected.addAll(items.map { it.url }) },
                    colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = colors.royalGold, checkmarkColor = Color.Black, uncheckedColor = colors.inkSecondary),
                )
                Text(if (selecting) "${selected.size} selected" else "Select all", color = colors.inkSecondary, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.weight(1f))
                Text("Sorted: ${sort.label}", color = colors.inkMuted, style = MaterialTheme.typography.labelMedium)
            }
        }

        // Kind chips
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val all = filter.kinds.size == MediaKind.entries.size
            Pill("All", all, { onFilter(filter.copy(kinds = MediaKind.entries.toSet())) })
            listOf(MediaKind.Video, MediaKind.Audio, MediaKind.Stream, MediaKind.Image, MediaKind.Document, MediaKind.Archive, MediaKind.Subtitle, MediaKind.App).forEach { kind ->
                val only = !all && filter.kinds == setOf(kind)
                Pill(kind.label.substringBefore(' '), only, { onFilter(filter.copy(kinds = if (only) MediaKind.entries.toSet() else setOf(kind))) }, icon = kind.icon(), accent = kind.accent())
            }
        }

        AnimatedVisibility(showFilter) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(16.dp)).padding(12.dp)) {
                FilterField("Name contains", filter.nameContains) { onFilter(filter.copy(nameContains = it)) }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterField("Min size (KB)", filter.minSizeKb.takeIf { it > 0 }?.toString().orEmpty(), Modifier.weight(1f)) { onFilter(filter.copy(minSizeKb = it.toLongOrNull() ?: 0)) }
                    FilterField("Max size (KB)", filter.maxSizeKb.takeIf { it > 0 }?.toString().orEmpty(), Modifier.weight(1f)) { onFilter(filter.copy(maxSizeKb = it.toLongOrNull() ?: 0)) }
                }
                Spacer(Modifier.height(8.dp))
                Text("Reset filter", color = colors.royalGold, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onFilter(CaptureFilter()) }.padding(6.dp))
            }
        }

        if (items.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Icon(Icons.Rounded.Radar, null, tint = colors.inkMuted, modifier = Modifier.size(52.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (totalCount == 0) "Nothing found yet" else "Nothing matches the filter",
                        style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "The browser listens for videos, music, documents and other files while pages load. Start playback to reveal hidden streams.",
                        style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            val played = remember { mutableSetOf<Any>() }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(sorted, key = { _, m -> m.url }) { index, media ->
                    Box(Modifier.animateItem().staggeredEntrance(index = index, key = media.url, played = played)) {
                        CapturedRow(
                            media,
                            selected = media.url in selected,
                            selecting = selecting,
                            onToggle = { if (media.url in selected) selected.remove(media.url) else selected.add(media.url) },
                            onDownload, onPreview, onCopy, onShare, onRemove,
                        )
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Clear all", color = colors.inkSecondary, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = totalCount > 0, onClick = onClearAll).padding(10.dp))
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(24.dp)).background(if (items.isNotEmpty()) colors.royalGold else colors.surfaceElevated).clickable(enabled = items.isNotEmpty()) { onDownloadAll(if (selecting) sorted.filter { it.url in selected } else sorted) }.padding(horizontal = 18.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Download, null, tint = if (items.isNotEmpty()) Color.Black else colors.inkMuted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (selecting) "Download selected (${selected.size})" else if (items.size > 1) "Download all (${items.size})" else "Download", color = if (items.isNotEmpty()) Color.Black else colors.inkMuted, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CapturedRow(
    media: CapturedMedia,
    selected: Boolean,
    selecting: Boolean,
    onToggle: () -> Unit,
    onDownload: (CapturedMedia) -> Unit,
    onPreview: (CapturedMedia) -> Unit,
    onCopy: (CapturedMedia) -> Unit,
    onShare: (CapturedMedia) -> Unit,
    onRemove: (CapturedMedia) -> Unit,
) {
    val colors = KaivoTheme.colors
    val accent = media.kind.accent()
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surfaceCard)
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.royalGold else colors.hairline, RoundedCornerShape(18.dp))
            .combinedClickable(onClick = { if (selecting) onToggle() else onDownload(media) }, onLongClick = onToggle)
            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            androidx.compose.material3.Checkbox(selected, { onToggle() }, colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = colors.royalGold, checkmarkColor = Color.Black, uncheckedColor = colors.inkSecondary))
        }
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(media.kind.icon(), null, tint = accent, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(media.fileName, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatBytes(media.sizeBytes), style = MaterialTheme.typography.labelMedium, color = accent)
                Text("  ·  ", color = colors.inkMuted, fontSize = 11.sp)
                Text(UrlResolver.hostOf(media.url).orEmpty(), style = MaterialTheme.typography.labelMedium, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        BrowserIconButton(Icons.Rounded.Download, "Download", { onDownload(media) }, tint = colors.royalGold, size = 40)
        Box {
            BrowserIconButton(Icons.Rounded.MoreVert, "More", { menu = true }, size = 40, tint = colors.inkSecondary)
            DropdownMenu(menu, { menu = false }, modifier = Modifier.background(colors.surfaceElevated)) {
                MenuItem("Preview", Icons.Rounded.PlayCircle) { menu = false; onPreview(media) }
                MenuItem("Copy link", Icons.Rounded.ContentCopy) { menu = false; onCopy(media) }
                MenuItem("Share link", Icons.Rounded.Share) { menu = false; onShare(media) }
                MenuItem("Remove", Icons.Rounded.Delete) { menu = false; onRemove(media) }
            }
        }
    }
}

@Composable
internal fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, color = KaivoTheme.colors.inkPrimary) },
        leadingIcon = { Icon(icon, null, tint = KaivoTheme.colors.inkSecondary) },
        onClick = onClick,
    )
}

@Composable
private fun FilterField(label: String, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val colors = KaivoTheme.colors
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceElevated).padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, tint = colors.inkMuted, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(color = colors.inkPrimary, fontSize = 14.sp), cursorBrush = SolidColor(colors.royalGold), modifier = Modifier.fillMaxWidth())
        }
    }
}


/** One of the two helpers shown above the list when a video is not caught directly. */
@Composable
private fun HelperChip(emoji: String, title: String, subtitle: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(16.dp)).background(colors.surfaceCard.copy(alpha = 0.72f))
            .border(1.dp, colors.royalGold.copy(alpha = 0.35f), RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(emoji, fontSize = 22.sp)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, color = colors.inkPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            Text(subtitle, color = colors.inkMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
