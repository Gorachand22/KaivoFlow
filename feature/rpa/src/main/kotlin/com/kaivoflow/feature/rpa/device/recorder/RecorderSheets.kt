package com.kaivoflow.feature.rpa.device.recorder

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.ZoomInMap
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.rpa.ui.RpaType

@Composable
internal fun RecorderSheet(r: Recorder) {
    val ui by r.ui.collectAsState()
    val sheet = ui.sheet ?: return
    val c = KaivoTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(10.dp).shadow(24.dp, RoundedCornerShape(26.dp)).clip(RoundedCornerShape(26.dp))
            .background(c.surfaceElevated).background(GlassSheen).border(1.dp, GlassEdge, RoundedCornerShape(26.dp))
            // A tall menu (picture, actions, every value) scrolls instead of running off the screen.
            .heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.82f).dp)
            .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp),
    ) {
        when (sheet) {
            is Recorder.Sheet.Menu -> ElementMenu(r, sheet)
            is Recorder.Sheet.Type -> TypeSheet(r, sheet)
            Recorder.Sheet.Comment -> TextSheet("Add a comment", "A note for whoever reads the flow", "Add", onCancel = r::closeSheet, onOk = r::addComment)
            Recorder.Sheet.RegionName -> TextSheet("Name this region", "Like Search the price", "Save", initial = ui.region, onCancel = r::closeSheet, onOk = r::renameRegion)
            is Recorder.Sheet.Selector -> SelectorSheet(r, sheet)
            is Recorder.Sheet.Website -> TextSheet("Open a website", "Website address", "Open", initial = "", keyboard = KeyboardType.Uri, onCancel = r::closeSheet, onOk = r::openWebsite)
            Recorder.Sheet.ConfirmCancel -> {
                Text("Throw away ${ui.items.size} recorded step${if (ui.items.size == 1) "" else "s"}?", style = RpaType.heading, color = c.inkPrimary)
                Text("Nothing is added to the flow.", style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SheetButton("Keep recording", Modifier.weight(1f)) { r.closeSheet() }
                    SheetButton("Throw away", Modifier.weight(1f), danger = true) { r.closeSheet(); r.finish(false) }
                }
            }
        }
    }
}
@Composable
private fun ElementMenu(r: Recorder, m: Recorder.Sheet.Menu) {
    val c = KaivoTheme.colors
    m.picture?.let { pic ->
        Image(pic.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(2.4f).clip(RoundedCornerShape(16.dp)).background(c.canvasVoid))
        Spacer(Modifier.height(10.dp))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(m.name, style = RpaType.bodyStrong, color = c.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (m.web) "On the web page · <${m.kind}>" else m.kind, style = RpaType.caption, color = c.inkSecondary)
        }
        RoundIcon(Icons.Rounded.ZoomOutMap, "Bigger (its container)", enabled = m.canBigger) { r.menuBigger() }
        RoundIcon(Icons.Rounded.ZoomInMap, "Smaller", enabled = m.canSmaller) { r.menuSmaller() }
        RoundIcon(Icons.Rounded.Close, "Close") { r.closeSheet() }
    }
    Spacer(Modifier.height(12.dp))
    val actions = buildList {
        add(Triple(Icons.Rounded.TouchApp, if (m.web) "Click" else "Tap", "Tap"))
        if (!m.web) { add(Triple(Icons.Rounded.TouchApp, "Long press", "LongPress")); add(Triple(Icons.Rounded.TouchApp, "Double tap", "DoubleTap")) }
        if (m.editable && !m.web) add(Triple(Icons.Rounded.Keyboard, "Type text", "Type"))
        add(Triple(Icons.Rounded.HourglassTop, "Wait for it", "WaitAppear"))
        add(Triple(Icons.Rounded.HourglassBottom, "Wait till gone", "WaitDisappear"))
        add(Triple(Icons.Rounded.PhotoCamera, "Take picture", "Screenshot"))
        if (!m.web) {
            if (m.words.isNotBlank()) add(Triple(Icons.Rounded.TextFields, "Wait for words", "WaitText"))
            add(Triple(Icons.Rounded.ToggleOn, "Wait till usable", "WaitEnabled"))
            if (m.list) add(Triple(Icons.Rounded.TableRows, "Collect rows", "Rows"))
        }
    }
    actions.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { (icon, label, key) -> Tile(icon, label, Modifier.weight(1f)) { r.menuChoose(key) } }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text("READ A VALUE INTO A VARIABLE", style = RpaType.overline, color = c.inkMuted)
    Spacer(Modifier.height(4.dp))
    m.values.forEach { v ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { r.menuChoose("Read:${v.key}") }.padding(horizontal = 6.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(v.label, style = RpaType.label, color = c.inkPrimary, modifier = Modifier.width(110.dp))
            Text(if (v.now.isEmpty()) "(empty)" else "'${v.now.replace('\n', ' ')}'", style = RpaType.secondary, color = if (v.now.isEmpty()) c.inkMuted else c.royalGold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.Check, "Read it", tint = c.inkMuted, modifier = Modifier.size(18.dp))
        }
    }
}
@Composable
private fun TypeSheet(r: Recorder, t: Recorder.Sheet.Type) {
    val c = KaivoTheme.colors
    var text by remember { mutableStateOf(t.current) }
    var hidden by remember { mutableStateOf(t.password) }
    var enter by remember { mutableStateOf(false) }
    Text("Type into ${t.name}", style = RpaType.heading, color = c.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text("Write the text, or a %variable% for a value the flow has.", style = RpaType.caption, color = c.inkSecondary, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
    ExpressionField(text, { text = it }, hidden = hidden, autofocus = true, onDone = { r.type(text, hidden, enter) }, hint = "Text to type")
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Choice(if (hidden) "Hidden (password)" else "Hide (password)", hidden, icon = if (hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility) { hidden = !hidden }
        Choice("Press Enter after", enter) { enter = !enter }
    }
    if (hidden) Text("A password is never saved in the flow. The step will ask you for a variable that holds it.", style = RpaType.caption, color = c.statusWarning, modifier = Modifier.padding(top = 8.dp))
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SheetButton("Cancel", Modifier.weight(1f)) { r.closeSheet() }
        SheetButton("Type it", Modifier.weight(1.4f), primary = true, enabled = text.isNotEmpty() || hidden) { r.type(text, hidden, enter) }
    }
}
/** The step's selector as text, checked as it's typed: green when it reads, red with the reason when not. */
@Composable
private fun SelectorSheet(r: Recorder, sh: Recorder.Sheet.Selector) {
    val c = KaivoTheme.colors
    var field by remember { mutableStateOf(TextFieldValue(sh.text, TextRange(sh.text.length))) }
    val problem = remember(field.text) { runCatching { com.kaivoflow.core.rpa.ui.SelectorText.parse(field.text, sh.web); null }.getOrElse { it.message ?: "This selector doesn't read." } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Text("How step ${sh.index + 1} finds its element", style = RpaType.heading, color = c.inkPrimary)
    Text(if (sh.web) "Like div[Id=\"main\"] > span[Text=\"Total\"]. > is directly inside, :eq(n) the n-th match." else "Like List[Id=\"chats\"] > Button[Text=\"Send\"]. > is directly inside, :eq(n) the n-th match.",
        style = RpaType.caption, color = c.inkSecondary, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.canvasVoid).border(1.5.dp, if (problem != null) Red else c.statusSuccess, RoundedCornerShape(12.dp)).padding(12.dp)) {
        BasicTextField(field, { field = it }, textStyle = RpaType.secondary.copy(color = c.inkPrimary, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
            cursorBrush = SolidColor(c.royalGold), modifier = Modifier.fillMaxWidth().focusRequester(focus))
    }
    Text(problem ?: "Reads well", style = RpaType.caption, color = if (problem != null) Red else c.statusSuccess, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SheetButton("Cancel", Modifier.weight(1f)) { r.closeSheet() }
        SheetButton("Save", Modifier.weight(1.4f), primary = true, enabled = problem == null) { r.saveSelector(sh.index, field.text) }
    }
}
@Composable
private fun TextSheet(title: String, hint: String, ok: String, initial: String = "", keyboard: KeyboardType = KeyboardType.Text, onCancel: () -> Unit, onOk: (String) -> Unit) {
    val c = KaivoTheme.colors
    // What's there already starts selected: typing replaces it, a tap puts the cursor in to change it.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val text = field.text
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Text(title, style = RpaType.heading, color = c.inkPrimary)
    Spacer(Modifier.height(10.dp))
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 11.dp)) {
        if (text.isEmpty()) Text(hint, style = RpaType.body, color = c.inkMuted)
        BasicTextField(field, { field = it }, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onOk(text) }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus))
    }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SheetButton("Cancel", Modifier.weight(1f)) { onCancel() }
        SheetButton(ok, Modifier.weight(1.4f), primary = true, enabled = text.isNotBlank()) { onOk(text) }
    }
}

// endregion

// region Small parts
