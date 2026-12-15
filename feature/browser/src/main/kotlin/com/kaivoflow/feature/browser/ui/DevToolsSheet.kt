package com.kaivoflow.feature.browser.ui

import com.kaivoflow.feature.browser.explainRequest
import com.kaivoflow.feature.browser.allowRequest
import com.kaivoflow.feature.browser.cookieList
import com.kaivoflow.feature.browser.curlFor
import com.kaivoflow.feature.browser.currentHost
import com.kaivoflow.feature.browser.deleteCookie
import com.kaivoflow.feature.browser.devConsole
import com.kaivoflow.feature.browser.devHeaders
import com.kaivoflow.feature.browser.devRun
import com.kaivoflow.feature.browser.devTabId
import com.kaivoflow.feature.browser.exportSiteCookies
import com.kaivoflow.feature.browser.setAutoRefresh
import com.kaivoflow.feature.browser.setCookie
import com.kaivoflow.feature.browser.setTabUserAgent
import com.kaivoflow.feature.browser.shareText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FormatPaint
import androidx.compose.material.icons.rounded.Http
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.BrowserViewModel
import com.kaivoflow.feature.browser.PageState
import com.kaivoflow.feature.browser.copyText
import com.kaivoflow.feature.browser.engine.DevLog
import com.kaivoflow.feature.browser.engine.DevScripts
import kotlinx.coroutines.delay
import org.json.JSONObject

private enum class DevTab(val label: String, val icon: ImageVector) {
    Tools("Tools", Icons.Rounded.AutoMode), Console("Console", Icons.Rounded.Terminal), Network("Network", Icons.Rounded.SwapVert),
    Storage("Storage", Icons.Rounded.Dns), Cookies("Cookies", Icons.Rounded.Security), Page("Page", Icons.Rounded.Code),
}

/**
 * Developer tools for everyone: power tools for the page, a JavaScript console with the page's own log, every
 * network request (copy, cURL, download), local/session storage and cookie editors, page and certificate info,
 * response headers, and a full in-page inspector.
 */
@Composable
internal fun DevToolsContent(viewModel: BrowserViewModel, page: PageState, context: Context) {
    val colors = KaivoTheme.colors
    var tab by remember { mutableStateOf(DevTab.Tools) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).navigationBarsPadding()) {
        SheetTitle("Developer tools", UrlResolver.hostOf(page.url) ?: "This page")
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DevTab.entries.forEach { t -> Pill(t.label, tab == t, { tab = t }, icon = t.icon) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                DevTab.Tools -> ToolsTab(viewModel, page, context)
                DevTab.Console -> ConsoleTab(viewModel)
                DevTab.Network -> NetworkTab(viewModel, context)
                DevTab.Storage -> StorageTab(viewModel)
                DevTab.Cookies -> CookiesTab(viewModel, context)
                DevTab.Page -> PageTab(viewModel, context)
            }
        }
    }
    @Suppress("UNUSED_EXPRESSION") colors
}

