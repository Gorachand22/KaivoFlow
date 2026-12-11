package com.kaivoflow.feature.rpa.editor

import com.kaivoflow.feature.rpa.ui.RpaDialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Shield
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.RunFlowActions
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.actions.DeviceNeeds
import com.kaivoflow.core.rpa.catalog.ActionGuides
import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.model.FlowVariable
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.run.RpaValidator
import com.kaivoflow.core.rpa.ui.RpaImage
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.feature.rpa.ui.FileBrowsing
import com.kaivoflow.feature.rpa.ui.PickableVariable
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaDropdown
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.VariableChip

/**
 * The action dialog, layout for a phone: title with ⓘ, note, the parameters (hidden when they
 * don't apply), an Advanced fold, Variables produced, and the footer (On error · Test | Cancel · Save).
 * Required fields are checked when you press Save, and the message appears under the field,.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionEditorDialog(
    step: RpaStep,
    isNew: Boolean,
    variables: List<String>,
    liveValues: Map<String, RpaValue>,
    /** Subflows Run subflow and On error's "Run subflow" rule can call. */
    subflows: List<String> = emptyList(),
    /** Labels of the step's subflow (Go to, On error's "Go to label"). */
    labels: List<String> = emptyList(),
    /** Other RPA flows (Run RPA flow). */
    flows: List<RpaFlow> = emptyList(),
    /** Installed apps for app pickers; [onNeedApps] loads them the first time a picker opens. */
    apps: List<AppInfo> = emptyList(),
    onNeedApps: () -> Unit = {},
    /** Special access already allowed; steps needing more show a banner whose Allow button calls [onAllow]. */
    granted: Set<DeviceNeed> = DeviceNeed.entries.toSet(),
    onAllow: (DeviceNeed) -> Unit = {},
    /** Where the Browse button of file and folder fields can look; null hides the button. */
    files: FileBrowsing? = null,
    /** The flow's UI elements (UI automation fields pick from them). */
    uiElements: List<UiElement> = emptyList(),
    /** Captures a new UI element on another app's screen; the callback gets it (null when cancelled). */
    onPickElement: ((UiElement?) -> Unit) -> Unit = {},
    lastWebUrl: String = "https://",
    onPickWebElement: (String, (UiElement?) -> Unit) -> Unit = { _, _ -> },
    /** The flow's images (image actions pick from them). */
    images: List<RpaImage> = emptyList(),
    /** Captures a new image from another app's screen; the callback gets it (null when cancelled). */
    onCaptureImage: ((RpaImage?) -> Unit) -> Unit = {},
    /** Changes a saved element (its selectors as text), tests it on its app's screen, or picks it again. */
    onSaveElement: (UiElement) -> Unit = {},
    onTestElement: (UiElement, (List<Int>?) -> Unit) -> Unit = { _, _ -> },
    onRepairElement: (UiElement, (UiElement?) -> Unit) -> Unit = { _, _ -> },
    onTest: (RpaStep) -> Unit,
    onSave: (RpaStep) -> Unit,
    onCancel: () -> Unit,
) {
    val c = KaivoTheme.colors
    val spec = RpaCatalog.spec(step.action) ?: return
    var draft by remember(step.id) { mutableStateOf(step) }
    var onErrorPage by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var producedOpen by remember { mutableStateOf(true) }
    var renaming by remember { mutableStateOf<OutputSpec?>(null) }
    var triedSave by remember { mutableStateOf(false) }
    val values = draft.params
    val issues = RpaValidator.checkStep(draft, 0, variables.toSet()).filterNot { it.warning }
    val pickable = variables.map { PickableVariable(it, liveValues[it]) }
    // Field messages: "Parameter 'X': message" → under field X.
    val fieldErrors = if (!triedSave) emptyMap() else issues.mapNotNull { i ->
        Regex("^Parameter '([^']+)': (.*)$").find(i.message)?.let { m -> m.groupValues[1] to m.groupValues[2] }
    }.toMap()

    fun set(key: String, v: String) { draft = draft.copy(params = draft.params + (key to v)) }

    RpaDialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.canvasVoid).statusBarsPadding().navigationBarsPadding().imePadding()) {
            // Header: title + ⓘ, close
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onErrorPage) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to parameters", tint = c.inkPrimary, modifier = Modifier.size(40.dp).clip(CircleShape).clickable { onErrorPage = false }.padding(8.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (onErrorPage) "On error" else spec.name, style = RpaType.title, color = c.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (!onErrorPage) Icon(Icons.Outlined.Info, "About this action", tint = if (showInfo) c.royalGold else c.inkSecondary, modifier = Modifier.size(36.dp).clip(CircleShape).clickable { showInfo = !showInfo }.padding(8.dp))
                }
                Icon(Icons.Rounded.Close, "Cancel", tint = c.inkSecondary, modifier = Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onCancel).padding(9.dp))
            }
            AnimatedVisibility(showInfo && !onErrorPage) { ActionHelp(spec) }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                if (!onErrorPage) {
                    Spacer(Modifier.height(14.dp))
                    NoteField(draft.note) { draft = draft.copy(note = it) }
                    Spacer(Modifier.height(10.dp))

                    // Set variable shows the variable first, as a pill.
                    if (spec.id == "Variables.SetVariable") spec.outputs.firstOrNull()?.let { o ->
                        FieldBlock("Variable") { VariableChip(draft.outputs[o.key] ?: o.defaultName, onClick = { renaming = o }) }
                    }

                    val visible = spec.params.filter { it.isVisible(values, spec) }
                    val refs = EditorRefs(labels, subflows, flows, apps, onNeedApps, files, uiElements, onPickElement, images, onCaptureImage, lastWebUrl, onPickWebElement, onSaveElement, onTestElement, onRepairElement)
                    DeviceNeeds.of(draft).filterNot { it in granted }.forEach { need -> AccessBanner(need) { onAllow(need) } }
                    // Run RPA flow: the chosen flow's inputs become fields, its outputs produced variables.
                    val calledFlow = if (spec.block == BlockRole.RunFlow) flows.firstOrNull { it.id == values["FlowId"] } else null
                    visible.filterNot { it.advanced }.forEach { p -> ParamRow(spec, p, values, pickable, refs, fieldErrors[p.label], ::set) }
                    calledFlow?.inputs?.forEach { v -> ParamRow(spec, inputParam(v), values, pickable, refs, fieldErrors[v.shownName], ::set) }
                    if (visible.any { it.advanced }) {
                        Fold("Advanced", advanced) { advanced = !advanced }
                        AnimatedVisibility(advanced) { Column { visible.filter { it.advanced }.forEach { p -> ParamRow(spec, p, values, pickable, refs, fieldErrors[p.label], ::set) } } }
                    }

                    val waits = (values["WaitToComplete"] ?: "True").equals("true", true)
                    val allOutputs = spec.outputs.filter { o -> o.visibleWhen.all { (k, allowed) -> (values[k] ?: spec.param(k)?.default ?: "") in allowed } } +
                        (calledFlow?.outputs?.takeIf { waits }?.map(::outputSpec) ?: emptyList())
                    allOutputs.filter { it.fieldLabel != null }.forEach { o ->
                        FieldBlock(o.fieldLabel!!, o.description) { VariableChip(draft.outputs[o.key] ?: o.defaultName, onClick = { renaming = o }) }
                    }
                    val outputs = allOutputs.filter { it.fieldLabel == null }
                    if (outputs.isNotEmpty() && spec.id != "Variables.SetVariable") {
                        Fold("Variables produced", producedOpen, trailing = {
                            if (!producedOpen) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { outputs.take(2).forEach { o -> VariableChip(draft.outputs[o.key] ?: o.defaultName, off = o.key in draft.outputsOff) } }
                        }) { producedOpen = !producedOpen }
                        AnimatedVisibility(producedOpen) {
                            FlowRow(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                outputs.forEach { o -> VariableChip(draft.outputs[o.key] ?: o.defaultName, onClick = { renaming = o }, off = o.key in draft.outputsOff) }
                            }
                        }
                    }
                    if (spec.block == BlockRole.ErrorBlock) {
                        OnErrorPage(spec, draft.onError, subflows, labels, forBlock = true) { draft = draft.copy(onError = it) }
                    }
                    if (triedSave) issues.filter { i -> fieldErrors.none { i.message.endsWith(it.value) } }.forEach {
                        Text(it.message, style = RpaType.caption, color = c.statusError, modifier = Modifier.padding(top = 6.dp))
                    }
                    Spacer(Modifier.height(24.dp))
                } else {
                    OnErrorPage(spec, draft.onError, subflows, labels) { draft = draft.copy(onError = it) }
                }
            }

            // Footer
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            Column(Modifier.fillMaxWidth().background(c.surfaceAtelier).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!onErrorPage) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // only actions that can raise an error offer On error.
                    if (spec.block != BlockRole.ErrorBlock && (spec.errors.isNotEmpty() || !draft.onError.isDefault)) IconTextButton(Icons.Rounded.Shield, "On error", highlight = !draft.onError.isDefault, modifier = Modifier.weight(1f)) { onErrorPage = true }
                    if (spec.isTestable) IconTextButton(Icons.Rounded.Science, "Test", modifier = Modifier.weight(1f)) { onTest(draft) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RpaButton("Cancel", onCancel, modifier = Modifier.weight(1f))
                    RpaButton(if (isNew) "Add" else "Save", primary = true, modifier = Modifier.weight(1f), onClick = {
                        if (issues.isEmpty()) onSave(draft) else { triedSave = true; onErrorPage = false }
                    })
                }
            }
        }
    }

    renaming?.let { o ->
        OutputDialog(o, draft.outputs[o.key] ?: o.defaultName, o.key !in draft.outputsOff, onDone = { name, on ->
            if (name != null) draft = draft.copy(outputs = draft.outputs + (o.key to name.trim().ifBlank { o.defaultName }), outputsOff = if (on) draft.outputsOff - o.key else draft.outputsOff + o.key)
            renaming = null
        })
    }
}
@Composable
private fun IconTextButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, highlight: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Row(modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, if (highlight) c.statusWarning else c.hairline, RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = if (highlight) c.statusWarning else c.inkSecondary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = RpaType.label, color = c.inkPrimary, maxLines = 1, softWrap = false)
    }
}
/** "> Advanced" / "> Variables produced" fold. */
@Composable
private fun Fold(title: String, open: Boolean, trailing: @Composable () -> Unit = {}, onToggle: () -> Unit) {
    val c = KaivoTheme.colors
    val arrow by animateFloatAsState(if (open) 90f else 0f, label = "fold")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onToggle).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.ChevronRight, null, tint = c.inkSecondary, modifier = Modifier.size(20.dp).rotate(arrow))
        Spacer(Modifier.width(6.dp))
        Text(title, style = RpaType.bodyStrong, color = c.inkPrimary)
        Spacer(Modifier.width(10.dp))
        trailing()
    }
}
@Composable
private fun NoteField(note: String, onChange: (String) -> Unit) {
    val c = KaivoTheme.colors
    BasicTextField(note, onChange, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.royalGold.copy(alpha = 0.07f)).border(1.dp, c.royalGold.copy(alpha = 0.18f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        decorationBox = { inner -> Box { if (note.isEmpty()) Text("Add note", style = RpaType.body, color = c.inkMuted); inner() } })
}
/** A label, its ⓘ help, the input, and its error. */
@Composable
internal fun FieldBlock(label: String, help: String = "", error: String? = null, content: @Composable () -> Unit) {
    val c = KaivoTheme.colors
    var showHelp by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = RpaType.label, color = c.inkSecondary)
            if (help.isNotBlank()) Icon(Icons.Outlined.Info, "About $label", tint = if (showHelp) c.royalGold else c.inkMuted, modifier = Modifier.size(28.dp).clip(CircleShape).clickable { showHelp = !showHelp }.padding(6.dp))
        }
        Spacer(Modifier.height(6.dp))
        content()
        AnimatedVisibility(showHelp) { Text(help, style = RpaType.caption, color = c.inkMuted, modifier = Modifier.padding(top = 6.dp)) }
        if (error != null) Text(error, style = RpaType.caption, color = c.statusError, modifier = Modifier.padding(top = 6.dp))
    }
}
/**
 * The (i) panel: what the action does, then — in plain words for people new to automation — how to use it, an
 * example, and a tip. Scrolls on its own so it never pushes the fields off the screen.
 */
