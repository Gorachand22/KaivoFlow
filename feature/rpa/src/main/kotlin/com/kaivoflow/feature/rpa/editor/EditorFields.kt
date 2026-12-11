package com.kaivoflow.feature.rpa.editor

import com.kaivoflow.feature.rpa.ui.RpaDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.actions.ActionContext
import com.kaivoflow.core.rpa.actions.FilterRule
import com.kaivoflow.core.rpa.actions.JoinRule
import com.kaivoflow.core.rpa.actions.TableDefinition
import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.feature.rpa.ui.AppPickerDialog
import com.kaivoflow.feature.rpa.panels.ElementPicture
import com.kaivoflow.feature.rpa.panels.ImageThumb
import com.kaivoflow.core.rpa.ui.RpaImage
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.feature.rpa.ui.FileBrowserDialog
import com.kaivoflow.feature.rpa.ui.FileBrowsing
import com.kaivoflow.feature.rpa.ui.PickableVariable
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaDropdown
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.VariablePickerDialog
import com.kaivoflow.feature.rpa.ui.VariableTokenTransformation
import com.kaivoflow.feature.rpa.ui.drawPills
import com.kaivoflow.feature.rpa.ui.tokenColors
import kotlinx.serialization.builtins.ListSerializer

/**
 * A UI element field: the chosen element's picture and name; tap to choose another saved element or to capture a
 * new one on the app's screen (the picker opens over the app and comes back here).
 */
