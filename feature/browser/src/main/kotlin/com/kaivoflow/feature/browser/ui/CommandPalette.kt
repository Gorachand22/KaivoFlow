package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoTheme

/** One thing the palette can do: a name, words it also answers to, a group, and what it runs. */
internal data class Command(val title: String, val group: String, val icon: ImageVector, val keywords: String = "", val run: () -> Unit)

/** Every browser action, built from the menu's own actions so the palette and the menu never disagree. */
internal fun browserCommands(
    a: MenuActions,
    x: MenuExtras,
    more: List<Command>,
): List<Command> = listOf(
    Command("New tab", "Tabs", Icons.Rounded.Add, "open", a.newTab),
    Command("New private tab", "Tabs", Icons.Rounded.VisibilityOff, "incognito switch", a.switchIncognito),
    Command("Show all tabs", "Tabs", Icons.Rounded.Tab, "switcher", a.openTabs),
    Command("Duplicate this tab", "Tabs", Icons.Rounded.ContentCopy, "clone", a.cloneTab),
    Command("Bookmark all tabs", "Tabs", Icons.Rounded.BookmarkAdd, "save", a.bookmarkAll),
    Command("Copy links of all tabs", "Tabs", Icons.Rounded.Link, "", a.copyAllLinks),
    Command("Open links from clipboard", "Tabs", Icons.Rounded.ContentPaste, "paste", a.clipboardLinks),
    Command("Back", "Page", Icons.Rounded.ArrowBack, "previous", a.back),
    Command("Forward", "Page", Icons.Rounded.ArrowForward, "next", a.forward),
    Command("Reload", "Page", Icons.Rounded.Refresh, "refresh", a.reload),
    Command("Find in page", "Page", Icons.Rounded.Search, "search text", a.find),
    Command("Reader view", "Page", Icons.Rounded.ChromeReaderMode, "read article", a.reader),
    Command("Translate page", "Page", Icons.Rounded.Translate, "language", a.translate),
    Command("Desktop site", "Page", Icons.Rounded.Computer, "user agent", a.toggleDesktop),
    Command("Share page", "Page", Icons.Rounded.Share, "send", a.share),
    Command("Copy link", "Page", Icons.Rounded.Link, "url address", a.copyLink),
    Command("Bookmark this page", "Page", Icons.Rounded.Bookmark, "star favourite", a.toggleBookmark),
    Command("Save page for offline", "Page", Icons.Rounded.SaveAlt, "mhtml", a.savePage),
    Command("Read later", "Page", Icons.Rounded.Schedule, "queue", a.readLater),
    Command("Print / save as PDF", "Page", Icons.Rounded.Print, "pdf", a.print),
    Command("View page source", "Page", Icons.Rounded.Code, "html", a.viewSource),
    Command("Open in another app", "Page", Icons.Rounded.OpenInNew, "external", a.openInApp),
    Command("Add to home screen", "Page", Icons.Rounded.AddToHomeScreen, "shortcut pwa", a.addToHome),
    Command("Screenshot", "Page", Icons.Rounded.Screenshot, "capture image", x.screenshot),
    Command("Show QR code", "Page", Icons.Rounded.QrCode, "", x.showQr),
    Command("Scan QR code", "Page", Icons.Rounded.QrCodeScanner, "camera", x.scanQr),
    Command("Picture-in-picture", "Media", Icons.Rounded.PictureInPicture, "pip pop out video", x.pip),
    Command("Background play", "Media", Icons.Rounded.Headphones, "audio lock screen", x.backgroundPlay),
    Command("Page resources", "Media", Icons.Rounded.PermMedia, "images videos files", a.pageResources),
    Command("Grab files from page", "Media", Icons.Rounded.Download, "batch download", a.grabber),
    Command("Media mask", "Media", Icons.Rounded.HideImage, "blur images", a.toggleMask),
    Command("Bookmarks", "Library", Icons.Rounded.Bookmarks, "favourites", a.openBookmarks),
    Command("History", "Library", Icons.Rounded.History, "visited", a.openHistory),
    Command("Downloads", "Library", Icons.Rounded.Download, "files", a.openDownloads),
    Command("Saved pages", "Library", Icons.Rounded.OfflinePin, "offline", a.savedPages),
    Command("Passwords", "Privacy", Icons.Rounded.Key, "logins 2fa totp", x.passwords),
    Command("Suggest a strong password", "Privacy", Icons.Rounded.Password, "generate", x.suggestPassword),
    Command("Site settings & Shields", "Privacy", Icons.Rounded.Shield, "permissions ad block", x.siteSettings),
    Command("Ad blocking on this site", "Privacy", Icons.Rounded.Block, "shields toggle", a.toggleSiteAdBlock),
    Command("Clear browsing data", "Privacy", Icons.Rounded.DeleteSweep, "cookies cache history", a.clearData),
    Command("Import cookies", "Privacy", Icons.Rounded.Cookie, "", x.importCookies),
    Command("Developer tools", "Tools", Icons.Rounded.DeveloperMode, "devtools console network", x.devTools),
    Command("Scripts", "Tools", Icons.Rounded.Javascript, "automation userscript", a.scriptsTile),
    Command("Plugins", "Tools", Icons.Rounded.Extension, "", x.plugins),
    Command("Floating window", "Tools", Icons.Rounded.OpenInFull, "bubble overlay", x.floating),
    Command("Settings", "Browser", Icons.Rounded.Settings, "preferences options", a.openSettings),
    Command("System downloads", "Browser", Icons.Rounded.FolderOpen, "android", a.systemDownloads),
    Command("Exit and keep tabs", "Browser", Icons.Rounded.Logout, "close quit", a.exitRemember),
    Command("Exit and close tabs", "Browser", Icons.Rounded.PowerSettingsNew, "close quit", a.exit),
) + more

