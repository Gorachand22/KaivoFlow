package com.kaivoflow.feature.browser.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.lifecycle.viewModelScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Javascript
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kaivoflow.core.browser.BackAction
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.DarkPages
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.PopupPolicy
import com.kaivoflow.core.browser.SearchEngine
import com.kaivoflow.core.browser.SitePermission
import com.kaivoflow.core.browser.UserAgentMode
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.data.AdBlockRepository
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import com.kaivoflow.feature.browser.engine.BrowserEngine
import com.kaivoflow.feature.browser.ui.Pill
import com.kaivoflow.feature.browser.ui.ToggleRow
import com.kaivoflow.feature.browser.ui.icon
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class BrowserSettingsViewModel @Inject constructor(
    private val store: BrowserSettingsStore,
    private val engine: BrowserEngine,
    adBlock: AdBlockRepository,
    val passwords: com.kaivoflow.feature.browser.data.PasswordStore,
    private val libraryStore: com.kaivoflow.feature.browser.data.BrowserLibraryStore,
    cronet: com.kaivoflow.feature.browser.download.CronetSetup,
) : ViewModel() {
    val cronetState = cronet.state
    val library = libraryStore.library
    val privateIsolationAvailable: Boolean get() = runCatching { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
    private var unlockedUntil = 0L
    fun isUnlocked() = !store.settings.value.lockPasswords || System.currentTimeMillis() < unlockedUntil
    fun markUnlocked() { unlockedUntil = System.currentTimeMillis() + 5 * 60_000 }

    fun updateSite(host: String, change: (com.kaivoflow.core.browser.SiteRule) -> com.kaivoflow.core.browser.SiteRule) =
        store.update { it.copy(siteRules = com.kaivoflow.core.browser.SiteRules.upsert(it.siteRules, host, change)) }
    fun resetSite(host: String) = store.update { it.copy(siteRules = com.kaivoflow.core.browser.SiteRules.remove(it.siteRules, host), adBlockWhitelist = it.adBlockWhitelist - host, maskExceptions = it.maskExceptions - host) }
    fun setSiteAdBlock(host: String, on: Boolean) = store.update { it.copy(adBlockWhitelist = if (on) it.adBlockWhitelist - host else it.adBlockWhitelist + host) }
    fun setSiteMask(host: String, on: Boolean) = store.update { it.copy(maskExceptions = if (on) it.maskExceptions - host else it.maskExceptions + host) }

    /** Settings, bookmarks, history, shortcuts, scripts and site rules as one JSON file. */
    suspend fun exportBackup(): String = com.kaivoflow.feature.browser.data.BrowserJson.encodeToString(
        com.kaivoflow.core.browser.BrowserBackup.serializer(),
        com.kaivoflow.core.browser.BrowserBackup(createdAt = System.currentTimeMillis(), settings = store.settings.value, library = libraryStore.fullLibrary()),
    )

    fun importBackup(text: String): Boolean = runCatching {
        val b = com.kaivoflow.feature.browser.data.BrowserJson.decodeFromString(com.kaivoflow.core.browser.BrowserBackup.serializer(), text)
        store.update { b.settings }
        libraryStore.restore(b.library)
    }.isSuccess

    fun exportBookmarks(): String = com.kaivoflow.core.browser.BookmarkHtml.format(libraryStore.library.value.bookmarks)
    fun importBookmarks(html: String): Int {
        val list = com.kaivoflow.core.browser.BookmarkHtml.parse(html, System.currentTimeMillis())
        var added = 0
        libraryStore.updateLibrary { lib -> com.kaivoflow.core.browser.BookmarkHtml.merge(lib, list).also { added = it.second }.first }
        return added
    }
    fun importCookies(text: String): Int = engine.importCookies(com.kaivoflow.core.browser.CookieFile.parse(text))
    val settings: StateFlow<BrowserSettings> = store.settings
    val ruleCount: StateFlow<Int> = adBlock.ruleCount
    val cosmeticCount: StateFlow<Int> = adBlock.cosmeticCount
    val scriptletCount: StateFlow<Int> = adBlock.scriptletCount
    val resources = adBlock.resources.info
    val listStatus = adBlock.status
    val building = adBlock.building
    private val lists = adBlock
    fun updateLists() = lists.update()
    fun setListEnabled(id: String, on: Boolean) = lists.setEnabled(id, on)
    fun addList(name: String, url: String) = lists.addCustomList(name, url)
    fun removeList(id: String) = lists.removeList(id)
    fun update(change: (BrowserSettings) -> BrowserSettings) = store.update(change)
    fun reset() = store.reset()
    fun clearCache() = engine.clearCache()
    fun clearCookies() = engine.clearCookies()
    fun clearStorage() = engine.clearWebStorage()
    fun checkLeaks(list: List<com.kaivoflow.core.browser.SavedLogin>, done: (Map<String, Int>) -> Unit) {
        viewModelScope.launch { done(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { passwords.checkLeaks(list) }) }
    }
    val proxySupported: Boolean get() = com.kaivoflow.feature.browser.engine.proxySupported
}

/** Lets the browser open its settings at one section (Shields › Global settings / Filter lists). */
object BrowserSettingsNav {
    @Volatile private var pending: String? = null
    fun open(section: String) { pending = section }
    internal fun take(): String? = pending.also { pending = null }
}

/**
 * The "Browser" tab in KaivoFlow's main Settings. Every global browser switch lives here, grouped in
 * collapsible cards: General, Downloads, Media capture, Ad blocking, Privacy, Display, Site permissions, Advanced.
 */
@Composable
fun BrowserSettingsPane() {
    val viewModel: BrowserSettingsViewModel = hiltViewModel()
    val s by viewModel.settings.collectAsStateWithLifecycle()
    val rules by viewModel.ruleCount.collectAsStateWithLifecycle()
    val cosmetic by viewModel.cosmeticCount.collectAsStateWithLifecycle()
    val listStatus by viewModel.listStatus.collectAsStateWithLifecycle()
    val building by viewModel.building.collectAsStateWithLifecycle()
    val scriptlets by viewModel.scriptletCount.collectAsStateWithLifecycle()
    val res by viewModel.resources.collectAsStateWithLifecycle()
    val set: ((BrowserSettings) -> BrowserSettings) -> Unit = viewModel::update
    var open by rememberSaveable { mutableStateOf(BrowserSettingsNav.take() ?: "general") }
    androidx.compose.runtime.LaunchedEffect(Unit) { BrowserSettingsNav.take()?.let { open = it } }
    fun toggle(key: String) { open = if (open == key) "" else key }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Header()

        Section("general", open, ::toggle, "General", "Search engine, tabs, address bar", Icons.Rounded.Public) {
            ChoiceRow("Search engine", SearchEngine.entries, s.searchEngine, { it.label }) { v -> set { it.copy(searchEngine = v) } }
            ChoiceRow("Search engine in private tabs", SearchEngine.entries, s.incognitoSearchEngine, { it.label }) { v -> set { it.copy(incognitoSearchEngine = v) } }
            AnimatedVisibility(s.searchEngine == SearchEngine.Custom || s.incognitoSearchEngine == SearchEngine.Custom) {
                TextSetting("Custom search address (%s = what you typed)", s.customSearchUrl, "https://example.com/search?q=%s") { v -> set { it.copy(customSearchUrl = v.trim()) } }
            }
            ChoiceRow("Close tabs not used for", listOf(0, 7, 14, 30), s.closeInactiveTabsDays, { if (it == 0) "Never" else "$it days" }) { v -> set { it.copy(closeInactiveTabsDays = v) } }
            ToggleRow("Offer the link you copied", "A chip on the start page opens a link copied in the last few minutes", s.suggestCopiedLink, { v -> set { it.copy(suggestCopiedLink = v) } })
            ToggleRow("Restore tabs on start", "Private tabs are never restored", s.restoreTabs, { v -> set { it.copy(restoreTabs = v) } })
            ToggleRow("Open links in background", "Long-press › open keeps you on the current page", s.openLinksInBackground, { v -> set { it.copy(openLinksInBackground = v) } })
            ToggleRow("Select the address when tapped", null, s.selectUrlOnFocus, { v -> set { it.copy(selectUrlOnFocus = v) } })
            ToggleRow("Swipe the address bar to switch tabs", null, s.swipeAddressBarToSwitchTabs, { v -> set { it.copy(swipeAddressBarToSwitchTabs = v) } })
            ToggleRow("Undo after closing a tab", null, s.showTabClosedUndo, { v -> set { it.copy(showTabClosedUndo = v) } })
            ChoiceRow("Tab switcher layout", listOf(false, true), s.tabsAsList, { if (it) "List" else "Grid" }) { v -> set { it.copy(tabsAsList = v) } }
            ChoiceRow("Back button on the first page", BackAction.entries, s.backAction, { it.label }) { v -> set { it.copy(backAction = v) } }
            TextSetting("Homepage", if (s.homepage == BrowserSettings.HOMEPAGE_START) "" else s.homepage, "Empty = Kaivo start page") { v ->
                set { it.copy(homepage = v.trim().ifBlank { BrowserSettings.HOMEPAGE_START }) }
            }
        }

        Section("downloads", open, ::toggle, "Downloads", "Where files go: Download/${s.downloadFolder}", Icons.Rounded.Download) {
            TextSetting("Save everything in Download/… (browser downloads and site scripts' \"Download all\")", s.downloadFolder, "KaivoFlow", icon = Icons.Rounded.Folder) { v ->
                set { it.copy(downloadFolder = v.trim().trim('/').ifBlank { BrowserSettings.DEFAULT_DOWNLOAD_FOLDER }) }
            }
            ToggleRow("Sort into folders by type", "Videos, Music, Images, Documents…", s.sortByType, { v -> set { it.copy(sortByType = v) } })
            ToggleRow("Name videos after the page title", null, s.useWebpageTitleAsFileName, { v -> set { it.copy(useWebpageTitleAsFileName = v) } })
            ToggleRow("Skip the download editor", "Start downloads right away with the suggested name", s.skipDownloadEditor, { v -> set { it.copy(skipDownloadEditor = v) } })
            ToggleRow("Download on Wi-Fi only", "Downloads wait for Wi-Fi and pause on mobile data", s.wifiOnlyDownloads, { v -> set { it.copy(wifiOnlyDownloads = v) } }, icon = Icons.Rounded.Wifi)
            ToggleRow("Resume when the network is back", "A download that lost its connection waits and continues by itself", s.autoResumeOnNetwork, { v -> set { it.copy(autoResumeOnNetwork = v) } })
            ChoiceRow("Pause downloads below battery", listOf(0, 10, 15, 20, 30), s.minBatteryPercent, { if (it == 0) "Never" else "$it%" }) { v -> set { it.copy(minBatteryPercent = v) } }
            ToggleRow("Notify when a download finishes", null, s.notifyOnDownloadComplete, { v -> set { it.copy(notifyOnDownloadComplete = v) } })
        }

        Section("capture", open, ::toggle, "Media capture", if (s.captureMedia) "On · ${s.captureKinds.size} kinds" else "Off", Icons.Rounded.Videocam) {
            ToggleRow("Capture audio, video and files", "Shows a badge with everything a page loads that can be saved", s.captureMedia, { v -> set { it.copy(captureMedia = v) } })
            Label("What to capture")
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MediaKind.entries.filter { it != MediaKind.Other }.forEach { kind ->
                    val on = kind in s.captureKinds
                    Pill(kind.label.substringBefore(' '), on, { set { st -> st.copy(captureKinds = if (on) st.captureKinds - kind else st.captureKinds + kind) } }, icon = kind.icon())
                }
            }
            TextSetting("Extra file types", s.customCaptureExtensions, "e.g. bin, dat  !gif  (! = ignore)") { v -> set { it.copy(customCaptureExtensions = v) } }
            ToggleRow("Animate the badge when something is found", null, s.showCaptureBadgeAnimation, { v -> set { it.copy(showCaptureBadgeAnimation = v) } })
        }

        Section("adblock", open, ::toggle, "Shields & ad blocking", if (s.blockAds) "On · ${s.adBlockLevel.label.lowercase()} · ${"%,d".format(rules)} rules" else "Off", Icons.Rounded.Shield) {
            ToggleRow("Block ads and trackers", if (building) "Updating the blocker…" else "${"%,d".format(rules)} network rules · ${"%,d".format(cosmetic)} hiding rules · ${"%,d".format(scriptlets)} site scripts", s.blockAds, { v -> set { it.copy(blockAds = v) } })
            ChoiceRow("Trackers & ads blocking", com.kaivoflow.core.browser.AdBlockLevel.entries, s.adBlockLevel, { it.label.substringBefore(" trackers") }) { v -> set { it.copy(adBlockLevel = v) } }
            Text(s.adBlockLevel.detail, style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.inkSecondary, modifier = Modifier.padding(horizontal = 14.dp))
            ToggleRow("Hide ad boxes on pages", "Removes empty ad slots and banners (cosmetic filtering)", s.cosmeticFiltering, { v -> set { it.copy(cosmeticFiltering = v) } }, enabled = s.blockAds)
            ToggleRow("Stop ad redirects", "Blocks pages that jump to ad sites without a tap", s.blockAdRedirects, { v -> set { it.copy(blockAdRedirects = v) } }, enabled = s.blockAds)
            ToggleRow("Remove tracking from links", "Strips fbclid, gclid, utm_… and similar before a page opens", s.stripTrackingParams, { v -> set { it.copy(stripTrackingParams = v) } })
            ToggleRow("Skip tracker bounce links", "Goes straight to where a tracking redirect leads${if (res.debounceRules > 0) " · ${res.debounceRules} Brave rules" else ""}", s.debounceLinks, { v -> set { it.copy(debounceLinks = v) } })
            ToggleRow("Upgrade connections to HTTPS", "Opens http sites securely when they support it, and falls back when they don't", s.httpsUpgrade, { v -> set { it.copy(httpsUpgrade = v) } })
            ToggleRow("Offer a private tab for sensitive sites", "Asks before sites on Brave's Request-OTR list open in a normal tab", s.requestOtr, { v -> set { it.copy(requestOtr = v) } })
            ToggleRow("Auto-redirect AMP pages", "Opens the publisher's own page instead of Google's AMP copy", s.deAmp, { v -> set { it.copy(deAmp = v) } })
            ChoiceRow("Pop-ups and new windows", PopupPolicy.entries, s.blockPopups, { it.label }) { v -> set { it.copy(blockPopups = v) } }
            ChoiceRow("Cookies", com.kaivoflow.core.browser.CookiePolicy.entries, com.kaivoflow.core.browser.SiteRules.globalCookies(s), { it.label.substringBefore(" cookies") }) { v ->
                set { it.copy(enableCookies = v != com.kaivoflow.core.browser.CookiePolicy.BlockAll, blockThirdPartyCookies = v != com.kaivoflow.core.browser.CookiePolicy.AllowAll) }
            }
            ToggleRow("Block fingerprinting", "Answers what trackers read with per-site noise, like Brave", s.fingerprintProtection, { v -> set { it.copy(fingerprintProtection = v) } })
            if (s.fingerprintProtection) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.kaivoflow.core.browser.FingerprintApi.entries.forEach { api ->
                        val on = api !in s.fingerprintAllowed
                        Pill(api.label, on, { set { st -> st.copy(fingerprintAllowed = if (on) st.fingerprintAllowed + api else st.fingerprintAllowed - api) } })
                    }
                }
            }
            Label("Site scripts")
            Text(
                when {
                    res.scriptlets > 0 -> "${res.scriptlets} scriptlets · ${res.redirects} stand-ins · updated " + java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(res.updatedAt)) +
                        (res.error?.let { "\nLast update failed: $it" } ?: "")
                    res.error != null -> "Download failed: ${res.error}"
                    else -> "Downloading the code that removes YouTube and other in-page ads…"
                },
                style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.inkSecondary, modifier = Modifier.padding(horizontal = 14.dp),
            )
            Text("From uBlock Origin's resources and Brave's adblock-resources, refreshed with the lists", style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.inkMuted, modifier = Modifier.padding(horizontal = 14.dp))
            Label("Your own rules")
            CodeField(s.customBlockRules, "One per line:\n||ads.example.com^\nexample.com##.banner\n@@||allowed.com^") { v -> set { it.copy(customBlockRules = v) } }
            val issues = remember(s.customBlockRules) { com.kaivoflow.core.browser.FilterLint.check(s.customBlockRules) }
            if (s.customBlockRules.isNotBlank()) {
                if (issues.isEmpty()) Text("✓ ${s.customBlockRules.lines().count { it.isNotBlank() && !it.trim().startsWith("!") }} rules, all understood", style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.statusSuccess, modifier = Modifier.padding(horizontal = 14.dp))
                issues.take(20).forEach { i ->
                    Text(
                        "Line ${i.line}: ${i.message}", style = MaterialTheme.typography.bodySmall,
                        color = if (i.error) KaivoTheme.colors.statusError else KaivoTheme.colors.statusWarning, modifier = Modifier.padding(horizontal = 14.dp, vertical = 1.dp),
                    )
                }
            }
            if (s.adBlockWhitelist.isNotEmpty()) {
                Label("Sites with Shields down")
                s.adBlockWhitelist.sorted().forEach { host ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(host, color = KaivoTheme.colors.inkPrimary, modifier = Modifier.weight(1f))
                        Text("Remove", color = KaivoTheme.colors.velvetRose, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { set { it.copy(adBlockWhitelist = it.adBlockWhitelist - host) } }.padding(6.dp))
                    }
                }
            }
        }

        Section("filters", open, ::toggle, "Filter lists", "${s.filterLists.count { it.enabled }} of ${s.filterLists.size} on · the lists Brave uses", Icons.Rounded.Shield) {
            ToggleRow("Update lists automatically", "Every 4 days", s.autoUpdateFilterLists, { v -> set { it.copy(autoUpdateFilterLists = v) } })
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (building) "Building the blocker…" else "${"%,d".format(rules)} rules in use", color = KaivoTheme.colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                SmallButton("Update now", viewModel::updateLists)
            }
            com.kaivoflow.core.browser.FilterGroup.entries.forEach { group ->
                val lists = s.filterLists.filter { it.group == group }
                if (lists.isEmpty()) return@forEach
                Label(group.label)
                lists.forEach { list ->
                    val st = listStatus[list.id]
                    val state = when {
                        st?.updating == true -> "Downloading…"
                        st?.error != null -> "Failed: ${st.error}"
                        st != null && st.updatedAt > 0 -> "${com.kaivoflow.core.browser.formatBytes(st.sizeBytes)} · updated " + java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(st.updatedAt))
                        list.enabled -> "Waiting to download"
                        else -> "Off"
                    }
                    val sub = listOf(list.summary, state).filter { it.isNotBlank() }.joinToString("\n")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { ToggleRow(list.name, sub, list.enabled, { on -> viewModel.setListEnabled(list.id, on) }) }
                        if (!list.builtIn) Text("Remove", color = KaivoTheme.colors.velvetRose, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 14.dp).clip(RoundedCornerShape(8.dp)).clickable { viewModel.removeList(list.id) }.padding(6.dp))
                    }
                }
            }
            var newListUrl by remember { mutableStateOf("") }
            TextSetting("Add a list by address", newListUrl, "https://…/filters.txt") { newListUrl = it }
            if (newListUrl.startsWith("http")) Row(Modifier.padding(horizontal = 14.dp)) { SmallButton("Add list") { viewModel.addList("", newListUrl.trim()); newListUrl = "" } }
        }

        Section("mask", open, ::toggle, "Media mask", if (s.mediaMask) "On · blur ${s.maskBlur}px" else "Off", Icons.Rounded.BlurOn) {
            ToggleRow("Blur images and videos", "Tap any picture or video to reveal it. On by default for privacy.", s.mediaMask, { v -> set { it.copy(mediaMask = v) } })
            Label("Blur strength: ${s.maskBlur}px")
            Slider(
                value = s.maskBlur.toFloat(),
                onValueChange = { v -> set { it.copy(maskBlur = v.toInt()) } },
                valueRange = 6f..60f,
                colors = SliderDefaults.colors(thumbColor = KaivoTheme.colors.royalGold, activeTrackColor = KaivoTheme.colors.royalGold),
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            if (s.maskExceptions.isNotEmpty()) {
                Label("Never masked on")
                s.maskExceptions.sorted().forEach { host ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(host, color = KaivoTheme.colors.inkPrimary, modifier = Modifier.weight(1f))
                        Text("Remove", color = KaivoTheme.colors.velvetRose, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { set { it.copy(maskExceptions = it.maskExceptions - host) } }.padding(6.dp))
                    }
                }
            }
        }

        Section("engine", open, ::toggle, "Download engine", if (s.useBuiltInDownloader) "Built-in · ${s.partsPerDownload} parts · ${s.maxConcurrentDownloads} at once" else "Android download manager", Icons.Rounded.Speed) {
            ToggleRow("Use KaivoFlow's download engine", "Multi-part, resumable, streams (HLS). Off = Android's simple downloader.", s.useBuiltInDownloader, { v -> set { it.copy(useBuiltInDownloader = v) } })
            Label("Parts per download: ${s.partsPerDownload}")
            Slider(s.partsPerDownload.toFloat(), { v -> set { it.copy(partsPerDownload = v.toInt().coerceIn(1, 32)) } }, valueRange = 1f..32f, steps = 30,
                colors = SliderDefaults.colors(thumbColor = KaivoTheme.colors.royalGold, activeTrackColor = KaivoTheme.colors.royalGold), modifier = Modifier.padding(horizontal = 14.dp))
            Label("Downloads at the same time: ${s.maxConcurrentDownloads}")
            Slider(s.maxConcurrentDownloads.toFloat(), { v -> set { it.copy(maxConcurrentDownloads = v.toInt().coerceIn(1, 10)) } }, valueRange = 1f..10f, steps = 8,
                colors = SliderDefaults.colors(thumbColor = KaivoTheme.colors.royalGold, activeTrackColor = KaivoTheme.colors.royalGold), modifier = Modifier.padding(horizontal = 14.dp))
            Label("Speed limit: ${if (s.speedLimitKbps == 0) "none" else "${s.speedLimitKbps} KB/s per download"}")
            Slider(s.speedLimitKbps.toFloat(), { v -> set { it.copy(speedLimitKbps = (v / 64).toInt() * 64) } }, valueRange = 0f..10240f,
                colors = SliderDefaults.colors(thumbColor = KaivoTheme.colors.royalGold, activeTrackColor = KaivoTheme.colors.royalGold), modifier = Modifier.padding(horizontal = 14.dp))
            Label("Retries per part: ${s.retryLimit}")
            Slider(s.retryLimit.toFloat(), { v -> set { it.copy(retryLimit = v.toInt().coerceIn(0, 20)) } }, valueRange = 0f..20f, steps = 19,
                colors = SliderDefaults.colors(thumbColor = KaivoTheme.colors.royalGold, activeTrackColor = KaivoTheme.colors.royalGold), modifier = Modifier.padding(horizontal = 14.dp))
            ToggleRow("Smart split", "A connection that finishes early takes over half of the slowest part", s.smartSplit, { v -> set { it.copy(smartSplit = v) } })
            val cronet by viewModel.cronetState.collectAsStateWithLifecycle()
            ToggleRow(
                "HTTP/3 network engine (Cronet)",
                when (val c = cronet) {
                    com.kaivoflow.feature.browser.download.CronetState.Off -> "Chrome's network engine with QUIC. Can help on weak or lossy mobile data; the standard engine is usually faster for big files on good networks."
                    com.kaivoflow.feature.browser.download.CronetState.Starting -> "Starting…"
                    is com.kaivoflow.feature.browser.download.CronetState.On -> "On · QUIC + HTTP/2 · Cronet ${c.version} from Play services"
                    is com.kaivoflow.feature.browser.download.CronetState.Unavailable -> "Not available on this phone (${c.why}). Downloads use the standard engine."
                },
                s.cronetDownloads, { v -> set { it.copy(cronetDownloads = v) } },
            )
            ChoiceRow("Stream (HLS) quality", com.kaivoflow.core.browser.HlsQuality.entries.filter { it != com.kaivoflow.core.browser.HlsQuality.Ask }, s.hlsVariant, { it.label }) { v -> set { it.copy(hlsVariant = v) } }
            ToggleRow("Save streams as MP4", "Stream pieces (.ts) are joined into one MP4 that every gallery and player opens", s.streamsToMp4, { v -> set { it.copy(streamsToMp4 = v) } })
            ChoiceRow("🦅 Hawk recording speed", listOf(0, 1, 2, 4, 8, 16), s.hawkSpeed, { if (it == 0) "Automatic (as fast as the site sends, muted)" else "${it}× (video plays muted)" }) { v -> set { it.copy(hawkSpeed = v) } }
            ToggleRow("Keep plugins up to date", "Bear's yt-dlp updates itself once a day (Plugins: menu ▸ Plugins)", s.bearAutoUpdate, { v -> set { it.copy(bearAutoUpdate = v) } })
        }

        Section("longpress", open, ::toggle, "Long-press menu", "${com.kaivoflow.core.browser.LongPressItem.entries.size - s.longPressHidden.size} menu items", Icons.Rounded.TouchApp) {
            Text("Long-press a link, image or video in the browser and tap the gear to choose and reorder items.", color = KaivoTheme.colors.inkSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) { SmallButton("Reset long-press menu") { set { it.copy(longPressOrder = emptyList(), longPressHidden = emptySet()) } } }
        }
        Section("privacy", open, ::toggle, "Privacy & security", "Cookies, tracking, what is cleared", Icons.Rounded.Lock) {
            ToggleRow("Allow cookies", "Needed to stay signed in", s.enableCookies, { v -> set { it.copy(enableCookies = v) } }, icon = Icons.Rounded.Cookie)
            ToggleRow("Block third-party cookies", "Stops most cross-site tracking", s.blockThirdPartyCookies, { v -> set { it.copy(blockThirdPartyCookies = v) } }, enabled = s.enableCookies)
            ToggleRow("Send 'Do Not Track'", null, s.doNotTrack, { v -> set { it.copy(doNotTrack = v) } })
            ToggleRow("Ask sites to save data", "Sends the Save-Data hint", s.saveData, { v -> set { it.copy(saveData = v) } })
            ToggleRow("Hide the app's identity header", "Removes X-Requested-With where the WebView allows it", s.removeIdentifyingHeaders, { v -> set { it.copy(removeIdentifyingHeaders = v) } })
            ToggleRow("Prevent WebRTC IP leaks", "Some video calls stop working", s.preventWebRtcLeak, { v -> set { it.copy(preventWebRtcLeak = v) } })
            ToggleRow(
                "Separate cookies for private tabs",
                if (viewModel.privateIsolationAvailable) "Private tabs never see your normal logins; all wiped when the last one closes" else "Needs a newer Android System WebView",
                s.isolatePrivateTabs && viewModel.privateIsolationAvailable, { v -> set { it.copy(isolatePrivateTabs = v) } }, enabled = viewModel.privateIsolationAvailable,
            )
            ToggleRow("Fingerprinting protection", "Adds per-site noise to canvas, audio and hardware details trackers read. Fine-tune in Shields", s.fingerprintProtection, { v -> set { it.copy(fingerprintProtection = v) } })
            val banners = s.filterLists.firstOrNull { it.id == "cookie-notices" }
            if (banners != null) ToggleRow("Hide cookie banners", "Uses Brave's cookie-notice lists", banners.enabled, { v -> viewModel.setListEnabled("cookie-notices", v) })
            ToggleRow("Open sites your network blocks", "When your internet provider blocks a site through DNS (it just times out), the browser looks it up over encrypted DNS and opens it", s.unblockWithSecureDns, { v -> set { it.copy(unblockWithSecureDns = v) } })
            PrivateDnsCard()
            Label("Proxy")
            if (!viewModel.proxySupported) Text("This phone's Android System WebView can't use a proxy. Update it from the Play Store.", style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.statusWarning, modifier = Modifier.padding(horizontal = 14.dp))
            ChoiceRow("Send pages through", com.kaivoflow.core.browser.ProxyMode.entries, s.proxyMode, { it.label }) { v -> set { it.copy(proxyMode = v) } }
            if (s.proxyMode != com.kaivoflow.core.browser.ProxyMode.Off) {
                TextSetting("Proxy server", s.proxyHost, "127.0.0.1 or proxy.example.com") { v -> set { it.copy(proxyHost = v.trim()) } }
                TextSetting("Port", if (s.proxyPort == 0) "" else s.proxyPort.toString(), "1080 for SOCKS, 8080 for HTTP") { v -> set { it.copy(proxyPort = v.filter(Char::isDigit).take(5).toIntOrNull() ?: 0) } }
                Label("Go direct for (one per line)")
                CodeField(s.proxyBypass, "*.bank.com\nintranet.local") { v -> set { it.copy(proxyBypass = v) } }
                Text(
                    if (s.proxyHost.isBlank() || s.proxyPort !in 1..65535) "Enter the server and port to turn it on" else "On for every tab. Downloads use their own connection; local addresses always go direct.",
                    style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.inkSecondary, modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
            ToggleRow("Safe Browsing", "Warns about dangerous sites", s.safeBrowsing, { v -> set { it.copy(safeBrowsing = v) } })
            ToggleRow("Ignore certificate errors", "Dangerous: only for your own test servers", s.ignoreSslErrors, { v -> set { it.copy(ignoreSslErrors = v) } })
            Label("When leaving the browser")
            ToggleRow("Clear cache", null, s.clearCacheOnExit, { v -> set { it.copy(clearCacheOnExit = v) } })
            ToggleRow("Clear history", null, s.clearHistoryOnExit, { v -> set { it.copy(clearHistoryOnExit = v) } })
            ToggleRow("Clear cookies", "Signs you out of every site", s.clearCookiesOnExit, { v -> set { it.copy(clearCookiesOnExit = v) } })
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Clear cache", viewModel::clearCache)
                SmallButton("Clear cookies", viewModel::clearCookies)
                SmallButton("Clear storage", viewModel::clearStorage)
            }
        }

        Section("video", open, ::toggle, "Video & media", listOfNotNull(if (s.backgroundPlay) "Background play" else null, if (s.autoPictureInPicture) "Auto pop-out" else null, if (s.videoGestures) "Gestures" else null).joinToString(" · ").ifBlank { "Player options" }, Icons.Rounded.PlayCircle) {
            ToggleRow("Background play", "Videos and music keep playing with a notification when you leave the app or lock the phone", s.backgroundPlay, { v -> set { it.copy(backgroundPlay = v) } })
            ToggleRow("Float the browser when leaving the app", "Press Home and the page keeps running in a small window you can move, resize or close (needs \"Display over other apps\")", s.floatOnLeave, { v -> set { it.copy(floatOnLeave = v) } })
            ToggleRow("Pop out video when leaving", "A full-screen video continues in a small window (picture-in-picture)", s.autoPictureInPicture, { v -> set { it.copy(autoPictureInPicture = v) } })
            ToggleRow("Player gestures", "Double-tap to skip, swipe for brightness, volume and seeking", s.videoGestures, { v -> set { it.copy(videoGestures = v) } })
            ChoiceRow("Double-tap skips", listOf(5, 10, 15, 30), s.seekSeconds, { "$it s" }) { v -> set { it.copy(seekSeconds = v) } }
            ToggleRow("Autoplay media", "Let pages start videos with sound by themselves", s.autoplayMedia, { v -> set { it.copy(autoplayMedia = v) } })
            Label("YouTube")
            ToggleRow("Skip sponsors (SponsorBlock)", "Jumps over parts the community marked; only a 4-character hash of the video is sent", s.sponsorBlock, { v -> set { it.copy(sponsorBlock = v) } })
            if (s.sponsorBlock) {
                val cats = listOf("sponsor" to "Sponsors", "selfpromo" to "Self-promotion", "interaction" to "\"Subscribe\" reminders", "intro" to "Intros", "outro" to "End cards", "preview" to "Previews / recaps", "filler" to "Filler and jokes", "music_offtopic" to "Non-music in music videos")
                cats.forEach { (id, label) ->
                    ToggleRow(label, null, id in s.sponsorCategories, { v -> set { it.copy(sponsorCategories = if (v) it.sponsorCategories + id else it.sponsorCategories - id) } })
                }
            }
            ToggleRow("Show dislikes", "Brings back the dislike count (Return YouTube Dislike estimates)", s.showDislikes, { v -> set { it.copy(showDislikes = v) } })
        }

        val logins by viewModel.passwords.logins.collectAsStateWithLifecycle()
        Section("passwords", open, ::toggle, "Passwords", "${logins.size} saved · encrypted on this phone", Icons.Rounded.Key) {
            PasswordsSection(viewModel, s, logins)
        }

        val hosts = com.kaivoflow.core.browser.SiteRules.knownHosts(s)
        Section("sites", open, ::toggle, "Site settings", if (hosts.isEmpty()) "Settings for single sites appear here" else "${hosts.size} sites with their own settings", Icons.Rounded.Language) {
            SitesSection(viewModel, s, hosts)
        }

        Section("backup", open, ::toggle, "Backup & restore", "Move bookmarks, settings and scripts to another phone", Icons.Rounded.Download) {
            BackupSection(viewModel)
        }

        Section("display", open, ::toggle, "Display", "Dark pages, text size, layout", Icons.Rounded.Palette) {
            ChoiceRow("Dark pages", DarkPages.entries, s.darkPages, { it.label }, icon = Icons.Rounded.DarkMode) { v -> set { it.copy(darkPages = v) } }
            Label("Text size: ${s.textZoom}%")
            Slider(
                value = s.textZoom.toFloat(),
                onValueChange = { v -> set { it.copy(textZoom = (v / 10).toInt() * 10) } },
                valueRange = 50f..200f,
                colors = SliderDefaults.colors(thumbColor = KaivoTheme.colors.royalGold, activeTrackColor = KaivoTheme.colors.royalGold),
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            ToggleRow("Address bar at the bottom", "Easier to reach with one hand", s.bottomAddressBar, { v -> set { it.copy(bottomAddressBar = v) } })
            ToggleRow("Hide the status bar while browsing", null, s.fullscreenBrowsing, { v -> set { it.copy(fullscreenBrowsing = v) } })
            ToggleRow("Use wide viewport", "Recommended", s.wideViewport, { v -> set { it.copy(wideViewport = v) } })
            ToggleRow("Load pages zoomed out", null, s.overviewMode, { v -> set { it.copy(overviewMode = v) } })
        }

        Section("permissions", open, ::toggle, "Site permissions", "Camera, microphone, location, other apps", Icons.Rounded.Language) {
            ChoiceRow("Camera", SitePermission.entries, s.cameraPermission, { it.label }) { v -> set { it.copy(cameraPermission = v) } }
            ChoiceRow("Microphone", SitePermission.entries, s.microphonePermission, { it.label }) { v -> set { it.copy(microphonePermission = v) } }
            ChoiceRow("Location", SitePermission.entries, s.locationPermission, { it.label }) { v -> set { it.copy(locationPermission = v) } }
            ChoiceRow("Open other apps from links", SitePermission.entries, s.allowExternalApps, { it.label }) { v -> set { it.copy(allowExternalApps = v) } }
            PermissionAudit(s, set)
        }

        Section("advanced", open, ::toggle, "Advanced", "JavaScript, user agent, developer options", Icons.Rounded.Tune) {
            ToggleRow("JavaScript", "Most sites need it", s.javaScript, { v -> set { it.copy(javaScript = v) } }, icon = Icons.Rounded.Javascript)
            ToggleRow("Block images", "Saves data; pages look broken", s.blockImages, { v -> set { it.copy(blockImages = v) } }, icon = Icons.Rounded.Block)
            ChoiceRow("User agent", UserAgentMode.entries, s.userAgent, { it.label }) { v -> set { it.copy(userAgent = v) } }
            AnimatedVisibility(s.userAgent == UserAgentMode.Custom) {
                TextSetting("Custom user agent", s.customUserAgent, "Mozilla/5.0 …") { v -> set { it.copy(customUserAgent = v) } }
            }
            ToggleRow("Keep desktop mode for new tabs", null, s.desktopModePersistent, { v -> set { it.copy(desktopModePersistent = v) } })
            ToggleRow("Force text selection", "On pages that block copying", s.forceTextSelection, { v -> set { it.copy(forceTextSelection = v) } })
            ToggleRow("WebView debugging", "Lets Chrome DevTools inspect pages (chrome://inspect)", s.webViewDebugging, { v -> set { it.copy(webViewDebugging = v) } })
            TextSetting("Text encoding", s.textEncoding, "UTF-8") { v -> set { it.copy(textEncoding = v.ifBlank { "UTF-8" }) } }
        }

        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = viewModel::reset).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.RestartAlt, null, tint = KaivoTheme.colors.velvetRose)
            Spacer(Modifier.width(10.dp))
            Text("Reset browser settings", color = KaivoTheme.colors.velvetRose, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun PasswordsSection(viewModel: BrowserSettingsViewModel, s: BrowserSettings, logins: List<com.kaivoflow.core.browser.SavedLogin>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val set: ((BrowserSettings) -> BrowserSettings) -> Unit = viewModel::update
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showList by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val keyguard = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) { viewModel.markUnlocked(); pending?.invoke() }
        pending = null
    }
    fun unlock(reason: String, action: () -> Unit) {
        if (viewModel.isUnlocked()) { action(); return }
        com.kaivoflow.feature.browser.authenticate(context, reason, { intent -> pending = action; keyguard.launch(intent) }) { ok -> if (ok) { viewModel.markUnlocked(); action() } }
    }
    val importCsv = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        uri?.let { u -> context.contentResolver.openInputStream(u)?.use { it.readBytes().decodeToString() } }?.let { message = "Imported ${viewModel.passwords.importCsv(it)} passwords" }
    }
    val exportCsv = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { u -> runCatching { context.contentResolver.openOutputStream(u)?.use { it.write(viewModel.passwords.exportCsv().toByteArray()) } }; message = "Exported ${logins.size} passwords. The file is not encrypted: keep it safe and delete it after use." }
    }
    ToggleRow("Offer to save passwords", "After you sign in on a site", s.savePasswords, { v -> set { it.copy(savePasswords = v) } })
    ToggleRow("Offer to fill saved logins", "A \"Sign in as …\" chip appears on sign-in pages", s.autofillPasswords, { v -> set { it.copy(autofillPasswords = v) } })
    ToggleRow("Sign in with one tap", "\"Sign in as …\" fills and presses the sign-in button", s.autoSubmitLogin, { v -> set { it.copy(autoSubmitLogin = v) } })
    ToggleRow("Ask for the screen lock", "Fingerprint, face or PIN before showing or filling a password", s.lockPasswords, { v -> unlock("Change password lock") { set { it.copy(lockPasswords = v) } } })
    if (s.neverSavePasswordSites.isNotEmpty()) {
        Label("Never saved on")
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            s.neverSavePasswordSites.sorted().forEach { h -> Pill("$h  ✕", false, { set { it.copy(neverSavePasswordSites = it.neverSavePasswordSites - h) } }) }
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton(if (showList) "Hide passwords" else "Manage passwords") { if (showList) showList = false else unlock("Open your passwords") { showList = true } }
        SmallButton("Import CSV") { runCatching { importCsv.launch("*/*") } }
        SmallButton("Export CSV") { unlock("Export your passwords") { runCatching { exportCsv.launch("kaivo-passwords.csv") } } }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.royalGold, modifier = Modifier.padding(horizontal = 14.dp)) }
    if (showList) {
        com.kaivoflow.feature.browser.ui.PasswordsContent(
            logins = logins,
            fillHeight = false,
            actions = com.kaivoflow.feature.browser.ui.PasswordActions(
                reveal = { l, cb -> unlock("Show your password for ${l.host}") { cb(true) } },
                copy = { t -> com.kaivoflow.feature.browser.copyText(context, t); message = "Copied" },
                save = viewModel.passwords::update,
                add = viewModel.passwords::save,
                delete = viewModel.passwords::delete,
                addWithTotp = viewModel.passwords::add,
                checkLeaks = viewModel::checkLeaks,
            ),
        )
    }
}

