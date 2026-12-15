package com.kaivoflow.feature.browser.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kaivoflow.core.browser.ScriptHeader
import com.kaivoflow.core.browser.ScriptRules
import com.kaivoflow.core.browser.SiteScript
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.BrowserViewModel
import com.kaivoflow.feature.browser.PageState
import com.kaivoflow.feature.browser.scripts.ScriptHost
import com.kaivoflow.feature.browser.scripts.ScriptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the last install did: problems (nothing was installed) or notes (installed, with parts that won't run). */
private data class InstallOutcome(val title: String, val problems: List<String>, val notes: List<String>)

/** The frosted card every group on this screen sits in. */
private fun Modifier.glass(colors: com.kaivoflow.core.design.KaivoColorScheme, radius: Int = 18, accent: Color? = null): Modifier =
    clip(RoundedCornerShape(radius.dp))
        .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.02f))))
        .background(colors.surfaceCard.copy(alpha = 0.55f))
        .border(1.dp, accent ?: Color.White.copy(alpha = 0.08f), RoundedCornerShape(radius.dp))

/**
 * Scripts: downloaders and tools that run on matching websites. A single `.js` file, a folder (or `.zip`) of them, or
 * a script pack with manifest.json — the bundled X / Instagram / Reddit downloader is one — all live in one list, each
 * with its own switch. Everything added is checked by [ScriptRules] first and refused with plain reasons when wrong.
 */
@Composable
internal fun AutomationContent(viewModel: BrowserViewModel, page: PageState, context: Context) {
    var editing by remember { mutableStateOf<SiteScript?>(null) }
    var guide by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).navigationBarsPadding()) {
        AnimatedContent(
            targetState = editing?.id to guide,
            transitionSpec = { (slideInHorizontally { it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 } + fadeOut()) },
            label = "scripts",
        ) { (scriptId, showGuide) ->
            when {
                showGuide -> ScriptGuide { guide = false }
                scriptId != null -> editing?.let { s -> ScriptEditor(viewModel, s) { editing = null } }
                else -> ScriptsHome(viewModel, page, context, onEdit = { editing = it }, onGuide = { guide = true })
            }
        }
    }
}

