package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.BrowserLibrary
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.DownloadDraft
import com.kaivoflow.feature.browser.FindState
import com.kaivoflow.feature.browser.engine.HitInfo
import java.text.DateFormat
import java.util.Date

/** Confirm a download: rename it, see where it goes and how big it is. */
/** Bookmarks and history in one sheet. */
@Composable
internal fun LibrarySheetContent(
    library: BrowserLibrary,
    startWithHistory: Boolean,
    onOpen: (String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    startWithSaved: Boolean = false,
    savedPages: List<java.io.File> = emptyList(),
    onDeleteSaved: (java.io.File) -> Unit = {},
) {
    val colors = KaivoTheme.colors
    var history by remember { mutableStateOf(startWithHistory) }
    var saved by remember { mutableStateOf(startWithSaved) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.86f).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("Bookmarks", !history && !saved, { history = false; saved = false }, icon = Icons.Rounded.Bookmark)
            Spacer(Modifier.width(8.dp))
            Pill("History", history && !saved, { history = true; saved = false }, icon = Icons.Rounded.History)
            Spacer(Modifier.width(8.dp))
            Pill("Saved", saved, { saved = true }, icon = Icons.Rounded.Folder)
            Spacer(Modifier.weight(1f))
            if (history && !saved && library.history.isNotEmpty()) {
                Text("Clear", color = colors.velvetRose, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClearHistory).padding(10.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        val rows: List<Triple<String, String, String>> = if (saved) {
            savedPages.sortedByDescending { it.lastModified() }.map { f ->
                Triple("file://" + f.absolutePath, f.nameWithoutExtension.substringBeforeLast('-'), format.format(Date(f.lastModified())) + " · " + com.kaivoflow.core.browser.formatBytes(f.length()))
            }
        } else if (history) {
            library.history.map { Triple(it.url, it.title.ifBlank { it.url }, format.format(Date(it.visitedAt))) }
        } else {
            library.bookmarks.map { Triple(it.url, it.title, UrlResolver.hostOf(it.url).orEmpty()) }
        }
        if (rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(when { saved -> "No saved pages. Use Menu › Save page for offline."; history -> "No history yet"; else -> "No bookmarks yet. Tap the star in the menu to add one." }, color = colors.inkSecondary)
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                items(rows, key = { it.first + it.third }) { (url, title, sub) ->
                    Row(
                        Modifier.fillMaxWidth().animateItem().clip(RoundedCornerShape(14.dp)).clickable { onOpen(url) }.padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LetterTile(UrlResolver.hostOf(url) ?: title, size = 36)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(title, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(sub, color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                        BrowserIconButton(Icons.Rounded.Close, "Remove", { when { saved -> onDeleteSaved(java.io.File(url.removePrefix("file://"))); history -> onRemoveHistory(url); else -> onRemoveBookmark(url) } }, size = 36, tint = colors.inkMuted)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ClearDataSheetContent(onClear: (history: Boolean, cookies: Boolean, cache: Boolean, storage: Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    var history by remember { mutableStateOf(true) }
    var cookies by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf(true) }
    var storage by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp)) {
        SheetTitle("Clear browsing data", "Cookies and site storage keep you signed in; clearing them signs you out")
        Spacer(Modifier.height(6.dp))
        CheckRow("Browsing history", history) { history = it }
        CheckRow("Cookies (signs you out)", cookies) { cookies = it }
        CheckRow("Cached images and files", cache) { cache = it }
        CheckRow("Site storage (local data of web apps)", storage) { storage = it }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(50.dp).clip(RoundedCornerShape(25.dp)).background(colors.velvetRose).clickable { onClear(history, cookies, cache, storage) },
            contentAlignment = Alignment.Center,
        ) { Text("Clear now", color = Color.White, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onChange(!checked) }.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, colors = CheckboxDefaults.colors(checkedColor = colors.royalGold, checkmarkColor = Color.Black, uncheckedColor = colors.inkSecondary))
        Text(label, color = colors.inkPrimary, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Find in page, docked above the keyboard. */
@Composable
internal fun FindBar(state: FindState, onQuery: (String) -> Unit, onNext: (Boolean) -> Unit, onClose: () -> Unit) {
    val colors = KaivoTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        Modifier.fillMaxWidth().background(colors.surfaceAtelier).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = state.query,
            onValueChange = onQuery,
            singleLine = true,
            textStyle = TextStyle(color = colors.inkPrimary, fontSize = 15.sp),
            cursorBrush = SolidColor(colors.royalGold),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onNext(true) }),
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(colors.surfaceCard).padding(horizontal = 14.dp, vertical = 10.dp).focusRequester(focus),
            decorationBox = { inner ->
                Box { if (state.query.isEmpty()) Text("Find in page", color = colors.inkMuted, fontSize = 15.sp); inner() }
            },
        )
        Spacer(Modifier.width(8.dp))
        Text(if (state.query.isBlank()) "" else "${state.active}/${state.total}", color = colors.inkSecondary, style = MaterialTheme.typography.labelMedium)
        BrowserIconButton(Icons.Rounded.KeyboardArrowUp, "Previous", { onNext(false) }, size = 40, enabled = state.total > 0)
        BrowserIconButton(Icons.Rounded.KeyboardArrowDown, "Next", { onNext(true) }, size = 40, enabled = state.total > 0)
        BrowserIconButton(Icons.Rounded.Close, "Close", onClose, size = 40)
    }
}

/** Small yes/no dialog used for SSL, site permissions and external apps. */
@Composable
internal fun BrowserDialog(title: String, text: String, confirm: String, dismiss: String, onConfirm: () -> Unit, onDismiss: () -> Unit, danger: Boolean = false) {
    val colors = KaivoTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = { Text(title, color = colors.inkPrimary) },
        text = { Text(text, color = colors.inkSecondary) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = if (danger) colors.velvetRose else colors.royalGold, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss, color = colors.inkSecondary) } },
    )
}

@Suppress("unused")
private val keepIcon = Icons.Rounded.OpenInBrowser
