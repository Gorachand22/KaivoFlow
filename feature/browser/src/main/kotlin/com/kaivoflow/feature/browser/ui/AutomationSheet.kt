package com.kaivoflow.feature.browser.ui

import android.content.Context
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.kaivoflow.core.browser.Recording
import com.kaivoflow.core.browser.RecordingRules
import com.kaivoflow.core.browser.RpaAction
import com.kaivoflow.core.browser.RpaSchedule
import com.kaivoflow.core.browser.RpaStep
import com.kaivoflow.core.browser.ScheduleKind
import com.kaivoflow.core.browser.ScriptHeader
import com.kaivoflow.core.browser.SiteScript
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.BrowserViewModel
import com.kaivoflow.feature.browser.PageState
import com.kaivoflow.feature.browser.automation.RunState
import java.text.DateFormat
import java.util.Date

/**
 * The automation hub inside the browser: site scripts (downloaders and tools that run on matching sites, including
 * Chrome-extension content scripts) and recorded automations with their schedules.
 */
@Composable
internal fun AutomationContent(viewModel: BrowserViewModel, page: PageState, startTab: Int, context: Context) {
    var tab by remember { mutableIntStateOf(startTab) }
    var editingScript by remember { mutableStateOf<SiteScript?>(null) }
    var editingRec by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).navigationBarsPadding()) {
        AnimatedContent(
            targetState = Triple(tab, editingScript?.id, editingRec),
            transitionSpec = { (slideInHorizontally { it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 } + fadeOut()) },
            label = "automation",
        ) { (t, scriptId, recId) ->
            when {
                scriptId != null -> editingScript?.let { s -> ScriptEditor(viewModel, s) { editingScript = null } }
                recId != null -> RecordingEditor(viewModel, recId) { editingRec = null }
                else -> Column {
                    SheetTitle("Automation", "Scripts and recordings for the browser")
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Site scripts", t == 0, { tab = 0 }, icon = Icons.Rounded.Code)
                        Pill("Recordings", t == 1, { tab = 1 }, icon = Icons.Rounded.SmartToy)
                    }
                    if (t == 0) ScriptsTab(viewModel, page, context) { editingScript = it }
                    else RecordingsTab(viewModel) { editingRec = it }
                }
            }
        }
    }
}