// region Home

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptsHome(viewModel: BrowserViewModel, page: PageState, context: Context, onEdit: (SiteScript) -> Unit, onGuide: () -> Unit) {
    val colors = KaivoTheme.colors
    val store = viewModel.scriptHost.store
    val scripts by store.scripts.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var askUrl by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<InstallOutcome?>(null) }
    val packs = scripts.filter { it.pack.isNotBlank() }.groupBy { it.pack }
    val singles = scripts.filter { it.pack.isBlank() }
    val here = scripts.filter { it.appliesTo(page.url) }

    /** Runs an install off the main thread and reports it: a toast when clean, a dialog with reasons or notes otherwise. */
    fun install(block: () -> ScriptStore.Installed) {
        busy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching(block) }
            busy = false
            r.onSuccess { done ->
                viewModel.reloadForScripts()
                val first = done.scripts.firstOrNull()
                val label = when {
                    first == null -> "nothing new"
                    first.pack.isNotBlank() -> first.pack
                    done.scripts.size > 1 -> "${done.scripts.size} scripts"
                    else -> first.name
                }
                if (done.notes.isEmpty()) viewModel.toast("Added $label") else outcome = InstallOutcome("Added $label", emptyList(), done.notes)
            }.onFailure { e ->
                outcome = InstallOutcome("Couldn't add this", (e as? ScriptRules.Rejected)?.report?.problems ?: listOf(e.message ?: "Unknown error"), emptyList())
            }
        }
    }
    val pickJs = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        install {
            val name = displayName(context, uri) ?: "script.js"
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            if (name.endsWith(".zip", true)) store.installZip(bytes, "zip") else store.importScript(bytes.decodeToString(), name, "file")
        }
    }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        install { store.installZip(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }) }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        install { store.installFolder(uri) }
    }
    if (askUrl) TextAskDialog("Add a script from a link", "", "https://…/script.user.js  or  …/scripts.zip", "Add", { askUrl = false }) { url ->
        askUrl = false
        install {
            val bytes = fetchLimited(url)
            if (url.substringBefore('?').endsWith(".zip", true)) store.installZip(bytes, "url:$url")
            else store.importScript(bytes.decodeToString(), url.substringBefore('?').substringAfterLast('/').ifBlank { "script.js" }, "url:$url")
        }
    }
    outcome?.let { InstallDialog(it, onGuide = { outcome = null; onGuide() }) { outcome = null } }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SheetTitle("Scripts", "Downloaders and tools that run on the sites you choose") {
                BrowserIconButton(Icons.Rounded.Info, "How scripts work", onGuide, tint = colors.royalGold)
            }
        }
        item { HereCard(here.size, UrlResolver.hostOf(page.url), viewModel) }
        item {
            Column(Modifier.fillMaxWidth().glass(colors)) {
                ToggleRow("Run scripts", if (settings.siteScriptsEnabled) "On — each script also has its own switch" else "Off — no script runs on any site", settings.siteScriptsEnabled, { v -> viewModel.updateSettings { it.copy(siteScriptsEnabled = v) }; viewModel.reloadForScripts() }, icon = Icons.Rounded.PowerSettingsNew)
            }
        }
        item {
            Column(Modifier.fillMaxWidth().glass(colors).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Add a script", color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Script file", false, { runCatching { pickJs.launch("*/*") } }, icon = Icons.Rounded.FileOpen)
                    Pill("Folder", false, { runCatching { pickFolder.launch(null) } }, icon = Icons.Rounded.FolderOpen)
                    Pill(".zip", false, { runCatching { pickZip.launch("application/zip") } }, icon = Icons.Rounded.Archive)
                    Pill("From a link", false, { askUrl = true }, icon = Icons.Rounded.Link)
                    Pill("Write one", false, { onEdit(store.addCode(ScriptHeader.template(UrlResolver.hostOf(page.url)), "My script")) }, icon = Icons.Rounded.Add)
                    if (!store.hasPack(ScriptHost.SOCIAL_PACK)) Pill("Social downloader", false, { install { store.installAssetPack(ScriptHost.SOCIAL_PACK) } }, icon = Icons.Rounded.CloudDownload)
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.royalGold.copy(alpha = 0.08f)).clickable(onClick = onGuide).padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Info, null, tint = colors.royalGold, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("A script runs only if it follows the rules. Read them before you build one.", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text("Rules", color = colors.royalGold, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)), color = colors.royalGold, trackColor = colors.surfaceElevated)
            }
        }
        item {
            Text("Installed · ${scripts.size}", color = colors.inkSecondary, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
        }
        if (scripts.isEmpty()) item { EmptyHint("No scripts yet", "Add a .js file, a folder or a .zip. Tap Rules to see what a script needs.") }
        packs.forEach { (pack, list) ->
            item(key = "pack-$pack") {
                ScriptGroup(
                    title = pack,
                    subtitle = listOfNotNull("v${list.first().version}", if (list.first().source.startsWith("pack:")) "Built in" else "Script pack", "${list.size} script${if (list.size == 1) "" else "s"}").joinToString(" · "),
                    icon = Icons.Rounded.Inventory2,
                    scripts = list, here = here,
                    onAll = { on -> list.forEach { store.setEnabled(it.id, on) }; viewModel.reloadForScripts() },
                    onToggle = { s, on -> store.setEnabled(s.id, on); viewModel.reloadForScripts() },
                    onEdit = onEdit,
                    onRemove = { list.forEach { store.delete(it.id) }; viewModel.reloadForScripts(); viewModel.toast("Removed $pack") },
                )
            }
        }
        if (singles.isNotEmpty()) item(key = "singles") {
            ScriptGroup(
                title = "Your scripts", subtitle = "${singles.size} script${if (singles.size == 1) "" else "s"} · tap one to edit", icon = Icons.Rounded.Code,
                scripts = singles, here = here,
                onAll = { on -> singles.forEach { store.setEnabled(it.id, on) }; viewModel.reloadForScripts() },
                onToggle = { s, on -> store.setEnabled(s.id, on); viewModel.reloadForScripts() },
                onEdit = onEdit, onRemove = null,
            )
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun HereCard(count: Int, host: String?, viewModel: BrowserViewModel) {
    val colors = KaivoTheme.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(colors.royalGold.copy(alpha = 0.16f), colors.imperialAmethyst.copy(alpha = 0.12f))))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp)).padding(14.dp),
    ) {
        Text(if (count == 0) "Nothing runs on this page" else "$count running on ${host ?: "this page"}", color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text("Scripts live outside the app: when a site changes, edit the script instead of waiting for an update.", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
        if (count > 0) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Run main action", true, viewModel::runScriptAction, icon = Icons.Rounded.PlayArrow)
            Pill("Reload page", false, viewModel::reloadForScripts, icon = Icons.Rounded.Refresh)
        }
    }
}

