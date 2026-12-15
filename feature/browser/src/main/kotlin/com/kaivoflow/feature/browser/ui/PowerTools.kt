package com.kaivoflow.feature.browser.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.PageWatch
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme

/** The bar between the two split-screen pages: which page is below, move the address bar there, or close it. */
@Composable
internal fun SplitDivider(title: String, onSwap: () -> Unit, onClose: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().background(colors.surfaceAtelier).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 28.dp, height = 4.dp).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.6f)))
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(
            Icons.Rounded.SwapVert, "Use the address bar for the lower page", tint = colors.royalGold,
            modifier = Modifier.clip(CircleShape).clickable(onClick = onSwap).padding(8.dp).size(20.dp),
        )
        Icon(
            Icons.Rounded.Close, "Close split screen", tint = colors.inkSecondary,
            modifier = Modifier.clip(CircleShape).clickable(onClick = onClose).padding(8.dp).size(20.dp),
        )
    }
}

internal class WatchActions(
    val add: (focus: String, everyMinutes: Int) -> Unit,
    val remove: (String) -> Unit,
    val open: (String) -> Unit,
    val checkNow: () -> Unit,
)

/** Page monitor: watch the open page, and the list of watched pages with what changed last. */
@Composable
internal fun WatchesContent(pageUrl: String?, pageTitle: String, watches: List<PageWatch>, actions: WatchActions) {
    val colors = KaivoTheme.colors
    var focus by remember { mutableStateOf("") }
    var every by remember { mutableIntStateOf(60) }
    val canWatch = pageUrl?.startsWith("http") == true
    val already = watches.any { it.url == pageUrl && it.focus == focus.trim() }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
        SheetTitle("Page monitor", "Get a notification when a page changes: prices, results, stock") {
            if (watches.isNotEmpty()) Icon(
                Icons.Rounded.Refresh, "Check all now", tint = colors.royalGold,
                modifier = Modifier.clip(CircleShape).clickable(onClick = actions.checkNow).padding(8.dp).size(22.dp),
            )
        }
        if (canWatch) Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(18.dp))
                .background(colors.surfaceCard).border(1.dp, colors.royalGold.copy(alpha = 0.25f), RoundedCornerShape(18.dp)).padding(14.dp),
        ) {
            Text(pageTitle.ifBlank { UrlResolver.hostOf(pageUrl) ?: "This page" }, style = MaterialTheme.typography.titleSmall, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(UrlResolver.hostOf(pageUrl) ?: "", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
            Spacer(Modifier.size(10.dp))
            Text("Only watch near this text (optional)", style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
            BasicTextField(
                value = focus, onValueChange = { focus = it.take(80) }, singleLine = true,
                textStyle = TextStyle(color = colors.inkPrimary, fontSize = 14.sp), cursorBrush = SolidColor(colors.royalGold),
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(12.dp)).background(colors.surfaceAtelier).padding(horizontal = 12.dp, vertical = 10.dp)
                    .semantics { contentDescription = "Text to watch" },
                decorationBox = { inner -> Box { if (focus.isEmpty()) Text("e.g. Price, In stock, Results", color = colors.inkMuted, fontSize = 14.sp); inner() } },
            )
            Spacer(Modifier.size(10.dp))
            Text("Check every", style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15 to "15 min", 60 to "1 hour", 360 to "6 hours", 1440 to "Daily").forEach { (m, label) ->
                    val on = every == m
                    Text(
                        label, style = MaterialTheme.typography.labelLarge, color = if (on) colors.canvasVoid else colors.inkPrimary,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) colors.royalGold else colors.surfaceAtelier).clickable { every = m }.padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
            }
            Spacer(Modifier.size(12.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (already) colors.surfaceAtelier else colors.royalGold)
                    .clickable(enabled = !already) { actions.add(focus, every); focus = "" }.padding(12.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.NotificationsActive, null, tint = if (already) colors.inkMuted else colors.canvasVoid, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (already) "Already watching" else "Watch this page", style = MaterialTheme.typography.labelLarge, color = if (already) colors.inkMuted else colors.canvasVoid)
            }
        }
        if (watches.isEmpty()) {
            Text("Nothing watched yet. Checks run in the background on Wi-Fi or data, about as often as you choose.", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, modifier = Modifier.padding(20.dp))
            return@Column
        }
        SectionDivider("Watching ${watches.size}")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(watches.sortedByDescending { it.changedAt }, key = { it.id }) { w ->
                Row(Modifier.fillMaxWidth().clickable { actions.open(w.url) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(when { w.error.isNotEmpty() -> colors.statusWarning; w.unseen -> colors.royalGold; else -> colors.inkMuted.copy(alpha = 0.4f) }))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(w.title, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = buildString {
                            append(UrlResolver.hostOf(w.url) ?: w.url)
                            if (w.focus.isNotEmpty()) append(" · near \"${w.focus}\"")
                            append(" · every ").append(if (w.everyMinutes >= 60) "${w.everyMinutes / 60} h" else "${w.everyMinutes} min")
                        }
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val status = when {
                            w.error.isNotEmpty() -> w.error
                            w.changedAt > 0 -> "Changed ${DateUtils.getRelativeTimeSpanString(w.changedAt)}: ${w.lastChange}"
                            w.lastChecked > 0 -> "No change · checked ${DateUtils.getRelativeTimeSpanString(w.lastChecked)}"
                            else -> "Waiting for the first check…"
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall, color = if (w.error.isNotEmpty()) colors.statusWarning else if (w.unseen) colors.royalGold else colors.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(
                        Icons.Rounded.Delete, "Stop watching ${w.title}", tint = colors.inkMuted,
                        modifier = Modifier.clip(CircleShape).clickable { actions.remove(w.id) }.padding(8.dp).size(20.dp),
                    )
                }
            }
        }
    }
}
