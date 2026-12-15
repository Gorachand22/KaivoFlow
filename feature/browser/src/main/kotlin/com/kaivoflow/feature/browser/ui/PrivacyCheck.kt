package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.CookiePolicy
import com.kaivoflow.core.browser.FingerprintApi
import com.kaivoflow.core.browser.ProxyMode
import com.kaivoflow.core.browser.SiteRules
import com.kaivoflow.core.design.KaivoTheme

/**
 * Privacy check for the open page: how Shields protect it, then what the page can actually read about the phone
 * (measured in the page itself, so the farbled values show exactly what a tracker gets).
 */
@Composable
internal fun PrivacyCheckContent(host: String?, url: String, settings: BrowserSettings, run: ((Map<String, String>) -> Unit) -> Unit) {
    val colors = KaivoTheme.colors
    var values by remember(url) { mutableStateOf<Map<String, String>?>(null) }
    LaunchedEffect(url) { run { values = it } }
    val e = SiteRules.effective(settings, host)
    val checks = listOf(
        Triple(e.shieldsUp, "Shields", if (e.shieldsUp) "Up · ${e.adLevel.label.lowercase()}" else "Down for this site"),
        Triple(url.startsWith("https://"), "Connection", if (url.startsWith("https://")) "Encrypted (HTTPS)" else "Not encrypted"),
        Triple(e.fingerprint, "Fingerprinting", if (e.fingerprint) "${e.fingerprintApis.size} of ${FingerprintApi.entries.size} details get per-site noise" else "Real values are shown"),
        Triple(e.cookies != CookiePolicy.AllowAll, "Cookies", e.cookies.label),
        Triple(settings.preventWebRtcLeak, "WebRTC", if (settings.preventWebRtcLeak) "Your IP can't leak through calls" else "Sites can see your local IP through WebRTC"),
        Triple(settings.proxyMode != ProxyMode.Off, "Proxy", if (settings.proxyMode != ProxyMode.Off) "${settings.proxyMode.label} ${settings.proxyHost}:${settings.proxyPort}" else "Direct connection"),
    )
    val score = checks.count { it.first }

    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
        SheetTitle("Privacy check", host ?: "This page")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(20.dp)).background(colors.royalGold.copy(alpha = 0.10f)).border(1.dp, colors.royalGold.copy(alpha = 0.35f), RoundedCornerShape(20.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(58.dp).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Text("$score/${checks.size}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.royalGold)
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(when { score >= 5 -> "Well protected"; score >= 3 -> "Partly protected"; else -> "Exposed" }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
                Text("What protects you on this site, and what it can still read", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
            }
        }
        checks.forEach { (ok, title, detail) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning, null, tint = if (ok) colors.statusSuccess else colors.statusWarning, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                }
            }
        }
        SectionDivider("What this page can read")
        val v = values
        when {
            v == null -> Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = colors.royalGold, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp)); Text("Measuring inside the page…", color = colors.inkSecondary)
            }
            v.isEmpty() -> Text("This page doesn't allow scripts, so it can read very little.", color = colors.inkSecondary, modifier = Modifier.padding(18.dp))
            else -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceCard).padding(vertical = 6.dp)) {
                LABELS.forEach { (key, label) ->
                    v[key]?.let { value ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary, modifier = Modifier.width(110.dp))
                            Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = colors.inkPrimary, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Icon(Icons.Rounded.Info, null, tint = colors.inkMuted, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "With fingerprint protection on, the canvas code, cores and screen change from site to site, so trackers can't link your visits. Open this check on two sites to compare.",
                style = MaterialTheme.typography.bodySmall, color = colors.inkMuted,
            )
        }
    }
}

private val LABELS = listOf(
    "userAgent" to "User agent", "languages" to "Languages", "timezone" to "Time zone", "screen" to "Screen", "cores" to "CPU cores",
    "memory" to "Memory", "gpu" to "Graphics", "canvas" to "Canvas code", "fonts" to "Fonts", "plugins" to "Plugins",
    "webrtc" to "WebRTC", "cookies" to "Cookies", "doNotTrack" to "Do Not Track",
)