/** One glass card: a pack (or "Your scripts") with a switch for all of them, then each script with its own switch. */
@Composable
private fun ScriptGroup(
    title: String, subtitle: String, icon: ImageVector, scripts: List<SiteScript>, here: List<SiteScript>,
    onAll: (Boolean) -> Unit, onToggle: (SiteScript, Boolean) -> Unit, onEdit: (SiteScript) -> Unit, onRemove: (() -> Unit)?,
) {
    val colors = KaivoTheme.colors
    var confirm by remember { mutableStateOf(false) }
    if (confirm && onRemove != null) BrowserDialog("Remove $title?", "Its ${scripts.size} script(s) and saved data are removed from this phone.", "Remove", "Keep", onConfirm = { confirm = false; onRemove() }, onDismiss = { confirm = false }, danger = true)
    val anyOn = scripts.any { it.enabled }
    Column(Modifier.fillMaxWidth().glass(colors, accent = if (scripts.any { it in here && it.enabled }) colors.royalGold.copy(alpha = 0.45f) else null)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(colors.royalGold.copy(alpha = 0.22f), colors.imperialAmethyst.copy(alpha = 0.18f)))), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onRemove != null) BrowserIconButton(Icons.Rounded.Delete, "Remove $title", { confirm = true }, tint = colors.inkSecondary, size = 40)
            if (scripts.size > 1) GlassSwitch(anyOn, onAll)
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(1.dp).background(Color.White.copy(alpha = 0.06f)))
        scripts.forEach { s -> ScriptRow(s, s in here, onToggle = { on -> onToggle(s, on) }, onEdit = { onEdit(s) }) }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun GlassSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    androidx.compose.material3.Switch(
        checked = checked, onCheckedChange = onChange,
        colors = androidx.compose.material3.SwitchDefaults.colors(
            checkedThumbColor = Color.Black, checkedTrackColor = colors.royalGold,
            uncheckedThumbColor = colors.inkSecondary, uncheckedTrackColor = colors.surfaceElevated, uncheckedBorderColor = colors.hairline,
        ),
    )
}

@Composable
private fun EmptyHint(title: String, text: String) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().glass(colors, 16).padding(16.dp)) {
        Text(title, color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall)
        Text(text, color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    }
}

