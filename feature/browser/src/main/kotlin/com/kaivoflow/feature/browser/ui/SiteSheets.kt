package com.kaivoflow.feature.browser.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Javascript
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WebAsset
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.DarkPages
import com.kaivoflow.core.browser.LoginVault
import com.kaivoflow.core.browser.PopupPolicy
import com.kaivoflow.core.browser.SavedLogin
import com.kaivoflow.core.browser.SitePermission
import com.kaivoflow.core.browser.SiteRule
import com.kaivoflow.core.browser.SiteRules
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.LoginChip
import com.kaivoflow.feature.browser.engine.QrCodes

/** What the per-site panel can do. */
internal class SiteActions(
    val rule: (change: (SiteRule) -> SiteRule) -> Unit,
    val adBlock: (Boolean) -> Unit,
    val mask: (Boolean) -> Unit,
    val clearCookies: () -> Unit = {},
    val clearData: () -> Unit = {},
    val exportCookies: () -> Unit = {},
    val reset: () -> Unit,
    val passwords: () -> Unit = {},
    /** Addresses blocked on the open page (for the Shields counter). */
    val blockedUrls: () -> List<String> = { emptyList() },
    val filterLists: (() -> Unit)? = null,
    val globalSettings: (() -> Unit)? = null,
    val privacyCheck: (() -> Unit)? = null,
    /** The filter rule that blocked an address (for the blocked list). */
    val explainBlock: ((String) -> String?)? = null,
    /** Element picker: tap something on the page to hide it for good. */
    val hideElement: (() -> Unit)? = null,
    /** Shares a short report of what Shields did here, when the site misbehaves. */
    val reportBroken: (() -> Unit)? = null,
)

/**
 * The per-site panel (like a browser "shield"): how much was blocked here, and every setting that can differ
 * for this one site. Opened from the lock in the address bar, the menu, or Browser settings › Site settings.
 */
