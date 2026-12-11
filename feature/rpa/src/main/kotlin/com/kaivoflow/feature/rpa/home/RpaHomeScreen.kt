package com.kaivoflow.feature.rpa.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.feature.rpa.RpaHomeViewModel
import com.kaivoflow.feature.rpa.designer.NameDialog
import com.kaivoflow.feature.rpa.ui.RpaGlass
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.glass
import com.kaivoflow.feature.rpa.ui.glassTint
import com.kaivoflow.feature.rpa.ui.pressable
import com.kaivoflow.feature.rpa.ui.rise

/**
 * The RPA studio's home: start recording or a new flow, your flows with Run and more, everything the studio needs
 * from the phone as plain switches (each opens the phone's own page, where the person decides), and the studio's
 * own settings.
 */
@Composable
fun RpaHomeScreen(onBack: () -> Unit, onOpen: (id: String, run: Boolean) -> Unit, onRecord: (id: String) -> Unit = { onOpen(it, false) }, viewModel: RpaHomeViewModel = hiltViewModel()) {
    val flows by viewModel.flows.collectAsState()
    val access by viewModel.access.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val deleted by viewModel.deleted.collectAsState()
    var renaming by remember { mutableStateOf<RpaFlow?>(null) }
    var deleting by remember { mutableStateOf<RpaFlow?>(null) }
    var scheduling by remember { mutableStateOf<RpaFlow?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val importer = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri).fold(
            onSuccess = { name -> android.widget.Toast.makeText(context, "Added \"$name\"", android.widget.Toast.LENGTH_SHORT).show() },
            onFailure = { e -> android.widget.Toast.makeText(context, e.message ?: "This file couldn't be added.", android.widget.Toast.LENGTH_LONG).show() },
        )
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { viewModel.refreshAccess(); onPauseOrDispose { } }

    RpaGlass {
        val c = KaivoTheme.colors
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = c.inkPrimary, modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onBack).padding(10.dp))
                Text("RPA studio", style = RpaType.title, color = c.inkPrimary, modifier = Modifier.weight(1f))
                Row(Modifier.padding(end = 8.dp).glass(RoundedCornerShape(16.dp)).clickable { importer.launch(arrayOf("*/*")) }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.FileOpen, null, tint = c.royalGold, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import", style = RpaType.label, color = c.inkPrimary)
                }
            }
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "hero") {
                    Hero(flows, access, onRecord = { onRecord(viewModel.create()) }, onNew = { onOpen(viewModel.create(), false) }, Modifier.rise(0))
                }
                item(key = "access") {
                    val needed = access.count { it.required && !it.on }
                    Fold(
                        icon = Icons.Rounded.Security, title = "Phone access",
                        summary = if (needed > 0) "$needed needed to record" else "${access.count { it.on }} of ${access.size} on",
                        warn = needed > 0, startOpen = needed > 0, modifier = Modifier.rise(1),
                    ) { AccessRows(access, viewModel::openAccess) }
                }
                item(key = "settings") {
                    Fold(icon = Icons.Rounded.Tune, title = "Recorder and runs",
                        summary = listOfNotNull("pictures".takeIf { settings.recordPictures }, "ticks".takeIf { settings.recordHaptics }).joinToString(" · ").ifBlank { "plain" } + " · ${delayLabel(settings.newFlowDelayMs)} pause",
                        modifier = Modifier.rise(2)) {
                        SettingRow("Step pictures", "Keep a picture of where each recorded step happened", settings.recordPictures) { on -> viewModel.updateSettings { it.copy(recordPictures = on) } }
                        Divider()
                        SettingRow("Tick on each step", "A light vibration as the recorder saves a step", settings.recordHaptics) { on -> viewModel.updateSettings { it.copy(recordHaptics = on) } }
                        Divider()
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text("Pause between actions", style = RpaType.bodyStrong, color = c.inkPrimary)
                            Text("For new flows; each flow can change it", style = RpaType.caption, color = c.inkSecondary)
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(0, 100, 300, 1000).forEach { ms ->
                                    com.kaivoflow.feature.rpa.ui.GlassChip(delayLabel(ms), settings.newFlowDelayMs == ms) { viewModel.updateSettings { it.copy(newFlowDelayMs = ms) } }
                                }
                            }
                        }
                    }
                }
                item(key = "flows-head") { SectionHead("My flows", if (flows.isEmpty()) "" else "${flows.size}", Modifier.padding(top = 6.dp).rise(3)) }
                if (flows.isEmpty()) item(key = "empty") {
                    Column(Modifier.fillMaxWidth().glass().padding(20.dp).rise(4), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No flows yet", style = RpaType.heading, color = c.inkPrimary)
                        Text("Record a task once, or start a flow and add actions.", style = RpaType.secondary, color = c.inkSecondary, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (deleted.isNotEmpty()) item(key = "deleted") {
                    Fold(icon = Icons.Rounded.RestoreFromTrash, title = "Recently deleted", summary = "${deleted.size} flow${if (deleted.size == 1) "" else "s"} · kept 30 days", modifier = Modifier.padding(top = 4.dp)) {
                        deleted.forEachIndexed { i, d ->
                            if (i > 0) Divider()
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(d.flow.name, style = RpaType.bodyStrong, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${d.flow.stepCount} actions · deleted ${ago(d.at).removePrefix("edited ")}", style = RpaType.caption, color = c.inkSecondary)
                                }
                                com.kaivoflow.feature.rpa.ui.GlassChip("Restore", true) { viewModel.restore(d.flow.id) }
                                Icon(Icons.Rounded.DeleteForever, "Delete for good", tint = c.velvetRose, modifier = Modifier.padding(start = 4.dp).size(40.dp).clip(CircleShape).clickable { viewModel.purge(d.flow.id) }.padding(9.dp))
                            }
                        }
                    }
                }
                itemsIndexed(flows, key = { _, f -> f.id }) { i, f ->
                    FlowCard(f, i, schedule = viewModel.scheduleOf(f)?.takeIf { it.enabled }?.let(::scheduleLabel), onOpen = { onOpen(f.id, false) }, onRun = { onOpen(f.id, true) }, onRename = { renaming = f }, onDuplicate = { viewModel.duplicate(f.id) }, onDelete = { deleting = f },
                        onSchedule = { scheduling = f },
                        onExport = { viewModel.exportIntent(f.id)?.let(context::startActivity) ?: android.widget.Toast.makeText(context, "The flow couldn't be exported.", android.widget.Toast.LENGTH_SHORT).show() },
                        modifier = Modifier.animateItem().rise(4 + i))
                }
            }
        }

        scheduling?.let { f ->
            ScheduleDialog(f.name, viewModel.scheduleOf(f), exactAllowed = access.firstOrNull { it.key == "alarms" }?.on != false,
                onSave = { params -> viewModel.setSchedule(f.id, params); scheduling = null }, onDismiss = { scheduling = null })
        }
        renaming?.let { f -> NameDialog("Rename flow", "Name", f.name, onDone = { n -> if (n != null && n.isNotBlank()) viewModel.rename(f.id, n); renaming = null }) }
        deleting?.let { f ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { deleting = null }, containerColor = Color(0xFF1B1828),
                title = { Text("Delete \"${f.name}\"?", color = c.inkPrimary, fontWeight = FontWeight.Bold) },
                text = { Text("It goes to Recently deleted for 30 days, where you can restore it.", color = c.inkSecondary) },
                confirmButton = { androidx.compose.material3.TextButton(onClick = { viewModel.delete(f.id); deleting = null }) { Text("Delete", color = c.velvetRose, fontWeight = FontWeight.Bold) } },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { deleting = null }) { Text("Cancel", color = c.inkSecondary) } },
            )
        }
    }
}

