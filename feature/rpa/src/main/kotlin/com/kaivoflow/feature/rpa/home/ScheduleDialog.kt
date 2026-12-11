package com.kaivoflow.feature.rpa.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.trigger.RpaTrigger
import com.kaivoflow.feature.rpa.ui.GlassButton
import com.kaivoflow.feature.rpa.ui.GlassChip
import com.kaivoflow.feature.rpa.ui.RpaDialog
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.glass
import com.kaivoflow.feature.rpa.ui.glassTint

/**
 * When a flow runs by itself: at a time (every day or on chosen days) or every few minutes. Saving turns the
 * flow's schedule on; Turn off removes it. Exact minutes need the phone's "exact schedules" access.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduleDialog(flowName: String, current: RpaTrigger?, exactAllowed: Boolean, onSave: (Map<String, String>?) -> Unit, onDismiss: () -> Unit) {
    val c = KaivoTheme.colors
    val p = current?.params.orEmpty()
    var everyMinutes by remember { mutableStateOf(p["Repeat"] == "Minutes") }
    val (h0, m0) = (p["Time"] ?: "09:00").split(":").let { (it.getOrNull(0)?.toIntOrNull() ?: 9) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
    var hour by remember { mutableIntStateOf(h0.coerceIn(0, 23)) }
    var minute by remember { mutableIntStateOf(m0.coerceIn(0, 59)) }
    val week = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    var days by remember { mutableStateOf(if (p["Repeat"] == "Weekly") com.kaivoflow.core.rpa.trigger.TriggerSchedule.days(p["Days"].orEmpty()).map { week[it.ordinal] }.toSet() else week.toSet()) }
    var minutes by remember { mutableStateOf(p["Minutes"] ?: "10") }

    RpaDialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp), strength = 1.2f).padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(c.royalGold.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Schedule, null, tint = c.royalGold, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Schedule", style = RpaType.title, color = c.inkPrimary)
                    Text(flowName, style = RpaType.caption, color = c.inkSecondary, maxLines = 1)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassChip("At a time", !everyMinutes, Modifier.weight(1f)) { everyMinutes = false }
                GlassChip("Every few min", everyMinutes, Modifier.weight(1f)) { everyMinutes = true }
            }
            Spacer(Modifier.height(18.dp))
            if (!everyMinutes) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Stepper("%02d".format(hour), onUp = { hour = (hour + 1) % 24 }, onDown = { hour = (hour + 23) % 24 })
                    Text(":", style = RpaType.title.copy(fontSize = 34.sp), color = c.inkPrimary, modifier = Modifier.padding(horizontal = 8.dp))
                    Stepper("%02d".format(minute), onUp = { minute = (minute + 5) / 5 * 5 % 60 }, onDown = { minute = if (minute % 5 == 0) (minute + 55) % 60 else minute / 5 * 5 })
                }
                Spacer(Modifier.height(16.dp))
                Text("On", style = RpaType.caption, color = c.inkSecondary)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassChip("Every day", days.size == 7) { days = week.toSet() }
                    week.forEach { d -> GlassChip(d, d in days && days.size < 7) { days = if (days.size == 7) setOf(d) else if (d in days) (days - d).ifEmpty { week.toSet() } else days + d } }
                }
            } else {
                Text("Run every", style = RpaType.caption, color = c.inkSecondary)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("5", "10", "15", "30", "60").forEach { m -> GlassChip(if (m == "60") "1 hour" else "$m min", minutes == m) { minutes = m } }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("or every", style = RpaType.body, color = c.inkPrimary)
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.width(72.dp).glass(RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
                        BasicTextField(minutes, { v -> minutes = v.filter(Char::isDigit).take(4) }, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary, textAlign = TextAlign.Center),
                            cursorBrush = SolidColor(c.royalGold), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("minutes", style = RpaType.body, color = c.inkPrimary)
                }
                if ((minutes.toIntOrNull() ?: 0) in 1..14) Text("The phone may run it a little later while it's asleep; 15 minutes or more is the most reliable.", style = RpaType.caption, color = c.inkSecondary, modifier = Modifier.padding(top = 8.dp))
            }
            if (!exactAllowed) Text("Turn on \"Exact schedules\" in Phone access for on-the-minute starts.", style = RpaType.caption, color = c.statusWarning, modifier = Modifier.padding(top = 12.dp))
            Spacer(Modifier.height(20.dp))
            val valid = !everyMinutes || (minutes.toIntOrNull() ?: 0) >= 1
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (current != null) GlassButton("Turn off", Modifier.weight(1f), danger = true) { onSave(null) }
                GlassButton("Cancel", Modifier.weight(1f)) { onDismiss() }
                GlassButton("Save", Modifier.weight(1f), primary = true, enabled = valid) {
                    onSave(if (everyMinutes) mapOf("Repeat" to "Minutes", "Minutes" to minutes.trimStart('0').ifEmpty { "1" })
                        else if (days.size == 7) mapOf("Repeat" to "Daily", "Time" to "%02d:%02d".format(hour, minute))
                        else mapOf("Repeat" to "Weekly", "Time" to "%02d:%02d".format(hour, minute), "Days" to week.filter { it in days }.joinToString(", ")))
                }
            }
        }
    }
}

/** A short line for the flow card: "Every 10 min", "Daily 09:00", "Mon, Wed 08:30". */
internal fun scheduleLabel(t: RpaTrigger): String {
    val p = t.params
    return when (p["Repeat"]) {
        "Minutes" -> (p["Minutes"]?.toIntOrNull() ?: 15).let { if (it % 60 == 0) "Every ${it / 60} h" else "Every $it min" }
        "Weekly" -> "${p["Days"].orEmpty()} ${p["Time"].orEmpty()}"
        "Once" -> "Once ${p["Date"].orEmpty()} ${p["Time"].orEmpty()}"
        else -> "Daily ${p["Time"] ?: "09:00"}"
    }
}



/** A big two-digit number with up and down buttons (hours, minutes). */
@Composable
private fun Stepper(value: String, onUp: () -> Unit, onDown: () -> Unit) {
    val c = KaivoTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Round(Icons.Rounded.Add, "Up", onUp)
        Text(value, style = RpaType.title.copy(fontSize = 40.sp, fontWeight = FontWeight.Bold), color = c.inkPrimary,
            modifier = Modifier.glass(RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 6.dp))
        Round(Icons.Rounded.Remove, "Down", onDown)
    }
}

@Composable
private fun Round(icon: ImageVector, description: String, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Icon(icon, description, tint = c.royalGold, modifier = Modifier.padding(4.dp).size(38.dp).clip(CircleShape).clickable(onClick = onClick).padding(8.dp))
}