@Composable
internal fun SitePanelContent(host: String, settings: BrowserSettings, blocked: Int, secure: Boolean, savedLogins: Int, actions: SiteActions, live: Boolean = true, embedded: Boolean = false) {
    val colors = KaivoTheme.colors
    val e = SiteRules.effective(settings, host)
    val r = e.rule ?: SiteRule(host)

    Column(Modifier.fillMaxWidth().then(if (embedded) Modifier else Modifier.fillMaxHeight(0.92f).verticalScroll(rememberScrollState()).navigationBarsPadding()).padding(bottom = 16.dp)) {
        ShieldsBlock(host, settings, e, r, blocked, secure, live, actions)
        if (r.overrideCount > 0) Text("${r.overrideCount} settings differ from your global ones here", style = MaterialTheme.typography.bodySmall, color = KaivoTheme.colors.inkSecondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp))

        SectionDivider("Protection")
        ToggleRow("Media mask here", "Blur images and videos until tapped", e.mediaMask, actions.mask, icon = Icons.Rounded.BlurOn, enabled = settings.mediaMask)
        ChoiceLine("Pop-ups", Icons.Rounded.OpenInNew, PopupPolicy.entries, r.popups, settings.blockPopups, { it.label }) { v -> actions.rule { it.copy(popups = v) } }

        SectionDivider("Content")
        TriToggle("JavaScript", Icons.Rounded.Javascript, r.javaScript, settings.javaScript) { v -> actions.rule { it.copy(javaScript = v) } }
        TriToggle("Images", Icons.Rounded.Image, r.blockImages?.not(), !settings.blockImages) { v -> actions.rule { it.copy(blockImages = v?.not()) } }
        TriToggle("Desktop site", Icons.Rounded.DesktopWindows, r.desktopMode, false) { v -> actions.rule { it.copy(desktopMode = v) } }
        TriToggle("Autoplay media", Icons.Rounded.PlayCircle, r.autoplay, settings.autoplayMedia) { v -> actions.rule { it.copy(autoplay = v) } }
        ChoiceLine("Dark pages", Icons.Rounded.DarkMode, DarkPages.entries, r.darkPages, settings.darkPages, { it.label }) { v -> actions.rule { it.copy(darkPages = v) } }
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.TextFields, null, tint = if (r.textZoom != null) colors.royalGold else colors.inkSecondary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Text("Text size", style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary, modifier = Modifier.weight(1f))
                Text("${e.textZoom}%", color = colors.royalGold, style = MaterialTheme.typography.labelLarge)
                if (r.textZoom != null) { Spacer(Modifier.width(8.dp)); Pill("Default", false, { actions.rule { it.copy(textZoom = null) } }) }
            }
            var zoom by remember(host, e.textZoom) { mutableStateOf(e.textZoom.toFloat()) }
            Slider(
                value = zoom, onValueChange = { zoom = it }, onValueChangeFinished = { val z = (zoom / 10).toInt() * 10; actions.rule { it.copy(textZoom = z) } },
                valueRange = 50f..200f, steps = 14,
                colors = SliderDefaults.colors(thumbColor = colors.royalGold, activeTrackColor = colors.royalGold, inactiveTrackColor = colors.surfaceElevated),
            )
        }

        SectionDivider("Permissions")
        ChoiceLine("Camera", Icons.Rounded.PhotoCamera, SitePermission.entries, r.camera, settings.cameraPermission, { it.label }) { v -> actions.rule { it.copy(camera = v) } }
        ChoiceLine("Microphone", Icons.Rounded.Mic, SitePermission.entries, r.microphone, settings.microphonePermission, { it.label }) { v -> actions.rule { it.copy(microphone = v) } }
        ChoiceLine("Location", Icons.Rounded.Place, SitePermission.entries, r.location, settings.locationPermission, { it.label }) { v -> actions.rule { it.copy(location = v) } }
        ChoiceLine("Open other apps", Icons.Rounded.WebAsset, SitePermission.entries, r.externalApps, settings.allowExternalApps, { it.label }) { v -> actions.rule { it.copy(externalApps = v) } }
        ChoiceLine("Download connections", Icons.Rounded.Upload, listOf(1, 2, 4, 8, 16, 32), r.maxParts, settings.partsPerDownload, { "$it" }) { v -> actions.rule { it.copy(maxParts = v) } }

        SectionDivider("Data")
        if (savedLogins > 0) ActionRow(Icons.Rounded.Key, "Saved passwords", actions.passwords, subtitle = "$savedLogins for this site")
        if (live) {
            ActionRow(Icons.Rounded.Cookie, "Export cookies (cookies.txt)", actions.exportCookies, subtitle = "For yt-dlp, curl or another browser")
            ActionRow(Icons.Rounded.Cookie, "Clear cookies", actions.clearCookies, subtitle = "Signs you out of $host")
            ActionRow(Icons.Rounded.DeleteSweep, "Clear all site data", actions.clearData, subtitle = "Cookies, local storage and databases")
        }
        ActionRow(Icons.Rounded.RestartAlt, "Reset this site", actions.reset, subtitle = "Use the normal browser settings here", tint = colors.velvetRose)
    }
}

/** On / Off / Default, where Default follows the global setting (shown in brackets). */
@Composable
private fun TriToggle(title: String, icon: ImageVector, value: Boolean?, global: Boolean, onChange: (Boolean?) -> Unit) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (value != null) colors.royalGold else colors.inkSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("Default (${if (global) "on" else "off"})", value == null, { onChange(null) })
            Pill("On", value == true, { onChange(true) })
            Pill("Off", value == false, { onChange(false) }, accent = colors.velvetRose)
        }
    }
}

@Composable
private fun <T> ChoiceLine(title: String, icon: ImageVector, options: List<T>, value: T?, global: T, label: (T) -> String, onChange: (T?) -> Unit) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (value != null) colors.royalGold else colors.inkSecondary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary)
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 36.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("Default (${label(global)})", value == null, { onChange(null) })
            options.forEach { o -> Pill(label(o), value == o, { onChange(o) }) }
        }
    }
}

/** Site permission prompt with "remember for this site". */
@Composable
internal fun PermissionDialog(host: String, what: String, onAnswer: (allow: Boolean, remember: Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    var remember by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = { onAnswer(false, false) },
        containerColor = colors.surfaceElevated,
        title = { Text("Allow $what?", color = colors.inkPrimary) },
        text = {
            Column {
                Text("$host wants to use your $what.", color = colors.inkSecondary)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { remember = !remember }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(remember, { remember = it }, colors = CheckboxDefaults.colors(checkedColor = colors.royalGold, checkmarkColor = Color.Black))
                    Text("Remember for this site", color = colors.inkPrimary)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onAnswer(true, remember) }) { Text("Allow", color = colors.royalGold, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = { onAnswer(false, remember) }) { Text("Block", color = colors.velvetRose) } },
    )
}

