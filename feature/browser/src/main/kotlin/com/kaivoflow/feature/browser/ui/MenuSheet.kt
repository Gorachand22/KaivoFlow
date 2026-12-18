package com.kaivoflow.feature.browser.ui

import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.VerticalSplit
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.BlurOff
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.AddToHomeScreen
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CopyAll
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Javascript
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.DarkPages
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.PageState

/** Everything the menu can do. Kept as one value so the sheet stays a plain function of state. */
internal class MenuActions(
    val back: () -> Unit,
    val forward: () -> Unit,
    val toggleBookmark: () -> Unit,
    val reload: () -> Unit,
    val share: () -> Unit,
    val openSettings: () -> Unit,
    val newTab: () -> Unit,
    val switchIncognito: () -> Unit,
    val openTabs: () -> Unit,
    val openDownloads: () -> Unit,
    val openBookmarks: () -> Unit,
    val openHistory: () -> Unit,
    val find: () -> Unit,
    val toggleDesktop: () -> Unit,
    val toggleBlockAds: (Boolean) -> Unit,
    val toggleSiteAdBlock: () -> Unit,
    val toggleCapture: (Boolean) -> Unit,
    val toggleJavaScript: (Boolean) -> Unit,
    val toggleDark: (Boolean) -> Unit,
    val pageResources: () -> Unit,
    val translate: () -> Unit,
    val openInApp: () -> Unit,
    val copyLink: () -> Unit,
    val copyAllLinks: () -> Unit,
    val cloneTab: () -> Unit,
    val addShortcut: () -> Unit,
    val print: () -> Unit,
    val viewSource: () -> Unit,
    val clearData: () -> Unit,
    val exitRemember: () -> Unit,
    val exit: () -> Unit,
    val toggleMask: () -> Unit,
    val toggleMaskSite: () -> Unit,
    val grabFiles: () -> Unit,
    val grabber: () -> Unit,
    val scriptsTile: () -> Unit,
    val savePage: () -> Unit,
    val readLater: () -> Unit = {},
    val savedPages: () -> Unit,
    val bookmarkAll: () -> Unit,
    val clipboardLinks: () -> Unit,
    val addToHome: () -> Unit,
    val systemDownloads: () -> Unit,
)

/** Menu entries added in phase 3 (site panel, passwords, video, QR…). */
internal class MenuExtras(
    val siteSettings: () -> Unit,
    val passwords: () -> Unit,
    val pip: () -> Unit,
    val backgroundPlay: () -> Unit,
    val screenshot: () -> Unit,
    val showQr: () -> Unit,
    val scanQr: () -> Unit,
    val suggestPassword: () -> Unit,
    val importCookies: () -> Unit,
    val backgroundPlayOn: Boolean,
    val devTools: () -> Unit = {},
    val scriptAction: () -> Unit = {},
    val scriptsHere: Int = 0,
    val floating: () -> Unit = {},
    val plugins: () -> Unit = {},
    val bear: () -> Unit = {},
    val hawk: () -> Unit = {},
    val commands: () -> Unit = {},
    val watches: () -> Unit = {},
    val split: () -> Unit = {},
    val watchCount: Int = 0,
    val council: () -> Unit = {},
)