// region Tools

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolsTab(viewModel: BrowserViewModel, page: PageState, context: Context) {
    val colors = KaivoTheme.colors
    val refresh by viewModel.autoRefresh.collectAsStateWithLifecycle()
    var scrolling by remember { mutableIntStateOf(0) }
    var designOn by remember { mutableStateOf(false) }
    var cssOff by remember { mutableStateOf(false) }
    fun toast(t: String) = viewModel.toast(t)
    val url = page.url
    val enc = android.net.Uri.encode(url)
    val host = UrlResolver.hostOf(url).orEmpty()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
        SectionDivider("Inspect")
        ActionRow(Icons.Rounded.BugReport, "Full inspector", { viewModel.dismissSheet(); viewModel.devRun(DevScripts.INSPECTOR) }, subtitle = "Elements, styles, console, network and sources inside the page (Eruda)")
        ActionRow(Icons.Rounded.Code, "Rendered HTML", { viewModel.devRun(DevScripts.OUTER_HTML) { viewModel.shareText(it, "$host.html", "text/html") } }, subtitle = "The page as it is now, after scripts ran")
        ActionRow(Icons.Rounded.Terminal, "Copy as cURL", { copyText(context, viewModel.curlFor(url)); toast("cURL command copied") }, subtitle = "With this tab's user agent and cookies")

        SectionDivider("Change the page")
        ToggleRow("Edit page text", "Type anywhere on the page (design mode)", designOn, { viewModel.devRun(DevScripts.DESIGN_MODE) { r -> designOn = r == "on" } }, icon = Icons.Rounded.Edit)
        ToggleRow("Turn off page styles", "See the raw structure", cssOff, { viewModel.devRun(DevScripts.TOGGLE_CSS) { r -> cssOff = r == "off" } }, icon = Icons.Rounded.FormatPaint)
        ActionRow(Icons.Rounded.CleaningServices, "Remove pop-overs & sticky bars", { viewModel.devRun(DevScripts.CLEAN_PAGE) { toast("Removed $it overlays") } }, subtitle = "Cookie walls, subscribe boxes, scroll locks")
        ActionRow(Icons.Rounded.LockOpen, "Allow copy & right-click", { viewModel.devRun(DevScripts.UNLOCK_PAGE) { toast("Copy and selection unlocked") } })
        ActionRow(Icons.Rounded.Visibility, "Show hidden passwords", { viewModel.devRun(DevScripts.REVEAL_PASSWORDS) { toast(if ((it.toIntOrNull() ?: 0) > 0) "Password boxes shown as text" else "Hidden again") } })

        SectionDivider("Automate")
        Label2("Auto-reload")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0, 5, 15, 30, 60, 300).forEach { s -> Pill(if (s == 0) "Off" else if (s < 60) "${s}s" else "${s / 60} min", refresh == s, { viewModel.setAutoRefresh(s) }) }
        }
        Label2("Auto-scroll")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Off", 1 to "Slow", 3 to "Medium", 8 to "Fast").forEach { (v, l) -> Pill(l, scrolling == v, { scrolling = v; viewModel.devRun(DevScripts.autoScroll(v)) }) }
        }

        SectionDivider("Extract from this page")
        FlowRow(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Triple("links", "All links", Icons.Rounded.Link), Triple("images", "Image URLs", Icons.Rounded.PhotoLibrary), Triple("emails", "Emails", Icons.Rounded.Mail), Triple("phones", "Phone numbers", Icons.Rounded.Phone), Triple("tables", "Tables → CSV", Icons.Rounded.TableChart)).forEach { (k, l, i) ->
                Pill(l, false, {
                    viewModel.devRun(DevScripts.extract(k)) { r ->
                        if (r.isBlank()) toast("Nothing found")
                        else if (k == "tables") viewModel.shareText(r, "$host-tables.csv", "text/csv")
                        else { copyText(context, r); toast("${r.lines().size} copied") }
                    }
                }, icon = i)
            }
        }

        SectionDivider("Identify as (this tab)")
        val agents = listOf(
            "Normal" to null,
            "Desktop Chrome" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "iPhone Safari" to "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1",
            "iPad" to "Mozilla/5.0 (iPad; CPU OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1",
            "Firefox desktop" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0",
            "Mac Safari" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15",
            "Googlebot" to "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            agents.forEach { (l, ua) -> Pill(l, false, { viewModel.setTabUserAgent(ua) }, icon = Icons.Rounded.Smartphone) }
        }

        SectionDivider("Look it up")
        ActionRow(Icons.Rounded.Archive, "Wayback Machine (old versions)", { viewModel.dismissSheet(); viewModel.newTab("https://web.archive.org/web/*/$url", afterCurrent = true) })
        ActionRow(Icons.Rounded.Archive, "Save a snapshot to archive.today", { viewModel.dismissSheet(); viewModel.newTab("https://archive.ph/?run=1&url=$enc", afterCurrent = true) })
        ActionRow(Icons.Rounded.Dns, "Who owns $host (WHOIS)", { viewModel.dismissSheet(); viewModel.newTab("https://who.is/whois/$host", afterCurrent = true) })
        ActionRow(Icons.Rounded.Security, "Security headers check", { viewModel.dismissSheet(); viewModel.newTab("https://securityheaders.com/?q=$enc&followRedirects=on", afterCurrent = true) })
        ActionRow(Icons.Rounded.Http, "Speed test (PageSpeed)", { viewModel.dismissSheet(); viewModel.newTab("https://pagespeed.web.dev/analysis?url=$enc", afterCurrent = true) })
        ActionRow(Icons.Rounded.Security, "Safety check (VirusTotal)", { viewModel.dismissSheet(); viewModel.newTab("https://www.virustotal.com/gui/domain/$host", afterCurrent = true) })
    }
    @Suppress("UNUSED_EXPRESSION") colors
}

