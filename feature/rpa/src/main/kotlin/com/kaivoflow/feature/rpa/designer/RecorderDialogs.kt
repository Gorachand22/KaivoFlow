package com.kaivoflow.feature.rpa.designer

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.feature.rpa.ui.AppPickerDialog
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.SectionLabel

/**
 * Starting the recorder: in a phone app, on the home screen, or on a website in the built-in browser. The four
 * gestures are shown first, since they're all there is to learn.
 */
@Composable
internal fun RecordStartDialog(
    apps: List<AppInfo>,
    onNeedApps: () -> Unit,
    lastUrl: String,
    accessOn: Boolean,
    /** Apps that are web browsers: picking one offers the built-in browser's full web recording. */
    browsers: Set<String> = emptySet(),
    onApps: (String?) -> Unit,
    onWeb: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = KaivoTheme.colors
    var choosingApp by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf(lastUrl.takeIf { it != "https://" }.orEmpty()) }
    RpaDialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surfaceCard).verticalScroll(rememberScrollState()).padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(c.velvetRose.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.TouchApp, null, tint = c.velvetRose, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Recorder", style = RpaType.title, color = c.inkPrimary)
                    Text("Do the task once. Each action becomes a step.", style = RpaType.caption, color = c.inkSecondary)
                }
                Icon(Icons.Rounded.Info, "How it works", tint = if (help) c.royalGold else c.inkSecondary, modifier = Modifier.size(36.dp).clip(CircleShape).clickable { help = !help }.padding(7.dp))
            }
            Spacer(Modifier.height(14.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.canvasVoid).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Gesture(Icons.Rounded.TouchApp, "Tap", "a red box shows the element; it's tapped and saved as a step")
                Gesture(Icons.Rounded.Swipe, "Swipe", "scrolls the app, as always; never a step")
                Gesture(Icons.Rounded.PanTool, "Hold", "the element menu: read its text or value, wait for it, take its picture")
            }
            if (help) Text(
                "Example: start On a website with a search site, tap the search box and type 'gold price today' with Enter, then two-finger tap the price → Read Text. " +
                    "You get Open web page, Fill text field and Get details of element steps, with the price in a variable. Fix or delete any step in the panel before Done.",
                style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(top = 10.dp),
            )
            if (!accessOn) Text("Needs KaivoFlow's accessibility service; you'll be asked to switch it on.", style = RpaType.caption, color = c.statusWarning, modifier = Modifier.padding(top = 10.dp))
            Spacer(Modifier.height(14.dp))
            SectionLabel("Start")
            Spacer(Modifier.height(6.dp))
            Choice(Icons.Rounded.Apps, "In an app", "Choose the app to open first") { onNeedApps(); choosingApp = true }
            Spacer(Modifier.height(6.dp))
            Choice(Icons.Rounded.Home, "On the home screen", "Open apps yourself while recording") { onApps(null) }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.royalGold.copy(alpha = 0.08f)).border(1.dp, c.royalGold.copy(alpha = 0.4f), RoundedCornerShape(14.dp)).padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Language, null, tint = c.royalGold, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) {
                    if (url.isEmpty()) Text("On a website: its address", style = RpaType.body, color = c.inkMuted)
                    AddressField(url, { url = it }, onGo = { if (url.trim().length > 3) onWeb(url) })
                }
                Text("Go", style = RpaType.label, color = if (url.trim().length > 3) Color.Black else c.inkMuted,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(if (url.trim().length > 3) c.royalGold else c.surfaceCard)
                        .clickable(enabled = url.trim().length > 3) { onWeb(url) }.padding(horizontal = 14.dp, vertical = 8.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text("Cancel", style = RpaType.label, color = c.inkSecondary, modifier = Modifier.align(Alignment.End).clip(RoundedCornerShape(10.dp)).clickable(onClick = onDismiss).padding(10.dp))
        }
    }
    var browserPicked by remember { mutableStateOf<AppInfo?>(null) }
    if (choosingApp) AppPickerDialog(apps, onPick = { choosingApp = false; if (it.packageName in browsers) browserPicked = it else onApps(it.packageName) }, onDismiss = { choosingApp = false })
    browserPicked?.let { b -> BrowserChoiceDialog(b.label, url, onWeb = { u -> browserPicked = null; onWeb(u) }, onApp = { browserPicked = null; onApps(b.packageName) }, onDismiss = { browserPicked = null }) }
}

