@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.kaivoflow.feature.rpa.designer

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.kaivoflow.feature.rpa.RunUi
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.run.RunState

@Composable
internal fun ToolbarButton(icon: ImageVector, label: String, primary: Boolean = false, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    val bg = when { !enabled -> Color.White.copy(alpha = 0.04f); primary -> c.royalGold; else -> Color.White.copy(alpha = 0.08f) }
    val fg = when { !enabled -> c.inkMuted.copy(alpha = 0.5f); primary -> Color.Black; danger -> c.velvetRose; else -> c.inkPrimary }
    Row(
        Modifier.height(38.dp).clip(RoundedCornerShape(19.dp)).background(bg)
            .border(1.dp, if (primary && enabled) Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.5f), Color.Transparent)) else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.05f))), RoundedCornerShape(19.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, softWrap = false)
    }
}
@Composable
internal fun StatusBar(run: RunUi, actions: Int, errors: Int, onErrors: () -> Unit) {
    val c = KaivoTheme.colors
    val state = run.state
    val error = run.error
    val finishedMs = run.finishedInMs
    val pc = run.pc
    val (label, color) = when {
        run.waitingMs != null && !run.state.isEnded -> "Waiting ${formatSeconds(run.waitingMs)} at step ${pc + 1}" to c.royalGold
        run.safeStopRequested && !run.state.isEnded -> "Safe stop requested · press Stop again to end now" to c.statusWarning
        else -> statusOf(state, pc, finishedMs, error)
    }
    Row(Modifier.fillMaxWidth().background(c.surfaceAtelier).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(label, color = if (state == RunState.Failed) c.statusError else c.inkSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).clickable(enabled = state == RunState.Failed, onClick = onErrors))
        Text("$actions action${if (actions == 1) "" else "s"}", color = c.inkMuted, fontSize = 12.sp)
        if (errors > 0) {
            Spacer(Modifier.width(10.dp))
            Text("$errors error${if (errors == 1) "" else "s"}", color = c.statusError, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable(onClick = onErrors))
        }
    }
}
private fun formatSeconds(ms: Long): String = if (ms % 1000 == 0L) "${ms / 1000} s" else "${"%.1f".format(ms / 1000.0)} s"
@Composable
private fun statusOf(state: RunState, pc: Int, finishedMs: Long?, error: String?): Pair<String, Color> {
    val c = KaivoTheme.colors
    return when (state) {
        RunState.Ready -> "Ready" to c.statusSuccess
        RunState.Running -> "Running step ${pc + 1}" to c.royalGold
        RunState.Stepping -> "Stepping" to c.royalGold
        RunState.Paused -> "Paused at step ${pc + 1}" to c.statusWarning
        RunState.Stopping, RunState.Stopped -> "Stopped" to c.inkSecondary
        RunState.Finished -> "Finished" + (finishedMs?.let { " in ${"%.1f".format(it / 1000.0)} s" } ?: "") to c.statusSuccess
        RunState.Failed -> "Failed: ${error ?: ""}" to c.statusError
    }
}
@Composable
internal fun Dock(open: Pane?, variableCount: Int, issueCount: Int, onPick: (Pane) -> Unit) {
    val c = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().height(60.dp).background(c.surfaceAtelier)
            .drawBehind { drawLine(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.22f), Color.Transparent)), Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pane.entries.forEach { p ->
            val on = open == p
            val badge = when (p) { Pane.Variables -> variableCount.takeIf { it > 0 }; Pane.Errors -> issueCount.takeIf { it > 0 }; else -> null }
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp))
                    .then(if (on) Modifier.background(Brush.verticalGradient(listOf(c.royalGold.copy(alpha = 0.18f), c.royalGold.copy(alpha = 0.05f)))) else Modifier)
                    .clickable { onPick(p) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Box {
                    Icon(if (p == Pane.Variables) Icons.Rounded.Layers else p.icon, p.label, tint = if (on) c.royalGold else c.inkSecondary, modifier = Modifier.size(22.dp))
                    if (badge != null) Text("$badge", color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-4).dp).clip(CircleShape).background(if (p == Pane.Errors) c.statusError else c.royalGold).padding(horizontal = 4.dp))
                }
                Text(p.label, color = if (on) c.royalGold else c.inkMuted, fontSize = 10.sp, maxLines = 1)
            }
        }
    }
}
@Composable
internal fun NameDialog(title: String, label: String, initial: String, numeric: Boolean = false, problem: (String) -> String? = { null }, onDone: (String?) -> Unit) {
    val c = KaivoTheme.colors
    // The old name starts selected, so typing replaces it; the box has the keyboard straight away.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val text = field.text
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { focus.requestFocus() }
    // Shown as soon as something is typed (an empty box just keeps OK off).
    val why = problem(text).takeIf { text.isNotBlank() }
    val ok = text.isNotBlank() && problem(text) == null
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(null) },
        containerColor = c.surfaceElevated,
        title = { Text(title, color = c.inkPrimary, fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = field, onValueChange = { field = it }, singleLine = true, label = { Text(label) },
                modifier = Modifier.focusRequester(focus),
                isError = why != null,
                supportingText = why?.let { { Text(it, color = c.velvetRose) } },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = if (numeric) androidx.compose.ui.text.input.KeyboardType.Number else androidx.compose.ui.text.input.KeyboardType.Text),
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onDone(text) }, enabled = ok) { Text("OK", color = if (ok) c.royalGold else c.inkMuted, fontWeight = FontWeight.Bold) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { onDone(null) }) { Text("Cancel", color = c.inkSecondary) } },
    )
}