// endregion

// region Console

@Composable
private fun ConsoleTab(viewModel: BrowserViewModel) {
    val colors = KaivoTheme.colors
    val tabId = viewModel.devTabId() ?: return
    var tick by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf("") }
    val results = remember { mutableStateListOf<Pair<String, String>>() }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
    val logs = remember(tick) { DevLog.console(tabId) }
    val state = rememberLazyListState()
    val items = logs.map { Triple(it.level, it.message, it.source) } + results.map { Triple("result", it.second, "› " + it.first) }
    LaunchedEffect(items.size) { if (items.isNotEmpty()) state.animateScrollToItem(items.lastIndex) }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (items.isEmpty()) item { Text("Console messages from the page appear here. Type JavaScript below and press Run.", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall) }
            items(items.size) { i ->
                val (level, msg, src) = items[i]
                val tint = when (level) { "error" -> colors.statusError; "warning" -> colors.statusWarning; "result" -> colors.royalGold; "debug" -> colors.inkMuted; else -> colors.inkPrimary }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (level == "error") colors.statusError.copy(alpha = 0.08f) else colors.surfaceCard).padding(8.dp)) {
                    Text(src, color = colors.inkMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(msg, color = tint, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = code, onValueChange = { code = it }, maxLines = 4,
                textStyle = TextStyle(color = colors.inkPrimary, fontSize = 13.sp, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(colors.royalGold),
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(colors.surfaceElevated).padding(12.dp),
                decorationBox = { inner -> Box { if (code.isEmpty()) Text("document.title", color = colors.inkMuted, fontSize = 13.sp, fontFamily = FontFamily.Monospace); inner() } },
            )
            Spacer(Modifier.width(6.dp))
            BrowserIconButton(Icons.Rounded.PlayArrow, "Run", { val c = code; if (c.isNotBlank()) viewModel.devConsole(c) { r -> results.add(c to r) } }, tint = colors.royalGold)
            BrowserIconButton(Icons.Rounded.DeleteSweep, "Clear", { DevLog.clearConsole(tabId); results.clear(); tick++ }, tint = colors.inkMuted, size = 38)
        }
    }
}

// endregion

// region Network

@Composable
private fun NetworkTab(viewModel: BrowserViewModel, context: Context) {
    val colors = KaivoTheme.colors
    val tabId = viewModel.devTabId() ?: return
    var tick by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("all") }
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
    val all = remember(tick) { DevLog.network(tabId) }
    val shown = all.filter { (filter == "all" || (filter == "blocked" && it.blocked) || (filter == "errors" && (it.status ?: 0) >= 400) || it.type == filter) && (query.isBlank() || it.url.contains(query, true)) }.asReversed()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("all", "doc", "xhr", "js", "css", "img", "media", "font", "blocked", "errors").forEach { f ->
                val n = when (f) { "all" -> all.size; "blocked" -> all.count { it.blocked }; "errors" -> all.count { (it.status ?: 0) >= 400 }; else -> all.count { it.type == f } }
                Pill("$f $n", filter == f, { filter = f })
            }
        }
        BasicTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            textStyle = TextStyle(color = colors.inkPrimary, fontSize = 13.sp), cursorBrush = SolidColor(colors.royalGold),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(50)).background(colors.surfaceCard).padding(horizontal = 14.dp, vertical = 9.dp),
            decorationBox = { inner -> Box { if (query.isEmpty()) Text("Filter by address", color = colors.inkMuted, fontSize = 13.sp); inner() } },
        )
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (shown.isEmpty()) item { Text("Requests appear here as the page loads. Reload to see everything from the start.", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall) }
            items(shown) { e ->
                val tint = when { e.blocked -> colors.velvetRose; (e.status ?: 0) >= 400 -> colors.statusError; else -> colors.inkPrimary }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.surfaceCard).clickable { open = if (open == e.url) null else e.url }.padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(e.type.uppercase(), color = colors.royalGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
                        Text(e.url.substringAfter("://"), color = tint, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = if (open == e.url) 6 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(when { e.blocked -> "blocked"; e.status != null -> "${e.status}"; else -> e.method }, color = tint, fontSize = 10.sp)
                    }
                    if (open == e.url && e.blocked) {
                        val why = remember(e.url) { viewModel.explainRequest(e.url) }
                        Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(colors.velvetRose.copy(alpha = 0.10f)).padding(8.dp)) {
                            Text(why.reason, color = colors.inkSecondary, fontSize = 11.sp)
                            why.rule?.let { Text("Rule: $it", color = colors.inkPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
                        }
                    }
                    if (open == e.url) Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (e.blocked) Pill("Allow", false, { viewModel.allowRequest(e.url) }, icon = Icons.Rounded.Check)
                        Pill("Copy", false, { copyText(context, e.url); viewModel.toast("Copied") }, icon = Icons.Rounded.ContentCopy)
                        Pill("cURL", false, { copyText(context, viewModel.curlFor(e.url)); viewModel.toast("cURL copied") }, icon = Icons.Rounded.Terminal)
                        Pill("Open", false, { viewModel.dismissSheet(); viewModel.newTab(e.url, afterCurrent = true) }, icon = Icons.Rounded.Link)
                        Pill("Download", false, { viewModel.requestDownloadOfLink(e.url, e.type == "img") }, icon = Icons.Rounded.Download)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Export list", false, { viewModel.shareText(all.joinToString("\n") { "${it.method}\t${it.type}\t${if (it.blocked) "blocked" else it.status ?: ""}\t${it.url}" }, "requests.tsv", "text/tab-separated-values") }, icon = Icons.Rounded.Download)
            Pill("Reload page", false, { viewModel.reloadOrStop() }, icon = Icons.Rounded.Refresh)
        }
    }
}