// region Scripts

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptsTab(viewModel: BrowserViewModel, page: PageState, context: Context, onEdit: (SiteScript) -> Unit) {
    val colors = KaivoTheme.colors
    val store = viewModel.scriptHost.store
    val scripts by store.scripts.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var askUrl by remember { mutableStateOf(false) }
    val here = scripts.filter { it.appliesTo(page.url) }
    fun install(block: () -> String) = runCatching(block).onSuccess { viewModel.toast(it); viewModel.reloadForScripts() }.onFailure { viewModel.toast(it.message ?: "Couldn't install") }
    val pickJs = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        install { val code = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }; "Installed " + store.addCode(code, uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Script", "file").name }
    }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        install { val list = store.installZip(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }); "Installed ${list.firstOrNull()?.pack ?: "extension"}: ${list.size} site scripts" }
    }
    if (askUrl) TextAskDialog("Install from address", "", "https://…/script.user.js", "Install", { askUrl = false }) { url ->
        askUrl = false
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launchInstall(url, store) { msg -> android.os.Handler(android.os.Looper.getMainLooper()).post { viewModel.toast(msg); viewModel.reloadForScripts() } }
    }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Brush.linearGradient(listOf(colors.royalGold.copy(alpha = 0.18f), colors.imperialAmethyst.copy(alpha = 0.12f)))).padding(14.dp)) {
                Text(if (here.isEmpty()) "No script runs on this page" else "${here.size} script(s) active on ${UrlResolver.hostOf(page.url) ?: "this page"}", color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall)
                Text("Scripts live outside the app: when a site changes, edit the script instead of waiting for an update. Chrome-extension scripts run as they are.", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
                if (here.isNotEmpty()) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Run main action", true, viewModel::runScriptAction, icon = Icons.Rounded.PlayArrow)
                    Pill("Reload page", false, viewModel::reloadForScripts)
                }
            }
        }
        item {
            ToggleRow("Run site scripts", "Turn every script off at once", settings.siteScriptsEnabled, { v -> viewModel.updateSettings { it.copy(siteScriptsEnabled = v) } })
            FlowRow(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("New script", false, { onEdit(store.addCode(ScriptHeader.template(UrlResolver.hostOf(page.url)), "My script")) }, icon = Icons.Rounded.Add)
                Pill(".js file", false, { runCatching { pickJs.launch("*/*") } }, icon = Icons.Rounded.FileOpen)
                Pill("Extension .zip", false, { runCatching { pickZip.launch("application/zip") } }, icon = Icons.Rounded.Archive)
                Pill("From address", false, { askUrl = true }, icon = Icons.Rounded.CloudDownload)
                if (!store.hasPack(com.kaivoflow.feature.browser.scripts.ScriptHost.SOCIAL_PACK)) Pill("Social downloader", false, { install { "Installed ${store.installAssetPack(com.kaivoflow.feature.browser.scripts.ScriptHost.SOCIAL_PACK).size} downloader scripts" } }, icon = Icons.Rounded.CloudDownload)
            }
        }
        val groups = scripts.groupBy { it.pack.ifBlank { "My scripts" } }
        groups.forEach { (pack, list) ->
            item(key = "h-$pack") { SectionDivider(pack) }
            list.forEach { s -> item(key = s.id) { ScriptRow(s, s in here, onToggle = { on -> store.setEnabled(s.id, on) }, onEdit = { onEdit(s) }) } }
        }
        if (scripts.isEmpty()) item { Text("No scripts yet. Install the social downloader or add your own.", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchInstall(url: String, store: com.kaivoflow.feature.browser.scripts.ScriptStore, done: (String) -> Unit) {
    this.launch {
        val msg = runCatching {
            val bytes = java.net.URL(url).openStream().use { it.readBytes() }
            if (url.substringBefore('?').endsWith(".zip", true)) "Installed ${store.installZip(bytes, "url:$url").size} scripts"
            else "Installed " + store.addCode(bytes.decodeToString(), url.substringAfterLast('/').substringBefore('.'), "url:$url").name
        }.getOrElse { "Couldn't install: ${it.message}" }
        done(msg)
    }
}

@Composable
private fun ScriptRow(s: SiteScript, activeHere: Boolean, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceCard).border(1.dp, if (activeHere && s.enabled) colors.royalGold.copy(alpha = 0.6f) else colors.hairline, RoundedCornerShape(16.dp)).clickable(onClick = onEdit).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(colors.royalGold.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Code, null, tint = colors.royalGold) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, color = colors.inkPrimary, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(if (activeHere) "Active here" else null, s.matches.take(2).joinToString(", ") { it.removePrefix("*://").removeSuffix("/*") }, "v${s.version}").joinToString(" · "), color = if (activeHere) colors.royalGold else colors.inkSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        androidx.compose.material3.Switch(
            checked = s.enabled, onCheckedChange = onToggle,
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = colors.royalGold, uncheckedTrackColor = colors.surfaceElevated),
        )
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

// region Recordings

@Composable
private fun RecordingsTab(viewModel: BrowserViewModel, onEdit: (String) -> Unit) {
    val colors = KaivoTheme.colors
    val items by viewModel.recordings.items.collectAsStateWithLifecycle()
    val run by viewModel.runner.state.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(29.dp)).background(Brush.horizontalGradient(listOf(colors.velvetRose, colors.velvetRose.copy(alpha = 0.7f)))).clickable(onClick = viewModel::startRecording),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.FiberManualRecord, null, tint = Color.White)
                Spacer(Modifier.width(8.dp))
                Text("Record on this page", color = Color.White, fontWeight = FontWeight.Bold)
            }
            Text("Use the website normally while recording: taps, typing, choices, Enter and scrolling become steps. Passwords are never stored — they're filled from your password vault when the automation runs.", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
        if (items.isEmpty()) item { Text("No recordings yet.", color = colors.inkMuted) }
        itemsIndexed(items, key = { _, r -> r.id }) { _, r -> RecordingCard(r, run, viewModel) { onEdit(r.id) } }
    }
}