/** The welcome card: what the studio does, how ready the phone is, and the two ways to start. */
@Composable
private fun Hero(flows: List<RpaFlow>, access: List<RpaHomeViewModel.Access>, onRecord: () -> Unit, onNew: () -> Unit, modifier: Modifier) {
    val c = KaivoTheme.colors
    val ready = access.filter { it.required }.all { it.on }
    Column(modifier.fillMaxWidth().glass(RoundedCornerShape(26.dp), strength = 1.2f).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(Brush.linearGradient(listOf(c.imperialAmethyst, c.velvetRose))), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Automate your phone", style = RpaType.heading, color = c.inkPrimary)
                Text("Do it once. KaivoFlow does it after that.", style = RpaType.secondary, color = c.inkSecondary)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat("${flows.size}", if (flows.size == 1) "flow" else "flows")
            Stat("${flows.sumOf { it.stepCount }}", "actions")
            Stat(if (ready) "Ready" else "Setup", if (ready) "to record" else "needed", accent = if (ready) c.statusSuccess else c.statusWarning)
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(Icons.Rounded.TouchApp, "Record a task", c.velvetRose, Modifier.weight(1.15f), onRecord)
            BigButton(Icons.Rounded.Add, "New flow", c.royalGold, Modifier.weight(1f), onNew)
        }
    }
}

