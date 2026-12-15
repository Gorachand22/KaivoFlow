package com.kaivoflow.feature.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.BrowserViewModel
import com.kaivoflow.feature.browser.engine.HawkStatus

@Composable
private fun BarButton(text: String, onClick: () -> Unit, primary: Boolean = false, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    Text(
        text, color = if (primary) Color.Black else colors.inkPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(12.dp)).background(if (primary) colors.royalGold else colors.surfaceElevated)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

/**
 * Asked when a page tries to open a new window, or to move itself to another site through an overlay or a script
 * (like 1DM+'s pop-up alert). Shows where it wants to go; Preview opens it in a peek sheet without leaving.
 */
@Composable
internal fun PopupAskBar(ask: BrowserViewModel.PopupAsk, onAnswer: (yes: Boolean, background: Boolean, closeCurrent: Boolean) -> Unit, onPreview: () -> Unit, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    var background by remember(ask) { mutableStateOf(false) }
    var closeCurrent by remember(ask) { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().padding(horizontal = 10.dp).clip(RoundedCornerShape(22.dp)).background(colors.surfaceCard.copy(alpha = 0.96f))
            .border(1.dp, colors.royalGold.copy(alpha = 0.5f), RoundedCornerShape(22.dp)).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (ask.jump) "Page wants to leave" else "Pop-up alert", color = colors.royalGold, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text("⚙", color = colors.inkSecondary, fontSize = 18.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onSettings).padding(6.dp))
            Text("✕", color = colors.inkSecondary, fontSize = 18.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onAnswer(false, false, false) }.padding(6.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            (ask.fromHost ?: "This page") + (if (ask.jump) " is trying to take you to " else " is trying to open a new window: ") + (UrlResolver.hostOf(ask.url) ?: ask.url),
            color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium,
        )
        Text(ask.url, color = colors.inkMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        CheckLine("Open in background tab", background) { background = it }
        CheckLine("Close current tab after opening", closeCurrent) { closeCurrent = it }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BarButton("Preview", onPreview, modifier = Modifier.weight(1f))
            BarButton("No", { onAnswer(false, false, false) }, modifier = Modifier.weight(1f))
            BarButton("Yes", { onAnswer(true, background, closeCurrent) }, primary = true, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun CheckLine(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, colors = CheckboxDefaults.colors(checkedColor = colors.royalGold, checkmarkColor = Color.Black, uncheckedColor = colors.inkSecondary))
        Text(text, color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * 🦅 Hawk's bar: looking for the player, recording (how much of the video is caught, speed, the site's pace),
 * catching missed parts, saving. Stop & save keeps everything caught so far.
 */
@Composable
internal fun HawkBar(status: HawkStatus, speed: Int, onStop: () -> Unit, onCancel: () -> Unit, onSpeed: (Int) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 10.dp).clip(RoundedCornerShape(20.dp)).background(colors.surfaceCard.copy(alpha = 0.96f))
            .border(1.dp, colors.velvetRose.copy(alpha = 0.6f), RoundedCornerShape(20.dp)).padding(14.dp),
    ) {
        val quality = status.height.takeIf { it > 0 }?.let { " · ${it}p" }.orEmpty()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🦅", fontSize = 20.sp)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        status.finding -> "Looking for the video…"
                        status.saving -> "Saving recording…"
                        status.error != null -> "Hawk stopped"
                        status.savedName != null -> "Saved to Downloads"
                        !status.recording && status.note != null -> "Sent to the downloader"
                        status.state == "wait" -> "Waiting for the internet…$quality"
                        status.capture -> "Recording as it plays · ${formatBytes(status.bytes)}$quality"
                        status.state == "fill" -> "Catching a missed part$quality"
                        status.state == "quality" -> "Improving quality$quality"
                        status.live -> "Recording live · ${formatBytes(status.bytes)}$quality"
                        else -> "Recording · ${formatBytes(status.bytes)}$quality"
                    },
                    color = colors.inkPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
                )
                val line = when {
                    status.error != null -> status.error
                    status.finding -> "Finding the player that is playing on this page"
                    status.savedName != null -> listOfNotNull(status.savedName, status.note).joinToString(" · ")
                    !status.recording -> status.note.orEmpty()
                    status.note != null && status.state != "rec" -> status.note
                    status.state == "wait" -> "Paused: nothing is coming from the site. Nothing is lost and it goes on by itself."
                    status.capture -> "Caught ${clock(status.recordedSec)}${if (status.durationSec > 0) " of ${clock(status.durationSec)}" else ""} · real time, buffering skipped"
                    status.state == "load" && status.durationSec > 0 -> "Caught ${clock(status.recordedSec)} of ${clock(status.durationSec)} · paused to load ahead, keeps full quality · ${speedText(status, speed)}"
                    status.live -> "Caught ${clock(status.recordedSec)} · ${speedText(status, speed)}"
                    status.durationSec > 0 -> "Caught ${clock(status.recordedSec)} of ${clock(status.durationSec)} · at ${clock(status.positionSec)} · ${speedText(status, speed)}"
                    else -> "Waiting for the video to play… tap play if it doesn't start"
                }
                Text(line, color = if (status.error != null) colors.statusError else colors.inkMuted, style = MaterialTheme.typography.labelSmall, maxLines = 3)
            }
            if (status.saving || status.finding) CircularProgressIndicator(color = colors.royalGold, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        }
        if (status.recording && status.durationSec > 0 && !status.live) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (status.recordedSec / status.durationSec).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = if (status.state == "wait") colors.statusWarning else colors.velvetRose, trackColor = colors.surfaceElevated,
            )
        }
        if (status.recording && !status.capture) {
            Spacer(Modifier.height(6.dp))
            // Speed on its own line so the buttons below always have room. Auto follows the site's pace.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Speed", color = colors.inkMuted, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(4.dp))
                listOf(0, 1, 2, 4, 8, 16).forEach { s ->
                    val on = if (s == 0) status.auto else !status.auto && s == speed
                    Text(if (s == 0) "Auto" else "${s}×", color = if (on) colors.royalGold else colors.inkSecondary, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.weight(if (s == 0) 1.4f else 1f).clip(RoundedCornerShape(8.dp)).clickable { onSpeed(s) }.padding(vertical = 6.dp))
                }
            }
        }
        if (status.recording) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BarButton("Cancel", onCancel, modifier = Modifier.weight(1f))
                BarButton("Stop & save", onStop, primary = true, modifier = Modifier.weight(1f))
            }
        } else if (!status.saving && !status.finding) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { BarButton("Close", onClose) }
        }
    }
}