// region Passwords

@Composable
internal fun SavePasswordContent(host: String, username: String, update: Boolean, onSave: () -> Unit, onNever: () -> Unit, onDismiss: () -> Unit) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(colors.royalGold.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Key, null, tint = colors.royalGold)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (update) "Update saved password?" else "Save password?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
                Text("${username.ifBlank { "(no username)" }} · $host", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Kept encrypted on this phone only, locked with your screen lock.", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!update) GhostButton("Never here", Modifier.weight(1f), onNever)
            GhostButton("Not now", Modifier.weight(1f), onDismiss)
            GoldButton(if (update) "Update" else "Save", Modifier.weight(1.2f), onSave)
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** Shown over a page with a sign-in form when logins are saved for it. */
@Composable
internal fun LoginChipBar(chip: LoginChip, onFill: (SavedLogin) -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    Row(
        modifier.padding(horizontal = 12.dp).clip(RoundedCornerShape(18.dp)).background(colors.surfaceElevated).border(1.dp, colors.royalGold.copy(alpha = 0.5f), RoundedCornerShape(18.dp)).padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Key, null, tint = colors.royalGold, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            chip.logins.take(4).forEach { l -> Pill("Sign in as ${l.username.ifBlank { "saved login" }}", true, { onFill(l) }) }
        }
        BrowserIconButton(Icons.Rounded.VisibilityOff, "Hide", onDismiss, size = 36, tint = colors.inkMuted)
    }
}

internal class PasswordActions(
    val reveal: (SavedLogin, (Boolean) -> Unit) -> Unit,
    val copy: (String) -> Unit,
    val save: (SavedLogin) -> Unit,
    val add: (host: String, user: String, password: String) -> Unit,
    val delete: (String) -> Unit,
    val open: (SavedLogin) -> Unit = {},
    /** Adds a login with a two-step key. */
    val addWithTotp: ((host: String, user: String, password: String, totp: String) -> Unit)? = null,
    /** Checks passwords against known breaches: login id → times found. */
    val checkLeaks: ((List<SavedLogin>, (Map<String, Int>) -> Unit) -> Unit)? = null,
)

/** The password manager: search, reveal (after the screen lock), copy, edit, delete, add. */
@Composable
internal fun PasswordsContent(logins: List<SavedLogin>, actions: PasswordActions, initialQuery: String = "", fillHeight: Boolean = true) {
    val colors = KaivoTheme.colors
    var query by remember { mutableStateOf(initialQuery) }
    var editing by remember { mutableStateOf<SavedLogin?>(null) }
    var adding by remember { mutableStateOf(false) }
    val reused = remember(logins) { LoginVault.reused(logins) }
    val shown = LoginVault.search(logins, query)
    var leaks by remember { mutableStateOf<Map<String, Int>?>(null) }
    var checking by remember { mutableStateOf(false) }

    editing?.let { l -> LoginEditDialog(l, onDismiss = { editing = null }) { actions.save(it); editing = null } }
    if (adding) LoginEditDialog(SavedLogin("", "", "", ""), onDismiss = { adding = false }) {
        actions.addWithTotp?.invoke(it.host, it.username, it.password, it.totp) ?: actions.add(it.host, it.username, it.password); adding = false
    }

    Column(Modifier.fillMaxWidth().then(if (fillHeight) Modifier.fillMaxHeight(0.9f) else Modifier).navigationBarsPadding()) {
        SheetTitle("Passwords", "${logins.size} saved · encrypted on this phone") {
            BrowserIconButton(Icons.Rounded.Add, "Add", { adding = true })
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(50)).background(colors.surfaceCard).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, tint = colors.inkMuted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                textStyle = TextStyle(color = colors.inkPrimary, fontSize = 15.sp), cursorBrush = SolidColor(colors.royalGold),
                modifier = Modifier.weight(1f),
                decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search sites and usernames", color = colors.inkMuted, fontSize = 15.sp); inner() } },
            )
        }
        if (actions.checkLeaks != null && logins.isNotEmpty()) {
            val found = leaks?.count { it.value > 0 }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(16.dp))
                .background(if ((found ?: 0) > 0) colors.statusError.copy(alpha = 0.12f) else colors.surfaceCard)
                .clickable(enabled = !checking) { checking = true; actions.checkLeaks.invoke(logins) { leaks = it; checking = false } }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if ((found ?: 0) > 0) Icons.Rounded.Warning else Icons.Rounded.Shield, null, tint = if ((found ?: 0) > 0) colors.statusError else colors.royalGold, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when { checking -> "Checking…"; found == null -> "Check for leaked passwords"; found == 0 -> "No leaked passwords found"; else -> "$found password${if (found == 1) "" else "s"} found in data breaches" },
                        style = MaterialTheme.typography.bodyLarge, color = colors.inkPrimary,
                    )
                    Text("Only the first 5 characters of each password's hash are sent to Have I Been Pwned", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                }
            }
        }
        if (shown.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Password, null, tint = colors.inkMuted, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(8.dp))
                Text(if (logins.isEmpty()) "No passwords yet" else "Nothing matches", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
                Text("Sign in on a site and the browser offers to save it. Or import a CSV from another browser in Browser settings.", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            LazyColumn(Modifier.then(if (fillHeight) Modifier.weight(1f) else Modifier.height(420.dp)), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.id }) { l -> LoginRow(l, l.id in reused, leaks?.get(l.id) ?: 0, actions) { editing = it } }
            }
        }
    }
}

