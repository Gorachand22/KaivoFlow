package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.kaivoflow.feature.browser.FindState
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
    /** The history to list (from the database: searched, and longer as the list is scrolled). */
    historyRows: List<com.kaivoflow.core.browser.HistoryEntry> = library.history,
    historyQuery: String = "",
    onHistoryQuery: (String) -> Unit = {},
    onLoadMoreHistory: () -> Unit = {},
    startWithReadLater: Boolean = false,
    readLater: List<com.kaivoflow.feature.browser.data.ReadLaterRow> = emptyList(),
    onOpenReadLater: (com.kaivoflow.feature.browser.data.ReadLaterRow) -> Unit = {},
    onSetRead: (url: String, read: Boolean) -> Unit = { _, _ -> },
    onRemoveReadLater: (String) -> Unit = {},
) {
    val colors = KaivoTheme.colors
    var history by remember { mutableStateOf(startWithHistory) }
    var saved by remember { mutableStateOf(startWithSaved) }
    var later by remember { mutableStateOf(startWithReadLater) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.86f).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Pill("Bookmarks", !history && !saved && !later, { history = false; saved = false; later = false }, icon = Icons.Rounded.Bookmark)
                Spacer(Modifier.width(8.dp))
                Pill("History", history && !saved && !later, { history = true; saved = false; later = false }, icon = Icons.Rounded.History)
                Spacer(Modifier.width(8.dp))
                val unread = readLater.count { !it.read }
                Pill(if (unread > 0) "Read later  $unread" else "Read later", later, { later = true; saved = false; history = false }, icon = Icons.Rounded.AutoStories)
                Spacer(Modifier.width(8.dp))
                Pill("Saved", saved && !later, { saved = true; later = false }, icon = Icons.Rounded.Folder)
            }
            if (history && !saved && !later && historyRows.isNotEmpty() && historyQuery.isEmpty()) {
                Text("Clear", color = colors.velvetRose, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClearHistory).padding(10.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        if (later) {
            ReadLaterList(readLater, onOpenReadLater, onSetRead, onRemoveReadLater)
            return@Column
        }
        if (history && !saved) {
            androidx.compose.foundation.text.BasicTextField(
                value = historyQuery, onValueChange = onHistoryQuery, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = colors.inkPrimary, fontSize = 15.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.royalGold),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(50)).background(colors.surfaceCard).padding(horizontal = 16.dp, vertical = 10.dp),
                decorationBox = { inner -> Box { if (historyQuery.isEmpty()) Text("Search history", color = colors.inkMuted, fontSize = 15.sp); inner() } },
            )
            Spacer(Modifier.height(4.dp))
        }
        // Saved pages: search inside the pages themselves (their text is read from the saved files, off the main thread).
        var savedQuery by remember { mutableStateOf("") }
        var savedHits by remember { mutableStateOf<Map<String, String>?>(null) }
        if (saved && savedPages.isNotEmpty()) {
            androidx.compose.foundation.text.BasicTextField(
                value = savedQuery, onValueChange = { savedQuery = it }, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = colors.inkPrimary, fontSize = 15.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.royalGold),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(50)).background(colors.surfaceCard).padding(horizontal = 16.dp, vertical = 10.dp),
                decorationBox = { inner -> Box { if (savedQuery.isEmpty()) Text("Search inside saved pages", color = colors.inkMuted, fontSize = 15.sp); inner() } },
            )
            Spacer(Modifier.height(4.dp))
            androidx.compose.runtime.LaunchedEffect(savedQuery, savedPages) {
                val q = savedQuery.trim()
                if (q.length < 2) { savedHits = null; return@LaunchedEffect }
                kotlinx.coroutines.delay(250)
                savedHits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    savedPages.mapNotNull { f ->
                        val text = SavedText.of(f)
                        val hit = com.kaivoflow.core.browser.Mhtml.snippet(text, q) ?: f.nameWithoutExtension.takeIf { it.contains(q, true) }?.let { "Title matches" }
                        hit?.let { "file://" + f.absolutePath to it }
                    }.toMap()
                }
            }
        }
        // Built once per change, not on every redraw: history holds up to 2,000 visits.
        val rows: List<Triple<String, String, String>> = remember(saved, history, historyRows, library.bookmarks, savedPages, savedHits) {
            if (saved) {
                val hits = savedHits
                savedPages.sortedByDescending { it.lastModified() }
                    .filter { hits == null || ("file://" + it.absolutePath) in hits }
                    .map { f ->
                        val path = "file://" + f.absolutePath
                        Triple(path, f.nameWithoutExtension.substringBeforeLast('-'), hits?.get(path) ?: (format.format(Date(f.lastModified())) + " · " + com.kaivoflow.core.browser.formatBytes(f.length())))
                    }
            } else if (history) {
                historyRows.map { Triple(it.url, it.title.ifBlank { it.url }, format.format(Date(it.visitedAt))) }
            } else {
                library.bookmarks.map { Triple(it.url, it.title, UrlResolver.hostOf(it.url).orEmpty()) }
            }
        }
        // A list key must be unique or the list crashes: the same page opened twice in one minute (redirects,
        // "loading…" pages) gave two rows the same url + time.
        val keys = remember(rows) {
            val seen = HashMap<String, Int>()
            rows.map { r -> val base = r.first + "|" + r.third; val n = (seen[base] ?: 0) + 1; seen[base] = n; if (n == 1) base else "$base#$n" }
        }
        if (rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(when { saved && savedHits != null -> "No saved page contains \"${savedQuery.trim()}\""; saved -> "No saved pages. Use Menu › Save page for offline."; history && historyQuery.isNotEmpty() -> "Nothing in history matches"; history -> "No history yet"; else -> "No bookmarks yet. Tap the star in the menu to add one." }, color = colors.inkSecondary)
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                items(rows.size, key = { keys[it] }) { i ->
                    val (url, title, sub) = rows[i]
                    // Near the end of the loaded history: ask the database for more.
                    if (history && !saved && i == rows.lastIndex) androidx.compose.runtime.LaunchedEffect(rows.size) { onLoadMoreHistory() }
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

/** The reading list: unread pages first; each shows whether it can be read offline. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ReadLaterList(
    rows: List<com.kaivoflow.feature.browser.data.ReadLaterRow>,
    onOpen: (com.kaivoflow.feature.browser.data.ReadLaterRow) -> Unit,
    onSetRead: (String, Boolean) -> Unit,
    onRemove: (String) -> Unit,
) {
    val colors = KaivoTheme.colors
    if (rows.isEmpty()) {
        Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("Nothing to read later. On any page, open the menu and tap Read later: the page is kept here with a copy that opens without internet.", color = colors.inkSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    val format = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
        items(rows.size, key = { rows[it].url }) { i ->
            val r = rows[i]
            Row(
                Modifier.fillMaxWidth().animateItem().clip(RoundedCornerShape(14.dp)).clickable { onOpen(r) }.padding(horizontal = 8.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    LetterTile(r.host.ifBlank { r.title }, size = 38)
                    if (!r.read) Box(Modifier.align(Alignment.TopEnd).size(10.dp).clip(RoundedCornerShape(5.dp)).background(colors.royalGold))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.title, color = if (r.read) colors.inkSecondary else colors.inkPrimary, fontWeight = if (r.read) FontWeight.Normal else FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        r.host + " · " + format.format(Date(r.addedAt)) + if (r.archive != null) " · offline copy" else "",
                        color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                BrowserIconButton(if (r.read) Icons.Rounded.MarkEmailUnread else Icons.Rounded.DoneAll, if (r.read) "Mark unread" else "Mark read", { onSetRead(r.url, !r.read) }, size = 36, tint = colors.inkMuted)
                BrowserIconButton(Icons.Rounded.Close, "Remove", { onRemove(r.url) }, size = 36, tint = colors.inkMuted)
            }
        }
    }
}

/** The readable text of saved pages, cached per file version so a search reads each file once. */
internal object SavedText {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()
    fun of(f: java.io.File): String {
        val key = f.absolutePath
        cache[key]?.takeIf { it.first == f.lastModified() }?.let { return it.second }
        val text = runCatching { if (f.length() > 25_000_000) "" else com.kaivoflow.core.browser.Mhtml.text(f.readText()) }.getOrDefault("")
        cache[key] = f.lastModified() to text
        return text
    }
}