/**
 * The speed really used. A chosen speed is a limit: Hawk only goes as fast as the player has video ready (a site that
 * keeps 30 s loaded allows about 4×), or the picture would drop to low quality. Muted only on the phone: the sound
 * is taken from the stream and is in the file.
 */
private fun speedText(s: HawkStatus, chosen: Int): String {
    fun x(v: Double) = if (v % 1.0 == 0.0) "${v.toInt()}×" else "%.1f×".format(v)
    val now = x(s.rate)
    return when {
        s.auto -> "auto $now · muted, sound is recorded"
        chosen > s.rate + 0.01 -> "$now of ${chosen}× (as fast as the site loads) · muted, sound is recorded"
        else -> "$now · muted, sound is recorded"
    }
}

private fun clock(sec: Double): String { val s = sec.toLong(); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/**
 * Brave's Request-OTR question: a normal tab is about to open a site where a visit itself may be sensitive
 * (abuse support and similar). A private tab leaves no history, cookies or cache behind.
 */
@Composable
internal fun OtrBar(url: String, onAnswer: (private: Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    androidx.compose.foundation.layout.Column(
        modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(20.dp)).background(colors.surfaceElevated)
            .border(1.dp, colors.imperialAmethyst.copy(alpha = 0.6f), RoundedCornerShape(20.dp)).padding(14.dp),
    ) {
        Text("Open this site privately?", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
        Text(
            "${UrlResolver.hostOf(url) ?: "This site"} is on Brave's list of sensitive sites. A private tab keeps it out of your history and wipes its cookies when closed.",
            style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BarButton("Continue here", { onAnswer(false) }, modifier = Modifier.weight(1f))
            BarButton("Open privately", { onAnswer(true) }, primary = true, modifier = Modifier.weight(1f))
        }
    }
}