/** The reasons an install was refused, or what was skipped in one that worked. */
@Composable
private fun InstallDialog(o: InstallOutcome, onGuide: () -> Unit, onDismiss: () -> Unit) {
    val colors = KaivoTheme.colors
    val failed = o.problems.isNotEmpty()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        icon = { Icon(if (failed) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle, null, tint = if (failed) colors.statusError else colors.statusSuccess) },
        title = { Text(o.title, color = colors.inkPrimary) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (failed) "Nothing was added. Fix this and try again:" else "Added. A few parts won't run on a phone:", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
                (o.problems.ifEmpty { o.notes }).forEach { line ->
                    Row {
                        Box(Modifier.padding(top = 7.dp).size(6.dp).clip(CircleShape).background(if (failed) colors.statusError else colors.royalGold))
                        Spacer(Modifier.width(10.dp))
                        Text(line, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("OK", color = colors.royalGold, fontWeight = FontWeight.Bold) } },
        dismissButton = if (failed) ({ androidx.compose.material3.TextButton(onClick = onGuide) { Text("See the rules", color = colors.inkSecondary) } }) else null,
    )
}

private fun displayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

// endregion

// region Guide

/** The rules a script must follow to be found and run, in plain words with examples to copy. */
@Composable
private fun ScriptGuide(onBack: () -> Unit) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().fillMaxHeight()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
            Text("How scripts work", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GuideText("Read this before you build a script. KaivoFlow checks everything you add; if a rule is broken it tells you exactly what to fix and adds nothing.")

            GuideCard(Icons.Rounded.CheckCircle, "When a script runs", null) {
                GuideStep(1, "It has a header with @name and at least one @match (or, in a pack, manifest.json lists it).")
                GuideStep(2, "The page address matches one of its @match patterns.")
                GuideStep(3, "\"Run scripts\" is on, and the script's own switch is on.")
                GuideStep(4, "The page has finished loading. After you add or edit a script, reload the page.")
                GuideText("If one of these is missing, the script stays silent on that page.")
            }

            GuideCard(Icons.Rounded.Code, "1 · One script file", "Add a script › Script file") {
                GuideText("A .js file that starts with this header. @name is what you see in the list; @match is a site it runs on (one line per site).")
                GuideCode(
                    """
                    // ==UserScript==
                    // @name     My downloader
                    // @match    *://*.example.com/*
                    // @version  1.0
                    // ==/UserScript==

                    Kaivo.button('Save images', async () => {
                      const urls = [...document.images].map(i => i.src);
                      await Kaivo.downloadAll(urls, 'example');
                    });
                    """.trimIndent(),
                )
                GuideText("Optional: @exclude (a page to skip), @description, @version. Adding a script with the same @name again updates it.")
            }

            GuideCard(Icons.Rounded.FolderOpen, "2 · A folder or .zip of scripts", "Add a script › Folder / .zip") {
                GuideText("Pick the folder your scripts are in (not the folder above it). Every .js file in it must have the header above; each becomes its own script with its own switch.")
                GuideCode(
                    """
                    my-scripts/
                      photos.user.js
                      videos.user.js
                    """.trimIndent(),
                )
            }

            GuideCard(Icons.Rounded.Inventory2, "3 · A script pack (manifest.json)", "Add a script › Folder / .zip") {
                GuideText("For bigger tools with several files, like the built-in X / Instagram / Reddit downloader. Put manifest.json in the top folder; it says which file runs on which site.")
                GuideCode(
                    """
                    my-pack/
                      manifest.json
                      x.js
                      reddit.js
                      style.css      (optional)
                    """.trimIndent(),
                )
                GuideCode(
                    """
                    {
                      "manifest_version": 3,
                      "name": "My pack",
                      "version": "1.0",
                      "content_scripts": [
                        { "matches": ["*://*.x.com/*"], "js": ["x.js"], "css": ["style.css"] },
                        { "matches": ["*://*.reddit.com/*"], "js": ["reddit.js"] }
                      ]
                    }
                    """.trimIndent(),
                )
                GuideText("Every file named in js and css must be in the folder. Adding the same pack again updates it and keeps each switch.")
            }

            GuideCard(Icons.Rounded.Language, "Site patterns", null) {
                GuideRow("*://*.example.com/*", "every page of example.com and its subdomains")
                GuideRow("https://example.com/watch*", "only pages that start like this")
                GuideRow("<all_urls>", "every website")
            }

            GuideCard(Icons.Rounded.Download, "Downloads", null) {
                GuideText("Files go through KaivoFlow's own download engine one after another, each file split over many connections, saved into Download/KaivoFlow/<folder>. Your script keeps showing its own progress.")
                GuideText("Kaivo.download(url, name, folder) · Kaivo.downloadAll(list, folder) · Kaivo.fetchText(url) · Kaivo.toast(text) · Kaivo.storage.get / set · Kaivo.button(label, onClick).")
                GuideText("Scripts written for Chrome also work: chrome.runtime.connect / sendMessage with { action: 'DOWNLOAD_FILE', url, filename, folder }, chrome.storage, chrome.runtime.getURL.")
            }

            GuideCard(Icons.Rounded.ErrorOutline, "What doesn't run", null) {
                GuideText("Background pages and service workers, toolbar popups, options pages, and APIs such as chrome.tabs — a pack's content scripts still run without them.")
                GuideText("In single scripts: @require and GM_ functions. Paste the library's code into the script and use the Kaivo helpers instead.")
                GuideText("Why not full browser extensions? Android's WebView, which this browser uses, has no extension engine. Firefox can only because it ships its own engine. KaivoFlow runs the part that does the work on the page, so most downloader extensions work as a script pack.")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun GuideCard(icon: ImageVector, title: String, where: String?, content: @Composable () -> Unit) {
    val colors = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().glass(colors).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                where?.let { Text(it, color = colors.inkMuted, style = MaterialTheme.typography.labelSmall) }
            }
        }
        content()
    }
}

