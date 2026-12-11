package com.kaivoflow.feature.rpa.panels

import com.kaivoflow.feature.rpa.ui.RpaDialog
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.ui.SelectorText
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.core.rpa.ui.UiSelector
import com.kaivoflow.feature.rpa.ui.EmptyHint
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.SectionLabel
import java.io.File

/**
 * The Elements pane: elements picked in phone apps or on web pages (or captured by the recorder), each with its
 * picture, name and where it lives. "Add" picks a new one; tapping one opens its editor (name and how it's found).
 */
@Composable
fun UiElementsPanel(
    elements: List<UiElement>,
    accessOn: Boolean,
    onAdd: () -> Unit,
    onAllow: () -> Unit,
    onSave: (UiElement) -> Unit,
    onDelete: (UiElement) -> Unit,
    usesOf: (String) -> Int,
    lastWebUrl: String = "https://",
    onAddWeb: (String) -> Unit = {},
    onTest: (UiElement, (List<Int>?) -> Unit) -> Unit = { _, _ -> },
    onRepair: (UiElement, (UiElement?) -> Unit) -> Unit = { _, _ -> },
) {
    val c = KaivoTheme.colors
    var editing by remember { mutableStateOf<UiElement?>(null) }
    var adding by remember { mutableStateOf(false) }
    var askUrl by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (!accessOn) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.statusWarning.copy(alpha = 0.12f)).border(1.dp, c.statusWarning.copy(alpha = 0.5f), RoundedCornerShape(14.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Switch on KaivoFlow's accessibility service to pick elements in other apps (web elements don't need it).", style = RpaType.secondary, color = c.inkPrimary, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                RpaButton("Allow", onAllow, primary = true)
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("${elements.size} element${if (elements.size == 1) "" else "s"}", Modifier.weight(1f))
            Box {
                RpaButton("+ Add element", { adding = true }, primary = true)
                DropdownMenu(adding, { adding = false }, modifier = Modifier.background(c.surfaceElevated)) {
                    DropdownMenuItem(text = { Text("In a phone app") }, leadingIcon = { Icon(Icons.Rounded.TouchApp, null) }, onClick = { adding = false; onAdd() })
                    DropdownMenuItem(text = { Text("On a web page") }, leadingIcon = { Icon(Icons.Rounded.Language, null) }, onClick = { adding = false; askUrl = true })
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (elements.isEmpty()) EmptyHint("No elements yet", "Tap Add, open the app or web page, then touch the button or field the flow should use. Recording adds them too.", "touch")
        else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(elements, key = { it.id }) { el ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(14.dp)).clickable { editing = el }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ElementPicture(el, 52)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(el.name, style = RpaType.body, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text((if (el.isWeb) "Web · " else "") + el.appName.ifBlank { el.app.ifBlank { el.url } }, style = RpaType.caption, color = c.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    editing?.let { el ->
        UiElementEditor(el, usesOf(el.id), onSave = { onSave(it); editing = null }, onDelete = { onDelete(el); editing = null }, onDismiss = { editing = null },
            onTest = onTest, onRepair = { cur, done -> onRepair(cur) { fixed -> if (fixed != null) editing = fixed; done(fixed) } })
    }
    if (askUrl) WebAddressDialog(lastWebUrl, onGo = { askUrl = false; onAddWeb(it) }, onDismiss = { askUrl = false })
}

/** Asks for the web page to pick an element on. */
@Composable
fun WebAddressDialog(initial: String, onGo: (String) -> Unit, onDismiss: () -> Unit) {
    val c = KaivoTheme.colors
    var url by remember { mutableStateOf(initial) }
    RpaDialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surfaceCard).padding(18.dp)) {
            Text("Pick on a web page", style = RpaType.title, color = c.inkPrimary)
            Text("The page opens in KaivoFlow's browser; tap the element there.", style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(12.dp)) {
                BasicTextField(url, { url = it }, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RpaButton("Cancel", onDismiss, modifier = Modifier.weight(1f))
                RpaButton("Open", { onGo(url) }, primary = true, enabled = url.trim().length > 8, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The element's picture from when it was picked, or an icon (a globe for web elements). */
@Composable
fun ElementPicture(el: UiElement, size: Int) {
    val c = KaivoTheme.colors
    val bitmap = remember(el.image) { el.image.takeIf { it.isNotBlank() && File(it).isFile }?.let { runCatching { BitmapFactory.decodeFile(it)?.asImageBitmap() }.getOrNull() } }
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap, el.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp))
        else Icon(if (el.isWeb) Icons.Rounded.Language else Icons.Rounded.TouchApp, null, tint = c.royalGold, modifier = Modifier.size((size / 2).dp))
    }
}

/**
 * An element's editor: its picture, its name and how the flow finds it. Each selector is one line of text
 * (CSS-like), coloured as it's written and checked as you type: green when it reads well, red with the reason
 * when it doesn't. Test shows on the app's screen what each selector finds; Repair picks the element again and
 * keeps its name and the steps that use it.
 */
@Composable
internal fun UiElementEditor(
    element: UiElement, uses: Int, onSave: (UiElement) -> Unit, onDelete: (() -> Unit)?, onDismiss: () -> Unit,
    onTest: (UiElement, (List<Int>?) -> Unit) -> Unit, onRepair: (UiElement, (UiElement?) -> Unit) -> Unit,
) {
    val c = KaivoTheme.colors
    var draft by remember(element) { mutableStateOf(element) }
    /** Each selector's text as typed (it may not read yet); saved only when every one reads. */
    val texts = remember(element) { mutableStateListOf(*element.selectors.map { SelectorText.format(it) }.toTypedArray()) }
    var counts by remember(element) { mutableStateOf<List<Int>?>(null) }
    var testing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    val problems = texts.map { t -> runCatching { SelectorText.parse(t, draft.isWeb); null }.getOrElse { it.message ?: "This selector doesn't read." } }
    fun built(): UiElement = draft.copy(name = draft.name.trim().ifBlank { element.name }, selectors = texts.mapIndexed { i, t ->
        val old = draft.selectors.getOrNull(i)
        SelectorText.parse(t, draft.isWeb).copy(name = old?.name ?: "Custom ${i + 1}", enabled = old?.enabled ?: true)
    })
    RpaDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.canvasVoid).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (draft.isWeb) "Web element" else "UI element", style = RpaType.title, color = c.inkPrimary, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.Info, "How selectors work", tint = if (help) c.royalGold else c.inkSecondary, modifier = Modifier.size(42.dp).clip(CircleShape).clickable { help = !help }.padding(9.dp))
                if (onDelete != null) Icon(Icons.Rounded.Delete, "Delete", tint = c.statusError, modifier = Modifier.size(42.dp).clip(CircleShape).clickable { confirmDelete = true }.padding(9.dp))
                Icon(Icons.Rounded.Close, "Close", tint = c.inkSecondary, modifier = Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onDismiss).padding(9.dp))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                ElementSnapshot(draft)
                Spacer(Modifier.height(12.dp))
                SectionLabel("Name")
                Spacer(Modifier.height(4.dp))
                Field(draft.name) { draft = draft.copy(name = it) }
                Text(if (draft.isWeb) "On ${draft.url.ifBlank { draft.appName }}" else "In ${draft.appName.ifBlank { draft.app }}", style = RpaType.caption, color = c.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("How the flow finds it", Modifier.weight(1f))
                    if (!draft.isWeb) ActionChip(Icons.Rounded.Science, if (testing) "Testing…" else "Test", enabled = !testing && problems.all { it == null }) {
                        testing = true
                        onTest(built()) { r -> testing = false; counts = r }
                    }
                    Spacer(Modifier.width(6.dp))
                    ActionChip(Icons.Rounded.Build, "Repair") { onRepair(draft) { fixed -> if (fixed != null) { counts = null } } }
                }
                if (help) Text(
                    "The first selector that finds exactly one element is used; the others are back-ups. " +
                        (if (draft.isWeb) "Example: div[Class*=\"card\"]:eq(1) > a[Text=\"Buy\"]" else "Example: List[Id=\"chats\"] > View:eq(2) Button[Text=\"Send\"]") +
                        "\n>  directly inside · space  anywhere inside · :eq(n)  the n-th match (0 = first)\n=  is · !=  is not · *=  contains · ^=  starts with · \$=  ends with · @=  pattern · %Variable% in a value" +
                        if (draft.isWeb) "\nAttributes: Text, Id, Class, Href, Name, Title, Value, Placeholder, AriaLabel, Type, Src, Alt, Role, or any other (data-testid…)"
                        else "\nAttributes: Text, Label, Id, Hint, Index, Class, Enabled, Checked, Selected, Clickable",
                    style = RpaType.caption, color = c.inkSecondary, modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(8.dp))
                texts.forEachIndexed { i, t ->
                    val sel = draft.selectors.getOrNull(i)
                    SelectorLine(
                        name = sel?.name ?: "Custom ${i + 1}", text = t, web = draft.isWeb, enabled = sel?.enabled ?: true, first = i == 0, problem = problems[i],
                        found = counts?.getOrNull(i),
                        onText = { texts[i] = it; counts = null },
                        onEnabled = { on -> draft = draft.copy(selectors = draft.selectors.toMutableList().also { l -> if (i < l.size) l[i] = l[i].copy(enabled = on) }) },
                        onUp = if (i > 0) ({
                            val x = texts.removeAt(i); texts.add(i - 1, x)
                            draft = draft.copy(selectors = draft.selectors.toMutableList().also { l -> if (i < l.size) { val y = l.removeAt(i); l.add(i - 1, y) } })
                            counts = null
                        }) else null,
                        onDelete = if (texts.size > 1) ({
                            texts.removeAt(i)
                            draft = draft.copy(selectors = draft.selectors.toMutableList().also { l -> if (i < l.size) l.removeAt(i) })
                            counts = null
                        }) else null,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable {
                    texts.add(texts.firstOrNull().orEmpty())
                    draft = draft.copy(selectors = draft.selectors + UiSelector("Custom ${draft.selectors.size + 1}"))
                }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Add, null, tint = c.royalGold, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add a selector", style = RpaType.body, color = c.royalGold)
                }
                Spacer(Modifier.height(16.dp))
            }
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RpaButton("Cancel", onDismiss, modifier = Modifier.weight(1f))
                RpaButton(if (problems.any { it != null }) "Fix the red selector" else "Save", { onSave(built()) }, primary = true, enabled = problems.all { it == null }, modifier = Modifier.weight(1f))
            }
        }
    }
    if (confirmDelete) RpaDialog(onDismissRequest = { confirmDelete = false }) {
        Column(Modifier.clip(RoundedCornerShape(20.dp)).background(c.surfaceCard).padding(20.dp)) {
            Text("Delete ${element.name}?", style = RpaType.title, color = c.inkPrimary)
            Spacer(Modifier.height(8.dp))
            Text(if (uses > 0) "$uses step${if (uses == 1) " uses" else "s use"} it; ${if (uses == 1) "it" else "they"} will need another element." else "No step uses it.", style = RpaType.secondary, color = c.inkSecondary)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RpaButton("Keep", { confirmDelete = false })
                RpaButton("Delete", { confirmDelete = false; onDelete?.invoke() }, primary = true)
            }
        }
    }
}