@Composable
private fun LoginRow(login: SavedLogin, reused: Boolean, breaches: Int, actions: PasswordActions, onEdit: (SavedLogin) -> Unit) {
    val colors = KaivoTheme.colors
    var shown by remember { mutableStateOf(false) }
    val strength = remember(login.password) { LoginVault.strength(login.password) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(18.dp)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LetterTile(login.host, size = 40)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(login.host, color = colors.inkPrimary, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(login.username.ifBlank { "(no username)" }, color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BrowserIconButton(Icons.Rounded.ContentCopy, "Copy username", { actions.copy(login.username) }, size = 36, tint = colors.inkSecondary)
            BrowserIconButton(Icons.Rounded.Edit, "Edit", { actions.reveal(login) { ok -> if (ok) onEdit(login) } }, size = 36, tint = colors.inkSecondary)
            BrowserIconButton(Icons.Rounded.Delete, "Delete", { actions.delete(login.id) }, size = 36, tint = colors.velvetRose)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceElevated).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (shown) login.password else "•".repeat(login.password.length.coerceIn(6, 14)), fontFamily = FontFamily.Monospace, color = colors.inkPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BrowserIconButton(if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show", { if (shown) shown = false else actions.reveal(login) { shown = it } }, size = 34, tint = colors.inkSecondary)
            BrowserIconButton(Icons.Rounded.ContentCopy, "Copy password", { actions.reveal(login) { ok -> if (ok) actions.copy(login.password) } }, size = 34, tint = colors.royalGold)
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val tint = when (strength) { "Weak" -> colors.statusError; "Fair" -> colors.statusWarning; else -> colors.statusSuccess }
            Text(strength, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            if (reused) Text("· used on other sites too", color = colors.statusWarning, fontSize = 11.sp)
            if (breaches > 0) Text("· seen in ${"%,d".format(breaches)} breaches, change it", color = colors.statusError, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        TotpLine(login.totp, actions.copy)
    }
}

@Composable
private fun LoginEditDialog(login: SavedLogin, onDismiss: () -> Unit, onSave: (SavedLogin) -> Unit) {
    val colors = KaivoTheme.colors
    var host by remember { mutableStateOf(login.host) }
    var user by remember { mutableStateOf(login.username) }
    var pass by remember { mutableStateOf(login.password) }
    var totp by remember { mutableStateOf(login.totp) }
    val totpOk = totp.isBlank() || com.kaivoflow.core.browser.Totp.parse(totp) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = { Text(if (login.id.isEmpty()) "Add password" else "Edit password", color = colors.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Site (example.com)", host) { host = it }
                Field("Username", user) { user = it }
                Field("Password", pass, mono = true) { pass = it }
                Pill("Generate strong password", false, { pass = LoginVault.generate() }, icon = Icons.Rounded.Key)
                Field("2-step key (otpauth link or secret)", totp, mono = true) { totp = it }
                if (!totpOk) Text("That isn't a valid two-step key", color = colors.statusError, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { if (host.isNotBlank() && pass.isNotBlank()) if (totpOk) onSave(login.copy(host = SiteRules.normalize(host), username = user, password = pass, totp = totp.trim())) }) { Text("Save", color = colors.royalGold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) } },
    )
}

@Composable
private fun Field(label: String, value: String, mono: Boolean = false, onChange: (String) -> Unit) {
    val colors = KaivoTheme.colors
    Column {
        Text(label, color = colors.inkSecondary, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = colors.inkPrimary, fontSize = 15.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default),
            cursorBrush = SolidColor(colors.royalGold),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.surfaceCard).padding(10.dp),
        )
    }
}

// endregion

// region QR

@Composable
internal fun QrSheetContent(text: String, title: String, onShare: () -> Unit, onCopy: () -> Unit) {
    val colors = KaivoTheme.colors
    val bitmap = remember(text) { QrCodes.encode(text) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Scan to open", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
        Text(title, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))
        Box(Modifier.size(260.dp).clip(RoundedCornerShape(24.dp)).background(Color.White).padding(14.dp), contentAlignment = Alignment.Center) {
            bitmap?.let { Image(it.asImageBitmap(), "QR code", Modifier.fillMaxWidth()) } ?: Text("Too long for a QR code", color = Color.Black)
        }
        Spacer(Modifier.height(12.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton("Copy link", Modifier.weight(1f), onCopy)
            GoldButton("Share QR", Modifier.weight(1f), onShare)
        }
    }
}

@Composable
internal fun QrResultContent(text: String, onCopy: () -> Unit, onSearch: () -> Unit, onShare: () -> Unit) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp)) {
        Text("QR code says", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
        Spacer(Modifier.height(10.dp))
        Text(text, color = colors.inkPrimary, fontFamily = FontFamily.Monospace, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceCard).padding(14.dp))
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton("Copy", Modifier.weight(1f), onCopy)
            GhostButton("Share", Modifier.weight(1f), onShare)
            GoldButton("Search", Modifier.weight(1f), onSearch)
        }
    }
}

