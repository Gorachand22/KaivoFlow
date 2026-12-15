package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kaivoflow.core.browser.BrowserTab
import com.kaivoflow.core.browser.TabGroup
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.PageState
import kotlin.math.roundToInt

/**
 * Chrome's tab-group bar: while the showing tab is in a group, the group's tabs sit at the bottom as icons.
 * Tap one to switch, tap the showing one's ✕ to close it, + opens a tab in the group, ^ shows the whole group.
 * Hold an icon and slide it left or right to reorder.
 */
@Composable
internal fun TabGroupBar(
    group: TabGroup,
    members: List<BrowserTab>,
    selectedId: String?,
    pages: Map<String, PageState>,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onNew: () -> Unit,
    onShowAll: () -> Unit,
    onMove: (tabId: String, targetId: String, after: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KaivoTheme.colors
    val tint = group.color.color()
    val haptics = LocalHapticFeedback.current
    val step = with(LocalDensity.current) { 50.dp.toPx() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragX by remember { mutableFloatStateOf(0f) }

    Row(
        modifier.fillMaxWidth().height(54.dp).background(colors.surfaceAtelier).padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(tint))
        // Keep the showing tab in view: in a big group it was often scrolled off the bar.
        val scroll = rememberScrollState()
        val selectedIndex = members.indexOfFirst { it.id == selectedId }
        androidx.compose.runtime.LaunchedEffect(selectedIndex, members.size) {
            if (selectedIndex >= 0) {
                val target = (selectedIndex * step - (scroll.viewportSize - step) / 2f).roundToInt()
                scroll.animateScrollTo(target.coerceIn(0, scroll.maxValue.coerceAtLeast(0)))
            }
        }
        Row(
            Modifier.weight(1f).horizontalScroll(scroll, enabled = dragging == null).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            members.forEachIndexed { index, t ->
                val selected = t.id == selectedId
                val isDragged = t.id == dragging
                val host = UrlResolver.hostOf(pages[t.id]?.url ?: t.url) ?: "Kaivo"
                Box(
                    Modifier
                        .size(44.dp)
                        .zIndex(if (isDragged) 5f else 0f)
                        .offset { IntOffset(if (isDragged) dragX.roundToInt() else 0, 0) }
                        .graphicsLayer { if (isDragged) { scaleX = 1.15f; scaleY = 1.15f } }
                        .pointerInput(t.id, members.size) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); dragging = t.id; dragX = 0f },
                                onDrag = { change, amount -> change.consume(); dragX += amount.x },
                                onDragEnd = {
                                    val shift = (dragX / step).roundToInt()
                                    val target = (index + shift).coerceIn(0, members.lastIndex)
                                    if (target != index) onMove(t.id, members[target].id, target > index)
                                    dragging = null; dragX = 0f
                                },
                                onDragCancel = { dragging = null; dragX = 0f },
                            )
                        }
                        .clip(CircleShape)
                        .background(if (selected) tint.copy(alpha = 0.22f) else colors.surfaceCard)
                        .border(if (selected) 2.dp else 0.dp, if (selected) tint else Color.Transparent, CircleShape)
                        .clickable { if (selected) onClose(t.id) else onSelect(t.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Favicon(pages[t.id], host, size = 22)
                    if (selected) {
                        Box(Modifier.align(Alignment.TopEnd).size(16.dp).clip(CircleShape).background(tint), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Close, "Close this tab", tint = Color.Black, modifier = Modifier.size(11.dp))
                        }
                    }
                }
            }
        }
        BrowserIconButton(Icons.Rounded.Add, "New tab in this group", onNew, size = 42, tint = tint)
        Spacer(Modifier.width(2.dp))
        BrowserIconButton(Icons.Rounded.KeyboardArrowUp, "Show the whole group", onShowAll, size = 42, tint = colors.inkSecondary)
    }
}
