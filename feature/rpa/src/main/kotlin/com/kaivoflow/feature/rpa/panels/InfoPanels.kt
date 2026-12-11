package com.kaivoflow.feature.rpa.panels

import com.kaivoflow.feature.rpa.ui.RpaDialog
import com.kaivoflow.feature.rpa.ui.RpaType

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.data.JsonCodec
import com.kaivoflow.core.rpa.model.FlowVariable
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.feature.rpa.TestResult
import com.kaivoflow.feature.rpa.ui.EmptyHint
import com.kaivoflow.feature.rpa.ui.SectionLabel
import com.kaivoflow.feature.rpa.ui.Tag
import com.kaivoflow.feature.rpa.ui.preview

/**
 * Variables pane: every flow variable with its type and current value. Variables the last step
 * changed flash gold; tap one to open the value viewer (text, list, data table or custom object).
 */
@Composable
fun VariablesPanel(
    values: Map<String, RpaValue>,
    changed: Set<String>,
    flowVariables: List<String>,
    onClear: () -> Unit,
    /** The flow's input and output variables (Input / Output sections). */
    io: List<FlowVariable> = emptyList(),
    onSaveIo: (FlowVariable, String?) -> Boolean = { _, _ -> false },
    onDeleteIo: (String) -> Unit = {},
) {
    val c = KaivoTheme.colors
    var viewing by remember { mutableStateOf<Pair<String, RpaValue>?>(null) }
    var editingIo by remember { mutableStateOf<Pair<FlowVariable?, FlowVariable.Direction>?>(null) }
    val ioNames = io.map { it.name }.toSet()
    val names = (flowVariables + values.keys).distinct().filter { it !in ioNames }
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
        FlowVariable.Direction.entries.forEach { direction ->
            val list = io.filter { it.direction == direction }
            item(key = "io:$direction") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("${direction.name}  ${list.size}", Modifier.weight(1f))
                    Text("+ Add", color = c.royalGold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { editingIo = null to direction }.padding(horizontal = 8.dp, vertical = 6.dp))
                }
            }
            items(list, key = { "io:" + it.name }) { v ->
                val value = values[v.name]
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(c.surfaceCard)
                        .clickable { editingIo = v to v.direction }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (direction == FlowVariable.Direction.Input) "in" else "out", color = c.royalGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(v.name, color = c.inkPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        val detail = when {
                            v.sensitive -> "Sensitive"
                            value != null -> value.preview()
                            v.defaultValue.isNotEmpty() -> "Default: ${v.defaultValue}"
                            else -> v.description.ifBlank { "No default value" }
                        }
                        Text(detail, color = c.inkSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Tag(v.type.label, c.inkSecondary)
                }
            }
        }
        if (names.isEmpty() && io.isEmpty()) item {
            Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) {
                EmptyHint("You haven't created any variables", "Variables appear here when an action produces them, like Set variable. Run the flow or test a step to see their values.")
            }
        }
        if (names.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Flow variables  ${names.size}", Modifier.weight(1f))
                if (values.isNotEmpty()) Text("Clear values", color = c.velvetRose, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClear).padding(6.dp))
            }
        }
        items(names, key = { it }) { name ->
            val v = values[name]
            val flash by animateColorAsState(if (name in changed) c.royalGold.copy(alpha = 0.20f) else c.surfaceCard, tween(500), label = "flash")
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(flash)
                    .clickable(enabled = v != null) { viewing = name to v!! }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("{x}", color = c.royalGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, color = c.inkPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(v?.preview() ?: "No value yet (run the flow)", color = if (v == null) c.inkMuted else c.inkSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = if (v is RpaValue.Num) FontFamily.Monospace else FontFamily.Default)
                }
                if (v != null) Tag(v.typeName, c.inkSecondary)
            }
        }
    }
    viewing?.let { (n, v) -> ValueViewer(n, v) { viewing = null } }
    editingIo?.let { (v, direction) ->
        FlowVariableDialog(
            initial = v, direction = direction,
            onSave = { saved -> onSaveIo(saved, v?.name).also { ok -> if (ok) editingIo = null } },
            onDelete = v?.let { { onDeleteIo(it.name); editingIo = null } },
            onDismiss = { editingIo = null },
        )
    }
}

/** Shows a value in full: text, numbered list, data table grid, or custom object as JSON. */
@Composable
fun ValueViewer(name: String, value: RpaValue, onDismiss: () -> Unit) {
    val c = KaivoTheme.colors
    RpaDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(0.94f).heightIn(max = 620.dp).clip(RoundedCornerShape(24.dp)).background(c.surfaceElevated).padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = c.royalGold, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                Tag(value.typeName, c.inkSecondary)
            }
            Spacer(Modifier.size(10.dp))
            Box(Modifier.weight(1f, fill = false)) { ValueBody(value) }
            Spacer(Modifier.size(10.dp))
            Text("Close", color = c.royalGold, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.End).clip(RoundedCornerShape(10.dp)).clickable(onClick = onDismiss).padding(10.dp))
        }
    }
}

@Composable
fun ValueBody(value: RpaValue) {
    val c = KaivoTheme.colors
    when (value) {
        is RpaValue.Table -> TableGrid(value.columns, value.rows.map { r -> r.map { it.asText() } })
        is RpaValue.Row -> TableGrid(value.columns, listOf(value.cells.map { it.asText() }))
        is RpaValue.ListV -> if (value.items.isEmpty()) Text("Empty list", color = c.inkMuted) else LazyColumn(Modifier.heightIn(max = 460.dp)) {
            items(value.items.size) { i ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text("$i", color = c.inkMuted, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.width(36.dp))
                    Text(value.items[i].let { if (it is RpaValue.Table || it is RpaValue.ListV || it is RpaValue.Obj) it.preview(80) else it.asText() }, color = c.inkPrimary, fontSize = 14.sp)
                }
            }
        }
        is RpaValue.Obj -> SelectionContainer { Text(JsonCodec.toJson(value), color = c.inkPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.verticalScroll(rememberScrollState())) }
        else -> SelectionContainer { Text(value.asText().ifEmpty { "(empty)" }, color = c.inkPrimary, fontSize = 15.sp, modifier = Modifier.verticalScroll(rememberScrollState())) }
    }
}