@Composable
private fun GuideText(text: String) = Text(text, color = KaivoTheme.colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun GuideStep(n: Int, text: String) {
    val colors = KaivoTheme.colors
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Text("$n", color = colors.royalGold, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Text(text, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 1.dp))
    }
}

@Composable
private fun GuideRow(pattern: String, meaning: String) {
    val colors = KaivoTheme.colors
    Column {
        Text(pattern, color = colors.royalGold, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        Text(meaning, color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun GuideCode(code: String) {
    val colors = KaivoTheme.colors
    Text(
        code, color = colors.inkPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.canvasVoid.copy(alpha = 0.6f)).border(1.dp, colors.hairline, RoundedCornerShape(12.dp)).horizontalScroll(rememberScrollState()).padding(12.dp),
    )
}

// endregion

// region Editing

@Composable
private fun ScriptRow(s: SiteScript, activeHere: Boolean, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onEdit).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (activeHere && s.enabled) colors.statusSuccess else if (s.enabled) colors.royalGold.copy(alpha = 0.6f) else colors.inkMuted.copy(alpha = 0.4f)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, color = if (s.enabled) colors.inkPrimary else colors.inkMuted, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(if (activeHere) "Active here" else null, s.matches.take(2).joinToString(", ") { it.removePrefix("*://").removePrefix("*.").removeSuffix("/*") }).joinToString(" · "), color = if (activeHere && s.enabled) colors.statusSuccess else colors.inkSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        GlassSwitch(s.enabled, onToggle)
    }
}

@Composable
private fun ScriptEditor(viewModel: BrowserViewModel, script: SiteScript, onBack: () -> Unit) {
    val colors = KaivoTheme.colors
    val store = viewModel.scriptHost.store
    var file by remember { mutableStateOf(script.js.firstOrNull() ?: "script.js") }
    var code by remember(file) { mutableStateOf(store.read(script, file).orEmpty()) }
    var name by remember { mutableStateOf(script.name) }
    var matches by remember { mutableStateOf(script.matches.joinToString("\n")) }
    var folder by remember { mutableStateOf(script.downloadFolder) }
    var dirty by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) BrowserDialog("Delete \"${script.name}\"?", "The script and its saved data are removed from this phone.", "Delete", "Keep", onConfirm = { store.delete(script.id); confirmDelete = false; onBack() }, onDismiss = { confirmDelete = false }, danger = true)
    fun save() {
        store.write(script, file, code)
        store.update(script.copy(name = name.ifBlank { script.name }, matches = matches.lines().map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("*") }, downloadFolder = folder.trim()))
        dirty = false
        viewModel.toast("Saved — reload the page to run the new version")
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
            Text(script.name, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BrowserIconButton(Icons.Rounded.Delete, "Delete", { confirmDelete = true }, tint = colors.velvetRose)
            BrowserIconButton(Icons.Rounded.Save, "Save", ::save, tint = if (dirty) colors.royalGold else colors.inkSecondary)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
            Small("Name"); EditBox(name, "Name") { name = it; dirty = true }
            Small("Runs on (one pattern per line, e.g. *://*.x.com/*)"); EditBox(matches, "*://*.example.com/*", mono = true, lines = 4) { matches = it; dirty = true }
            Small("Downloads go to Download/KaivoFlow/…"); EditBox(folder, script.name) { folder = it; dirty = true }
            if (script.js.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                script.js.forEach { f -> Pill(f.substringAfterLast('/'), f == file, { if (dirty) save(); file = f }) }
            }
            Small("Code · ${file.substringAfterLast('/')} · ${code.length / 1024} KB")
            EditBox(code, "// JavaScript", mono = true, lines = 30) { code = it; dirty = true }
            Spacer(Modifier.height(16.dp))
        }
    }
}