// endregion

// region Storage & cookies

@Composable
private fun StorageTab(viewModel: BrowserViewModel) {
    val colors = KaivoTheme.colors
    var session by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var edit by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(session, tick) {
        viewModel.devRun(DevScripts.STORAGE_LIST) { raw ->
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return@devRun
            val arr = o.optJSONArray(if (session) "session" else "local") ?: return@devRun
            entries = (0 until arr.length()).mapNotNull { i -> arr.optJSONArray(i)?.let { it.optString(0) to it.optString(1) } }
        }
    }
    edit?.let { (k, v) -> KeyValueDialog("Edit ${if (session) "session" else "local"} storage", k, v, { edit = null }) { nk, nv -> viewModel.devRun(DevScripts.storageSet(session, nk, nv)) { tick++ }; edit = null } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("localStorage", !session, { session = false })
            Pill("sessionStorage", session, { session = true })
            Pill("Add", false, { edit = "" to "" }, icon = Icons.Rounded.Add)
        }
        KeyValueList(entries, empty = "Nothing stored", onEdit = { edit = it }, onDelete = { k -> viewModel.devRun(DevScripts.storageDelete(session, k)) { tick++ } })
    }
    @Suppress("UNUSED_EXPRESSION") colors
}

@Composable
private fun CookiesTab(viewModel: BrowserViewModel, context: Context) {
    var tick by remember { mutableIntStateOf(0) }
    val cookies = remember(tick) { viewModel.cookieList() }
    var edit by remember { mutableStateOf<Pair<String, String>?>(null) }
    edit?.let { (k, v) -> KeyValueDialog("Cookie", k, v, { edit = null }) { nk, nv -> viewModel.setCookie(nk, nv); edit = null; tick++ } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Add", false, { edit = "" to "" }, icon = Icons.Rounded.Add)
            Pill("Copy header", false, { copyText(context, cookies.joinToString("; ") { "${it.first}=${it.second}" }); viewModel.toast("Cookie header copied") }, icon = Icons.Rounded.ContentCopy)
            Pill("Export cookies.txt", false, { viewModel.currentHost()?.let(viewModel::exportSiteCookies) }, icon = Icons.Rounded.Download)
        }
        KeyValueList(cookies, empty = "No cookies for this site", onEdit = { edit = it }, onDelete = { k -> viewModel.deleteCookie(k); tick++ })
    }
}

@Composable
private fun KeyValueList(entries: List<Pair<String, String>>, empty: String, onEdit: (Pair<String, String>) -> Unit, onDelete: (String) -> Unit) {
    val colors = KaivoTheme.colors
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (entries.isEmpty()) item { Text(empty, color = colors.inkMuted, style = MaterialTheme.typography.bodySmall) }
        items(entries, key = { it.first }) { (k, v) ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.surfaceCard).clickable { onEdit(k to v) }.padding(start = 10.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(k, color = colors.royalGold, fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(v, color = colors.inkPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                BrowserIconButton(Icons.Rounded.Delete, "Delete", { onDelete(k) }, size = 36, tint = colors.velvetRose)
            }
        }
    }
}

