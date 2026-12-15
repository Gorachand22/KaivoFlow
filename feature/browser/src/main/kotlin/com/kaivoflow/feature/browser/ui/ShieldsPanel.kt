package com.kaivoflow.feature.browser.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ReportProblem
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.AutoDelete
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.AdBlockLevel
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.CookiePolicy
import com.kaivoflow.core.browser.EffectiveSite
import com.kaivoflow.core.browser.FingerprintApi
import com.kaivoflow.core.browser.SiteRule
import com.kaivoflow.core.browser.SiteRules
import com.kaivoflow.core.design.KaivoTheme

/**
 * Brave-style Shields for one site: the big Shields switch, what was blocked on this page, and the advanced
 * controls (how hard to block, scripts, fingerprinting with each detail, cookies, forget me).
 */
@Composable
internal fun ShieldsBlock(host: String, settings: BrowserSettings, e: EffectiveSite, r: SiteRule, blocked: Int, secure: Boolean, live: Boolean, actions: SiteActions) {
    val colors = KaivoTheme.colors
    val up = e.shieldsUp
    val pulse by animateFloatAsState(if (up) 1f else 0.88f, spring(dampingRatio = 0.45f), label = "shield")
    val glow = if (up) colors.royalGold else colors.inkMuted
    val shape = RoundedCornerShape(24.dp)

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp).clip(shape)
            .background(Brush.verticalGradient(listOf(glow.copy(alpha = if (up) 0.16f else 0.06f), colors.surfaceCard.copy(alpha = 0.92f))))
            .border(1.dp, Brush.verticalGradient(listOf(glow.copy(alpha = 0.55f), colors.hairline)), shape),
    ) {
        // Site and the Shields switch.
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(54.dp).scale(pulse).clip(CircleShape)
                    .background(Brush.radialGradient(listOf(glow.copy(alpha = 0.35f), glow.copy(alpha = 0.06f))))
                    .border(1.dp, glow.copy(alpha = 0.8f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Shield, null, tint = glow, modifier = Modifier.size(28.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(host, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (secure) Icons.Rounded.Lock else Icons.Rounded.Warning, null, tint = if (secure) colors.statusSuccess else colors.statusWarning, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (secure) "Secure connection" else "Not secure", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    if (up) "Shields are UP for this site" else "Shields are DOWN for this site",
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = if (up) colors.royalGold else colors.inkSecondary,
                )
            }
            Switch(
                checked = up, onCheckedChange = actions.adBlock, modifier = Modifier.scale(1.15f),
                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = colors.royalGold, uncheckedThumbColor = colors.inkSecondary, uncheckedTrackColor = colors.surfaceElevated, uncheckedBorderColor = colors.hairline),
            )
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.hairline.copy(alpha = 0.6f)))

        if (!up) {
            Text(
                "Ads, trackers, fingerprinting and cookie blocking are off here. Turn Shields up if the site works without them.",
                style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary, modifier = Modifier.padding(16.dp),
            )
        } else {
            BlockedCounter(blocked, live, settings.blockAds, actions)
            AdvancedControls(settings, e, r, actions)
        }

        actions.hideElement?.takeIf { live && up }?.let { pick ->
            Row(Modifier.fillMaxWidth().clickable(onClick = pick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Block, null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Hide something on this page", style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary)
                    Text("Tap a banner or box, and it stays hidden on this site", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = colors.inkMuted)
            }
        }
        actions.reportBroken?.takeIf { live }?.let { report ->
            Row(Modifier.fillMaxWidth().clickable(onClick = report).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ReportProblem, null, tint = colors.statusWarning, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Site not working?", style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary)
                    Text(if (up) "Try Shields down above first. Or share a report of what was blocked" else "Share a report of what Shields did here", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = colors.inkMuted)
            }
        }
        actions.privacyCheck?.takeIf { live }?.let { check ->
            Row(Modifier.fillMaxWidth().clickable(onClick = check).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Fingerprint, null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Privacy check", style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary)
                    Text("See exactly what this site can read about your phone", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = colors.inkMuted)
            }
        }
        if (actions.filterLists != null || actions.globalSettings != null) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                actions.filterLists?.let { ShieldButton(Icons.Rounded.FilterList, "Filter lists", Modifier.weight(1f), it) }
                actions.globalSettings?.let { ShieldButton(Icons.Rounded.Settings, "Global settings", Modifier.weight(1f), it) }
            }
        }
    }
}

