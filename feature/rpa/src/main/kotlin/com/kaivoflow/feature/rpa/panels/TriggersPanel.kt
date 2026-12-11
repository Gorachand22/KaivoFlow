package com.kaivoflow.feature.rpa.panels

import com.kaivoflow.feature.rpa.ui.RpaDialog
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.actions.TriggerActions
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.run.StepSummary
import com.kaivoflow.core.rpa.trigger.RpaTrigger
import com.kaivoflow.feature.rpa.trigger.RpaAutoRun
import com.kaivoflow.feature.rpa.ui.EmptyHint
import com.kaivoflow.feature.rpa.ui.IconBadge
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.SectionLabel

/**
 * The Triggers pane: "start this flow by itself when …". Each trigger has an on/off switch and opens in the usual
 * editor; below, the flow's latest automatic runs (what started them and how they ended).
 */
@Composable
fun TriggersPanel(
    triggers: List<RpaTrigger>,
    runs: List<RpaAutoRun>,
    onAdd: (kind: String) -> Unit,
    onEdit: (RpaTrigger) -> Unit,
    onToggle: (RpaTrigger, Boolean) -> Unit,
    onDelete: (RpaTrigger) -> Unit,
) {
    val c = KaivoTheme.colors
    var choosing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Start by itself when…", Modifier.weight(1f))
            RpaButton("+ Add trigger", { choosing = true }, primary = true)
        }
        Spacer(Modifier.height(8.dp))
        if (triggers.isEmpty()) EmptyHint("No triggers yet", "Add one to start this flow automatically: when a payment notification arrives, an SMS comes, an app opens, at a time, or when the charger is connected.", "bell")
        triggers.forEach { t ->
            val spec = TriggerActions.kinds.firstOrNull { it.spec.id == t.kind }?.spec
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(c.surfaceCard)
                    .border(1.dp, if (t.enabled) c.royalGold.copy(alpha = 0.45f) else c.hairline, RoundedCornerShape(14.dp)).clickable { onEdit(t) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(spec?.icon ?: "bell", c.royalGold, 36)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(spec?.name ?: t.kind, style = RpaType.caption, color = c.inkMuted)
                    Text(StepSummary.plain(RpaStep(t.id, t.kind, t.params)), style = RpaType.body, color = if (t.enabled) c.inkPrimary else c.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Delete, "Delete trigger", tint = c.inkMuted,
                    modifier = Modifier.size(36.dp).clip(CircleShape).clickable { onDelete(t) }.padding(8.dp))
                Switch(t.enabled, { onToggle(t, it) }, colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = c.royalGold, uncheckedTrackColor = c.surfaceCard, uncheckedBorderColor = c.hairline))
            }
        }
        if (runs.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            SectionLabel("Recent automatic runs")
            Spacer(Modifier.height(6.dp))
            runs.take(15).forEach { r -> RunRow(r) }
        }
    }
    if (choosing) RpaDialog(onDismissRequest = { choosing = false }) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surfaceCard).padding(16.dp)) {
            Text("Start this flow when…", style = RpaType.title, color = c.inkPrimary)
            Spacer(Modifier.height(10.dp))
            TriggerActions.kinds.forEach { k ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { choosing = false; onAdd(k.spec.id) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(k.spec.icon, c.royalGold, 36)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(k.spec.name, style = RpaType.body, color = c.inkPrimary)
                        Text(k.spec.description, style = RpaType.caption, color = c.inkSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun RunRow(r: RpaAutoRun) {
    val c = KaivoTheme.colors
    val color = when (r.result) { "Done" -> c.statusSuccess; "Failed" -> c.statusError; "Running" -> c.royalGold; else -> c.inkMuted }
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("${r.result} · ${ago(r.startedAt)}" + if (r.endedAt > r.startedAt) " · ${"%.1f".format((r.endedAt - r.startedAt) / 1000.0)} s" else "", style = RpaType.caption, color = color)
            Text(r.trigger, style = RpaType.secondary, color = c.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (r.error.isNotBlank()) Text(r.error, style = RpaType.caption, color = c.statusError, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun ago(t: Long): String {
    val s = (System.currentTimeMillis() - t) / 1000
    return when { s < 60 -> "just now"; s < 3600 -> "${s / 60} min ago"; s < 86_400 -> "${s / 3600} h ago"; else -> "${s / 86_400} d ago" }
}
