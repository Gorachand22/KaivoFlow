package com.kaivoflow.feature.rpa.panels

import com.kaivoflow.feature.rpa.ui.RpaDialog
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.FlowVariable
import com.kaivoflow.core.rpa.model.FlowVariables
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaDropdown
import com.kaivoflow.feature.rpa.ui.RpaType

/**
 * "Add a new input / output variable" dialog: variable type, name, data type, default value
 * (inputs), external name, description, sensitive and optional (inputs). [onSave] returns false when the name is
 * invalid or taken; the dialog then says so and stays open.
 */
@Composable
internal fun FlowVariableDialog(
    initial: FlowVariable?,
    direction: FlowVariable.Direction,
    onSave: (FlowVariable) -> Boolean,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val c = KaivoTheme.colors
    var v by remember { mutableStateOf(initial ?: FlowVariable(name = if (direction == FlowVariable.Direction.Input) "NewInput" else "NewOutput", direction = direction)) }
    var problem by remember { mutableStateOf<String?>(null) }
    val isInput = v.direction == FlowVariable.Direction.Input
    // The default value must read as the chosen data type.
    val defaultProblem = if (!isInput || v.defaultValue.isEmpty()) null else runCatching { FlowVariables.convert(RpaValue.Text(v.defaultValue), v.type, v.name); null }.getOrElse { (it as? RpaError)?.message }

    RpaDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(0.94f).heightIn(max = 680.dp).clip(RoundedCornerShape(22.dp)).background(c.surfaceElevated).padding(18.dp)) {
            Text(if (initial == null) "New ${if (isInput) "input" else "output"} variable" else "Edit variable", style = RpaType.heading, color = c.inkPrimary)
            Spacer(Modifier.padding(top = 10.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Labeled("Variable type") {
                    RpaDropdown(FlowVariable.Direction.entries, v.direction, { it.name }, { v = v.copy(direction = it) })
                }
                Labeled("Variable name", "The name used inside this flow.") { Field(v.name, "Name") { v = v.copy(name = it.filter { ch -> ch.isLetterOrDigit() || ch == '_' }) } }
                Labeled("Data type") { RpaDropdown(FlowVariable.DataType.entries, v.type, { it.label }, { v = v.copy(type = it) }) }
                if (isInput) Labeled("Default value", "Used when the flow runs on its own, or the caller leaves it empty.") {
                    Field(v.defaultValue, when (v.type) { FlowVariable.DataType.Number -> "0"; FlowVariable.DataType.Boolean -> "False"; FlowVariable.DataType.Text -> "Text"; else -> "JSON" }) { v = v.copy(defaultValue = it) }
                    defaultProblem?.let { Text(it, style = RpaType.caption, color = c.statusError, modifier = Modifier.padding(top = 4.dp)) }
                }
                Labeled("External name", "The name callers see. Leave empty to use the variable name.") { Field(v.externalName, v.name) { v = v.copy(externalName = it.filter { ch -> ch.isLetterOrDigit() || ch == '_' }) } }
                Labeled("Description") { Field(v.description, "What this variable is for") { v = v.copy(description = it) } }
                Toggle("Mark as sensitive", "Hide its value in logs and the Variables pane.", v.sensitive) { v = v.copy(sensitive = it) }
                if (isInput) Toggle("Mark as optional", "Callers may leave it empty.", v.optional) { v = v.copy(optional = it) }
            }
            problem?.let { Text(it, style = RpaType.caption, color = c.statusError, modifier = Modifier.padding(top = 8.dp)) }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) RpaButton("Delete", onDelete)
                Spacer(Modifier.weight(1f))
                RpaButton("Cancel", onDismiss)
                RpaButton("Save", primary = true, enabled = defaultProblem == null, onClick = {
                    val clean = if (isInput) v else v.copy(defaultValue = "", optional = false)
                    problem = when {
                        !RpaExpressions.isValidName(clean.name) -> "Use letters, digits and _, and don't start with a digit."
                        !onSave(clean) -> "A variable named '${clean.name}' already exists."
                        else -> null
                    }
                })
            }
        }
    }
}

@Composable
private fun Labeled(label: String, help: String = "", content: @Composable () -> Unit) {
    val c = KaivoTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = RpaType.label, color = c.inkSecondary)
        if (help.isNotEmpty()) Text(help, style = RpaType.caption, color = c.inkMuted)
        Spacer(Modifier.padding(top = 6.dp))
        content()
    }
}

@Composable
private fun Field(value: String, hint: String, onChange: (String) -> Unit) {
    val c = KaivoTheme.colors
    BasicTextField(value, onChange, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, style = RpaType.body, color = c.inkMuted); inner() } })
}

@Composable
private fun Toggle(label: String, help: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onChange(!on) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = RpaType.body, color = c.inkPrimary)
            Text(help, style = RpaType.caption, color = c.inkMuted)
        }
        Spacer(Modifier.width(10.dp))
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = c.royalGold, uncheckedTrackColor = c.surfaceCard, uncheckedBorderColor = c.hairline))
    }
}