@Composable
private fun KeyValueDialog(title: String, key: String, value: String, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    val colors = KaivoTheme.colors
    var k by remember { mutableStateOf(key) }
    var v by remember { mutableStateOf(value) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = { Text(title, color = colors.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MonoField(k, "name") { k = it }
                MonoField(v, "value", lines = 5) { v = it }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { if (k.isNotBlank()) onSave(k.trim(), v) }) { Text("Save", color = colors.royalGold) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) } },
    )
}

@Composable
private fun MonoField(value: String, hint: String, lines: Int = 1, onChange: (String) -> Unit) {
    val colors = KaivoTheme.colors
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = lines == 1, maxLines = lines,
        textStyle = TextStyle(color = colors.inkPrimary, fontSize = 13.sp, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(colors.royalGold),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.surfaceCard).padding(10.dp),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = colors.inkMuted, fontSize = 13.sp); inner() } },
    )
}

// endregion

// region Page info

@Composable
private fun PageTab(viewModel: BrowserViewModel, context: Context) {
    val colors = KaivoTheme.colors
    var info by remember { mutableStateOf<JSONObject?>(null) }
    var headers by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    LaunchedEffect(Unit) { viewModel.devRun(DevScripts.PAGE_INFO) { info = runCatching { JSONObject(it) }.getOrNull() } }
    val cert = viewModel.devTabId()?.let { viewModel.engine.certificate(it) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        info?.let { o ->
            InfoCard("Page", listOf(
                "Title" to o.optString("title"), "Address" to o.optString("url"), "Language" to o.optString("lang"), "Encoding" to o.optString("charset"),
                "Description" to o.optString("description"), "Built with" to o.optString("generator"),
            ), context)
            InfoCard("Performance", listOf(
                "Loaded in" to "${o.optLong("load")} ms", "DOM ready" to "${o.optLong("dom")} ms", "Requests" to o.optInt("requests").toString(),
                "Transferred" to formatBytes(o.optLong("bytes")), "Elements" to o.optInt("nodes").toString(),
            ), context)
            InfoCard("Content", listOf(
                "Scripts" to o.optInt("scripts").toString(), "Style sheets" to o.optInt("styles").toString(), "Images" to o.optInt("images").toString(),
                "Links" to o.optInt("links").toString(), "Forms" to o.optInt("forms").toString(), "Frames" to o.optInt("iframes").toString(),
                "Videos" to o.optInt("videos").toString(), "Cookies" to o.optInt("cookies").toString(), "localStorage keys" to o.optInt("localStorage").toString(),
            ), context)
            InfoCard("Device as the page sees it", listOf("Viewport" to o.optString("viewport"), "User agent" to o.optString("ua")), context)
        } ?: Text("Reading the page…", color = colors.inkMuted)
        cert?.let { c ->
            InfoCard("Certificate", listOf(
                "Issued to" to (c.issuedTo?.cName ?: ""), "Organisation" to (c.issuedTo?.oName ?: ""), "Issued by" to (c.issuedBy?.oName?.ifBlank { null } ?: c.issuedBy?.cName ?: ""),
                "Valid from" to (c.validNotBeforeDate?.toString() ?: ""), "Valid until" to (c.validNotAfterDate?.toString() ?: ""),
            ), context)
        } ?: InfoCard("Certificate", listOf("Connection" to "Not encrypted (no certificate)"), context)
        if (headers == null) Pill("Load response headers", false, { viewModel.devHeaders { headers = it } }, icon = Icons.Rounded.Http)
        headers?.let { InfoCard("Response headers", it, context) }
    }
}

@Composable
private fun InfoCard(title: String, rows: List<Pair<String, String>>, context: Context) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(14.dp)).padding(12.dp)) {
        Text(title, color = colors.royalGold, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        rows.filter { it.second.isNotBlank() }.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().clickable { copyText(context, v) }.padding(vertical = 3.dp)) {
                Text(k, color = colors.inkSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                Text(v, color = colors.inkPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Label2(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = KaivoTheme.colors.inkMuted, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 6.dp))
}

private fun Modifier.fillMaxSize(): Modifier = this.fillMaxWidth().fillMaxHeight()


// endregion
