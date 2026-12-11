package com.kaivoflow.feature.browser.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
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
import androidx.compose.ui.draw.alpha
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

/**
 * The browser's own home: a search pill, the person's shortcuts and recent pages. Shown for new tabs and when
 * the homepage setting points here. Shortcuts are edited by long-pressing them.
 */
@Composable
internal fun StartPage(
    library: BrowserLibrary,
    incognito: Boolean,
    blockedAdsRules: Int,
    onSearchTap: () -> Unit,
    onOpen: (String) -> Unit,
    onRemoveShortcut: (String) -> Unit,
) {
    val colors = KaivoTheme.colors
    val motion = KaivoTheme.motionPolicy.animationsEnabled
    val shimmer = rememberInfiniteTransition(label = "start")
    val drift by shimmer.animateFloat(0f, 1f, infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Reverse), label = "drift")
    val accent = if (incognito) colors.imperialAmethyst else colors.royalGold
    var editing by remember { mutableStateOf<String?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvasVoid)
            .drawBehind {
                val d = if (motion) drift else 0.5f
                drawCircle(
                    Brush.radialGradient(listOf(accent.copy(alpha = 0.16f), accent.copy(alpha = 0f)), center = Offset(size.width * (0.2f + 0.6f * d), size.height * 0.18f), radius = size.width * 0.8f),
                    radius = size.width * 0.8f,
                    center = Offset(size.width * (0.2f + 0.6f * d), size.height * 0.18f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(colors.velvetRose.copy(alpha = 0.10f), colors.velvetRose.copy(alpha = 0f)), center = Offset(size.width * (0.9f - 0.5f * d), size.height * 0.55f), radius = size.width * 0.7f),
                    radius = size.width * 0.7f,
                    center = Offset(size.width * (0.9f - 0.5f * d), size.height * 0.55f),
                )
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(56.dp))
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
            Spacer(Modifier.height(28.dp))

            // Search pill (focuses the real address bar)
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(27.dp))
                    .background(colors.surfaceCard)
                    .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(27.dp))
                    .clickable(onClick = onSearchTap)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = accent)
                Spacer(Modifier.width(12.dp))
                Text("Search or type a web address", color = colors.inkMuted, style = MaterialTheme.typography.bodyLarge)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.Shield, null, tint = colors.statusSuccess, modifier = Modifier.size(14.dp))
                Text(
                    if (blockedAdsRules > 0) "Ad and tracker blocking on" else "Ad blocking off",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                )
            }

            Spacer(Modifier.height(28.dp))
            if (library.shortcuts.isNotEmpty()) {
                SectionLabel("Shortcuts")
                Spacer(Modifier.height(10.dp))
                library.shortcuts.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { s ->
                            ShortcutTile(
                                s,
                                editing = editing == s.url,
                                onClick = { if (editing != null) editing = null else onOpen(s.url) },
                                onLongClick = { editing = s.url },
                                onRemove = { onRemoveShortcut(s.url); editing = null },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Text(
                    "Long-press a shortcut to remove it. Add one from any page with Menu › Add to start page.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.alpha(0.8f),
                )
            }

            if (!incognito && library.history.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                SectionLabel("Recent")
                Spacer(Modifier.height(6.dp))
                library.history.distinctBy { it.url }.take(5).forEach { h ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onOpen(h.url) }.padding(horizontal = 6.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.History, null, tint = colors.inkMuted, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(h.title.ifBlank { h.url }, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(UrlResolver.hostOf(h.url).orEmpty(), color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                    }
                }
            }
            Spacer(Modifier.height(80.dp))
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
            LetterTile(item.title.ifBlank { UrlResolver.hostOf(item.url).orEmpty() }, size = 52)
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