// endregion

/** Shown while one element is picked on a page for an RPA flow (the Elements pane): it asks for the tap. */
@Composable
internal fun RpaPickBar(viewModel: BrowserViewModel, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    val pulse = rememberInfiniteTransition(label = "rpa-pick")
    val a by pulse.animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "rpa-pick-dot")
    Row(
        modifier.padding(horizontal = 10.dp).clip(RoundedCornerShape(20.dp)).background(colors.surfaceElevated).border(1.dp, colors.royalGold.copy(alpha = 0.7f), RoundedCornerShape(20.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).alpha(a).clip(CircleShape).background(colors.velvetRose))
        Spacer(Modifier.width(10.dp))
        Text("Tap the element to add to your RPA flow", color = colors.inkPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2)
        Pill("Cancel", false, { viewModel.finishRpaRecording(false) }, accent = colors.velvetRose)
    }
}

@Composable
private fun Small(text: String) {
    Text(text, color = KaivoTheme.colors.inkSecondary, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp, start = 2.dp))
}

@Composable
private fun EditBox(value: String, hint: String, mono: Boolean = false, lines: Int = 1, onChange: (String) -> Unit) {
    val colors = KaivoTheme.colors
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = lines == 1, minLines = if (lines > 1) minOf(lines, 4) else 1, maxLines = if (lines == 1) 1 else lines * 40,
        textStyle = TextStyle(color = colors.inkPrimary, fontSize = if (mono) 12.sp else 15.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default),
        cursorBrush = SolidColor(colors.royalGold),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(12.dp)).padding(12.dp),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = colors.inkMuted, fontSize = 13.sp); inner() } },
    )
}

/** Downloads a script or pack from a link, giving up on a slow server or a file bigger than a pack may be. */
private fun fetchLimited(url: String): ByteArray {
    require(url.startsWith("https://") || url.startsWith("http://")) { "Use an http(s) link" }
    val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 20_000 }
    try {
        if (conn.responseCode !in 200..299) error("The link answered HTTP ${conn.responseCode}")
        val limit = ScriptRules.MAX_PACK_BYTES
        conn.inputStream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > limit) error("The file is bigger than ${limit / (1024 * 1024)} MB")
            }
            return out.toByteArray()
        }
    } finally {
        conn.disconnect()
    }
}
