package com.kaivoflow.feature.browser.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.TextDecrease
import androidx.compose.material.icons.rounded.TextIncrease
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.kaivoflow.core.browser.TabsState
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.browser.UserScript
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.ReaderArticle
import org.json.JSONObject

/** Quick look at a link or image in a small, separate WebView, without leaving the page. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PreviewSheetContent(url: String, blockImages: Boolean, userAgent: String?, onOpenInTab: () -> Unit) {
    val colors = KaivoTheme.colors
    var title by remember { mutableStateOf(url) }
    var progress by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.82f).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(UrlResolver.hostOf(url) ?: url, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 1)
            }
            BrowserIconButton(Icons.AutoMirrored.Rounded.OpenInNew, "Open in new tab", onOpenInTab, tint = colors.royalGold)
        }
        PageProgress(progress, progress < 100, false)
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.blockNetworkImage = blockImages
                    settings.loadsImagesAutomatically = !blockImages
                    userAgent?.let { settings.userAgentString = it }
                    webViewClient = WebViewClient()
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                        override fun onReceivedTitle(view: WebView, t: String?) { if (!t.isNullOrBlank()) title = t }
                    }
                    loadUrl(url)
                }
            },
            onRelease = { it.stopLoading(); it.destroy() },
            modifier = Modifier.fillMaxWidth().weight(1f).padding(8.dp).clip(RoundedCornerShape(16.dp)),
        )
    }
}

/** Reader mode: the article alone, in a calm typeface, with adjustable size and theme. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ReaderSheetContent(article: ReaderArticle, onSpeak: (String) -> Unit) {
    val colors = KaivoTheme.colors
    var size by rememberSaveable { mutableIntStateOf(18) }
    var light by rememberSaveable { mutableStateOf(false) }
    val html = remember(article, size, light) { readerHtml(article, size, light) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.FormatSize, null, tint = colors.royalGold)
            Spacer(Modifier.width(8.dp))
            Text("Reader", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            BrowserIconButton(Icons.Rounded.TextDecrease, "Smaller text", { size = (size - 2).coerceAtLeast(12) })
            BrowserIconButton(Icons.Rounded.TextIncrease, "Larger text", { size = (size + 2).coerceAtMost(32) })
            Pill(if (light) "Light" else "Dark", light, { light = !light })
            Spacer(Modifier.width(6.dp))
            Pill("Listen", false, { onSpeak(article.blocks.filter { it.first != "img" }.joinToString("\n") { it.second }) })
        }
        AndroidView(
            factory = { ctx -> WebView(ctx).apply { settings.javaScriptEnabled = false; setBackgroundColor(android.graphics.Color.TRANSPARENT) } },
            update = { it.loadDataWithBaseURL(article.url, html, "text/html", "utf-8", null) },
            onRelease = { it.destroy() },
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
    }
}

private fun readerHtml(a: ReaderArticle, size: Int, light: Boolean): String {
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    val bg = if (light) "#faf6ee" else "#0f0f14"
    val fg = if (light) "#1d1b18" else "#e9e6df"
    val muted = if (light) "#6d675d" else "#8f8b84"
    val body = buildString {
        a.image?.let { append("<img src=\"").append(esc(it)).append("\">") }
        a.blocks.forEach { (t, v) ->
            when (t) {
                "img" -> append("<img src=\"").append(esc(v)).append("\">")
                "h1", "h2", "h3", "h4" -> append("<$t>").append(esc(v)).append("</$t>")
                "li" -> append("<p>• ").append(esc(v)).append("</p>")
                "blockquote" -> append("<blockquote>").append(esc(v)).append("</blockquote>")
                "pre" -> append("<pre>").append(esc(v)).append("</pre>")
                else -> append("<p>").append(esc(v)).append("</p>")
            }
        }
    }
    return """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>body{background:$bg;color:$fg;font-family:Georgia,'Noto Serif',serif;font-size:${size}px;line-height:1.7;margin:0;padding:20px 22px 80px}
        h1{font-size:1.6em;line-height:1.25;margin:.2em 0 .1em}.site{color:$muted;font-family:sans-serif;font-size:.75em;letter-spacing:.08em;text-transform:uppercase}
        img{max-width:100%;border-radius:12px;margin:12px 0}blockquote{border-left:3px solid #d9a441;margin:1em 0;padding-left:14px;color:$muted}
        pre{white-space:pre-wrap;font-size:.8em;background:rgba(127,127,127,.12);padding:12px;border-radius:10px}a{color:#d9a441}</style></head>
        <body><div class="site">${esc(a.site)}</div><h1>${esc(a.title)}</h1>$body</body></html>"""
}

/** User scripts: add, switch on/off, edit, delete. */
@Composable
internal fun UserScriptsSheetContent(scripts: List<UserScript>, onSave: (UserScript) -> Unit, onDelete: (String) -> Unit, onToggle: (String, Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    var editing by remember { mutableStateOf<UserScript?>(null) }
    var code by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding()) {
        SheetTitle("User scripts", "JavaScript that runs on the sites you choose. Paste Tampermonkey/Greasemonkey scripts as they are.") {
            BrowserIconButton(Icons.Rounded.Add, "New script", {
                editing = UserScript(java.util.UUID.randomUUID().toString(), "New script", "")
                code = "// ==UserScript==\n// @name   My script\n// @match  *://*.example.com/*\n// ==/UserScript==\n\n"
            }, tint = colors.royalGold)
        }
        val e = editing
        if (e != null) {
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                BasicTextField(
                    value = code,
                    onValueChange = { code = it },
                    textStyle = TextStyle(color = colors.inkPrimary, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(colors.royalGold),
                    modifier = Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp)).background(colors.surfaceElevated).padding(12.dp),
                )
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Cancel", color = colors.inkSecondary, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { editing = null }.padding(12.dp))
                    Spacer(Modifier.weight(1f))
                    Text("Save", color = Color.Black, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(colors.royalGold).clickable {
                        onSave(UserScript.fromSource(e.id, code, e.name).copy(enabled = e.enabled)); editing = null
                    }.padding(horizontal = 20.dp, vertical = 12.dp))
                }
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                if (scripts.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No scripts yet. Tap + to add one.", color = colors.inkSecondary)
                    }
                }
                scripts.forEach { s ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceCard).clickable { editing = s; code = s.code }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Code, null, tint = colors.royalGold)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.name, color = colors.inkPrimary, style = MaterialTheme.typography.bodyLarge)
                            Text(s.matches.joinToString(", ") + if (s.runAtStart) " · at start" else "", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(s.enabled, { onToggle(s.id, it) }, colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = colors.royalGold))
                        BrowserIconButton(Icons.Rounded.Delete, "Delete", { onDelete(s.id) }, tint = colors.inkMuted, size = 40)
                    }
                }
            }
        }
    }
}