@Composable
private fun SitesSection(viewModel: BrowserSettingsViewModel, s: BrowserSettings, hosts: List<String>) {
    val colors = KaivoTheme.colors
    var openHost by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    if (adding) com.kaivoflow.feature.browser.ui.TextAskDialog("Add a site", "", "example.com", "Add", { adding = false }) { h ->
        val host = com.kaivoflow.core.browser.SiteRules.normalize(h)
        if (host.isNotBlank()) { viewModel.updateSite(host) { it.copy(javaScript = it.javaScript ?: s.javaScript) }; openHost = host }
        adding = false
    }
    Text("Every site can have its own JavaScript, pop-up, permission, zoom and download settings. Tap the lock in the address bar to change the site you are on.", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
    Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) { SmallButton("Add a site") { adding = true } }
    hosts.forEach { host ->
        val rule = com.kaivoflow.core.browser.SiteRules.find(s.siteRules, host)?.takeIf { com.kaivoflow.core.browser.SiteRules.normalize(it.host) == host }
        val notes = listOfNotNull(
            if (host in s.adBlockWhitelist) "ads allowed" else null,
            if (host in s.maskExceptions) "never masked" else null,
            rule?.overrideCount?.takeIf { it > 0 }?.let { "$it settings" },
        ).joinToString(" · ")
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceElevated)) {
            Row(Modifier.fillMaxWidth().clickable { openHost = if (openHost == host) null else host }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                com.kaivoflow.feature.browser.ui.LetterTile(host, size = 34)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(host, color = colors.inkPrimary, style = MaterialTheme.typography.bodyLarge)
                    Text(notes.ifBlank { "Default settings" }, color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.Rounded.ExpandMore, null, tint = colors.inkMuted)
            }
            AnimatedVisibility(openHost == host) {
                com.kaivoflow.feature.browser.ui.SitePanelContent(
                    host = host, settings = s, blocked = 0, secure = true, savedLogins = viewModel.passwords.forHost(host).size, live = false, embedded = true,
                    actions = com.kaivoflow.feature.browser.ui.SiteActions(
                        rule = { change -> viewModel.updateSite(host, change) },
                        adBlock = { on -> viewModel.setSiteAdBlock(host, on) },
                        mask = { on -> viewModel.setSiteMask(host, on) },
                        reset = { viewModel.resetSite(host); openHost = null },
                    ),
                )
            }
        }
    }
}