/** The element's picture as it was recorded or picked (with its red box), wide like the recorder's cards. */
@Composable
private fun ElementSnapshot(el: UiElement) {
    val c = KaivoTheme.colors
    val bitmap = remember(el.image) { el.image.takeIf { it.isNotBlank() && File(it).isFile }?.let { runCatching { BitmapFactory.decodeFile(it)?.asImageBitmap() }.getOrNull() } }
    if (bitmap == null) { ElementPicture(el, 72); return }
    Image(bitmap, el.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp).clip(RoundedCornerShape(16.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(16.dp)))
}

/** One selector: ticked or not, tried first or a back-up, and its text, coloured and checked as it's typed. */
@Composable
private fun SelectorLine(
    name: String, text: String, web: Boolean, enabled: Boolean, first: Boolean, problem: String?, found: Int?,
    onText: (String) -> Unit, onEnabled: (Boolean) -> Unit, onUp: (() -> Unit)?, onDelete: (() -> Unit)?,
) {
    val c = KaivoTheme.colors
    val edge = when { problem != null -> c.statusError; !enabled -> c.hairline; else -> c.statusSuccess.copy(alpha = 0.7f) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).border(1.dp, if (first && enabled) c.royalGold.copy(alpha = 0.5f) else c.hairline, RoundedCornerShape(14.dp)).padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(enabled, onEnabled, colors = CheckboxDefaults.colors(checkedColor = c.royalGold, checkmarkColor = Color.Black, uncheckedColor = c.inkMuted))
            Column(Modifier.weight(1f)) {
                Text(name, style = RpaType.body, color = if (enabled) c.inkPrimary else c.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (first) Text("tried first", style = RpaType.caption, color = c.royalGold)
            }
            if (found != null && found >= 0) Text(
                when (found) { 0 -> "finds none"; 1 -> "finds 1 ✓"; else -> "finds $found" }, style = RpaType.caption,
                color = if (found == 1) c.statusSuccess else c.statusWarning,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background((if (found == 1) c.statusSuccess else c.statusWarning).copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
            onUp?.let { Icon(Icons.Rounded.ArrowUpward, "Try earlier", tint = c.inkSecondary, modifier = Modifier.size(36.dp).clip(CircleShape).clickable(onClick = it).padding(8.dp)) }
            onDelete?.let { Icon(Icons.Rounded.Delete, "Delete selector", tint = c.inkSecondary, modifier = Modifier.size(36.dp).clip(CircleShape).clickable(onClick = it).padding(8.dp)) }
        }
        val highlight = remember(c) { SelectorHighlight(c.imperialAmethyst, c.royalGold, c.stepSaas, c.statusSuccess, c.inkMuted) }
        Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).border(1.5.dp, edge, RoundedCornerShape(10.dp)).padding(10.dp)) {
            BasicTextField(text, onText, textStyle = RpaType.secondary.copy(color = c.inkPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                cursorBrush = SolidColor(c.royalGold), visualTransformation = highlight, modifier = Modifier.fillMaxWidth())
        }
        Text(problem ?: "Reads well", style = RpaType.caption, color = if (problem != null) c.statusError else c.statusSuccess, modifier = Modifier.padding(start = 12.dp, top = 4.dp))
    }
}