/** Grabber: paste page addresses, the browser fetches them and lists every file they link to. */
@Composable
internal fun GrabberSheetContent(onGrab: (List<String>) -> Unit, onGrabThisPage: () -> Unit, busy: Boolean) {
    val colors = KaivoTheme.colors
    var text by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 4.dp)) {
        SheetTitle("Grabber", "Find every downloadable file on one or more pages")
        Spacer(Modifier.height(6.dp))
        ActionRow(Icons.Rounded.Radar, "Grab files from this page", onGrabThisPage, subtitle = "Uses the page as it is now, scripts included")
        Spacer(Modifier.height(8.dp))
        Text("Page addresses, one per line", color = colors.inkSecondary, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            textStyle = TextStyle(color = colors.inkPrimary, fontSize = 14.sp),
            cursorBrush = SolidColor(colors.royalGold),
            minLines = 4,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(14.dp)).padding(12.dp),
        )
        Spacer(Modifier.height(12.dp))
        val urls = text.lines().map { it.trim() }.filter { it.startsWith("http") }
        Box(
            Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(25.dp)).background(if (urls.isNotEmpty() && !busy) colors.royalGold else colors.surfaceElevated)
                .clickable(enabled = urls.isNotEmpty() && !busy) { onGrab(urls) },
            contentAlignment = Alignment.Center,
        ) { Text(if (busy) "Grabbing…" else "Grab ${urls.size} page${if (urls.size == 1) "" else "s"}", color = if (urls.isNotEmpty()) Color.Black else colors.inkMuted, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(16.dp))
    }
}

/** Choose a tab group to open a link in (or start a new one). */
@Composable
internal fun GroupPickerSheetContent(tabs: TabsState, incognito: Boolean, onPick: (String?) -> Unit) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
        SheetTitle("Open in tab group")
        ActionRow(Icons.Rounded.CreateNewFolder, "New group with this tab", { onPick(null) })
        tabs.groups.filter { it.incognito == incognito }.forEach { g ->
            ActionRow(Icons.Rounded.Workspaces, g.displayName(tabs.tabsIn(g.id)), { onPick(g.id) }, subtitle = "${tabs.tabsIn(g.id).size} tabs", tint = g.color.color())
        }
    }
}

/** Small floating bar while the page is being read aloud. */
@Composable
internal fun ReadAloudBar(onStop: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(50)).background(colors.surfaceElevated).border(1.dp, colors.royalGold, RoundedCornerShape(50)).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(colors.royalGold))
        Spacer(Modifier.width(8.dp))
        Text("Reading aloud", color = colors.inkPrimary, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(4.dp))
        Text("Stop", color = colors.royalGold, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onStop).padding(12.dp))
    }
}