@Composable
private fun RecordingCard(r: Recording, run: RunState?, viewModel: BrowserViewModel, onEdit: () -> Unit) {
    val colors = KaivoTheme.colors
    val running = run?.recordingId == r.id
    val last = r.runs.firstOrNull()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surfaceCard).border(1.dp, if (running) colors.royalGold else colors.hairline, RoundedCornerShape(18.dp)).clickable(onClick = onEdit).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(CircleShape).background(colors.imperialAmethyst.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.SmartToy, null, tint = colors.imperialAmethyst) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.name, color = colors.inkPrimary, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${r.steps.size} steps · ${UrlResolver.hostOf(r.startUrl) ?: r.startUrl}", color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
            }
            if (running) BrowserIconButton(Icons.Rounded.Stop, "Stop", viewModel::stopRun, tint = colors.velvetRose)
            else BrowserIconButton(Icons.Rounded.PlayCircle, "Run", { viewModel.runRecording(r) }, tint = colors.royalGold, size = 48)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Schedule, null, tint = if (r.schedule.kind != ScheduleKind.Off) colors.royalGold else colors.inkMuted, modifier = Modifier.size(16.dp))
            Text(r.schedule.describe(), color = colors.inkSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
            last?.let { Text((if (it.ok) "✓ " else "✗ ") + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it.at)), color = if (it.ok) colors.statusSuccess else colors.statusError, fontSize = 11.sp) }
        }
        if (running) Text("Step ${run!!.step}/${run.total}: ${run.title}", color = colors.royalGold, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingEditor(viewModel: BrowserViewModel, id: String, onBack: () -> Unit) {
    val colors = KaivoTheme.colors
    val items by viewModel.recordings.items.collectAsStateWithLifecycle()
    val r = items.firstOrNull { it.id == id } ?: run { onBack(); return }
    var editStep by remember { mutableStateOf<Int?>(null) }
    var schedule by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun save(n: Recording) = viewModel.recordings.save(n)
    editStep?.let { i -> StepDialog(r.steps.getOrNull(i) ?: RpaStep(RpaAction.Wait, waitMs = 2000), onDismiss = { editStep = null }) { st -> save(r.copy(steps = if (i < r.steps.size) r.steps.toMutableList().also { it[i] = st } else r.steps + st)); editStep = null } }
    if (schedule) ScheduleDialog(r.schedule, onDismiss = { schedule = false }) { sc -> save(r.copy(schedule = sc)); schedule = false; viewModel.toast(sc.describe()) }
    if (rename) TextAskDialog("Rename", r.name, "Name", "Save", { rename = false }) { save(r.copy(name = it)); rename = false }
    if (confirmDelete) BrowserDialog("Delete \"${r.name}\"?", "Its steps, schedule and history are removed.", "Delete", "Keep", onConfirm = { viewModel.recordings.delete(r.id); confirmDelete = false; onBack() }, onDismiss = { confirmDelete = false }, danger = true)

    Column(Modifier.fillMaxWidth().fillMaxHeight()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
            Text(r.name, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f).clickable { rename = true }, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BrowserIconButton(Icons.Rounded.Delete, "Delete", { confirmDelete = true }, tint = colors.velvetRose)
        }
        FlowRow(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Run", true, { viewModel.runRecording(r) }, icon = Icons.Rounded.PlayArrow)
            Pill("Run in background", false, { viewModel.runRecordingInBackground(r) }, icon = Icons.Rounded.Nightlight)
            Pill(if (r.schedule.kind == ScheduleKind.Off) "Schedule" else r.schedule.describe(), r.schedule.kind != ScheduleKind.Off, { schedule = true }, icon = Icons.Rounded.Schedule)
            Pill("Duplicate", false, { viewModel.recordings.duplicate(r.id); viewModel.toast("Copied") }, icon = Icons.Rounded.ContentCopy)
            Pill("Repeat ×${r.repeat}", r.repeat > 1, { save(r.copy(repeat = if (r.repeat >= 10) 1 else r.repeat + 1)) })
            Pill("Wait ${r.timeoutSec}s for elements", false, { save(r.copy(timeoutSec = listOf(5, 10, 15, 30, 60).let { l -> l[(l.indexOf(r.timeoutSec) + 1).mod(l.size)] })) }, icon = Icons.Rounded.Timer)
        }
        Small("Starts at  ${r.startUrl}")
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(r.steps) { i, st ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceCard).clickable { editStep = i }.padding(start = 10.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(28.dp).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) { Text("${i + 1}", color = colors.royalGold, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(st.title, color = colors.inkPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (st.selector.isNotBlank()) Text(st.selector, color = colors.inkMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Column {
                        Icon(Icons.Rounded.KeyboardArrowUp, "Up", tint = colors.inkSecondary, modifier = Modifier.size(22.dp).clickable { save(r.copy(steps = RecordingRules.move(r.steps, i, i - 1))) })
                        Icon(Icons.Rounded.KeyboardArrowDown, "Down", tint = colors.inkSecondary, modifier = Modifier.size(22.dp).clickable { save(r.copy(steps = RecordingRules.move(r.steps, i, i + 1))) })
                    }
                    BrowserIconButton(Icons.Rounded.Delete, "Delete step", { save(r.copy(steps = r.steps.filterIndexed { j, _ -> j != i })) }, size = 36, tint = colors.velvetRose)
                }
            }
            item { Pill("Add step", false, { editStep = r.steps.size }, icon = Icons.Rounded.Add) }
            if (r.runs.isNotEmpty()) {
                item { SectionDivider("History") }
                r.runs.take(10).forEach { log ->
                    item {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceCard).clickable { if (log.extracted.isNotEmpty()) com.kaivoflow.feature.browser.copyText(context, log.extracted.joinToString("\n")) }.padding(10.dp)) {
                            Text((if (log.ok) "✓ " else "✗ ") + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(log.at)) + " · ${log.durationMs / 1000}s · " + log.message, color = if (log.ok) colors.statusSuccess else colors.statusError, fontSize = 12.sp)
                            log.extracted.take(5).forEach { Text("• " + it.take(200), color = colors.inkPrimary, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepDialog(step: RpaStep, onDismiss: () -> Unit, onSave: (RpaStep) -> Unit) {
    val colors = KaivoTheme.colors
    var s by remember { mutableStateOf(step) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = { Text("Step", color = colors.inkPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RpaAction.entries.forEach { a -> Pill(a.label, s.action == a, { s = s.copy(action = a) }) }
                }
                if (s.needsElement || s.action == RpaAction.Key) {
                    Small("CSS selector"); EditBox(s.selector, "#id or tag.class", mono = true) { s = s.copy(selector = it) }
                    Small("XPath (used if the selector finds nothing)"); EditBox(s.xpath, "//button[1]", mono = true) { s = s.copy(xpath = it) }
                    Small("Visible text (last resort)"); EditBox(s.text, "Sign in") { s = s.copy(text = it) }
                }
                if (s.action in setOf(RpaAction.Type, RpaAction.Select, RpaAction.Key, RpaAction.Scroll, RpaAction.RunJs)) {
                    Small(when (s.action) { RpaAction.Key -> "Key (Enter, Tab, Escape…)"; RpaAction.Scroll -> "Scroll to (pixels from top)"; RpaAction.RunJs -> "JavaScript"; else -> "Text" })
                    EditBox(s.value, "", mono = s.action == RpaAction.RunJs, lines = if (s.action == RpaAction.RunJs) 6 else 1) { s = s.copy(value = it) }
                    if (s.action == RpaAction.Type) Row(Modifier.clickable { s = s.copy(fromVault = !s.fromVault) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(s.fromVault, { s = s.copy(fromVault = it) })
                        Text("Fill the saved password for this site", color = colors.inkPrimary, fontSize = 13.sp)
                    }
                }
                if (s.action == RpaAction.Open || s.action == RpaAction.Download) { Small("Address"); EditBox(s.url, "https://", mono = true) { s = s.copy(url = it) } }
                if (s.action == RpaAction.Wait) { Small("Seconds"); EditBox((s.waitMs / 1000.0).toString(), "2") { v -> s = s.copy(waitMs = ((v.toDoubleOrNull() ?: 0.0) * 1000).toLong()) } }
                Row(Modifier.clickable { s = s.copy(optional = !s.optional) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(s.optional, { s = s.copy(optional = it) })
                    Text("Optional (keep going if it fails)", color = colors.inkPrimary, fontSize = 13.sp)
                }
                Small("Label (optional)"); EditBox(s.label, s.title) { s = s.copy(label = it) }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onSave(s) }) { Text("Save", color = colors.royalGold) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleDialog(initial: RpaSchedule, onDismiss: () -> Unit, onSave: (RpaSchedule) -> Unit) {
    val colors = KaivoTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    var s by remember { mutableStateOf(initial) }
    fun pickTime(then: (Int, Int) -> Unit) = android.app.TimePickerDialog(context, { _, h, m -> then(h, m) }, s.hour, s.minute, android.text.format.DateFormat.is24HourFormat(context)).show()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        title = { Text("Schedule", color = colors.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScheduleKind.entries.forEach { k -> Pill(k.label, s.kind == k, { s = s.copy(kind = k, at = if (k == ScheduleKind.Interval) System.currentTimeMillis() else s.at) }) }
                }
                when (s.kind) {
                    ScheduleKind.Once -> Pill(if (s.at > System.currentTimeMillis()) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.at)) else "Pick a time", true, {
                        pickTime { h, m -> s = s.copy(at = com.kaivoflow.core.browser.DownloadConditions.nextAt(h, m, System.currentTimeMillis()), hour = h, minute = m) }
                    }, icon = Icons.Rounded.Schedule)
                    ScheduleKind.Interval -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 60, 180, 360, 720).forEach { m -> Pill(if (m < 60) "$m min" else "${m / 60} h", s.everyMinutes == m, { s = s.copy(everyMinutes = m, at = System.currentTimeMillis()) }) }
                    }
                    ScheduleKind.Daily, ScheduleKind.Weekly -> {
                        Pill("At %02d:%02d".format(s.hour, s.minute), true, { pickTime { h, m -> s = s.copy(hour = h, minute = m) } }, icon = Icons.Rounded.Schedule)
                        if (s.kind == ScheduleKind.Weekly) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEachIndexed { i, d -> val day = i + 1; Pill(d, day in s.days, { s = s.copy(days = if (day in s.days) s.days - day else s.days + day) }) }
                        }
                    }
                    ScheduleKind.Off -> Text("Runs only when you press Run.", color = colors.inkSecondary, fontSize = 13.sp)
                }
                if (s.kind != ScheduleKind.Off) Text("Scheduled runs happen in the background (a hidden tab) with a notification, even when the app is closed.", color = colors.inkMuted, fontSize = 12.sp)
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onSave(s.copy(background = true)) }) { Text("Save", color = colors.royalGold) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) } },
    )
}

// endregion

// region Bars over the page

/** Shown while recording: live step count and quick tools. */
@Composable
internal fun RecorderBar(session: BrowserViewModel.RecordingSession, viewModel: BrowserViewModel, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    var naming by remember { mutableStateOf(false) }
    val pulse = rememberInfiniteTransition(label = "rec")
    val a by pulse.animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "rec-dot")
    if (naming) TextAskDialog("Save automation", "Automation " + (UrlResolver.hostOf(session.startUrl) ?: ""), "Name", "Save", { naming = false }) { viewModel.stopRecording(it); naming = false }
    Column(modifier.padding(horizontal = 10.dp).clip(RoundedCornerShape(20.dp)).background(colors.surfaceElevated).border(1.dp, colors.velvetRose.copy(alpha = 0.6f), RoundedCornerShape(20.dp)).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).alpha(a).clip(CircleShape).background(colors.velvetRose))
            Spacer(Modifier.width(8.dp))
            Text(if (session.extractNext) "Tap the text to read…" else "Recording · ${session.steps.size - 1} steps", color = colors.inkPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(session.steps.lastOrNull()?.title.orEmpty(), color = colors.inkMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(140.dp))
        }
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("Wait 2s", false, { viewModel.recordWait(2) }, icon = Icons.Rounded.Timer)
            Pill("Read text", session.extractNext, viewModel::recordExtractNext, icon = Icons.Rounded.TextFields)
            Pill("Undo", false, viewModel::recordUndo, icon = Icons.Rounded.Undo)
            Pill("Discard", false, { viewModel.stopRecording(null) }, accent = colors.velvetRose)
            Pill("Finish", true, { naming = true }, icon = Icons.Rounded.Save)
        }
    }
}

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

/** Shown while an automation plays in a visible tab. */
@Composable
internal fun RunBar(state: RunState, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    Row(
        modifier.padding(horizontal = 10.dp).clip(RoundedCornerShape(20.dp)).background(colors.surfaceElevated).border(1.dp, (if (state.error != null) colors.statusError else colors.royalGold).copy(alpha = 0.7f), RoundedCornerShape(20.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.SmartToy, null, tint = if (state.error != null) colors.statusError else colors.royalGold)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(state.name + if (state.background) " (background)" else "", color = colors.inkPrimary, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(state.error ?: "Step ${state.step}/${state.total} · ${state.title}", color = if (state.error != null) colors.statusError else colors.inkSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            androidx.compose.material3.LinearProgressIndicator(
                progress = { if (state.total > 0) state.step.toFloat() / state.total else 0f },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = colors.royalGold, trackColor = colors.surfaceCard,
            )
        }
        if (state.error == null) BrowserIconButton(Icons.Rounded.Stop, "Stop", onStop, tint = colors.velvetRose)
    }
}

// endregion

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

@Suppress("unused") private val keepIcons = listOf(Icons.Rounded.Edit)
