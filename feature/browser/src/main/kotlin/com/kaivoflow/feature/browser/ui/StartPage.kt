package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.key
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.Bookmark
import com.kaivoflow.core.browser.BrowserLibrary
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme

/** What the home page can do besides opening pages. */
internal class StartPageActions(
    val onSearchTap: () -> Unit,
    val onOpen: (String) -> Unit,
    val onOpenInNewTab: (String) -> Unit,
    val onRemoveShortcut: (String) -> Unit,
    val onRemoveRecent: (String) -> Unit,
    val onCopy: (String) -> Unit,
    val onOpenTabs: () -> Unit,
    val onOpenDownloads: () -> Unit,
    val onOpenHistory: () -> Unit,
    val onFreeMemory: () -> Unit,
    val onOpenReadLater: (com.kaivoflow.feature.browser.data.ReadLaterRow) -> Unit = {},
    val onAllReadLater: () -> Unit = {},
)

/**
 * The browser's own home: a search pill, a live monitor of what the browser is doing, the person's shortcuts and
 * recent pages. Shown for new tabs and when the homepage setting points here.
 */
@Composable
internal fun StartPage(
    library: BrowserLibrary,
    incognito: Boolean,
    blockedAdsRules: Int,
    monitor: MonitorData,
    actions: StartPageActions,
    readLater: List<com.kaivoflow.feature.browser.data.ReadLaterRow> = emptyList(),
) {
    val colors = KaivoTheme.colors
    val accent = if (incognito) colors.imperialAmethyst else colors.royalGold
    var editing by remember { mutableStateOf<String?>(null) }
    // The recents: one row per page, worked out once per change of the history (not on every frame).
    val recents = remember(library.history) { library.history.asSequence().distinctBy { it.url }.take(6).toList() }
    // A still glow (it used to drift forever, redrawing the page every frame).
    val glow = remember(accent) { accent.copy(alpha = 0.16f) }
    val rose = colors.velvetRose

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvasVoid)
            .drawBehind {
                drawCircle(Brush.radialGradient(listOf(glow, glow.copy(alpha = 0f)), center = Offset(size.width * 0.3f, size.height * 0.12f), radius = size.width * 0.8f), radius = size.width * 0.8f, center = Offset(size.width * 0.3f, size.height * 0.12f))
                drawCircle(Brush.radialGradient(listOf(rose.copy(alpha = 0.08f), rose.copy(alpha = 0f)), center = Offset(size.width * 0.85f, size.height * 0.6f), radius = size.width * 0.7f), radius = size.width * 0.7f, center = Offset(size.width * 0.85f, size.height * 0.6f))
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(36.dp))
            if (incognito) {
                Icon(Icons.Rounded.VisibilityOff, null, tint = accent, modifier = Modifier.size(44.dp))
                Spacer(Modifier.height(10.dp))
                Text("Private tab", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Pages you open here are not saved to history and use no disk cache. Downloads and bookmarks you make are still kept.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary, textAlign = TextAlign.Center,
                )
            } else {
                Text(
                    "Kaivo",
                    style = MaterialTheme.typography.displaySmall.copy(
                        brush = Brush.linearGradient(listOf(colors.royalGold, colors.velvetRose, colors.imperialAmethyst)),
                        letterSpacing = 1.sp,
                    ),
                    fontWeight = FontWeight.Black,
                )
                Text("BROWSER", style = MaterialTheme.typography.labelMedium, color = colors.inkMuted, letterSpacing = 6.sp)
            }
            Spacer(Modifier.height(22.dp))

            // Search pill (focuses the real address bar)
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(27.dp))
                    .background(colors.surfaceCard)
                    .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(27.dp))
                    .clickable(onClick = actions.onSearchTap)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = accent)
                Spacer(Modifier.width(12.dp))
                Text("Search or type a web address", color = colors.inkMuted, style = MaterialTheme.typography.bodyLarge)
            }

            // Shortcuts: one compact row that scrolls sideways.
            if (library.shortcuts.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    library.shortcuts.forEach { s ->
                        ShortcutTile(
                            s,
                            editing = editing == s.url,
                            onClick = { if (editing != null) editing = null else actions.onOpen(s.url) },
                            onLongClick = { editing = s.url },
                            onRemove = { actions.onRemoveShortcut(s.url); editing = null },
                            modifier = Modifier.width(72.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            MonitorCard(monitor, blockedAdsRules > 0, accent, actions)

            val unread = remember(readLater) { readLater.filter { !it.read } }
            if (!incognito && unread.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SectionLabel("Read later · ${unread.size} unread") }
                    Text(
                        "All", color = accent, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = actions.onAllReadLater).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                unread.take(3).forEach { r ->
                    key(r.url) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { actions.onOpenReadLater(r) }.padding(start = 6.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LetterTile(r.host.ifBlank { r.title }, size = 32)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.title, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(r.host + if (r.archive != null) " · offline copy" else "", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                        }
                    }
                }
            }

            if (!incognito && recents.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SectionLabel("Recent") }
                    Text(
                        "All history", color = accent, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = actions.onOpenHistory).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                recents.forEach { h -> key(h.url) { RecentRow(h.url, h.title, actions) } }
            }
            Spacer(Modifier.height(80.dp))
        }
    }
}

@Composable
private fun RecentRow(url: String, title: String, actions: StartPageActions) {
    val colors = KaivoTheme.colors
    var menu by remember { mutableStateOf(false) }
    val host = UrlResolver.hostOf(url).orEmpty()
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).combinedClickable(onClick = { actions.onOpen(url) }, onLongClick = { menu = true })
                .padding(start = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LetterTile(host.ifBlank { title }, size = 32)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title.ifBlank { url }, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(host, color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { actions.onRemoveRecent(url) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, "Remove from recent", tint = colors.inkMuted, modifier = Modifier.size(18.dp))
            }
        }
        DropdownMenu(menu, { menu = false }, modifier = Modifier.background(colors.surfaceElevated)) {
            MenuItem("Open", Icons.Rounded.History) { menu = false; actions.onOpen(url) }
            MenuItem("Open in new tab", Icons.Rounded.Add) { menu = false; actions.onOpenInNewTab(url) }
            MenuItem("Copy link", Icons.Rounded.Link) { menu = false; actions.onCopy(url) }
            MenuItem("Remove from history", Icons.Rounded.Delete) { menu = false; actions.onRemoveRecent(url) }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = KaivoTheme.colors.inkMuted,
        letterSpacing = 2.sp,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ShortcutTile(item: Bookmark, editing: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, onRemove: () -> Unit, modifier: Modifier) {
    val colors = KaivoTheme.colors
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            LetterTile(item.title.ifBlank { UrlResolver.hostOf(item.url).orEmpty() }, size = 46)
            if (editing) {
                Box(
                    Modifier.align(Alignment.TopEnd).size(22.dp).clip(RoundedCornerShape(11.dp)).background(colors.statusError).clickable(onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Close, "Remove", tint = colors.inkPrimary, modifier = Modifier.size(14.dp)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(item.title, color = colors.inkSecondary, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
    }
}