@Composable
private fun ActionHelp(spec: ActionSpec) {
    val c = KaivoTheme.colors
    val guide = ActionGuides.of(spec.id)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(c.surfaceCard)
            .border(1.dp, c.royalGold.copy(alpha = 0.35f), RoundedCornerShape(16.dp)).heightIn(max = 330.dp).verticalScroll(rememberScrollState()).padding(14.dp),
    ) {
        Text(spec.description, style = RpaType.body, color = c.inkPrimary)
        if (guide == null) return@Column
        Spacer(Modifier.height(12.dp))
        Text("HOW TO USE", style = RpaType.caption, color = c.royalGold)
        guide.steps.forEachIndexed { i, step ->
            Row(Modifier.padding(top = 6.dp)) {
                Box(Modifier.size(20.dp).clip(CircleShape).background(c.royalGold.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", style = RpaType.caption, color = c.royalGold)
                }
                Spacer(Modifier.width(10.dp))
                Text(step, style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("EXAMPLE", style = RpaType.caption, color = c.royalGold)
        Text(
            guide.example, style = RpaType.secondary, color = c.inkPrimary,
            modifier = Modifier.padding(top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.royalGold.copy(alpha = 0.08f)).padding(10.dp),
        )
        guide.tip?.let { tip ->
            Spacer(Modifier.height(10.dp))
            Text("Tip: $tip", style = RpaType.secondary, color = c.inkSecondary)
        }
    }
}
/** What reference fields can pick from: the subflow's labels, the flow's other subflows, other flows. */
internal data class EditorRefs(val labels: List<String>, val subflows: List<String>, val flows: List<RpaFlow>, val apps: List<AppInfo>, val onNeedApps: () -> Unit, val files: FileBrowsing?,
    val uiElements: List<UiElement> = emptyList(), val onPickElement: ((UiElement?) -> Unit) -> Unit = {},
    val images: List<RpaImage> = emptyList(), val onCaptureImage: ((RpaImage?) -> Unit) -> Unit = {},
    val webUrl: String = "https://", val onPickWebElement: (String, (UiElement?) -> Unit) -> Unit = { _, _ -> },
    val onSaveElement: (UiElement) -> Unit = {}, val onTestElement: (UiElement, (List<Int>?) -> Unit) -> Unit = { _, _ -> },
    val onRepairElement: (UiElement, (UiElement?) -> Unit) -> Unit = { _, _ -> })
/** A called flow's input variable as a parameter of Run RPA flow ("Input.<name>"). */
private fun inputParam(v: FlowVariable) = ParamSpec(
    key = RunFlowActions.inputKey(v), label = v.shownName,
    type = if (v.type == FlowVariable.DataType.Number) ParamType.Number else ParamType.General,
    description = v.description.ifBlank { "${v.type.label} input of the called flow" },
    optional = v.optional || v.defaultValue.isNotEmpty(),
)
/** A called flow's output variable as a produced variable of Run RPA flow ("Output.<name>"). */
private fun outputSpec(v: FlowVariable) = OutputSpec(RunFlowActions.outputKey(v), v.shownName, v.type.label, v.description.ifBlank { "Output of the called flow" })
@Composable
private fun ParamRow(spec: ActionSpec, p: ParamSpec, values: Map<String, String>, variables: List<PickableVariable>, refs: EditorRefs, error: String?, set: (String, String) -> Unit) {
    val c = KaivoTheme.colors
    val value = values[p.key] ?: p.default ?: ""
    /** A web element capture waiting for its page address. */
    var pendingWebPick by remember { mutableStateOf<((UiElement?) -> Unit)?>(null) }
    if (p.type == ParamType.Bool) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(p.label, style = RpaType.body, color = c.inkPrimary, modifier = Modifier.weight(1f))
            Switch(value.equals("true", true), { set(p.key, if (it) "True" else "False") },
                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = c.royalGold, uncheckedTrackColor = c.surfaceCard, uncheckedBorderColor = c.hairline))
        }
        return
    }
    FieldBlock(p.label + if (p.optional) " (optional)" else "", p.description, error) {
        when (p.type) {
            ParamType.Choice -> RpaDropdown(p.options, p.options.firstOrNull { it.value == value } ?: Option(value, value), { it.label }, { set(p.key, it.value) })
            ParamType.TableEditor -> TableField(value) { set(p.key, it) }
            ParamType.LabelRef -> ReferenceField(refs.labels, value, "This subflow has no labels yet. Add a Label action first.") { set(p.key, it) }
            ParamType.SubflowRef -> ReferenceField(refs.subflows, value, "This flow has no other subflows yet. Add one with + Subflow.") { set(p.key, it) }
            ParamType.FlowRef -> FlowField(refs.flows, value) { f -> set(p.key, f.id); set("FlowName", f.name) }
            ParamType.AppRef -> AppField(values["AppName"].orEmpty(), value, refs.apps, refs.onNeedApps) { a -> set(p.key, a.packageName); set("AppName", a.label) }
            ParamType.FilterRules -> RulesField(
                summary = rulesCount(value, filter = true),
                dialog = { done -> FilterRulesDialog(value, forList = spec.id == "Variables.FilterList", onDone = { v -> if (v != null) set(p.key, v); done() }) },
            )
            ParamType.Code -> CodeField(value, variables) { set(p.key, it) }
            ParamType.UiElementRef -> {
                // Browser steps use web elements; every other step uses elements of phone apps.
                val web = spec.group == com.kaivoflow.core.rpa.actions.BrowserActions.GROUP
                UiElementField(value, refs.uiElements.filter { it.isWeb == web }, optional = p.optional, web = web, webUrl = refs.webUrl,
                    onCapture = if (web) { done -> pendingWebPick = done } else refs.onPickElement, refs = refs) { el -> set(p.key, el?.id.orEmpty()); set(p.key + "Name", el?.name.orEmpty()) }
                pendingWebPick?.let { done -> com.kaivoflow.feature.rpa.panels.WebAddressDialog(refs.webUrl, onGo = { url -> pendingWebPick = null; refs.onPickWebElement(url, done) }, onDismiss = { pendingWebPick = null }) }
            }
            ParamType.ImageRef -> ImageField(value, refs.images, onCapture = refs.onCaptureImage) { img -> set(p.key, img.id); set(p.key + "Name", img.name) }
            ParamType.FilePath, ParamType.FolderPath -> PathField(value, p.type == ParamType.FolderPath, variables, refs.files, error != null) { set(p.key, it) }
            ParamType.JoinRules -> RulesField(
                summary = rulesCount(value, filter = false),
                dialog = { done -> JoinRulesDialog(value, onDone = { v -> if (v != null) set(p.key, v); done() }) },
            )
            else -> TemplateField(
                value = value, onChange = { set(p.key, it) },
                numeric = p.type == ParamType.Number,
                variableOnly = p.type == ParamType.VariableRef,
                multiline = spec.id == "Variables.SetVariable" || spec.id == "File.WriteText" && p.key == "Text" || p.key == "Json" || p.key == "CSVText" || p.key == "Comment",
                variables = variables, error = error != null,
            )
        }
    }
}
