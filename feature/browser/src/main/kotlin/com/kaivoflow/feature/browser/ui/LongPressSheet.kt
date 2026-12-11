package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kaivoflow.core.browser.LongPressItem
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.engine.HitInfo
import kotlin.math.roundToInt

internal fun LongPressItem.icon(): ImageVector = when (this) {
    LongPressItem.OpenInDownloadEditor -> Icons.Rounded.Download
    LongPressItem.Preview -> Icons.Rounded.Preview
    LongPressItem.PreviewNoImages -> Icons.Rounded.HideImage
    LongPressItem.HideElement -> Icons.Rounded.VisibilityOff
    LongPressItem.HideElementPanel -> Icons.Rounded.Layers
    LongPressItem.OpenInApp -> Icons.Rounded.Apps
    LongPressItem.OpenInNewTab -> Icons.Rounded.Tab
    LongPressItem.OpenInBackgroundTab -> Icons.AutoMirrored.Rounded.OpenInNew
    LongPressItem.OpenInPrivateTab -> Icons.Rounded.VisibilityOff
    LongPressItem.OpenInGroup -> Icons.Rounded.Workspaces
    LongPressItem.CopyLinkText -> Icons.Rounded.TextFields
    LongPressItem.CopyLink -> Icons.Rounded.Link
    LongPressItem.ShareLink -> Icons.Rounded.Share
    LongPressItem.DownloadVideo -> Icons.Rounded.Download
    LongPressItem.PlayVideoFullscreen -> Icons.Rounded.Fullscreen
    LongPressItem.CopyVideoLink -> Icons.Rounded.Movie
    LongPressItem.PreviewImage -> Icons.Rounded.Image
    LongPressItem.ViewImage -> Icons.Rounded.Image
    LongPressItem.DownloadImage -> Icons.Rounded.Download
    LongPressItem.SearchByImage -> Icons.Rounded.ImageSearch
    LongPressItem.CopyImageLink -> Icons.Rounded.ContentCopy
    LongPressItem.ShareImageLink -> Icons.Rounded.Share
    LongPressItem.ShareImage -> Icons.Rounded.Share
    LongPressItem.OpenInGoogleLens -> Icons.Rounded.Search
    LongPressItem.UnmaskMedia -> Icons.Rounded.Visibility
}

/** Which items make sense for what was pressed. */
internal fun LongPressItem.appliesTo(hit: HitInfo): Boolean = when (target) {
    LongPressItem.Target.Link -> hit.linkUrl != null
    LongPressItem.Target.Image -> hit.imageUrl != null
    LongPressItem.Target.Video -> hit.hasVideo || hit.videoUrl != null
    LongPressItem.Target.Media -> hit.masked
    LongPressItem.Target.Any -> hit.chain.isNotEmpty()
}

/** Long-press on a link, image or video: the person's own ordered menu, with a gear to edit it. */
@Composable
internal fun LongPressSheetContent(
    hit: HitInfo,
    items: List<Pair<LongPressItem, Boolean>>,
    onAction: (LongPressItem) -> Unit,
    onEdit: () -> Unit,
) {
    val colors = KaivoTheme.colors
    val shown = items.filter { (item, visible) -> visible && item.appliesTo(hit) }.map { it.first }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val title = when {
                    hit.hasVideo -> "Video"
                    hit.linkUrl != null && hit.imageUrl != null -> "Image link"
                    hit.linkUrl != null -> hit.linkText?.takeIf { it.isNotBlank() } ?: "Link"
                    hit.imageUrl != null -> "Image"
                    else -> "Element"
                }
                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(
                    (hit.linkUrl ?: hit.videoUrl ?: hit.imageUrl ?: hit.pageUrl).orEmpty().let { if (it.startsWith("data:")) "Embedded image" else it },
                    style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            BrowserIconButton(Icons.Rounded.Settings, "Choose and reorder these items", onEdit, tint = colors.inkSecondary)
        }
        Spacer(Modifier.height(4.dp))
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (shown.isEmpty()) {
                Text("Nothing to do here. Tap the gear to show more items.", color = colors.inkSecondary, modifier = Modifier.padding(20.dp))
            }
            shown.forEach { item -> ActionRow(item.icon(), item.label, { onAction(item) }) }
        }
    }
}

/**
 * "Select/Reorder menu items": tick what shows, drag the handle to reorder. Reset, Cancel, Save.
 */