@Composable
private fun BackupSection(viewModel: BrowserSettingsViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun read(uri: android.net.Uri?): String? = uri?.let { u -> runCatching { context.contentResolver.openInputStream(u)?.use { it.readBytes().decodeToString() } }.getOrNull() }
    fun write(uri: android.net.Uri?, text: String, done: String) { uri?.let { u -> runCatching { context.contentResolver.openOutputStream(u)?.use { it.write(text.toByteArray()) } }.onSuccess { message = done }.onFailure { message = "Couldn't write the file" } } }
    val exportAll = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) scope.launch { write(uri, viewModel.exportBackup(), "Browser data saved") } }
    val importAll = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        read(uri)?.let { message = if (viewModel.importBackup(it)) "Browser data restored" else "That file isn't a Kaivo Browser backup" }
    }
    val exportMarks = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/html")) { write(it, viewModel.exportBookmarks(), "Bookmarks exported") }
    val importMarks = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        read(uri)?.let { message = "Added ${viewModel.importBookmarks(it)} bookmarks" }
    }
    val importCookies = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        read(uri)?.let { message = "Imported ${viewModel.importCookies(it)} cookies" }
    }
    Text("Passwords are not in the backup; export them separately under Passwords.", style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.inkSecondary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
    Label("Everything (settings, bookmarks, history, scripts, site settings)")
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Export") { runCatching { exportAll.launch("kaivo-browser-backup.json") } }
        SmallButton("Restore") { runCatching { importAll.launch("*/*") } }
    }
    Label("Bookmarks (HTML, works with Chrome, Firefox, Edge)")
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Export") { runCatching { exportMarks.launch("bookmarks.html") } }
        SmallButton("Import") { runCatching { importMarks.launch("text/html") } }
    }
    Label("Cookies (cookies.txt or JSON from an extension)")
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Import cookies") { runCatching { importCookies.launch("*/*") } }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.royalGold, modifier = Modifier.padding(14.dp)) }
}

/**
 * Android's own Private DNS covers every app including this browser (a WebView cannot change DNS by itself).
 * Shows ready-made providers to copy and a button to the system setting.
 */
