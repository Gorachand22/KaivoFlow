package com.kaivoflow.feature.rpa.panels

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.feature.rpa.ui.IconBadge
import com.kaivoflow.feature.rpa.ui.Tag
import com.kaivoflow.feature.rpa.ui.groupAccent

/**
 * Actions pane: search, All / Favorites, groups that fold open (with subgroups). Tap an action
 * to add it after the selected step; hold and drag it onto the workspace to place it exactly.
 */
@Composable
fun ActionsPanel(
    onAdd: (ActionSpec) -> Unit,
    onDragStart: (ActionSpec, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    val c = KaivoTheme.colors
    var query by rememberSaveable { mutableStateOf("") }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var favorites by rememberSaveable { mutableStateOf(setOf<String>()) }
    var open by rememberSaveable { mutableStateOf(setOf("Variables")) }

    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp).clip(RoundedCornerShape(50)).background(c.surfaceCard).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, tint = c.inkMuted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            BasicTextField(query, { query = it }, singleLine = true, textStyle = TextStyle(color = c.inkPrimary, fontSize = 15.sp), cursorBrush = SolidColor(c.royalGold), modifier = Modifier.weight(1f),
                decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search actions", color = c.inkMuted, fontSize = 15.sp); inner() } })
        }
        Row(Modifier.padding(horizontal = 14.dp)) {
            FilterChip("All", !favoritesOnly) { favoritesOnly = false }
            Spacer(Modifier.width(8.dp))
            FilterChip("Favorites", favoritesOnly) { favoritesOnly = true }
        }
        Spacer(Modifier.size(4.dp))

        val searching = query.isNotBlank() || favoritesOnly
        LazyColumn(contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 24.dp)) {
            if (searching) {
                val found = RpaCatalog.search(query).filter { !favoritesOnly || it.spec.id in favorites }
                if (found.isEmpty()) item { Text(if (favoritesOnly) "Star an action to keep it here." else "No action matches \"$query\".", color = c.inkMuted, modifier = Modifier.padding(16.dp)) }
                items(found, key = { it.spec.id }) { a ->
                    ActionItem(a.spec, a.spec.id in favorites, { favorites = if (a.spec.id in favorites) favorites - a.spec.id else favorites + a.spec.id }, onAdd, onDragStart, onDrag, onDragEnd, onDragCancel, showGroup = true)
                }
            } else {
                RpaCatalog.groups.forEach { g ->
                    item(key = "g:" + g.name) {
                        val expanded = g.name in open
                        val arrow by animateFloatAsState(if (expanded) 90f else 0f, label = "arrow")
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = g.ready) { open = if (expanded) open - g.name else open + g.name }.padding(horizontal = 8.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.ChevronRight, null, tint = if (g.ready) c.inkSecondary else c.inkMuted.copy(alpha = 0.4f), modifier = Modifier.size(18.dp).rotate(arrow))
                            Spacer(Modifier.width(6.dp))
                            IconBadge(g.icon, if (g.ready) groupAccent(g.name) else c.inkMuted.copy(alpha = 0.5f), 26)
                            Spacer(Modifier.width(10.dp))
                            Text(g.name, color = if (g.ready) c.inkPrimary else c.inkMuted, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            if (g.ready) Tag("${RpaCatalog.inGroup(g.name).size}", c.royalGold) else Tag("soon", c.inkMuted)
                        }
                    }
                    if (g.name in open && g.ready) {
                        val inGroup = RpaCatalog.inGroup(g.name)
                        val top = inGroup.filter { it.spec.subgroup == null }
                        items(top, key = { it.spec.id }) { a ->
                            ActionItem(a.spec, a.spec.id in favorites, { favorites = if (a.spec.id in favorites) favorites - a.spec.id else favorites + a.spec.id }, onAdd, onDragStart, onDrag, onDragEnd, onDragCancel)
                        }
                        inGroup.mapNotNull { it.spec.subgroup }.distinct().forEach { sub ->
                            val key = g.name + "/" + sub
                            item(key = "s:$key") {
                                val expanded = key in open
                                val arrow by animateFloatAsState(if (expanded) 90f else 0f, label = "arrow2")
                                Row(Modifier.fillMaxWidth().padding(start = 28.dp).clip(RoundedCornerShape(12.dp)).clickable { open = if (expanded) open - key else open + key }.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.ChevronRight, null, tint = c.inkSecondary, modifier = Modifier.size(18.dp).rotate(arrow))
                                    Spacer(Modifier.width(6.dp))
                                    Text(sub, color = c.inkPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                    Tag("${inGroup.count { it.spec.subgroup == sub }}", c.inkSecondary)
                                }
                            }
                            if (key in open) items(inGroup.filter { it.spec.subgroup == sub }, key = { it.spec.id }) { a ->
                                Box(Modifier.padding(start = 20.dp)) {
                                    ActionItem(a.spec, a.spec.id in favorites, { favorites = if (a.spec.id in favorites) favorites - a.spec.id else favorites + a.spec.id }, onAdd, onDragStart, onDrag, onDragEnd, onDragCancel)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChip(label: String, on: Boolean, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Text(label, color = if (on) c.royalGold else c.inkSecondary, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, fontSize = 13.sp,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) c.royalGold.copy(alpha = 0.14f) else c.surfaceCard).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp))
}

@Composable
private fun ActionItem(
    spec: ActionSpec, favorite: Boolean, onFavorite: () -> Unit,
    onAdd: (ActionSpec) -> Unit, onDragStart: (ActionSpec, Offset) -> Unit, onDrag: (Offset) -> Unit, onDragEnd: () -> Unit, onDragCancel: () -> Unit,
    showGroup: Boolean = false,
) {
    val c = KaivoTheme.colors
    var bounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp)
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(spec.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { o -> onDragStart(spec, bounds.topLeft + o) },
                    onDrag = { ch, amount -> ch.consume(); onDrag(amount) },
                    onDragEnd = onDragEnd, onDragCancel = onDragCancel,
                )
            }
            .clickable { onAdd(spec) }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(spec.icon, groupAccent(spec.group), 28)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(spec.name, color = c.inkPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (showGroup) listOfNotNull(spec.group, spec.subgroup).joinToString(" › ") else spec.description, color = c.inkMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Favorite", tint = if (favorite) c.royalGold else c.inkMuted, modifier = Modifier.size(34.dp).clip(RoundedCornerShape(50)).clickable(onClick = onFavorite).padding(8.dp))
        Icon(Icons.Rounded.DragIndicator, null, tint = c.inkMuted.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
    }
}