@Composable
internal fun UiElementField(value: String, elements: List<UiElement>, optional: Boolean, web: Boolean = false, webUrl: String = "", onCapture: ((UiElement?) -> Unit) -> Unit, refs: EditorRefs, onPick: (UiElement?) -> Unit) {
    val c = KaivoTheme.colors
    var choosing by remember { mutableStateOf(false) }
    var editingSelectors by remember { mutableStateOf(false) }
    val chosen = elements.firstOrNull { it.id == value }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp))
            .clickable { choosing = true }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chosen != null) ElementPicture(chosen, 40) else Icon(Icons.Rounded.TouchApp, null, tint = c.royalGold, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(chosen?.name ?: if (value.isNotBlank()) "This element was removed — choose another" else if (web) "Choose a web element" else "Choose a UI element", style = RpaType.body,
                color = if (chosen == null) c.inkMuted else c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (chosen != null) Text(chosen.appName.ifBlank { chosen.app }, style = RpaType.caption, color = c.inkMuted, maxLines = 1)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = c.inkSecondary, modifier = Modifier.size(20.dp))
    }
    // How the element is found, as text (like a CSS selector); the pencil opens the selector editor.
    chosen?.selectors?.firstOrNull { it.enabled }?.let { sel ->
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(10.dp))
                .clickable { editingSelectors = true }.padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(com.kaivoflow.core.rpa.ui.SelectorText.format(sel), style = RpaType.caption.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                color = c.inkSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.Edit, "Edit selectors", tint = c.royalGold, modifier = Modifier.size(36.dp).padding(8.dp))
        }
    }
    if (editingSelectors && chosen != null) com.kaivoflow.feature.rpa.panels.UiElementEditor(
        chosen, uses = 0, onSave = { refs.onSaveElement(it); editingSelectors = false }, onDelete = null, onDismiss = { editingSelectors = false },
        onTest = refs.onTestElement, onRepair = refs.onRepairElement,
    )
    if (choosing) RpaDialog(onDismissRequest = { choosing = false }) {
        Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).clip(RoundedCornerShape(20.dp)).background(c.surfaceCard).padding(16.dp)) {
            Text(if (web) "Web element" else "UI element", style = RpaType.title, color = c.inkPrimary)
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.royalGold.copy(alpha = 0.14f)).border(1.dp, c.royalGold.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .clickable { choosing = false; onCapture { el -> if (el != null) onPick(el) } }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.TouchApp, null, tint = c.royalGold, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("Capture a new one", style = RpaType.body, color = c.royalGold)
                    Text(if (web) "Open the page in the browser and tap the element" else "Open the app, tap Pick, touch the element", style = RpaType.caption, color = c.inkSecondary)
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (optional) Text("None", style = RpaType.body, color = c.inkSecondary, modifier = Modifier.fillMaxWidth().clickable { choosing = false; onPick(null) }.padding(12.dp))
                elements.forEach { el ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { choosing = false; onPick(el) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ElementPicture(el, 40)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(el.name, style = RpaType.body, color = if (el.id == value) c.royalGold else c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(el.appName.ifBlank { el.app }, style = RpaType.caption, color = c.inkMuted, maxLines = 1)
                        }
                    }
                }
                if (elements.isEmpty()) Text(if (web) "This flow has no web elements yet. Record the website or capture one." else "This flow has no UI elements yet.", style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(12.dp))
            }
        }
    }
}
/** An image field: the chosen image; tap to choose another one or capture a new one from a screen. */
@Composable
internal fun ImageField(value: String, images: List<RpaImage>, onCapture: ((RpaImage?) -> Unit) -> Unit, onPick: (RpaImage) -> Unit) {
    val c = KaivoTheme.colors
    var choosing by remember { mutableStateOf(false) }
    val chosen = images.firstOrNull { it.id == value }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).clickable { choosing = true }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chosen != null) ImageThumb(chosen, 44) else Icon(Icons.Rounded.TouchApp, null, tint = c.royalGold, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Text(chosen?.name ?: if (value.isNotBlank()) "This image was removed — choose another" else "Choose an image", style = RpaType.body,
            color = if (chosen == null) c.inkMuted else c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight, null, tint = c.inkSecondary, modifier = Modifier.size(20.dp))
    }
    if (choosing) RpaDialog(onDismissRequest = { choosing = false }) {
        Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).clip(RoundedCornerShape(20.dp)).background(c.surfaceCard).padding(16.dp)) {
            Text("Image", style = RpaType.title, color = c.inkPrimary)
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.royalGold.copy(alpha = 0.14f)).border(1.dp, c.royalGold.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .clickable { choosing = false; onCapture { img -> if (img != null) onPick(img) } }.padding(12.dp),
            ) {
                Column {
                    Text("Capture a new one", style = RpaType.body, color = c.royalGold)
                    Text("Open the app, tap Capture, drag a box around the picture", style = RpaType.caption, color = c.inkSecondary)
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(Modifier.verticalScroll(rememberScrollState())) {
                images.forEach { img ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { choosing = false; onPick(img) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ImageThumb(img, 44)
                        Spacer(Modifier.width(12.dp))
                        Text(img.name, style = RpaType.body, color = if (img.id == value) c.royalGold else c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (images.isEmpty()) Text("This flow has no images yet.", style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(12.dp))
            }
        }
    }
}
/**
 * A file or folder path: typed (with %variables%) like any text, or picked with the Browse button, which
 * replaces the field with the picked path.
 */
@Composable
internal fun PathField(value: String, folder: Boolean, variables: List<PickableVariable>, files: FileBrowsing?, error: Boolean, onChange: (String) -> Unit) {
    val c = KaivoTheme.colors
    var browsing by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            TemplateField(value = value, onChange = onChange, numeric = false, variableOnly = false, multiline = value.contains('\n'), variables = variables, error = error)
        }
        if (files != null) Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).clickable { browsing = true },
            contentAlignment = Alignment.Center,
        ) { Icon(if (folder) Icons.Rounded.FolderOpen else Icons.Rounded.Description, "Browse", tint = c.royalGold, modifier = Modifier.size(22.dp)) }
    }
    if (browsing && files != null) FileBrowserDialog(files, pickFolder = folder, current = value.lineSequence().lastOrNull().orEmpty(), onPick = { path ->
        browsing = false
        onChange(path)
    }, onDismiss = { browsing = false })
}
/** A dropdown of names (labels, subflows), or a hint when there is nothing to pick yet. */
@Composable
internal fun ReferenceField(options: List<String>, value: String, empty: String, onPick: (String) -> Unit) {
    val c = KaivoTheme.colors
    val all = if (value.isNotBlank() && value !in options) listOf(value) + options else options
    if (all.isEmpty()) { Text(empty, style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(vertical = 6.dp)); return }
    // A new step starts on the first choice, like combo box.
    if (value.isBlank()) LaunchedEffect(all.first()) { onPick(all.first()) }
    RpaDropdown(all, value.ifBlank { all.first() }, { it }, onPick)
}
/** An app field: the chosen app's name, tap to pick another from the installed apps. */
@Composable
internal fun AppField(name: String, packageName: String, apps: List<AppInfo>, onNeedApps: () -> Unit, onPick: (AppInfo) -> Unit) {
    val c = KaivoTheme.colors
    var picking by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp))
            .clickable { onNeedApps(); picking = true }.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name.ifBlank { "Choose an app" }, style = RpaType.body, color = if (packageName.isBlank()) c.inkMuted else c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (packageName.isNotBlank()) Text(packageName, style = RpaType.caption, color = c.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = c.inkSecondary, modifier = Modifier.size(20.dp))
    }
    if (picking) AppPickerDialog(apps, onPick = { picking = false; onPick(it) }, onDismiss = { picking = false })
}
/** Shown when a step needs special access that isn't allowed yet. */
@Composable
internal fun AccessBanner(need: DeviceNeed, onAllow: () -> Unit) {
    val c = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(c.statusWarning.copy(alpha = 0.12f))
            .border(1.dp, c.statusWarning.copy(alpha = 0.5f), RoundedCornerShape(14.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(need.title, style = RpaType.bodyStrong, color = c.inkPrimary)
            Text(need.explanation, style = RpaType.caption, color = c.inkSecondary)
        }
        Spacer(Modifier.width(8.dp))
        RpaButton("Allow", onAllow, primary = true)
    }
}
/** Run RPA flow's picker: the other RPA flows by name. */
@Composable
internal fun FlowField(flows: List<RpaFlow>, selectedId: String, onPick: (RpaFlow) -> Unit) {
    val c = KaivoTheme.colors
    if (flows.isEmpty()) { Text("There are no other RPA flows yet. Create one on the RPA studio home screen.", style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(vertical = 6.dp)); return }
    val selected = flows.firstOrNull { it.id == selectedId }
    if (selected == null) LaunchedEffect(flows.first().id) { onPick(flows.first()) }
    RpaDropdown(flows, selected ?: flows.first(), { f -> f.name + if (f.inputs.isNotEmpty() || f.outputs.isNotEmpty()) "  ·  ${f.inputs.size} in, ${f.outputs.size} out" else "" }, onPick)
}
internal fun rulesCount(json: String, filter: Boolean): String {
    val n = runCatching {
        if (filter) ActionContext.RULES_JSON.decodeFromString(ListSerializer(FilterRule.serializer()), json.ifBlank { "[]" }).size
        else ActionContext.RULES_JSON.decodeFromString(ListSerializer(JoinRule.serializer()), json.ifBlank { "[]" }).size
    }.getOrDefault(0)
    return if (n == 0) "" else "$n rule${if (n == 1) "" else "s"}"
}
/**
 * A text field that shows %Name% as a highlighted Name (the % signs are hidden but kept), with {x}
 * button to insert a variable. For variable-only fields the pick replaces the text.
 */