@Composable
private fun BlockedCounter(blocked: Int, live: Boolean, adsOn: Boolean, actions: SiteActions) {
    val colors = KaivoTheme.colors
    if (!live) return
    var open by remember { mutableStateOf(false) }
    val shown by animateIntAsState(blocked, tween(600), label = "count")
    Row(
        Modifier.fillMaxWidth().clickable(enabled = blocked > 0) { open = !open }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (shown > 99) "99+" else "$shown", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = colors.royalGold)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("trackers, ads, and more blocked", style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary)
            Text(
                when { !adsOn -> "Ad blocking is off in Global settings"; blocked == 0 -> "Nothing to block on this page yet"; else -> "$blocked requests on this page · tap to see them" },
                style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary,
            )
        }
        if (blocked > 0) Icon(Icons.Rounded.ExpandMore, null, tint = colors.inkMuted, modifier = Modifier.rotate(if (open) 180f else 0f))
    }
    AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val urls = remember(blocked) { actions.blockedUrls() }
        val byHost = remember(urls) {
            urls.groupBy { com.kaivoflow.core.browser.UrlResolver.hostOf(it) ?: it }.map { (h, list) -> Triple(h, list.size, list.first()) }.sortedByDescending { it.second }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp).clip(RoundedCornerShape(14.dp)).background(colors.surfaceElevated.copy(alpha = 0.6f)).padding(vertical = 6.dp)) {
            if (byHost.isEmpty()) Text("The list is kept while the tab is open", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, modifier = Modifier.padding(12.dp))
            byHost.take(40).forEach { (h, n, sample) ->
                var why by remember(sample) { mutableStateOf<String?>(null) }
                Column(Modifier.fillMaxWidth().clickable(enabled = actions.explainBlock != null) { why = if (why == null) actions.explainBlock?.invoke(sample) ?: "No rule (blocked as a pop-up or redirect)" else null }.padding(horizontal = 12.dp, vertical = 5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Block, null, tint = colors.velvetRose, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(h, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("×$n", style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
                    }
                    why?.let { Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = colors.royalGold, modifier = Modifier.padding(start = 22.dp, top = 2.dp)) }
                }
            }
            if (byHost.size > 40) Text("and ${byHost.size - 40} more sites", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
    }
}

@Composable
private fun AdvancedControls(settings: BrowserSettings, e: EffectiveSite, r: SiteRule, actions: SiteActions) {
    val colors = KaivoTheme.colors
    var open by rememberSaveable { mutableStateOf(false) }
    var fpOpen by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.hairline.copy(alpha = 0.6f)))
    Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Advanced options", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.ExpandMore, null, tint = colors.inkSecondary, modifier = Modifier.rotate(if (open) 180f else 0f))
    }
    AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            DropRow(
                Icons.Rounded.Shield, "Trackers & ads", e.adLevel.label, AdBlockLevel.entries.map { it to it.label }, e.adLevel, custom = r.adLevel != null,
                detail = e.adLevel.detail, enabled = settings.blockAds,
            ) { v -> actions.rule { it.copy(adLevel = v.takeIf { x -> x != settings.adBlockLevel }) } }
            ShieldToggle(Icons.Rounded.Code, "Block scripts", "Stops all JavaScript here. Many sites need it", !e.javaScript, custom = r.javaScript != null) { on ->
                actions.rule { it.copy(javaScript = if (on) false else if (settings.javaScript) null else true) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    ShieldToggle(Icons.Rounded.Fingerprint, "Block fingerprinting", "${e.fingerprintApis.size} of ${FingerprintApi.entries.size} details get per-site noise", e.fingerprint, custom = r.fingerprint != null) { on ->
                        actions.rule { it.copy(fingerprint = on.takeIf { v -> v != settings.fingerprintProtection }) }
                    }
                }
                Icon(
                    Icons.Rounded.ChevronRight, "Fingerprint details", tint = if (e.fingerprint) colors.inkPrimary else colors.inkMuted,
                    modifier = Modifier.padding(end = 10.dp).clip(CircleShape).clickable(enabled = e.fingerprint) { fpOpen = !fpOpen }.padding(8.dp).rotate(if (fpOpen && e.fingerprint) 90f else 0f),
                )
            }
            AnimatedVisibility(fpOpen && e.fingerprint, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.fillMaxWidth().padding(start = 30.dp, end = 12.dp, bottom = 6.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceElevated.copy(alpha = 0.55f)).padding(vertical = 4.dp)) {
                    FingerprintApi.entries.forEach { api ->
                        val on = api in e.fingerprintApis
                        ApiRow(api, on) { now ->
                            actions.rule { rule ->
                                val enabled = if (now) e.fingerprintApis + api else e.fingerprintApis - api
                                val allowed = FingerprintApi.entries.toSet() - enabled
                                rule.copy(fingerprintAllowed = allowed.takeIf { a -> a != settings.fingerprintAllowed })
                            }
                        }
                    }
                }
            }
            DropRow(
                Icons.Rounded.Cookie, "Cookies", e.cookies.label, CookiePolicy.entries.map { it to it.label }, e.cookies, custom = r.cookies != null,
                detail = when (e.cookies) { CookiePolicy.BlockAll -> "This site can't keep any cookies or storage. Sign-in won't stay"; CookiePolicy.BlockThirdParty -> "Other sites embedded here can't set cookies"; CookiePolicy.AllowAll -> "Every site on this page may keep cookies" },
                enabled = settings.enableCookies,
            ) { v -> actions.rule { it.copy(cookies = v.takeIf { x -> x != SiteRules.globalCookies(settings) }) } }
            ShieldToggle(Icons.Rounded.AutoDelete, "Forget me when I close this site", "Clears its cookies and storage when its last tab leaves", e.forgetMe, custom = r.forgetMe != null) { on ->
                actions.rule { it.copy(forgetMe = on.takeIf { v -> v }) }
            }
        }
    }
}

