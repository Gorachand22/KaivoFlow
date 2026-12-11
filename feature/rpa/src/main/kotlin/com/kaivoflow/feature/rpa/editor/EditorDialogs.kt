package com.kaivoflow.feature.rpa.editor

import com.kaivoflow.feature.rpa.ui.RpaDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.actions.ActionContext
import com.kaivoflow.core.rpa.actions.FilterOperators
import com.kaivoflow.core.rpa.actions.FilterRule
import com.kaivoflow.core.rpa.actions.JoinRule
import com.kaivoflow.core.rpa.actions.TableDefinition
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaDropdown
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.VariableTokenTransformation
import com.kaivoflow.feature.rpa.ui.drawPills
import com.kaivoflow.feature.rpa.ui.tokenColors
import kotlinx.serialization.builtins.ListSerializer

@Composable
private fun EditorDialog(title: String, onCancel: () -> Unit, onSave: () -> Unit, content: @Composable () -> Unit) {
    val c = KaivoTheme.colors
    RpaDialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(0.95f).heightIn(max = 660.dp).clip(RoundedCornerShape(20.dp)).background(c.surfaceElevated)) {
            Text(title, style = RpaType.heading, color = c.inkPrimary, modifier = Modifier.padding(start = 18.dp, top = 16.dp, bottom = 10.dp))
            Box(Modifier.weight(1f, fill = false).padding(horizontal = 14.dp)) { content() }
            Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                RpaButton("Cancel", onCancel)
                RpaButton("Save", onSave, primary = true)
            }
        }
    }
}
@Composable
internal fun TableEditorDialog(initial: TableDefinition, onDone: (TableDefinition?) -> Unit) {
    val c = KaivoTheme.colors
    var cols by remember { mutableStateOf(initial.columns.ifEmpty { listOf("Column1") }) }
    var rows by remember { mutableStateOf(initial.rows.map { r -> List(cols.size) { r.getOrElse(it) { "" } } }) }
    EditorDialog("Edit data table", onCancel = { onDone(null) }, onSave = { onDone(TableDefinition(cols, rows)) }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Cells may hold variables. Numbers become numeric values.", style = RpaType.caption, color = c.inkMuted)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(30.dp))
                    cols.forEachIndexed { ci, name ->
                        Column(Modifier.width(132.dp).padding(2.dp)) {
                            Cell(name, header = true) { v -> cols = cols.toMutableList().also { it[ci] = v } }
                            if (cols.size > 1) Text("Remove", style = RpaType.caption, color = c.velvetRose, modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { cols = cols.filterIndexed { i, _ -> i != ci }; rows = rows.map { r -> r.filterIndexed { i, _ -> i != ci } } }.padding(4.dp))
                        }
                    }
                    RpaButton("+ Column", onClick = { cols = cols + "Column${cols.size + 1}"; rows = rows.map { it + "" } })
                }
                rows.forEachIndexed { ri, r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(30.dp).height(40.dp).clip(RoundedCornerShape(6.dp)).clickable { rows = rows.filterIndexed { i, _ -> i != ri } }, contentAlignment = Alignment.Center) {
                            Text("$ri", style = RpaType.caption, color = c.inkMuted)
                        }
                        r.forEachIndexed { ci, cell -> Box(Modifier.width(132.dp).padding(2.dp)) { Cell(cell) { v -> rows = rows.mapIndexed { i, row -> if (i == ri) row.toMutableList().also { it[ci] = v } else row } } } }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            RpaButton("+ Row", onClick = { rows = rows + listOf(List(cols.size) { "" }) })
            Text("Tap a row number to remove that row.", style = RpaType.caption, color = c.inkMuted, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
@Composable
private fun Cell(value: String, header: Boolean = false, onChange: (String) -> Unit) {
    val c = KaivoTheme.colors
    BasicTextField(value, onChange, singleLine = true, textStyle = (if (header) RpaType.bodyStrong else RpaType.body).copy(color = if (header) c.royalGold else c.inkPrimary),
        cursorBrush = SolidColor(c.royalGold),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (header) c.royalGold.copy(alpha = 0.10f) else c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 10.dp))
}
@Composable
internal fun FilterRulesDialog(json: String, forList: Boolean, onDone: (String?) -> Unit) {
    val c = KaivoTheme.colors
    val ser = ListSerializer(FilterRule.serializer())
    var rules by remember { mutableStateOf(runCatching { ActionContext.RULES_JSON.decodeFromString(ser, json.ifBlank { "[]" }) }.getOrDefault(emptyList()).ifEmpty { listOf(FilterRule()) }) }
    EditorDialog("Filters to apply", onCancel = { onDone(null) }, onSave = { onDone(ActionContext.RULES_JSON.encodeToString(ser, rules.filter { it.column.isNotBlank() || forList })) }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rules.forEachIndexed { i, r ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (i == 0) Text("Rule ${i + 1}", style = RpaType.label, color = c.inkSecondary)
                        else RpaDropdown(listOf("And", "Or"), r.logical, { it }, { v -> rules = rules.toMutableList().also { it[i] = r.copy(logical = v) } }, compact = true)
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.Rounded.Close, "Remove rule", tint = c.inkMuted, modifier = Modifier.size(34.dp).clip(CircleShape).clickable { rules = rules.filterIndexed { k, _ -> k != i } }.padding(8.dp))
                    }
                    SmallField(r.column, if (forList) "Property (optional, for objects)" else "Column name or index") { v -> rules = rules.toMutableList().also { it[i] = r.copy(column = v) } }
                    RpaDropdown(FilterOperators.all.map { it.first }, r.operator, FilterOperators::label, { v -> rules = rules.toMutableList().also { it[i] = r.copy(operator = v) } })
                    if (r.operator !in FilterOperators.noValue) SmallField(r.value, "Value") { v -> rules = rules.toMutableList().also { it[i] = r.copy(value = v) } }
                }
            }
            RpaButton("+ Add rule", onClick = { rules = rules + FilterRule() })
            Text("And is checked before Or.", style = RpaType.caption, color = c.inkMuted)
        }
    }
}
@Composable
internal fun JoinRulesDialog(json: String, onDone: (String?) -> Unit) {
    val c = KaivoTheme.colors
    val ser = ListSerializer(JoinRule.serializer())
    var rules by remember { mutableStateOf(runCatching { ActionContext.RULES_JSON.decodeFromString(ser, json.ifBlank { "[]" }) }.getOrDefault(emptyList()).ifEmpty { listOf(JoinRule()) }) }
    val ops = listOf("Equal", "NotEqual", "GreaterThan", "GreaterThanOrEqual", "LessThan", "LessThanOrEqual")
    EditorDialog("Join rules", onCancel = { onDone(null) }, onSave = { onDone(ActionContext.RULES_JSON.encodeToString(ser, rules.filter { it.first.isNotBlank() && it.second.isNotBlank() })) }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rules.forEachIndexed { i, r ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (i == 0) "Rule 1" else "And", style = RpaType.label, color = c.inkSecondary, modifier = Modifier.weight(1f))
                        Icon(Icons.Rounded.Close, "Remove rule", tint = c.inkMuted, modifier = Modifier.size(34.dp).clip(CircleShape).clickable { rules = rules.filterIndexed { k, _ -> k != i } }.padding(8.dp))
                    }
                    SmallField(r.first, "First table column") { v -> rules = rules.toMutableList().also { it[i] = r.copy(first = v) } }
                    RpaDropdown(ops, r.operator, FilterOperators::label, { v -> rules = rules.toMutableList().also { it[i] = r.copy(operator = v) } })
                    SmallField(r.second, "Second table column") { v -> rules = rules.toMutableList().also { it[i] = r.copy(second = v) } }
                }
            }
            RpaButton("+ Add rule", onClick = { rules = rules + JoinRule() })
        }
    }
}
@Composable
internal fun SmallField(value: String, hint: String, onChange: (String) -> Unit) {
    val c = KaivoTheme.colors
    val transformation = remember(c.royalGold) { VariableTokenTransformation(c.royalGold) }
    var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val tokens = tokenColors()
    BasicTextField(value, onChange, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold), visualTransformation = transformation,
        onTextLayout = { layout = it },
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.surfaceElevated).border(1.dp, c.hairline, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 11.dp),
        decorationBox = { inner -> Box(Modifier.drawPills({ layout }, tokens, padX = 2.dp)) { if (value.isEmpty()) Text(hint, style = RpaType.body, color = c.inkMuted); inner() } })
}

// endregion
@Composable
internal fun OutputDialog(o: OutputSpec, current: String, on: Boolean, onDone: (String?, Boolean) -> Unit) {
    val c = KaivoTheme.colors
    var name by remember { mutableStateOf(current) }
    var enabled by remember { mutableStateOf(on) }
    val valid = RpaExpressions.isValidName(name.trim())
    RpaDialog(onDismissRequest = { onDone(null, on) }) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surfaceElevated).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Variable produced", style = RpaType.heading, color = c.inkPrimary)
            Text("${o.typeName} · ${o.description}", style = RpaType.caption, color = c.inkMuted)
            SmallField(name, "Name") { name = it }
            if (!valid) Text("Use letters, digits and _, and don't start with a digit.", style = RpaType.caption, color = c.statusError)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Produce this variable", style = RpaType.body, color = c.inkPrimary, modifier = Modifier.weight(1f))
                Switch(enabled, { enabled = it }, colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = c.royalGold))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                RpaButton("Cancel", { onDone(null, on) })
                RpaButton("OK", { if (valid) onDone(name, enabled) }, primary = true, enabled = valid)
            }
        }
    }
}