@Composable
internal fun MenuSheetContent(
    page: PageState,
    settings: BrowserSettings,
    incognito: Boolean,
    desktopMode: Boolean,
    bookmarked: Boolean,
    captureCount: Int,
    actions: MenuActions,
    maskOn: Boolean = false,
    activeDownloads: Int = 0,
    extras: MenuExtras? = null,
) {
    val colors = KaivoTheme.colors
    val host = UrlResolver.hostOf(page.url)
    val siteWhitelisted = host != null && host in settings.adBlockWhitelist
    val web = !page.isStartPage

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
        // Page header
        if (web) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Favicon(page, host ?: page.title, size = 34)
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(page.title.ifBlank { host.orEmpty() }, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(page.url, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BlockedChip(page.blocked)
            }
            Spacer(Modifier.height(8.dp))
        }

        // A dedicated destination inside Browser, not another KaivoFlow home category.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surfaceCard)
                .border(1.dp, colors.royalGold.copy(alpha = 0.72f), RoundedCornerShape(20.dp))
                .clickable(onClick = actionsCouncil(extras))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(15.dp))
                    .background(colors.royalGold.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Groups, null, tint = colors.royalGold, modifier = Modifier.size(25.dp)) }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("AI Council", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Bring your AI workspaces together", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = colors.royalGold)
        }

        // Quick icon row
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            BrowserIconButton(Icons.Rounded.Home, "KaivoFlow home", actions.exitRemember)
            BrowserIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", actions.back, enabled = page.canGoBack)
            BrowserIconButton(Icons.AutoMirrored.Rounded.ArrowForward, "Forward", actions.forward, enabled = page.canGoForward)
            BrowserIconButton(if (bookmarked) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Bookmark", actions.toggleBookmark, enabled = web, tint = if (bookmarked) colors.royalGold else colors.inkPrimary)
            BrowserIconButton(Icons.Rounded.Refresh, "Reload", actions.reload, enabled = web)
            BrowserIconButton(Icons.Rounded.Share, "Share", actions.share, enabled = web)
            BrowserIconButton(Icons.Rounded.Settings, "Browser settings", actions.openSettings)
        }
        Spacer(Modifier.height(10.dp))

        // Primary tiles
        val tiles = listOf(
            Tile(Icons.Rounded.Add, "New tab", actions.newTab),
            Tile(Icons.Rounded.VisibilityOff, if (incognito) "Normal tab" else "Private tab", actions.switchIncognito, highlight = incognito),
            Tile(Icons.Rounded.Tab, "Tabs", actions.openTabs),
            Tile(Icons.Rounded.DownloadForOffline, if (activeDownloads > 0) "Downloads ($activeDownloads)" else "Downloads", actions.openDownloads, highlight = activeDownloads > 0),
            Tile(Icons.Rounded.Bookmarks, "Bookmarks", actions.openBookmarks),
            Tile(Icons.Rounded.History, "History", actions.openHistory),
            Tile(Icons.Rounded.FindInPage, "Find in page", actions.find, enabled = web),
            Tile(Icons.Rounded.DesktopWindows, "Desktop site", actions.toggleDesktop, highlight = desktopMode, enabled = web),
            Tile(Icons.Rounded.BlurOn, "Media mask", actions.toggleMask, highlight = maskOn),
            Tile(Icons.Rounded.Radar, "Grab files", actions.grabFiles, enabled = web),
            Tile(Icons.Rounded.Code, "Scripts", actions.scriptsTile),
        ) + listOfNotNull(
            extras?.let { Tile(Icons.Rounded.Shield, "This site", it.siteSettings, enabled = web) },
            extras?.let { Tile(Icons.Rounded.Key, "Passwords", it.passwords) },
            extras?.let { Tile(Icons.Rounded.PictureInPicture, "Pop-out video", it.pip, enabled = web) },
            extras?.let { Tile(Icons.Rounded.Layers, "Float window", it.floating, enabled = web) },
            extras?.let { Tile(Icons.Rounded.QrCodeScanner, "Scan QR", it.scanQr) },
            extras?.let { Tile(Icons.Rounded.Code, "Dev tools", it.devTools, enabled = web) },
            extras?.let { Tile(Icons.Rounded.Pets, "Bear 🐻", it.bear, enabled = web) },
            extras?.let { Tile(Icons.Rounded.FiberManualRecord, "Hawk 🦅", it.hawk, enabled = web) },
            extras?.let { Tile(Icons.Rounded.Extension, "Plugins", it.plugins) },
            extras?.let { Tile(Icons.Rounded.Search, "Commands", it.commands) },
            extras?.let { Tile(Icons.Rounded.NotificationsActive, if (it.watchCount > 0) "Watching ${it.watchCount}" else "Page monitor", it.watches) },
            extras?.let { Tile(Icons.Rounded.VerticalSplit, "Split screen", it.split, enabled = web) },
        )
        tiles.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { MenuTile(it, Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (extras != null && extras.scriptsHere > 0) {
            SectionDivider("Automation")
            ActionRow(Icons.Rounded.PlayCircle, "Run this site's script", extras.scriptAction, subtitle = "${extras.scriptsHere} running on this page", tint = colors.royalGold)
        }

        SectionDivider("Protection & capture")
        ToggleRow("Block ads & trackers", if (page.blocked > 0) "${page.blocked} blocked on this page" else "Uses the built-in list and your rules", settings.blockAds, actions.toggleBlockAds, icon = Icons.Rounded.Shield)
        if (web && host != null) {
            ToggleRow("Allow ads on $host", "Turns blocking off for this site only", siteWhitelisted, { actions.toggleSiteAdBlock() }, icon = Icons.Rounded.VerifiedUser, enabled = settings.blockAds)
        }
        ToggleRow("Capture audio & video", if (captureCount > 0) "$captureCount files found on this page" else "Lists media and files pages load", settings.captureMedia, actions.toggleCapture, icon = Icons.Rounded.Videocam)
        if (web && host != null) {
            ToggleRow("Never mask media on $host", "Images and videos show normally on this site", host in settings.maskExceptions, { actions.toggleMaskSite() }, icon = Icons.Rounded.BlurOff)
        }
        ToggleRow("JavaScript", "Turning it off breaks many sites", settings.javaScript, actions.toggleJavaScript, icon = Icons.Rounded.Javascript)
        ToggleRow("Dark pages", "Darkens websites that have no dark theme", settings.darkPages != DarkPages.Never, actions.toggleDark, icon = Icons.Rounded.DarkMode)

        SectionDivider("Page")
        ActionRow(Icons.Rounded.Layers, "View page resources", actions.pageResources, subtitle = "Everything the page loaded that can be saved")
        if (web) {
            ActionRow(Icons.Rounded.Translate, "Translate page", actions.translate)
            ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "Open in another app", actions.openInApp)
            ActionRow(Icons.Rounded.ContentCopy, "Copy link", actions.copyLink)
            ActionRow(Icons.Rounded.Tab, "Clone tab", actions.cloneTab)
            ActionRow(Icons.Rounded.AddToHomeScreen, "Add to start page", actions.addShortcut)
            ActionRow(Icons.Rounded.Print, "Print or save as PDF", actions.print)
            ActionRow(Icons.Rounded.Code, "View page source", actions.viewSource)
        }
        if (web) {
            ActionRow(Icons.Rounded.AutoStories, "Read later (keeps an offline copy)", actions.readLater)
            ActionRow(Icons.Rounded.SaveAlt, "Save page for offline", actions.savePage)
            ActionRow(Icons.Rounded.AddToHomeScreen, "Add to home screen", actions.addToHome)
        }
        ActionRow(Icons.Rounded.Folder, "Saved pages", actions.savedPages)
        ActionRow(Icons.Rounded.Search, "Grabber (find files on many pages)", actions.grabber)

        if (extras != null) {
            SectionDivider("Media & tools")
            ToggleRow("Background play", "Videos and music keep playing when you leave the app", extras.backgroundPlayOn, { extras.backgroundPlay() }, icon = Icons.Rounded.Headphones)
            if (web) {
                ActionRow(Icons.Rounded.Screenshot, "Screenshot", extras.screenshot, subtitle = "Saves what you see to Pictures/KaivoFlow")
                ActionRow(Icons.Rounded.QrCode2, "Share as QR code", extras.showQr)
                ActionRow(Icons.Rounded.Password, "Suggest a strong password", extras.suggestPassword, subtitle = "Fills sign-up forms and copies it")
            }
            ActionRow(Icons.Rounded.Cookie, "Import cookies", extras.importCookies, subtitle = "cookies.txt or a JSON export from another browser")
        }

        SectionDivider("Tabs & tools")
        ActionRow(Icons.Rounded.CopyAll, "Copy all tab links", actions.copyAllLinks)
        ActionRow(Icons.Rounded.ContentPaste, "Open links from clipboard", actions.clipboardLinks)
        ActionRow(Icons.Rounded.BookmarkAdd, "Bookmark all tabs", actions.bookmarkAll)
        ActionRow(Icons.Rounded.DownloadForOffline, "System downloads app", actions.systemDownloads)
        ActionRow(Icons.Rounded.DeleteSweep, "Clear browsing data", actions.clearData)

        SectionDivider("Leave")
        ActionRow(Icons.Rounded.Save, "Remember tabs & exit", actions.exitRemember)
        ActionRow(Icons.AutoMirrored.Rounded.ExitToApp, "Close all tabs & exit", actions.exit, tint = colors.velvetRose)
    }
}