@Composable
internal fun LongPressEditorContent(
    items: List<Pair<LongPressItem, Boolean>>,
    onSave: (order: List<LongPressItem>, hidden: Set<LongPressItem>) -> Unit,
    onReset: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = KaivoTheme.colors
    val order = remember { mutableStateListOf<LongPressItem>().apply { addAll(items.map { it.first }) } }
    val hidden = remember { mutableStateListOf<LongPressItem>().apply { addAll(items.filter { !it.second }.map { it.first }) } }
    var query by remember { mutableStateOf("") }
    var draggingItem by remember { mutableStateOf<LongPressItem?>(null) }
    var dragDy by remember { mutableStateOf(0f) }
    val rowHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() }
    val listState = rememberLazyListState()

    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding()) {
        SheetTitle("Select/Reorder menu items", "Tick what the long-press menu shows; drag ≡ to change the order")
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceCard).padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, tint = colors.inkMuted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            BasicTextField(query, { query = it }, singleLine = true, textStyle = TextStyle(color = colors.inkPrimary, fontSize = 15.sp), cursorBrush = SolidColor(colors.royalGold), modifier = Modifier.weight(1f),
                decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search…", color = colors.inkMuted, fontSize = 15.sp); inner() } })
            if (query.isNotEmpty()) Icon(Icons.Rounded.Close, null, tint = colors.inkMuted, modifier = Modifier.size(18.dp).clickable { query = "" })
        }
        val visible = order.filter { query.isBlank() || it.label.contains(query, ignoreCase = true) }
        LazyColumn(Modifier.weight(1f), state = listState) {
            itemsIndexed(visible, key = { _, it -> it.name }) { _, item ->
                val isDragging = draggingItem == item
                val checked = item !in hidden
                Row(
                    Modifier
                        .then(if (isDragging) Modifier else Modifier.animateItem())
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer { if (isDragging) { translationY = dragDy; shadowElevation = 16f } }
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                        .fillMaxWidth()
                        .height(58.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isDragging) colors.surfaceElevated else colors.surfaceCard)
                        .border(1.dp, if (isDragging) colors.royalGold else colors.hairline, RoundedCornerShape(14.dp))
                        .clickable { if (checked) hidden += item else hidden -= item }
                        .padding(start = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked, { on -> if (on) hidden -= item else hidden += item },
                        colors = CheckboxDefaults.colors(checkedColor = colors.royalGold, checkmarkColor = Color.Black, uncheckedColor = colors.inkSecondary))
                    Icon(item.icon(), null, tint = colors.inkSecondary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(item.label, color = colors.inkPrimary, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Drag handle: moves the row; reordering is disabled while searching.
                    Box(
                        Modifier.size(48.dp).pointerInput(item, query) {
                            if (query.isNotBlank()) return@pointerInput
                            detectVerticalDragGestures(
                                onDragStart = { draggingItem = item; dragDy = 0f },
                                onVerticalDrag = { change, amount ->
                                    change.consume()
                                    dragDy += amount
                                    val from = order.indexOf(item)
                                    val steps = (dragDy / rowHeightPx).roundToInt()
                                    if (steps != 0) {
                                        val to = (from + steps).coerceIn(0, order.lastIndex)
                                        if (to != from) {
                                            order.add(to, order.removeAt(from))
                                            dragDy -= (to - from) * rowHeightPx
                                        }
                                    }
                                },
                                onDragEnd = { draggingItem = null; dragDy = 0f },
                                onDragCancel = { draggingItem = null; dragDy = 0f },
                            )
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.DragHandle, "Drag to reorder", tint = colors.inkPrimary) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("RESET", color = colors.royalGold, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onReset).padding(12.dp))
            Spacer(Modifier.weight(1f))
            Text("CANCEL", color = colors.inkSecondary, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onCancel).padding(12.dp))
            Text("SAVE", color = Color.Black, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(colors.royalGold).clickable { onSave(order.toList(), hidden.toSet()) }.padding(horizontal = 20.dp, vertical = 12.dp))
        }
    }
}

/** "Hide element (choose)": pick how much of the page to hide, from the tapped element out to its parents. */
@Composable
internal fun HideElementSheetContent(hit: HitInfo, onHide: (String) -> Unit) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
        SheetTitle("Hide element", "Choose what to hide on ${UrlResolver.hostOf(hit.pageUrl) ?: "this site"}. It stays hidden next time.")
        hit.chain.forEachIndexed { i, el ->
            ActionRow(
                Icons.Rounded.VisibilityOff,
                if (i == 0) "This element (${el.tag})" else "Parent ${i} (${el.tag})",
                { onHide(el.selector) },
                subtitle = "${el.selector}  ·  ${el.width}×${el.height}",
            )
        }
    }
}