@Composable
private fun PrivateDnsCard() {
    val colors = KaivoTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    var copied by remember { mutableStateOf<String?>(null) }
    val mode = remember { runCatching { android.provider.Settings.Global.getString(context.contentResolver, "private_dns_mode") }.getOrNull() }
    val host = remember { runCatching { android.provider.Settings.Global.getString(context.contentResolver, "private_dns_specifier") }.getOrNull() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceElevated).padding(12.dp)) {
        Text("Secure DNS", style = MaterialTheme.typography.titleSmall, color = colors.inkPrimary)
        Text(
            when (mode) { "hostname" -> "On: ${host ?: "custom"}"; "opportunistic" -> "Automatic (encrypted when the network supports it)"; "off" -> "Off — your network can see every site you open"; else -> "Set in Android's Private DNS" },
            style = MaterialTheme.typography.bodySmall, color = if (mode == "hostname") colors.statusSuccess else colors.inkSecondary,
        )
        Spacer(Modifier.height(8.dp))
        Text("Tap a provider to copy it, then paste it in Private DNS:", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("dns.adguard-dns.com" to "AdGuard (blocks ads)", "one.one.one.one" to "Cloudflare", "dns.google" to "Google", "dns.quad9.net" to "Quad9 (blocks malware)").forEach { (h, label) ->
                Pill(label, copied == h, { com.kaivoflow.feature.browser.copyText(context, h); copied = h })
            }
        }
        SmallButton("Open Private DNS settings") {
            runCatching { context.startActivity(android.content.Intent("android.settings.PRIVATE_DNS_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .recoverCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

@Composable
private fun Header() {
    val colors = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.royalGold.copy(alpha = 0.10f)).border(1.dp, colors.royalGold.copy(alpha = 0.3f), RoundedCornerShape(20.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(42.dp).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Search, null, tint = colors.royalGold)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Kaivo Browser", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
            Text("Global settings for the built-in browser. Changes apply instantly to open tabs.", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        }
    }
}

@Composable
private fun Section(
    key: String,
    open: String,
    onToggle: (String) -> Unit,
    title: String,
    subtitle: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    val colors = KaivoTheme.colors
    val expanded = open == key
    val arrow by animateFloatAsState(if (expanded) 180f else 0f, label = "arrow")
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceCard)
            .border(1.dp, if (expanded) colors.royalGold.copy(alpha = 0.5f) else colors.hairline, RoundedCornerShape(20.dp))
            .animateContentSize(),
    ) {
        Row(Modifier.fillMaxWidth().clickable { onToggle(key) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
            }
            Icon(Icons.Rounded.ExpandMore, null, tint = colors.inkMuted, modifier = Modifier.rotate(arrow))
        }
        if (expanded) {
            Column(Modifier.padding(bottom = 10.dp)) { content() }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = KaivoTheme.colors.inkMuted, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 6.dp))
}

@Composable
private fun <T> ChoiceRow(title: String, options: List<T>, selected: T, label: (T) -> String, icon: ImageVector? = null, onSelect: (T) -> Unit) {
    val colors = KaivoTheme.colors
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { Icon(icon, null, tint = colors.inkSecondary, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(14.dp)) }
            Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary, modifier = Modifier.weight(1f))
            Text(label(selected), style = MaterialTheme.typography.labelLarge, color = colors.royalGold)
        }
        AnimatedVisibility(expanded) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { option -> Pill(label(option), option == selected, { onSelect(option); expanded = false }) }
            }
        }
    }
}

