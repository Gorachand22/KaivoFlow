package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.BearChoice
import com.kaivoflow.core.browser.PluginId
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.plugins.BearContext
import com.kaivoflow.feature.browser.plugins.PluginState
import com.kaivoflow.feature.browser.plugins.PluginsViewModel

/** Glass card used by the plugin screens. */
@Composable
private fun GlassCard(modifier: Modifier = Modifier, accent: Color = KaivoTheme.colors.hairline, content: @Composable () -> Unit) {
    val colors = KaivoTheme.colors
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceCard.copy(alpha = 0.72f))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(20.dp)).padding(16.dp),
    ) { content() }
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit, primary: Boolean = false, enabled: Boolean = true, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(if (primary) colors.royalGold.copy(alpha = if (enabled) 1f else 0.4f) else colors.surfaceElevated)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, tint = if (primary) Color.Black else colors.inkPrimary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, color = if (primary) Color.Black else colors.inkPrimary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * Plugins: optional power tools that download their engines only when installed, like adding a tool to an AI
 * assistant. Each card shows what it does, its size, its versions, and install / update / remove.
 */
@Composable
internal fun PluginsSheetContent(onOpenBear: () -> Unit, onOpenTorrents: () -> Unit = {}, vm: PluginsViewModel = androidx.hilt.navigation.compose.hiltViewModel()) {
    val colors = KaivoTheme.colors
    val states by vm.states.collectAsState()
    val settings by vm.settings.collectAsState()
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding()) {
        SheetTitle("Plugins", "Install only what you need. Engines come from their official releases.") {
            BrowserIconButton(Icons.Rounded.Refresh, "Check for updates", vm::checkNow)
        }
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(PluginId.entries) { id ->
                PluginCard(id, states[id] ?: PluginState(), onInstall = { vm.install(id) }, onRemove = { vm.remove(id) }, onCancel = { vm.cancel(id) }, onOpen = when (id) { PluginId.Bear -> onOpenBear; PluginId.Torrent -> onOpenTorrents; else -> null })
            }
            item {
                GlassCard {
                    Column {
                        ToggleRow("Keep plugins up to date", "Sites change often; a current yt-dlp keeps Bear finding videos. Checks once a day.", settings.bearAutoUpdate, { vm.setAutoUpdate(!settings.bearAutoUpdate) }, icon = Icons.Rounded.SystemUpdate)
                        Text(
                            "Built in, nothing to install: 🦅 Hawk records any video a page plays (open Files found ▸ Record), and the converter turns downloads into MP4 / smaller / sound only (Downloads ▸ ⋮ ▸ Convert).",
                            color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun PluginCard(id: PluginId, state: PluginState, onInstall: () -> Unit, onRemove: () -> Unit, onCancel: () -> Unit, onOpen: (() -> Unit)?) {
    val colors = KaivoTheme.colors
    GlassCard(accent = if (state.installed) colors.royalGold else colors.hairline) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(colors.surfaceElevated), contentAlignment = Alignment.Center) { Text(id.emoji, fontSize = 24.sp) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(id.title, color = colors.inkPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        if (state.installed) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.CheckCircle, "Installed", tint = colors.statusSuccess, modifier = Modifier.size(16.dp)) }
                    }
                    Text(
                        if (state.installed) state.versions.entries.joinToString(" · ") { "${it.key.label.substringBefore(' ')} ${it.value}" } + " · ${formatBytes(state.sizeBytes)}"
                        else "≈ ${id.needs.sumOf { it.approxMb }} MB · " + id.needs.joinToString(" + ") { it.label },
                        color = colors.inkMuted, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(id.summary, color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)
            state.progress?.let { p ->
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)), color = colors.royalGold, trackColor = colors.surfaceElevated)
                Text(state.step ?: "", color = colors.inkMuted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
            }
            state.error?.let { Text(it, color = colors.statusError, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    state.progress != null -> SmallButton("Cancel", onCancel, icon = Icons.Rounded.Close)
                    !state.installed -> SmallButton("Install", onInstall, primary = true, icon = Icons.Rounded.Download)
                    else -> {
                        onOpen?.let { SmallButton("Open", it, primary = true, icon = Icons.Rounded.Extension) }
                        if (state.updateAvailable) SmallButton("Update", onInstall, primary = onOpen == null, icon = Icons.Rounded.SystemUpdate)
                        SmallButton("Remove", onRemove, icon = Icons.Rounded.Delete)
                    }
                }
            }
        }
    }
}

