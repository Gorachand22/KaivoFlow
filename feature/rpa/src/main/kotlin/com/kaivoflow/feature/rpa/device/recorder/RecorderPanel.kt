package com.kaivoflow.feature.rpa.device.recorder

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.actions.PhoneButton
import com.kaivoflow.core.rpa.record.RecordedItem
import com.kaivoflow.core.rpa.run.StepSummary
import com.kaivoflow.feature.rpa.ui.IconBadge
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.StepSummaryText
import com.kaivoflow.feature.rpa.ui.groupAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val Red = Color(0xFFE5484D)
/** The studio's glass: light falling on the top of a surface, and its lit edge. */
internal val GlassSheen = androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.09f), Color.Transparent))
internal val GlassEdge = androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.34f), Color(0x33F3C677)))

// region The panel: a small pill that opens into the list of recorded steps
@Composable
internal fun RecorderPanel(r: Recorder) {
    val ui by r.ui.collectAsState()
    if (ui.sheet?.typing == true) return
    val c = KaivoTheme.colors
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.58f).dp
    Column(
        Modifier.fillMaxWidth(0.95f).widthIn(max = 520.dp).padding(vertical = 6.dp)
            .shadow(18.dp, RoundedCornerShape(26.dp)).clip(RoundedCornerShape(26.dp))
            .background(c.surfaceElevated).background(GlassSheen)
            .border(1.dp, GlassEdge, RoundedCornerShape(26.dp)),
    ) {
        if (ui.expanded && !ui.atTop) Steps(r, ui, maxH)
        PillRow(r, ui)
        if (ui.expanded && ui.atTop) Steps(r, ui, maxH)
    }
}
@Composable
private fun PillRow(r: Recorder, ui: Recorder.Ui) {
    val c = KaivoTheme.colors
    val last = ui.items.lastOrNull()
    // Tap to open the steps; drag up or down to put the panel where it's out of the way.
    Row(
        Modifier.fillMaxWidth()
            .pointerInput(Unit) { detectVerticalDragGestures { change, dy -> change.consume(); r.dragPanel(dy) } }
            .clickable { r.setExpanded(!ui.expanded) }.padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RecDot(ui.paused, ui.inBrowser)
        Spacer(Modifier.width(10.dp))
        if (last != null) {
            AnimatedContent(last.step.id to last.snapshot, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(220)) }, label = "last") { _ -> Thumb(last, 36, 28) }
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            val headline = when {
                ui.repicking >= 0 -> "Pick again · step ${ui.repicking + 1}"
                ui.menuArmed -> "Element menu"
                ui.paused -> "Paused"
                ui.items.isEmpty() -> "Recording"
                else -> "${ui.items.size} step${if (ui.items.size == 1) "" else "s"}"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(headline, style = RpaType.caption.copy(fontWeight = FontWeight.SemiBold), color = if (ui.paused) c.inkSecondary else c.royalGold, maxLines = 1)
                Icon(if (ui.expanded == ui.atTop) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess, "Show steps", tint = c.inkSecondary, modifier = Modifier.size(16.dp))
            }
            when {
                ui.message != null -> Text(ui.message, style = RpaType.secondary, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ui.paused -> Text("Touches go to the app, nothing is recorded", style = RpaType.secondary, color = c.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ui.inBrowser && last == null -> Text("Use the page. Hold an element for more", style = RpaType.secondary, color = c.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                last == null -> Text("Tap to act · swipe to scroll · hold for more", style = RpaType.secondary, color = c.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                else -> StepSummaryText(StepSummary.parts(last.step), maxLines = 1)
            }
        }
        if (ui.repicking >= 0) RoundIcon(Icons.Rounded.Close, "Stop picking") { r.cancelRepick() }
        else {
            RoundIcon(if (ui.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (ui.paused) "Resume" else "Pause") { r.togglePause() }
        }
        Spacer(Modifier.width(4.dp))
        GoldButton("Done") { r.finish(true) }
    }
}
/** The red recording dot, breathing while recording; a pause bar when paused. */
@Composable
private fun RecDot(paused: Boolean, web: Boolean) {
    val c = KaivoTheme.colors
    val t = rememberInfiniteTransition(label = "rec")
    val s by t.animateFloat(0.75f, 1.15f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "dot")
    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
        if (paused) Icon(Icons.Rounded.Pause, null, tint = c.inkSecondary, modifier = Modifier.size(20.dp))
        else {
            Box(Modifier.size(22.dp).scale(s).clip(CircleShape).background(Red.copy(alpha = 0.22f)))
            Box(Modifier.size(11.dp).clip(CircleShape).background(Red))
        }
    }
}
@Composable
private fun Steps(r: Recorder, ui: Recorder.Ui, maxH: androidx.compose.ui.unit.Dp) {
    val c = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().heightIn(max = maxH)) {
        // Every quick action in view: two even lines of three, none hidden past the panel's edge.
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuickChip(Icons.Rounded.KeyboardReturn, "Enter", Modifier.weight(1f), enabled = ui.items.lastOrNull()?.step?.action == "UI.FillField") { r.pressEnter() }
                QuickChip(Icons.Rounded.Home, "Home", Modifier.weight(1f)) { r.phoneButton(PhoneButton.Home) }
                QuickChip(Icons.Rounded.Language, "Website", Modifier.weight(1f)) { r.askWebsite() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuickChip(Icons.Rounded.AdsClick, "Menu", Modifier.weight(1f)) { r.armMenu() }
                QuickChip(Icons.Rounded.ChatBubbleOutline, "Note", Modifier.weight(1f)) { r.askComment() }
                QuickChip(Icons.Rounded.Undo, "Undo", Modifier.weight(1f), enabled = ui.items.isNotEmpty()) { r.undo() }
            }
        }
        // The region the steps go into, named so several recordings in one flow stay apart.
        Row(
            Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { r.askRegionName() }.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Region", style = RpaType.caption, color = c.inkMuted)
            Spacer(Modifier.width(8.dp))
            Text(ui.region, style = RpaType.caption.copy(fontWeight = FontWeight.SemiBold), color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.Edit, "Rename region", tint = c.royalGold, modifier = Modifier.size(15.dp))
        }
        if (ui.items.isEmpty()) {
            Text("Nothing yet. Every tap, text and choice you make shows up here as a step, with a picture of where it happened.",
                style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
        } else {
            val list = rememberLazyListState()
            LaunchedEffect(ui.items.size) { if (ui.items.isNotEmpty()) list.animateScrollToItem(ui.items.lastIndex) }
            // An opened step shows its settings: scroll so the card starts at the top of the list.
            LaunchedEffect(ui.editing) { if (ui.editing in ui.items.indices) list.animateScrollToItem(ui.editing) }
            LazyColumn(Modifier.weight(1f, fill = false), state = list, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(ui.items, key = { _, it -> it.step.id }) { i, item ->
                    StepCard(r, i, item, editing = ui.editing == i, fresh = i == ui.lastChangedIndex, pulse = ui.pulse)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Cancel recording", style = RpaType.label, color = c.velvetRose, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { r.askCancel() }.padding(8.dp))
            Spacer(Modifier.weight(1f))
            Text("Added to the flow on Done", style = RpaType.caption, color = c.inkMuted, maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
    }
}
@Composable
private fun StepCard(r: Recorder, index: Int, item: RecordedItem, editing: Boolean, fresh: Boolean, pulse: Int) {
    val c = KaivoTheme.colors
    val spec = RpaCatalog.spec(item.step.action)
    val glow = remember { Animatable(0f) }
    LaunchedEffect(pulse, fresh) { if (fresh) { glow.snapTo(1f); glow.animateTo(0f, tween(1200)) } }
    val border by animateColorAsState(if (editing) c.royalGold else c.hairline, label = "border")
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceCard)
            .border(1.dp, if (glow.value > 0.01f) c.royalGold.copy(alpha = 0.3f + glow.value * 0.7f) else border, RoundedCornerShape(12.dp))
            .clickable { r.edit(index) }.padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        // One slim line per step (number, picture, what it does); opening it shows the picture big and its settings.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}", style = RpaType.caption, color = c.inkMuted, modifier = Modifier.width(18.dp))
            if (editing) Thumb(item, 76, 52) else Thumb(item, 40, 28)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(spec?.name ?: item.step.action, style = RpaType.caption.copy(fontWeight = FontWeight.SemiBold), color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                StepSummaryText(StepSummary.parts(item.step), maxLines = if (editing) 3 else 1)
            }
            RoundIcon(Icons.Rounded.DeleteOutline, "Delete step", tint = c.inkSecondary, size = 32) { r.delete(index) }
        }
        if (editing) StepEditor(r, index, item)
    }
}
/** The settings a recorded step can be corrected with, drawn from its action's own parameters. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepEditor(r: Recorder, index: Int, item: RecordedItem) {
    val c = KaivoTheme.colors
    val spec = RpaCatalog.spec(item.step.action) ?: return
    val editable = spec.params.filter { it.key in EDITABLE && it.visibleWhen.all { (k, v) -> (item.step.params[k] ?: "") in v } }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        editable.forEach { p ->
            val value = item.step.params[p.key] ?: p.default.orEmpty()
            Text(p.label, style = RpaType.caption, color = c.inkSecondary)
            when (p.type) {
                // A few choices wrap; a long list stays one line that scrolls sideways (the chosen one first in view).
                ParamType.Choice -> if (p.options.size <= 5) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    p.options.forEach { o -> Choice(o.label, o.value == value) { r.change(index, mapOf(p.key to o.value)) } }
                } else {
                    val row = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = p.options.indexOfFirst { it.value == value }.coerceAtLeast(0))
                    androidx.compose.foundation.lazy.LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(p.options.size) { i -> val o = p.options[i]; Choice(o.label, o.value == value) { r.change(index, mapOf(p.key to o.value)) } }
                    }
                }
                ParamType.Bool -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Choice("On", value.equals("True", true)) { r.change(index, mapOf(p.key to "True")) }
                    Choice("Off", !value.equals("True", true)) { r.change(index, mapOf(p.key to "False")) }
                }
                else -> ExpressionField(value, onChange = { r.change(index, mapOf(p.key to it)) })
            }
        }
        item.element?.selectors?.firstOrNull { it.enabled }?.let { sel ->
            Text("Found by", style = RpaType.caption, color = c.inkSecondary)
            // Every way the recorder found it: tap one to use it first (the rest stay as next tries).
            val ways = item.element?.selectors.orEmpty()
            if (ways.size > 1) androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // Always in the same order, so a choice doesn't jump when it's picked.
                val order = ways.indices.sortedBy { WAY_ORDER.indexOf(ways[it].name).let { k -> if (k < 0) WAY_ORDER.size else k } }
                items(order.size) { k -> val i = order[k]; Choice(wayName(ways[i].name), ways[i] === sel) { r.useSelector(index, i) } }
            }
            Text(com.kaivoflow.core.rpa.ui.SelectorText.format(sel), style = RpaType.caption.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = c.inkPrimary,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).clickable { r.editSelector(index) }.padding(10.dp))
        }
        if (item.element != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuickChip(Icons.Rounded.TouchApp, "Pick again") { r.startRepick(index) }
            QuickChip(Icons.Rounded.Code, "Edit selector") { r.editSelector(index) }
        }
    }
}
private val WAY_ORDER = listOf("By id", "By id and text", "By text", "By text in its place", "By label", "By hint", "By position")
/** A selector's name for the "Found by" choices: the same words the UI element editor shows (By text in its place…). */
private fun wayName(name: String): String = name
/** Settings worth correcting right in the recorder (the rest is in the step's editor in the flow). */
private val EDITABLE = setOf("Text", "How", "State", "Attribute", "Condition", "PressEnter", "Url", "Comment", "Option", "Button", "Direction", "IfNotEmpty")
/** A text that may hold %variables%: the border turns green when it reads well, red with the reason when it doesn't. */
@Composable
internal fun ExpressionField(value: String, onChange: (String) -> Unit, hidden: Boolean = false, autofocus: Boolean = false, onDone: (() -> Unit)? = null, hint: String = "") {
    val c = KaivoTheme.colors
    // The field keeps its own cursor; a new value from outside replaces the text and puts the cursor at the end.
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    val text = field.text
    val problem = remember(text) { if (!text.contains('%')) null else runCatching { RpaExpressions.split(text); null }.getOrElse { it.message ?: "This expression isn't complete." } }
    val ok = text.contains('%') && problem == null
    val edge = when { problem != null -> Red; ok -> c.statusSuccess; else -> c.hairline }
    val focus = remember { FocusRequester() }
    if (autofocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.canvasVoid).border(1.5.dp, edge, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 11.dp)) {
            if (text.isEmpty() && hint.isNotEmpty()) Text(hint, style = RpaType.body, color = c.inkMuted)
            BasicTextField(
                field, { field = it; if (it.text != value) onChange(it.text) }, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold),
                visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (hidden) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        when {
            problem != null -> Text(problem, style = RpaType.caption, color = Red, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
            ok -> Text("Reads well. Variables get their value when the flow runs.", style = RpaType.caption, color = c.statusSuccess, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
        }
    }
}
/** A step's picture (red box on where it happened), or its action's icon when there's none. */
@Composable
private fun Thumb(item: RecordedItem, w: Int, h: Int) {
    val c = KaivoTheme.colors
    val spec = RpaCatalog.spec(item.step.action)
    val bmp by produceState<ImageBitmap?>(null, item.snapshot) {
        value = if (item.snapshot.isBlank()) null else withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(item.snapshot)?.asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.size(w.dp, h.dp).clip(RoundedCornerShape(10.dp)).background(c.canvasVoid), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(w / h.toFloat()))
        else IconBadge(spec?.icon ?: "touch", groupAccent(spec?.group), (minOf(w, h) * 0.8f).toInt())
    }
}

// endregion

// region Sheets: the element menu, typing, a comment, a website