@Composable
private fun ShieldToggle(icon: ImageVector, title: String, subtitle: String, checked: Boolean, custom: Boolean, onChange: (Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (checked) colors.royalGold else colors.inkSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary)
                if (custom) CustomDot()
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = colors.royalGold, uncheckedThumbColor = colors.inkSecondary, uncheckedTrackColor = colors.surfaceElevated, uncheckedBorderColor = colors.hairline),
        )
    }
}

@Composable
private fun ApiRow(api: FingerprintApi, on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(api.label, style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary)
            Text(api.detail, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        }
        Switch(
            checked = on, onCheckedChange = onChange, modifier = Modifier.scale(0.85f),
            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = colors.royalGold, uncheckedThumbColor = colors.inkSecondary, uncheckedTrackColor = colors.surfaceElevated, uncheckedBorderColor = colors.hairline),
        )
    }
}

/** A setting with a few choices, shown as a dropdown like Brave's ("Block trackers & ads ▾"). */
@Composable
private fun <T> DropRow(icon: ImageVector, title: String, value: String, options: List<Pair<T, String>>, selected: T, custom: Boolean, detail: String, enabled: Boolean, onPick: (T) -> Unit) {
    val colors = KaivoTheme.colors
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { menu = true }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (enabled) colors.royalGold else colors.inkMuted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
                if (custom) CustomDot()
            }
            Box {
                Row(
                    Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, colors.hairline, RoundedCornerShape(10.dp))
                        .background(colors.surfaceElevated.copy(alpha = 0.5f)).padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(value, style = MaterialTheme.typography.bodyMedium, color = if (enabled) colors.inkPrimary else colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Rounded.ExpandMore, null, tint = colors.inkSecondary, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(menu, { menu = false }, containerColor = colors.surfaceElevated) {
                    options.forEach { (o, label) ->
                        DropdownMenuItem(
                            text = { Text(label, color = colors.inkPrimary) },
                            leadingIcon = { if (o == selected) Icon(Icons.Rounded.Check, null, tint = colors.royalGold) else Spacer(Modifier.size(24.dp)) },
                            onClick = { menu = false; onPick(o) },
                        )
                    }
                }
            }
            Text(if (enabled) detail else "Off in Global settings", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Marks a setting that differs from the global one on this site. */
@Composable
private fun CustomDot() {
    Spacer(Modifier.width(6.dp))
    Box(Modifier.size(6.dp).clip(CircleShape).background(KaivoTheme.colors.royalGold))
}

@Composable
private fun ShieldButton(icon: ImageVector, text: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(23.dp)).border(1.dp, colors.hairline, RoundedCornerShape(23.dp)).background(colors.surfaceElevated.copy(alpha = 0.4f)).clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = colors.royalGold, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = colors.inkPrimary, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelLarge)
    }
}