@Composable
private fun Stat(value: String, label: String, accent: Color = KaivoTheme.colors.royalGold) {
    val c = KaivoTheme.colors
    Column(Modifier.glass(RoundedCornerShape(14.dp), strength = 0.8f).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(value, style = RpaType.bodyStrong, color = accent, maxLines = 1)
        Text(label, style = RpaType.caption, color = c.inkSecondary, maxLines = 1)
    }
}

@Composable
private fun BigButton(icon: ImageVector, label: String, tint: Color, modifier: Modifier, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    Row(
        modifier.pressable(press).glassTint(tint, RoundedCornerShape(18.dp)).clickable(interactionSource = press, indication = null, onClick = onClick).padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = RpaType.label.copy(fontWeight = FontWeight.SemiBold), color = KaivoTheme.colors.inkPrimary, maxLines = 1)
    }
}

@Composable
private fun SectionHead(title: String, side: String, modifier: Modifier = Modifier) {
    val c = KaivoTheme.colors
    Row(modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = RpaType.heading, color = c.inkPrimary, modifier = Modifier.weight(1f))
        if (side.isNotEmpty()) Text(side, style = RpaType.caption, color = c.inkSecondary)
    }
}

/** A flow: its colour, name, size and age; Run right there, the rest in its menu. */
@Composable
private fun FlowCard(
    f: RpaFlow, index: Int, schedule: String?, onOpen: () -> Unit, onRun: () -> Unit, onRename: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit,
    onSchedule: () -> Unit, onExport: () -> Unit, modifier: Modifier,
) {
    val c = KaivoTheme.colors
    var menu by remember { mutableStateOf(false) }
    val press = remember { MutableInteractionSource() }
    val tint = listOf(c.royalGold, c.imperialAmethyst, c.stepDevice, c.velvetRose, c.stepSaas, c.stepLogic)[index % 6]
    Row(
        modifier.fillMaxWidth().pressable(press).glass(RoundedCornerShape(22.dp)).clickable(interactionSource = press, indication = null, onClick = onOpen)
            .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(tint.copy(alpha = 0.55f), tint.copy(alpha = 0.18f)))), contentAlignment = Alignment.Center) {
            Text(f.name.trim().firstOrNull()?.uppercase() ?: "F", style = RpaType.heading, color = Color.White)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, style = RpaType.bodyStrong, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${f.stepCount} action${if (f.stepCount == 1) "" else "s"} · ${ago(f.updatedAt)}", style = RpaType.caption, color = c.inkSecondary, maxLines = 1)
            if (schedule != null) Row(Modifier.padding(top = 4.dp).glassTint(c.stepDevice, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Schedule, null, tint = c.stepDevice, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text(schedule, style = RpaType.caption, color = c.inkPrimary, maxLines = 1)
            }
        }
        Box(Modifier.size(40.dp).clip(CircleShape).background(if (f.stepCount > 0) c.royalGold.copy(alpha = 0.18f) else Color.Transparent).clickable(enabled = f.stepCount > 0, onClick = onRun), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, "Run", tint = if (f.stepCount > 0) c.royalGold else c.inkMuted, modifier = Modifier.size(24.dp))
        }
        Box {
            Icon(Icons.Rounded.MoreVert, "More", tint = c.inkSecondary, modifier = Modifier.size(40.dp).clip(CircleShape).clickable { menu = true }.padding(9.dp))
            DropdownMenu(menu, { menu = false }, modifier = Modifier.background(Color(0xFF1F1B2E))) {
                DropdownMenuItem(text = { Text("Edit", color = c.inkPrimary) }, leadingIcon = { Icon(Icons.Rounded.Edit, null, tint = c.inkSecondary) }, onClick = { menu = false; onOpen() })
                DropdownMenuItem(text = { Text("Rename", color = c.inkPrimary) }, leadingIcon = { Icon(Icons.Rounded.Edit, null, tint = c.inkSecondary) }, onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text(if (schedule != null) "Schedule · $schedule" else "Schedule…", color = c.inkPrimary) }, leadingIcon = { Icon(Icons.Rounded.Schedule, null, tint = c.inkSecondary) }, onClick = { menu = false; onSchedule() })
                DropdownMenuItem(text = { Text("Duplicate", color = c.inkPrimary) }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, tint = c.inkSecondary) }, onClick = { menu = false; onDuplicate() })
                DropdownMenuItem(text = { Text("Export (share)", color = c.inkPrimary) }, leadingIcon = { Icon(Icons.Rounded.IosShare, null, tint = c.inkSecondary) }, onClick = { menu = false; onExport() })
                DropdownMenuItem(text = { Text("Delete", color = c.velvetRose) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = c.velvetRose) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

/** What the studio needs from the phone, as switches. A switch opens the phone's page; the person decides there. */
@Composable
private fun AccessRows(access: List<RpaHomeViewModel.Access>, onOpen: (String) -> Unit) {
    access.forEachIndexed { i, a ->
        if (i > 0) Divider()
        SettingRow(a.title + if (a.required && !a.on) "  · needed" else "", a.why, a.on, warn = a.required && !a.on) { onOpen(a.key) }
    }
}

/** A glass card that opens to show its rows; its summary says what's inside while it's closed. */
@Composable
private fun Fold(icon: ImageVector, title: String, summary: String, warn: Boolean = false, startOpen: Boolean = false, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = KaivoTheme.colors
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(startOpen) }
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, label = "fold")
    Column(modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp))) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background((if (warn) c.statusWarning else c.royalGold).copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = if (warn) c.statusWarning else c.royalGold, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = RpaType.bodyStrong, color = c.inkPrimary)
                Text(summary, style = RpaType.caption, color = if (warn) c.statusWarning else c.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.ExpandMore, if (open) "Close" else "Open", tint = c.inkSecondary, modifier = Modifier.size(22.dp).androidxRotate(turn))
        }
        androidx.compose.animation.AnimatedVisibility(open) {
            Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) { Divider(); content() }
        }
    }
}

