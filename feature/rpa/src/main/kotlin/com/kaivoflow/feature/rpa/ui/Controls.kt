package com.kaivoflow.feature.rpa.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.model.RpaValue

/**
 * A select field: the chosen option, a chevron, and a menu as wide as the field with the current choice ticked
 * (combo box).
 */
@Composable
fun <T> RpaDropdown(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val c = KaivoTheme.colors
    var open by remember { mutableStateOf(false) }
    var widthPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    Box(modifier) {
        Row(
            Modifier.then(if (compact) Modifier else Modifier.fillMaxWidth())
                .onSizeChanged { widthPx = it.width }
                .clip(RoundedCornerShape(12.dp))
                .background(c.surfaceCard)
                .border(1.dp, if (open) c.royalGold else c.hairline, RoundedCornerShape(12.dp))
                .clickable { open = true }
                .padding(start = 14.dp, end = 10.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label(selected), style = RpaType.body, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = if (compact) Modifier else Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.ExpandMore, null, tint = c.inkSecondary, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false },
            shape = RoundedCornerShape(14.dp), containerColor = c.surfaceElevated,
            modifier = Modifier.width(with(density) { maxOf(widthPx, 200).toDp() }).heightIn(max = 380.dp),
        ) {
            options.forEach { o ->
                val on = o == selected
                DropdownMenuItem(
                    text = { Text(label(o), style = RpaType.body, color = if (on) c.royalGold else c.inkPrimary) },
                    trailingIcon = { if (on) Icon(Icons.Rounded.Check, null, tint = c.royalGold, modifier = Modifier.size(18.dp)) },
                    onClick = { open = false; onPick(o) },
                    colors = MenuDefaults.itemColors(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/** One variable the picker can offer: its name and, when known, its current value. */
data class PickableVariable(val name: String, val value: RpaValue?, val section: String = "Flow")

/**
 * variable picker: title, search, then sections (Flow variables made by earlier steps) with
 * each variable's type and value. Picking one inserts it (the % signs are added for you).
 */
@Composable
fun VariablePickerDialog(variables: List<PickableVariable>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val c = KaivoTheme.colors
    var query by remember { mutableStateOf("") }
    RpaDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(0.92f).heightIn(max = 560.dp).clip(RoundedCornerShape(22.dp)).background(c.surfaceElevated).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("{x}", style = RpaType.heading, color = c.royalGold)
                Spacer(Modifier.width(10.dp))
                Text("Variables", style = RpaType.heading, color = c.inkPrimary)
            }
            Spacer(Modifier.size(12.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, tint = c.inkMuted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                BasicTextField(query, { query = it }, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold), modifier = Modifier.weight(1f),
                    decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search", style = RpaType.body, color = c.inkMuted); inner() } })
            }
            Spacer(Modifier.size(10.dp))
            val shown = variables.filter { query.isBlank() || it.name.contains(query, true) }
            if (shown.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("{x}", style = RpaType.heading, color = c.royalGold.copy(alpha = 0.7f))
                    Spacer(Modifier.size(6.dp))
                    Text(if (variables.isEmpty()) "You haven't created any flow variables" else "No variable matches", style = RpaType.secondary, color = c.inkSecondary)
                }
            } else LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                shown.groupBy { it.section }.forEach { (section, list) ->
                    item(key = "h:$section") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(section, style = RpaType.label, color = c.inkPrimary, modifier = Modifier.weight(1f))
                            Text("${list.size}", style = RpaType.caption, color = c.inkSecondary, modifier = Modifier.clip(RoundedCornerShape(50)).background(c.surfaceCard).padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                    }
                    items(list, key = { "v:" + it.name }) { v ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(v.name) }.padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(v.name, style = RpaType.bodyStrong, color = c.royalGold,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.royalGold.copy(alpha = 0.10f)).border(1.dp, c.royalGold.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                v.value?.let {
                                    Text(it.typeName, style = RpaType.caption, color = c.inkSecondary, maxLines = 1)
                                    Text(it.preview(40), style = RpaType.caption, color = c.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Picks an installed app: search by name, each row with the app's name and package. */
@Composable
fun AppPickerDialog(apps: List<AppInfo>, onPick: (AppInfo) -> Unit, onDismiss: () -> Unit) {
    val c = KaivoTheme.colors
    var query by remember { mutableStateOf("") }
    RpaDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(0.92f).heightIn(max = 600.dp).clip(RoundedCornerShape(22.dp)).background(c.surfaceElevated).padding(16.dp)) {
            Text("Choose an app", style = RpaType.heading, color = c.inkPrimary)
            Spacer(Modifier.size(12.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, tint = c.inkMuted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                BasicTextField(query, { query = it }, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold), modifier = Modifier.weight(1f),
                    decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search apps", style = RpaType.body, color = c.inkMuted); inner() } })
            }
            Spacer(Modifier.size(8.dp))
            val shown = apps.filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }
            if (apps.isEmpty()) Text("Loading apps…", style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(vertical = 20.dp))
            else LazyColumn {
                items(shown, key = { it.packageName }) { a ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(a) }.padding(horizontal = 10.dp, vertical = 10.dp)) {
                        Text(a.label, style = RpaType.bodyStrong, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(a.packageName, style = RpaType.caption, color = c.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The dialog footer's buttons: one shape and size everywhere. */
@Composable
fun RpaButton(text: String, onClick: () -> Unit, primary: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val c = KaivoTheme.colors
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
            .then(if (primary) Modifier.background(if (enabled) c.royalGold else c.royalGold.copy(alpha = 0.35f)) else Modifier.border(1.dp, c.hairline, RoundedCornerShape(12.dp)))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = RpaType.label, color = if (primary) Color.Black else c.inkPrimary, maxLines = 1, softWrap = false)
    }
}