/** Colours a selector as it's written: kinds, attribute names, quoted values, :eq(n), and the rest dimmed. */
private class SelectorHighlight(private val kind: Color, private val attr: Color, private val value: Color, private val pseudo: Color, private val punct: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val out = buildAnnotatedString {
            append(s)
            var i = 0
            var inBracket = false
            while (i < s.length) {
                val ch = s[i]
                when {
                    ch == '"' -> {
                        var j = i + 1
                        while (j < s.length && s[j] != '"') { if (s[j] == '\\') j++; j++ }
                        val end = (j + 1).coerceAtMost(s.length)
                        addStyle(SpanStyle(color = value), i, end); i = end; continue
                    }
                    ch == '[' -> { inBracket = true; addStyle(SpanStyle(color = punct), i, i + 1) }
                    ch == ']' -> { inBracket = false; addStyle(SpanStyle(color = punct), i, i + 1) }
                    ch == ':' && !inBracket -> {
                        var j = i + 1
                        while (j < s.length && s[j] != ' ' && s[j] != '>' && s[j] != '[') { j++; if (s[j - 1] == ')') break }
                        addStyle(SpanStyle(color = pseudo), i, j); i = j; continue
                    }
                    ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '*' -> {
                        var j = i
                        while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '-' || s[j] == '_' || s[j] == '*')) j++
                        addStyle(SpanStyle(color = if (inBracket) attr else kind, fontWeight = if (inBracket) FontWeight.Normal else FontWeight.SemiBold), i, j); i = j; continue
                    }
                    !ch.isWhitespace() -> addStyle(SpanStyle(color = punct), i, i + 1)
                }
                i++
            }
        }
        return TransformedText(out, OffsetMapping.Identity)
    }
}

@Composable
private fun ActionChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(16.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (enabled) c.royalGold else c.inkMuted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, style = RpaType.caption.copy(fontWeight = FontWeight.Medium), color = if (enabled) c.inkPrimary else c.inkMuted)
    }
}

@Composable
private fun Field(value: String, placeholder: String = "", onChange: (String) -> Unit) {
    val c = KaivoTheme.colors
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 10.dp)) {
        if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = RpaType.body, color = c.inkMuted, maxLines = 1)
        BasicTextField(value, onChange, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold), modifier = Modifier.fillMaxWidth())
    }
}