// endregion

@Composable
internal fun GoldButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Box(modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(colors.royalGold).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, color = Color.Black, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun GhostButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Box(modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).border(1.dp, colors.hairline, RoundedCornerShape(24.dp)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, color = colors.inkPrimary, fontWeight = FontWeight.Medium)
    }
}

/** A chip on the start page: "Open the link you copied", like Chrome. */
@Composable
internal fun CopiedLinkChip(visible: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    AnimatedVisibility(visible, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically(), modifier = modifier) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(colors.royalGold.copy(alpha = 0.14f)).border(1.dp, colors.royalGold.copy(alpha = 0.5f), RoundedCornerShape(50)).clickable(onClick = onOpen).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Share, null, tint = colors.royalGold, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("Open the link you copied", color = colors.inkPrimary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** The live two-step code for a login, with the seconds left, tap to copy. */
@Composable
private fun TotpLine(key: String, copy: (String) -> Unit) {
    val spec = remember(key) { com.kaivoflow.core.browser.Totp.parse(key) } ?: return
    val colors = KaivoTheme.colors
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(spec) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val code = remember(spec, now / 1000 / spec.period) { com.kaivoflow.core.browser.Totp.code(spec, now) }
    val left = com.kaivoflow.core.browser.Totp.secondsLeft(spec, now)
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(colors.royalGold.copy(alpha = 0.10f)).clickable { copy(code) }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(code.chunked(3).joinToString(" "), fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.royalGold, modifier = Modifier.weight(1f))
        androidx.compose.material3.CircularProgressIndicator(
            progress = { left / spec.period.toFloat() }, modifier = Modifier.size(22.dp), color = if (left <= 5) colors.statusError else colors.royalGold, strokeWidth = 3.dp, trackColor = colors.surfaceElevated,
        )
        Spacer(Modifier.width(8.dp))
        Text("${left}s", color = colors.inkSecondary, fontSize = 12.sp)
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Rounded.ContentCopy, "Copy code", tint = colors.inkSecondary, modifier = Modifier.size(18.dp))
    }
}