private fun actionsCouncil(extras: MenuExtras?): () -> Unit = extras?.council ?: {}

private data class Tile(val icon: ImageVector, val label: String, val onClick: () -> Unit, val highlight: Boolean = false, val enabled: Boolean = true)

@Composable
private fun MenuTile(tile: Tile, modifier: Modifier) {
    val colors = KaivoTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val tint = when {
        !tile.enabled -> colors.inkMuted.copy(alpha = 0.5f)
        tile.highlight -> Color.Black
        else -> colors.inkPrimary
    }
    Column(
        modifier
            .pressScale(interaction)
            .clip(RoundedCornerShape(18.dp))
            .background(if (tile.highlight) colors.royalGold else colors.surfaceCard)
            .border(1.dp, if (tile.highlight) colors.royalGold else colors.hairline, RoundedCornerShape(18.dp))
            .clickable(interaction, androidx.compose.foundation.LocalIndication.current, enabled = tile.enabled, onClick = tile.onClick)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(tile.icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(6.dp))
        Text(tile.label, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun SectionDivider(label: String) {
    val colors = KaivoTheme.colors
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = colors.inkMuted, fontWeight = FontWeight.Bold)
        Spacer(Modifier.size(10.dp))
        HorizontalDivider(Modifier.weight(1f), color = colors.hairline)
    }
}