@Composable
internal fun TemplateField(value: String, onChange: (String) -> Unit, numeric: Boolean, variableOnly: Boolean, multiline: Boolean, variables: List<PickableVariable>, error: Boolean) {
    val c = KaivoTheme.colors
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (tfv.text != value) tfv = TextFieldValue(value, TextRange(value.length))
    var picking by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val tokens = tokenColors()
    val transformation = remember(c.royalGold) { VariableTokenTransformation(c.royalGold) }
    val border = when { error -> c.statusError; focused -> c.royalGold; else -> c.hairline }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(if (focused || error) 1.5.dp else 1.dp, border, RoundedCornerShape(12.dp)), verticalAlignment = if (multiline) Alignment.Top else Alignment.CenterVertically) {
        BasicTextField(
            value = tfv,
            onValueChange = { tfv = it; onChange(it.text) },
            singleLine = !multiline, minLines = if (multiline) 3 else 1,
            textStyle = RpaType.body.copy(color = c.inkPrimary),
            cursorBrush = SolidColor(c.royalGold),
            visualTransformation = transformation,
            onTextLayout = { layout = it },
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 12.dp).onFocusChanged { focused = it.isFocused },
            decorationBox = { inner -> Box(Modifier.drawPills({ layout }, tokens, padX = 2.dp)) { inner() } },
        )
        Box(Modifier.padding(6.dp).size(34.dp).clip(RoundedCornerShape(9.dp)).background(c.royalGold.copy(alpha = 0.16f)).border(1.dp, c.royalGold.copy(alpha = 0.5f), RoundedCornerShape(9.dp)).clickable { picking = true }, contentAlignment = Alignment.Center) {
            Text("{x}", style = RpaType.caption, color = c.royalGold)
        }
    }
    if (picking) VariablePickerDialog(variables, onPick = { name ->
        picking = false
        val insert = "%$name%"
        val next = if (variableOnly) insert else tfv.text.substring(0, tfv.selection.start) + insert + tfv.text.substring(tfv.selection.end)
        tfv = TextFieldValue(next, TextRange(if (variableOnly) next.length else tfv.selection.start + insert.length))
        onChange(next)
    }, onDismiss = { picking = false })
}
/**
 * A code editor for scripts: monospaced, line numbers, no autocorrect, text used as written (no variable pills).
 * Under it, one-tap inserts for what a phone keyboard makes slow to type: a flow variable as `vars.Name`,
 * `setVar(…)`, `print(…)`, `return`, and brackets.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CodeField(value: String, variables: List<PickableVariable>, onChange: (String) -> Unit) {
    val c = KaivoTheme.colors
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (tfv.text != value) tfv = TextFieldValue(value, TextRange(value.length))
    var focused by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val mono = RpaType.body.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)

    /** Puts [text] at the cursor (replacing a selection); [caretBack] moves the cursor back into brackets. */
    fun insert(text: String, caretBack: Int = 0) {
        val t = tfv.text
        val next = t.substring(0, tfv.selection.min) + text + t.substring(tfv.selection.max)
        val caret = tfv.selection.min + text.length - caretBack
        tfv = TextFieldValue(next, TextRange(caret)); onChange(next)
    }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(if (focused) 1.5.dp else 1.dp, if (focused) c.royalGold else c.hairline, RoundedCornerShape(12.dp))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 340.dp).verticalScroll(rememberScrollState()).padding(vertical = 10.dp)) {
            val lines = tfv.text.count { it == '\n' } + 1
            Text((1..lines).joinToString("\n"), style = mono.copy(color = c.inkMuted, textAlign = TextAlign.End), modifier = Modifier.width(30.dp).padding(end = 8.dp))
            BasicTextField(
                value = tfv,
                onValueChange = { tfv = it; onChange(it.text) },
                textStyle = mono.copy(color = c.inkPrimary),
                cursorBrush = SolidColor(c.royalGold),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrect = false, keyboardType = KeyboardType.Ascii),
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 12.dp).onFocusChanged { focused = it.isFocused },
            )
        }
        FlowRow(
            Modifier.fillMaxWidth().background(c.surfaceAtelier).padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CodeChip("vars.", gold = true) { picking = true }
            CodeChip("setVar()") { insert("setVar('', )", caretBack = 4) }
            CodeChip("print()") { insert("print()", caretBack = 1) }
            CodeChip("return") { insert("return ") }
            CodeChip("( )") { insert("()", caretBack = 1) }
            CodeChip("[ ]") { insert("[]", caretBack = 1) }
            CodeChip("{ }") { insert("{}", caretBack = 1) }
            CodeChip("' '") { insert("''", caretBack = 1) }
            CodeChip(";") { insert(";") }
            CodeChip("⇥") { insert("  ") }
        }
    }
    if (picking) VariablePickerDialog(variables, onPick = { name -> picking = false; insert("vars.$name") }, onDismiss = { picking = false })
}
@Composable
private fun CodeChip(label: String, gold: Boolean = false, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    val tint = if (gold) c.royalGold else c.inkSecondary
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (gold) c.royalGold.copy(alpha = 0.16f) else c.surfaceCard)
            .border(1.dp, if (gold) c.royalGold.copy(alpha = 0.5f) else c.hairline, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    ) { Text(label, style = RpaType.caption.copy(fontFamily = FontFamily.Monospace), color = tint) }
}
/** table / rules field: a summary box and an Edit button that opens the editor. */
@Composable
private fun SummaryBoxWithEdit(summary: String, placeholder: String, onEdit: () -> Unit) {
    val c = KaivoTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(summary.ifBlank { placeholder }, style = RpaType.body, color = if (summary.isBlank()) c.inkMuted else c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        RpaButton("Edit", onEdit, primary = true)
    }
}
@Composable
internal fun TableField(json: String, onChange: (String) -> Unit) {
    val def = remember(json) { runCatching { ActionContext.RULES_JSON.decodeFromString(TableDefinition.serializer(), json.ifBlank { "{}" }) }.getOrDefault(TableDefinition()) }
    var open by remember { mutableStateOf(false) }
    SummaryBoxWithEdit("${def.rows.size} rows, ${def.columns.size} columns", "", onEdit = { open = true })
    if (open) TableEditorDialog(def, onDone = { d -> if (d != null) onChange(ActionContext.RULES_JSON.encodeToString(TableDefinition.serializer(), d)); open = false })
}
@Composable
internal fun RulesField(summary: String, dialog: @Composable (done: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SummaryBoxWithEdit(summary, "No rules yet", onEdit = { open = true })
    if (open) dialog { open = false }
}

// region Editors (each in its own dialog,)
