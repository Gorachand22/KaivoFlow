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
import com.kaivoflow.core.design.KaivoTheme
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