private fun Modifier.androidxRotate(deg: Float) = this.then(Modifier.graphicsLayer { rotationZ = deg })

private fun delayLabel(ms: Int) = when (ms) { 0 -> "No"; 1000 -> "1 s"; else -> "${ms / 1000.0} s".replace(".0 s", " s") }

@Composable
private fun SettingRow(title: String, body: String, on: Boolean, warn: Boolean = false, onChange: (Boolean) -> Unit) {
    val c = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = RpaType.bodyStrong, color = if (warn) c.statusWarning else c.inkPrimary)
            Text(body, style = RpaType.caption, color = c.inkSecondary)
        }
        Spacer(Modifier.width(10.dp))
        Switch(on, onChange, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.Black, checkedTrackColor = c.royalGold, checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = c.inkSecondary, uncheckedTrackColor = Color.White.copy(alpha = 0.08f), uncheckedBorderColor = Color.White.copy(alpha = 0.22f),
        ))
    }
}

@Composable
private fun Divider() = Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(Color.White.copy(alpha = 0.07f)))

private fun ago(t: Long): String {
    val s = (System.currentTimeMillis() - t) / 1000
    return when {
        s < 60 -> "edited just now"
        s < 3600 -> "edited ${s / 60} min ago"
        s < 86400 -> "edited ${s / 3600} h ago"
        else -> "edited ${s / 86400} d ago"
    }
}