/** Ranks [commands] for [query]: title starts first, then word starts, then anywhere, then keyword hits. */
internal fun rankCommands(commands: List<Command>, query: String): List<Command> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return commands
    fun score(c: Command): Int {
        val t = c.title.lowercase()
        return when {
            t.startsWith(q) -> 0
            t.split(' ', '/', '-').any { it.startsWith(q) } -> 1
            t.contains(q) -> 2
            c.keywords.split(' ').any { it.startsWith(q) } -> 3
            c.group.lowercase().startsWith(q) -> 4
            // Initials: "rv" → Reader view.
            t.split(' ').mapNotNull { it.firstOrNull() }.joinToString("").startsWith(q) -> 5
            else -> 99
        }
    }
    return commands.map { it to score(it) }.filter { it.second < 99 }.sortedBy { it.second }.map { it.first }
}

@Composable
internal fun CommandPaletteContent(commands: List<Command>, onRun: (Command) -> Unit) {
    val colors = KaivoTheme.colors
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val shown = remember(query, commands) { rankCommands(commands, query) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f).navigationBarsPadding().imePadding()) {
        SheetTitle("Commands", "Type to find any browser action")
        BasicTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            textStyle = TextStyle(color = colors.inkPrimary, fontSize = 16.sp), cursorBrush = SolidColor(colors.royalGold),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { shown.firstOrNull()?.let(onRun) }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceCard)
                .padding(horizontal = 16.dp, vertical = 13.dp).focusRequester(focus),
            decorationBox = { inner ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = colors.inkMuted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) { if (query.isEmpty()) Text("Reader, PDF, private tab…", color = colors.inkMuted, fontSize = 16.sp); inner() }
                }
            },
        )
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (shown.isEmpty()) item { Text("No command matches \"$query\"", color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(20.dp)) }
            items(shown, key = { it.group + it.title }) { c ->
                Row(
                    Modifier.fillMaxWidth().clickable { onRun(c) }.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(c.icon, null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(c.title, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary, modifier = Modifier.weight(1f))
                    Text(c.group, style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
                }
            }
        }
    }
}