/**
 * 🐻 Bear's playground. The page's link is read at once (signed in, with the browser's cookies) and shown like a
 * media card: picture, title, who posted it. Below: a suggested download, every quality with how it will be saved
 * (one file, joined, or converted), sound only, and every raw format for picking video and sound by hand. Extras:
 * subtitles, the thumbnail, a playlist's videos, and the file name.
 */
@Composable
internal fun BearSheetContent(context: BearContext, onOpenPlugins: () -> Unit, onDone: (String) -> Unit, vm: PluginsViewModel = androidx.hilt.navigation.compose.hiltViewModel()) {
    val colors = KaivoTheme.colors
    val ui by vm.bearUi.collectAsState()
    val states by vm.states.collectAsState()
    val installed = states[PluginId.Bear]?.installed == true
    val ffmpeg = states[PluginId.FFmpeg]?.installed == true
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(context.url, installed) { vm.open(context, auto = installed) }
    var tab by androidx.compose.runtime.saveable.rememberSaveable(ui.info?.title) { androidx.compose.runtime.mutableIntStateOf(0) }
    var pickVideo by androidx.compose.runtime.remember(ui.info) { androidx.compose.runtime.mutableStateOf<com.kaivoflow.core.browser.BearFormat?>(null) }
    var pickAudio by androidx.compose.runtime.remember(ui.info) { androidx.compose.runtime.mutableStateOf<com.kaivoflow.core.browser.BearFormat?>(null) }
    var showSubs by androidx.compose.runtime.remember(ui.info) { androidx.compose.runtime.mutableStateOf(false) }
    var showTranslated by androidx.compose.runtime.remember(ui.info) { androidx.compose.runtime.mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).navigationBarsPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
            Text("🐻", fontSize = 28.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Bear", color = colors.inkPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                Text("Finds the video when the grabber can't", color = colors.inkMuted, style = MaterialTheme.typography.labelMedium)
            }
            if (installed) BrowserIconButton(Icons.Rounded.Extension, "Plugins", onOpenPlugins)
        }
        if (!installed) {
            GlassCard(accent = colors.royalGold) {
                Column {
                    Text("Bear needs its engine (yt-dlp + Python, about 18 MB) once.", color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    states[PluginId.Bear]?.progress?.let { p ->
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)), color = colors.royalGold, trackColor = colors.surfaceElevated)
                        Text(states[PluginId.Bear]?.step ?: "", color = colors.inkMuted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                    } ?: Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Install Bear", { vm.install(PluginId.Bear) }, primary = true, icon = Icons.Rounded.Download)
                        SmallButton("All plugins", onOpenPlugins, icon = Icons.Rounded.Extension)
                    }
                    states[PluginId.Bear]?.error?.let { Text(it, color = colors.statusError, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp)) }
                }
            }
            return@Column
        }

        // Link box: the page's address, or anything pasted.
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceElevated).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                ui.url, vm::setUrl, singleLine = true,
                textStyle = TextStyle(color = colors.inkPrimary, fontSize = 14.sp),
                cursorBrush = SolidColor(colors.royalGold),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.look() }),
                modifier = Modifier.weight(1f).padding(vertical = 14.dp),
            )
            BrowserIconButton(Icons.Rounded.ContentPaste, "Paste link", { clipboard.getText()?.text?.let { vm.setUrl(it.trim()); vm.look(it.trim()) } })
            BrowserIconButton(Icons.Rounded.Search, "Find video", { vm.look() }, tint = colors.royalGold)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(if (ui.useLogin) "Using my login" else "Not signed in", ui.useLogin, { vm.setUseLogin(!ui.useLogin) }, icon = Icons.Rounded.Person)
            if (!ffmpeg) Pill("FFmpeg: off", false, onOpenPlugins, icon = Icons.Rounded.Movie)
            else Pill("FFmpeg: on", true, onOpenPlugins, icon = Icons.Rounded.Movie, accent = colors.statusSuccess)
        }
        Spacer(Modifier.height(10.dp))

        when {
            ui.loading -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = colors.royalGold, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.height(10.dp))
                Text(ui.step ?: "Bear is reading the page…", color = colors.inkSecondary)
                Text("Sites like YouTube take 5–15 s", color = colors.inkMuted, style = MaterialTheme.typography.labelSmall)
            }
            ui.error != null -> GlassCard(accent = colors.statusError) {
                Column {
                    Text(ui.error!!, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("Other ways: play the video in the page and use Files found (⬇) or 🦅 Hawk; they work where Bear does not.", color = colors.inkMuted, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(8.dp))
                    SmallButton("Try again", { vm.look() }, icon = Icons.Rounded.Refresh)
                }
            }
            ui.info != null -> {
                val info = ui.info!!
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { MediaHeader(info, ui.thumb) }
                    // File name (applies to every download from here).
                    item {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceElevated.copy(alpha = 0.7f)).padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Edit, null, tint = colors.inkMuted, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            BasicTextField(ui.name, vm::setName, singleLine = true, textStyle = TextStyle(color = colors.inkPrimary, fontSize = 14.sp), cursorBrush = SolidColor(colors.royalGold), modifier = Modifier.weight(1f))
                        }
                    }
                    // Extras.
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                            if (info.subtitles.isNotEmpty()) Pill("Subtitles (${info.subtitles.count { !it.translated }.takeIf { it > 0 } ?: info.subtitles.size})", showSubs, { showSubs = !showSubs }, icon = Icons.Rounded.ClosedCaption)
                            if (info.thumbnail != null) Pill(if ("thumb" in ui.started) "Thumbnail saved" else "Save thumbnail", "thumb" in ui.started, { vm.saveThumbnail(); onDone("Thumbnail") }, icon = Icons.Rounded.Image)
                            if (info.entries.isEmpty() && !info.direct) Pill("Playlist", false, { vm.look(playlist = true) }, icon = Icons.Rounded.PlaylistPlay)
                        }
                    }
                    if (showSubs) {
                        val own = info.subtitles.filterNot { it.translated }
                        val translated = info.subtitles.filter { it.translated }
                        items(if (showTranslated) own + translated else own, key = { "sub" + it.lang + it.auto }) { sub ->
                            val done = "sub:${sub.lang}" in ui.started
                            val kind = when { sub.translated -> " (machine translation)"; sub.auto -> " (auto)"; else -> "" }
                            ActionRow(Icons.Rounded.ClosedCaption, "${sub.name}$kind · .${sub.ext}", { vm.downloadSubtitle(sub); onDone("Subtitles") }, subtitle = if (done) "Added to downloads" else null)
                        }
                        if (translated.isNotEmpty() && !showTranslated) item(key = "subs-more") {
                            SmallButton("Show ${translated.size} machine translations", { showTranslated = true }, icon = Icons.Rounded.ClosedCaption)
                        }
                    }
                    if (info.entries.isNotEmpty()) {
                        item { Text("${info.entries.size} videos in this list", color = colors.inkSecondary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
                        items(info.entries) { e -> ActionRow(Icons.Rounded.PlaylistPlay, e.title, { vm.setUrl(e.url); vm.look(e.url) }) }
                    }
                    if (info.choices.isNotEmpty()) {
                        // Suggested first, big.
                        info.suggested?.let { s ->
                            item { SectionLabel("Suggested") }
                            item { ChoiceRow(s, started = s.key in ui.started, big = true) { vm.download(s); onDone(s.label) } }
                        }
                        item {
                            Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(colors.surfaceElevated.copy(alpha = 0.6f)).padding(4.dp)) {
                                listOf("Video (${info.videoChoices.size})", "Audio (${info.audioChoices.size})", "All formats (${info.formats.size})").forEachIndexed { i, t ->
                                    Text(
                                        t, color = if (tab == i) Color.Black else colors.inkSecondary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1,
                                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (tab == i) colors.royalGold else Color.Transparent)
                                            .clickable { tab = i }.padding(vertical = 8.dp),
                                    )
                                }
                            }
                        }
                        when (tab) {
                            0 -> {
                                items(info.videoChoices, key = { "v" + it.key }) { c -> ChoiceRow(c, started = c.key in ui.started) { vm.download(c); onDone(c.label) } }
                                if (!ffmpeg && info.videoChoices.any { it.join == com.kaivoflow.core.browser.BearJoin.Convert }) item {
                                    GlassCard(accent = colors.imperialAmethyst) {
                                        Column {
                                            Text("Some qualities come as VP9/AV1 video + separate sound. Without FFmpeg the phone re-encodes them to H.264 (slower, a little softer).", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
                                            Spacer(Modifier.height(8.dp))
                                            SmallButton("Get FFmpeg (copy as is)", onOpenPlugins, icon = Icons.Rounded.Download)
                                        }
                                    }
                                }
                            }
                            1 -> if (info.audioChoices.isEmpty()) item { Text("No separate sound: pick a video, or convert it to sound only from Downloads.", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall) }
                                else items(info.audioChoices, key = { "a" + it.key }) { c -> ChoiceRow(c, started = c.key in ui.started) { vm.download(c); onDone(c.label) } }
                            else -> {
                                item { Text("Tap one video and one sound to join them, or one file that has both.", color = colors.inkMuted, style = MaterialTheme.typography.labelMedium) }
                                // Grouped like Seal: sound, picture without sound (best first), then files with both.
                                val groups = listOf(
                                    "Sound only" to info.formats.filter { !it.hasVideo && it.hasAudio }.sortedByDescending { it.abr ?: it.tbr ?: 0.0 },
                                    "Video only (pick a sound too)" to info.formats.filter { it.hasVideo && !it.hasAudio }.sortedWith(compareByDescending<com.kaivoflow.core.browser.BearFormat> { minOf(it.width ?: 0, it.height ?: 0).takeIf { m -> m > 0 } ?: it.height ?: 0 }.thenByDescending { it.tbr ?: 0.0 }),
                                    "Video + sound" to info.formats.filter { it.hasVideo && it.hasAudio },
                                ).filter { it.second.isNotEmpty() }
                                groups.forEach { (title, list) ->
                                    item(key = "g$title") { SectionLabel("$title · ${list.size}") }
                                    items(list, key = { "f" + it.id + it.url.hashCode() }) { f ->
                                        val selected = f == pickVideo || f == pickAudio
                                        FormatRow(f, selected) {
                                            when {
                                                f.hasVideo && f.hasAudio -> { pickVideo = if (pickVideo == f) null else f; pickAudio = null }
                                                f.hasVideo -> { pickVideo = if (pickVideo == f) null else f; if (pickVideo?.hasAudio == true) pickAudio = null }
                                                else -> { pickAudio = if (pickAudio == f) null else f; if (pickVideo?.hasAudio == true) pickVideo = null }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else if (info.entries.isEmpty()) {
                        item {
                            Text("No video found here. This may be a list:", color = colors.inkSecondary)
                            SmallButton("Show its videos", { vm.look(playlist = true) }, icon = Icons.Rounded.PlaylistPlay)
                        }
                    }
                    item { Spacer(Modifier.height(if (tab == 2) 72.dp else 16.dp)) }
                }
                // Hand-picked pair: one bar at the bottom.
                if (tab == 2 && (pickVideo != null || pickAudio != null)) {
                    val v = pickVideo; val a = pickAudio
                    val text = listOfNotNull(
                        v?.let { f -> listOfNotNull(f.width?.let { w -> f.height?.let { h -> "${minOf(w, h)}p" } } ?: f.height?.let { "${it}p" }, f.videoCodec?.takeIf { it != "?" }).joinToString(" ").ifBlank { "Video" } },
                        a?.let { f -> f.audioCodec?.takeIf { it != "?" } ?: "sound" },
                    ).joinToString(" + ")
                    val how = if (v != null && a != null && !v.hasAudio) when (com.kaivoflow.core.browser.BearParser.joinOf(v, a, ffmpeg)) {
                        com.kaivoflow.core.browser.BearJoin.Convert -> "re-encoded to H.264"
                        else -> "joined as is"
                    } else if (v != null && !v.hasAudio) "no sound" else "one file"
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(16.dp)).background(colors.royalGold).clickable {
                            if (v != null) vm.downloadPair(v, a) else if (a != null) vm.downloadPair(a, null)
                            onDone(text); pickVideo = null; pickAudio = null
                        }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Download, null, tint = Color.Black)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Download $text", color = Color.Black, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(how, color = Color.Black.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            else -> Text("Paste any video link, or open Bear from a page.", color = colors.inkMuted, modifier = Modifier.padding(8.dp))
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = KaivoTheme.colors.royalGold, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
}

/** Picture, title, who posted it, site and length: what Bear found, at a glance. */
@Composable
private fun MediaHeader(info: com.kaivoflow.core.browser.BearInfo, thumb: androidx.compose.ui.graphics.ImageBitmap?) {
    val colors = KaivoTheme.colors
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(120.dp).height(72.dp).clip(RoundedCornerShape(12.dp)).background(colors.surfaceElevated), contentAlignment = Alignment.Center) {
                if (thumb != null) androidx.compose.foundation.Image(thumb, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Icon(if (info.direct) Icons.Rounded.InsertDriveFile else Icons.Rounded.Movie, null, tint = colors.inkMuted)
                info.durationSec?.let { d ->
                    Text(
                        if (d >= 3600) "%d:%02d:%02d".format(d / 3600, d / 60 % 60, d % 60) else "%d:%02d".format(d / 60, d % 60),
                        color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(info.title, color = colors.inkPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                info.uploader?.let { Text(it, color = colors.inkSecondary, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Text(info.extractor, color = colors.inkMuted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ChoiceRow(c: BearChoice, started: Boolean, big: Boolean = false, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    val accent = when {
        started -> colors.statusSuccess
        big -> colors.royalGold
        else -> colors.hairline
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (big) colors.royalGold.copy(alpha = 0.10f) else colors.surfaceCard.copy(alpha = 0.72f))
            .border(1.dp, accent.copy(alpha = if (big || started) 0.7f else 0.5f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = if (big) 16.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(if (big) 52.dp else 44.dp).clip(RoundedCornerShape(12.dp)).background(if (c.audioOnly) colors.imperialAmethyst.copy(alpha = 0.25f) else colors.royalGold.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            val number = c.label.substringBefore(' ').removeSuffix("p").takeIf { it.isNotEmpty() && it.length <= 4 && it.first().isDigit() }
            when {
                c.audioOnly -> Icon(Icons.Rounded.MusicNote, null, tint = colors.imperialAmethyst)
                number != null -> Text(number, color = colors.royalGold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                else -> Icon(if (c.label.startsWith("Stream")) Icons.Rounded.Movie else Icons.Rounded.Star, null, tint = colors.royalGold)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.label, color = colors.inkPrimary, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(6.dp))
                val (badge, tint) = when {
                    c.audioOnly -> "Sound" to colors.imperialAmethyst
                    c.join == com.kaivoflow.core.browser.BearJoin.Convert -> "Converted" to colors.statusWarning
                    c.join == com.kaivoflow.core.browser.BearJoin.Copy -> "Joined" to colors.statusSuccess
                    else -> "1 file" to colors.statusSuccess
                }
                Text(badge, color = tint, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(tint.copy(alpha = 0.15f)).padding(horizontal = 6.dp, vertical = 1.dp))
            }
            Text(c.detail.split(" · ").filterNot { it == "1 file" }.joinToString(" · "), color = colors.inkMuted, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(c.sizeBytes?.let { "≈ " + formatBytes(it) } ?: "", color = colors.inkSecondary, style = MaterialTheme.typography.labelLarge)
            Icon(if (started) Icons.Rounded.CheckCircle else Icons.Rounded.Download, if (started) "Added" else "Download", tint = if (started) colors.statusSuccess else colors.royalGold)
        }
    }
}

/** One raw format, Seal-style: id, resolution, codecs, bitrate, and a mark for picture / sound. */
@Composable
private fun FormatRow(f: com.kaivoflow.core.browser.BearFormat, selected: Boolean, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (selected) colors.royalGold.copy(alpha = 0.14f) else colors.surfaceCard.copy(alpha = 0.6f))
            .border(1.dp, if (selected) colors.royalGold else colors.hairline.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            // What it is first (Seal-style); the site's own id small, shortened when it is a long number.
            val what = when {
                f.hasVideo && f.hasAudio -> "Video + sound"
                f.hasVideo -> "Video only"
                else -> "Sound only"
            }
            val shortId = if (f.id.length > 12) "…" + f.id.takeLast(6) else f.id
            Text(f.summary.ifBlank { what }, color = colors.inkPrimary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(if (f.summary.isNotBlank()) what else "details not given by the site", f.ext.uppercase(), if (f.protocol == "m3u8") "stream" else null, "id $shortId").joinToString(" · "),
                color = colors.inkMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        f.sizeBytes?.let { Text(formatBytes(it), color = colors.inkSecondary, style = MaterialTheme.typography.labelMedium); Spacer(Modifier.width(8.dp)) }
        if (f.hasVideo) Icon(Icons.Rounded.Videocam, "Picture", tint = colors.royalGold, modifier = Modifier.size(18.dp))
        if (f.hasAudio) Icon(Icons.Rounded.MusicNote, "Sound", tint = colors.imperialAmethyst, modifier = Modifier.size(18.dp))
    }
}