/**
 * A web browser was picked: websites record best in KaivoFlow's browser, where each step finds its element in the
 * page itself (like div[Id="…"] > span) and can read any of its details. Recording in the other browser works too,
 * with the phone's view of the page (what it shows, without the page's code).
 */
@Composable
private fun BrowserChoiceDialog(browser: String, lastUrl: String, onWeb: (String) -> Unit, onApp: () -> Unit, onDismiss: () -> Unit) {
    val c = KaivoTheme.colors
    var url by remember { mutableStateOf(lastUrl) }
    RpaDialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surfaceCard).padding(18.dp)) {
            Text("Recording a website?", style = RpaType.title, color = c.inkPrimary)
            Text("$browser is a web browser. For websites, record in KaivoFlow's browser: every step finds its element in the page itself, and you can read its text, value, link or any attribute.",
                style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Language, null, tint = c.royalGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (url.isEmpty()) Text("Website address", style = RpaType.body, color = c.inkMuted)
                    AddressField(url, { url = it }, onGo = { if (url.trim().length > 3) onWeb(url) })
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("Record in KaivoFlow's browser", style = RpaType.label, color = if (url.trim().length > 3) Color.Black else c.inkMuted,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (url.trim().length > 3) c.royalGold else c.canvasVoid)
                    .clickable(enabled = url.trim().length > 3) { onWeb(url) }.padding(vertical = 13.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text("Record $browser as an app", style = RpaType.label, color = c.inkPrimary,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, c.hairline, RoundedCornerShape(14.dp)).clickable(onClick = onApp).padding(vertical = 13.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text("In $browser, steps see the page the way the phone does: words, labels and positions, not the page's code.",
                style = RpaType.caption, color = c.inkMuted, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun Gesture(icon: ImageVector, title: String, body: String) {
    val c = KaivoTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = c.royalGold, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(title, style = RpaType.label, color = c.inkPrimary, modifier = Modifier.width(98.dp))
        Text(body, style = RpaType.caption, color = c.inkSecondary, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Choice(icon: ImageVector, title: String, body: String, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.royalGold.copy(alpha = 0.08f)).border(1.dp, c.royalGold.copy(alpha = 0.4f), RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.royalGold, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = RpaType.body, color = c.inkPrimary)
            Text(body, style = RpaType.caption, color = c.inkSecondary)
        }
    }
}

/**
 * The website address box. It starts with the last address; the first tap selects all of it, so typing a new
 * address replaces it instead of landing in the middle of the old one ("goo" + "google.com").
 */
@Composable
private fun AddressField(value: String, onValueChange: (String) -> Unit, onGo: () -> Unit) {
    val c = KaivoTheme.colors
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(value)) }
    var justFocused by remember { mutableStateOf(false) }
    if (field.text != value) field = field.copy(text = value)
    BasicTextField(
        value = field,
        onValueChange = { new ->
            // The tap that focused the box only moves the cursor: keep the whole address selected instead.
            field = if (justFocused && new.text == field.text) field.copy(selection = androidx.compose.ui.text.TextRange(0, field.text.length)) else new
            justFocused = false
            if (new.text != value) onValueChange(new.text)
        },
        singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onGo() }),
        modifier = Modifier.fillMaxWidth().onFocusChanged { f ->
            if (f.isFocused && field.text.isNotEmpty()) { field = field.copy(selection = androidx.compose.ui.text.TextRange(0, field.text.length)); justFocused = true }
        },
    )
}