@Composable
private fun TextSetting(title: String, value: String, placeholder: String, icon: ImageVector? = null, onChange: (String) -> Unit) {
    val colors = KaivoTheme.colors
    var text by remember(value) { mutableStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { Icon(icon, null, tint = colors.inkSecondary, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
            Text(title, style = MaterialTheme.typography.labelLarge, color = colors.inkSecondary)
        }
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = text,
            onValueChange = { text = it; onChange(it) },
            singleLine = true,
            textStyle = TextStyle(color = colors.inkPrimary, fontSize = 15.sp),
            cursorBrush = SolidColor(colors.royalGold),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceElevated).padding(12.dp),
            decorationBox = { inner -> Box { if (text.isEmpty()) Text(placeholder, color = colors.inkMuted, fontSize = 15.sp); inner() } },
        )
    }
}

@Composable
private fun CodeField(value: String, placeholder: String, onChange: (String) -> Unit) {
    val colors = KaivoTheme.colors
    var text by remember(value) { mutableStateOf(value) }
    BasicTextField(
        value = text,
        onValueChange = { text = it; onChange(it) },
        textStyle = TextStyle(color = colors.inkPrimary, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
        cursorBrush = SolidColor(colors.royalGold),
        minLines = 4,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).clip(RoundedCornerShape(12.dp)).background(colors.surfaceElevated).padding(12.dp),
        decorationBox = { inner -> Box { if (text.isEmpty()) Text(placeholder, color = colors.inkMuted, fontSize = 13.sp, fontFamily = FontFamily.Monospace); inner() } },
    )
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Text(
        text,
        color = colors.inkPrimary,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, colors.hairline, RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
    )
}