@Composable
fun TableGrid(columns: List<String>, rows: List<List<String>>) {
    val c = KaivoTheme.colors
    val h = rememberScrollState()
    Column(Modifier.horizontalScroll(h)) {
        Row(Modifier.background(c.surfaceCard)) {
            Text("#", color = c.inkMuted, fontSize = 12.sp, modifier = Modifier.width(36.dp).padding(8.dp))
            columns.forEach { Text(it, color = c.royalGold, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, modifier = Modifier.widthIn(min = 90.dp, max = 200.dp).padding(8.dp)) }
        }
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(rows.size) { i ->
                Row(Modifier.background(if (i % 2 == 0) Color.Transparent else c.surfaceCard.copy(alpha = 0.5f))) {
                    Text("$i", color = c.inkMuted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(36.dp).padding(8.dp))
                    rows[i].forEach { Text(it, color = c.inkPrimary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(min = 90.dp, max = 200.dp).padding(8.dp)) }
                }
            }
        }
        if (rows.isEmpty()) Text("No rows", color = c.inkMuted, modifier = Modifier.padding(8.dp))
    }
}

/** Errors pane: problems found before running, plus the error that stopped the last run. */
@Composable
fun ErrorsPanel(issues: List<RpaValidator.Issue>, runError: String?, runErrorIndex: Int, onOpen: (Int) -> Unit) {
    val c = KaivoTheme.colors
    if (issues.isEmpty() && runError == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyHint("No errors", "The flow looks good. Problems like empty parameters or variables used too early appear here.", "check") }
        return
    }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (runError != null) item {
            ErrorRow(Icons.Rounded.Error, c.statusError, "Run failed at step ${runErrorIndex + 1}", runError) { onOpen(runErrorIndex) }
        }
        items(issues) { i -> ErrorRow(if (i.warning) Icons.Rounded.Warning else Icons.Rounded.Error, if (i.warning) c.statusWarning else c.statusError, "Step ${i.index + 1}", i.message) { onOpen(i.index) } }
    }
}

@Composable
private fun ErrorRow(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, title: String, body: String, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).clickable(onClick = onClick).padding(12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, color = c.inkPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(body, color = c.inkSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
fun PlaceholderPanel(title: String, body: String, icon: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyHint("No $title yet", body, icon) }
}

/** The playground's result for "Test this step": what it changed (with values) or why it failed. Keep or discard. */
@Composable
fun TestResultSheet(result: TestResult, onKeep: () -> Unit, onDismiss: () -> Unit, onRunAbove: (() -> Unit)? = null) {
    val c = KaivoTheme.colors
    val spec = RpaCatalog.spec(result.step.action)
    var viewing by remember { mutableStateOf<Pair<String, RpaValue>?>(null) }
    RpaDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(0.94f).heightIn(max = 600.dp).clip(RoundedCornerShape(24.dp)).background(c.surfaceElevated).border(1.dp, if (result.ok) c.statusSuccess.copy(alpha = 0.5f) else c.statusError.copy(alpha = 0.5f), RoundedCornerShape(24.dp)).padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (result.ok) Icons.Rounded.CheckCircle else Icons.Rounded.Error, null, tint = if (result.ok) c.statusSuccess else c.statusError, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (result.ok) "Step worked" else "Step failed", style = MaterialTheme.typography.titleMedium, color = c.inkPrimary, fontWeight = FontWeight.Bold)
                    Text("${spec?.name ?: result.step.action} · ${result.millis} ms" + (if (result.ranAbove > 0) " · after ${result.ranAbove} step${if (result.ranAbove == 1) "" else "s"} above" else "") + " · playground (the flow is not changed)", color = c.inkMuted, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.size(12.dp))
            if (result.error != null) {
                Text(result.error.code, color = c.statusError, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(result.error.message, color = c.inkPrimary, fontSize = 14.sp)
            } else if (result.notes.isNotEmpty() && result.changed.isEmpty()) {
                result.notes.forEach { Text(it, style = RpaType.body, color = c.inkPrimary) }
            } else if (result.changed.isEmpty()) {
                Text("It ran without changing any variable.", color = c.inkSecondary)
            } else {
                SectionLabel("Variables it set")
                Spacer(Modifier.size(6.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    result.changed.forEach { (n, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).clickable { viewing = n to v }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(n, color = c.royalGold, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(v.preview(90), color = c.inkSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Tag(v.typeName, c.inkSecondary)
                        }
                    }
                }
            }
            Spacer(Modifier.size(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.align(Alignment.End)) {
                Text("Close", color = c.inkSecondary, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onDismiss).padding(10.dp))
                if (!result.ok && result.ranAbove == 0 && result.index > 0 && onRunAbove != null) Text("Run steps above, then test", color = Color.Black, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(c.royalGold).clickable(onClick = onRunAbove).padding(horizontal = 16.dp, vertical = 10.dp))
                if (result.ok && result.changed.isNotEmpty()) Text("Keep values", color = Color.Black, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(c.royalGold).clickable(onClick = onKeep).padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }
    viewing?.let { (n, v) -> ValueViewer(n, v) { viewing = null } }
}