/**
 * Which sites hold which powers: every site-specific permission and Shields exception in one place, each with a
 * one-tap revoke.
 */
@Composable
private fun PermissionAudit(s: BrowserSettings, set: ((BrowserSettings) -> BrowserSettings) -> Unit) {
    val colors = KaivoTheme.colors
    data class Grant(val host: String, val what: String, val revoke: (BrowserSettings) -> BrowserSettings)
    val grants = buildList {
        s.siteRules.forEach { r ->
            fun rule(change: (com.kaivoflow.core.browser.SiteRule) -> com.kaivoflow.core.browser.SiteRule): (BrowserSettings) -> BrowserSettings =
                { st -> st.copy(siteRules = com.kaivoflow.core.browser.SiteRules.upsert(st.siteRules, r.host, change)) }
            if (r.camera == SitePermission.Allow) add(Grant(r.host, "Camera", rule { it.copy(camera = null) }))
            if (r.microphone == SitePermission.Allow) add(Grant(r.host, "Microphone", rule { it.copy(microphone = null) }))
            if (r.location == SitePermission.Allow) add(Grant(r.host, "Location", rule { it.copy(location = null) }))
            if (r.externalApps == SitePermission.Allow) add(Grant(r.host, "Opens other apps", rule { it.copy(externalApps = null) }))
            if (r.cookies == com.kaivoflow.core.browser.CookiePolicy.AllowAll) add(Grant(r.host, "All cookies allowed", rule { it.copy(cookies = null) }))
            if (r.fingerprint == false) add(Grant(r.host, "Fingerprinting allowed", rule { it.copy(fingerprint = null) }))
        }
        s.adBlockWhitelist.forEach { h -> add(Grant(h, "Shields down", { st -> st.copy(adBlockWhitelist = st.adBlockWhitelist - h) })) }
    }
    Label("Permission audit")
    if (grants.isEmpty()) {
        Text("No site has extra permissions. Sites ask when they need something.", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        return
    }
    Text("${grants.size} grants on ${grants.map { it.host }.distinct().size} sites", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, modifier = Modifier.padding(horizontal = 14.dp))
    grants.sortedWith(compareBy({ it.what }, { it.host })).forEach { g ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(g.host, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
                Text(g.what, color = colors.statusWarning, style = MaterialTheme.typography.bodySmall)
            }
            Text("Revoke", color = colors.velvetRose, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { set(g.revoke) }.padding(6.dp))
        }
    }
}
