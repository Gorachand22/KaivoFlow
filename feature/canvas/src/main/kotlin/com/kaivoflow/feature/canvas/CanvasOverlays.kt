package com.kaivoflow.feature.canvas

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.AnimatedCounter
import com.kaivoflow.core.design.BadgeKind
import com.kaivoflow.core.design.SuccessCheck
import com.kaivoflow.core.design.rememberKaivoHaptics
import com.kaivoflow.core.design.rememberShakeState
import com.kaivoflow.core.design.shake
import com.kaivoflow.core.design.GlassPill
import com.kaivoflow.core.design.GoldButton
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.StatusBadge
import com.kaivoflow.core.model.FlowGroup
import com.kaivoflow.core.model.StickyNote
import com.kaivoflow.feature.canvas.layout.Rect2
import com.kaivoflow.feature.canvas.layout.StepLayout
import com.kaivoflow.feature.canvas.render.jewelToneColor

/**
 * Floating HUD shown while a Run is in flight: progress, elapsed time, current Step, Cancel.
 * Glass, one-handed, thumb-reachable — never a dialog that blocks the canvas.
 */
@Composable
fun RunHud(
    run: RunUiState,
    flowName: String,
    onCancel: () -> Unit,
    onOpenHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KaivoTheme.colors
    val policy = KaivoTheme.motionPolicy
    val progress by animateFloatAsState(run.progress, label = "runProgress")
    val haptics = rememberKaivoHaptics()
    val shake = rememberShakeState()
    // Finish moment: confirm on success, reject plus shake on failure. Fires once per finished Run.
    LaunchedEffect(run.runId, run.isRunning, run.status) {
        if (run.runId == null || run.isRunning) return@LaunchedEffect
        when (run.status) {
            com.kaivoflow.core.model.RunStatus.Succeeded -> haptics.confirm()
            com.kaivoflow.core.model.RunStatus.Failed -> {
                haptics.reject()
                shake.shake(policy)
            }
            else -> Unit
        }
    }

    Box(modifier.shake(shake)) {
        GlassPill {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (run.isRunning) {
                    CircularProgressIndicator(
                        color = colors.royalGold,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                } else if (run.status == com.kaivoflow.core.model.RunStatus.Succeeded) {
                    SuccessCheck(diameter = 18.dp, color = colors.statusSuccess)
                } else {
                    Icon(
                        imageVector = KaivoIcons.icon(
                            when (run.status) {
                                com.kaivoflow.core.model.RunStatus.Failed -> "error"
                                else -> "info"
                            }
                        ),
                        contentDescription = null,
                        tint = when (run.status) {
                            com.kaivoflow.core.model.RunStatus.Failed -> colors.statusError
                            else -> colors.inkSecondary
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = if (run.isRunning) flowName else statusText(run),
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (run.isRunning) {
                        Row {
                            // Ticker on the percentage; elapsed time is read once per recomposition.
                            AnimatedCounter(
                                value = (progress * 100).toInt(),
                                style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                                format = { "$it%" },
                            )
                            Text(
                                text = " • ${run.elapsedMs / 1000}s",
                                style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                            )
                        }
                    } else {
                        Text(
                            text = "${run.elapsedMs / 1000}s • ${run.completedSteps}/${run.totalSteps} Steps",
                            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                            color = colors.inkSecondary,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier
                        .clip(CircleShape)
                        .clickable { if (run.isRunning) onCancel() else onOpenHistory() }
                        .padding(8.dp),
                ) {
                    Icon(
                        imageVector = KaivoIcons.icon(if (run.isRunning) "close" else "history"),
                        contentDescription = if (run.isRunning) "Stop this Run" else "Open Run history",
                        tint = if (run.isRunning) colors.statusError else colors.inkSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

private fun statusText(run: RunUiState): String = when (run.status) {
    com.kaivoflow.core.model.RunStatus.Succeeded -> "Run finished"
    com.kaivoflow.core.model.RunStatus.PartialSuccess -> "Finished with warnings"
    com.kaivoflow.core.model.RunStatus.Failed -> "Run failed"
    com.kaivoflow.core.model.RunStatus.Canceled -> "Run stopped"
    else -> "Ready"
}

/**
 * Translucent interactive minimap radar. Drawn in one Canvas from the same layout data as the canvas.
 * Direct tap-to-jump navigates precisely to the tapped canvas location.
 */
@Composable
fun Minimap(
    layouts: Collection<StepLayout>,
    notes: Collection<StickyNote> = emptyList(),
    activeStepId: String?,
    visible: Rect2,
    onJump: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KaivoTheme.colors
    if (layouts.isEmpty() && notes.isEmpty()) return
    val bounds = com.kaivoflow.feature.canvas.layout.CanvasGeometry.contentBounds(layouts, notes)
    if (bounds.width <= 0f || bounds.height <= 0f) return

    val density = LocalDensity.current.density
    Box(
        modifier
            .size(width = 100.dp, height = 132.dp)
            .clip(KaivoShapes.chip)
            .background(colors.surfaceGlass)
            .border(1.dp, colors.hairline, KaivoShapes.chip)
            .pointerInput(bounds) {
                detectTapGestures { offset ->
                    val pad = 6f * density
                    val effectiveW = (size.width - pad * 2).coerceAtLeast(1f)
                    val effectiveH = (size.height - pad * 2).coerceAtLeast(1f)
                    val scale = minOf(effectiveW / bounds.width, effectiveH / bounds.height)
                    val worldX = bounds.left + (offset.x - pad) / scale
                    val worldY = bounds.top + (offset.y - pad) / scale
                    onJump(worldX, worldY)
                }
            },
    ) {
        Canvas(Modifier.padding(6.dp)) {
            val scale = minOf(size.width / bounds.width, size.height / bounds.height)
            fun mapX(x: Float) = (x - bounds.left) * scale
            fun mapY(y: Float) = (y - bounds.top) * scale

            // Draw notes on radar
            notes.forEach { note ->
                drawRoundRect(
                    color = colors.royalGold.copy(alpha = 0.35f),
                    topLeft = Offset(mapX(note.x), mapY(note.y)),
                    size = Size(
                        (note.width * scale).coerceAtLeast(3f),
                        (note.height * scale).coerceAtLeast(3f),
                    ),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.5f * density),
                )
            }

            // Draw steps on radar
            layouts.forEach { layout ->
                drawRoundRect(
                    color = if (layout.id == activeStepId) colors.royalGold else colors.inkMuted.copy(alpha = 0.6f),
                    topLeft = Offset(mapX(layout.topLeft.x), mapY(layout.topLeft.y)),
                    size = Size(
                        (layout.size.width * scale).coerceAtLeast(3f),
                        (layout.size.height * scale).coerceAtLeast(3f),
                    ),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f * density),
                )
            }

            // Draw viewport rectangle
            drawRect(
                color = colors.royalGold.copy(alpha = 0.75f),
                topLeft = Offset(mapX(visible.left), mapY(visible.top)),
                size = Size(visible.width * scale, visible.height * scale),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f * density),
            )
        }
    }
}

/**
 * Glass pill dock with Undo and Redo actions above the zoom dock.
 */
@Composable
fun CanvasUndoRedoDock(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KaivoTheme.colors
    GlassPill(modifier) {
        Column(
            Modifier.padding(vertical = 4.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Undo
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canUndo, onClick = onUndo)
                    .semantics { contentDescription = "Undo Canvas Change" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    KaivoIcons.icon("undo"),
                    contentDescription = "Undo",
                    tint = if (canUndo) colors.inkPrimary else colors.inkMuted.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp),
                )
            }

            // Redo
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canRedo, onClick = onRedo)
                    .semantics { contentDescription = "Redo Canvas Change" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    KaivoIcons.icon("redo"),
                    contentDescription = "Redo",
                    tint = if (canRedo) colors.inkPrimary else colors.inkMuted.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Sleek floating vertical glass dock providing quick zoom in, zoom out, 100% zoom reset,
 * and fit-to-screen actions for comfortable one-handed canvas navigation.
 */
@Composable
fun CanvasControlsDock(
    currentZoom: Float,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetZoom: () -> Unit,
    onFitToScreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KaivoTheme.colors
    GlassPill(modifier) {
        Column(
            Modifier.padding(vertical = 4.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Zoom In (+)
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onZoomIn)
                    .semantics { contentDescription = "Zoom In" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(KaivoIcons.icon("add"), contentDescription = "Zoom In", tint = colors.inkPrimary, modifier = Modifier.size(18.dp))
            }

            // Zoom Out (-)
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onZoomOut)
                    .semantics { contentDescription = "Zoom Out" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(KaivoIcons.icon("remove"), contentDescription = "Zoom Out", tint = colors.inkPrimary, modifier = Modifier.size(18.dp))
            }

            // Center / Fit to screen
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onFitToScreen)
                    .semantics { contentDescription = "Fit to Screen" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(KaivoIcons.icon("center"), contentDescription = "Fit to Screen", tint = colors.inkSecondary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * Dialog to rename a Step on the canvas.
 */
@Composable
fun StepRenameDialog(
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = KaivoTheme.colors
    var name by remember { mutableStateOf(initialName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        shape = KaivoShapes.stepCard,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(KaivoIcons.icon("edit"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Rename Step", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
            }
        },
        text = {
            Column {
                Text(
                    "Give this step a descriptive name that clarifies its role in your workflow.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    shape = KaivoShapes.chip,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.royalGold,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = colors.canvasVoid),
                shape = KaivoShapes.chip,
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = colors.inkSecondary),
            ) {
                Text("Cancel")
            }
        },
    )
}

/**
 * Dialog to disconnect / delete a stream edge between two nodes.
 */
@Composable
fun StreamDisconnectDialog(
    fromStepName: String,
    toStepName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = KaivoTheme.colors

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        shape = KaivoShapes.stepCard,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(KaivoIcons.icon("disconnect"), contentDescription = null, tint = colors.velvetRose, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Disconnect Stream", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
            }
        },
        text = {
            Text(
                "Remove the connection between '$fromStepName' and '$toStepName'? Data will no longer flow between these steps.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = colors.velvetRose, contentColor = Color.White),
                shape = KaivoShapes.chip,
            ) {
                Text("Disconnect")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = colors.inkSecondary),
            ) {
                Text("Cancel")
            }
        },
    )
}

/** Small validation banner: what is stopping the Flow from running. */
@Composable
fun ValidationBanner(
    message: String,
    onFix: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KaivoTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(KaivoShapes.chip)
            .background(colors.statusError.copy(alpha = 0.12f))
            .border(1.dp, colors.statusError.copy(alpha = 0.35f), KaivoShapes.chip)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(KaivoIcons.icon("error"), null, tint = colors.statusError, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            message,
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            color = colors.inkPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.clip(CircleShape).clickable(onClick = onFix).padding(6.dp)) {
            Text("Fix", style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.statusError)
        }
    }
}

/** Empty canvas hint, shown when a Flow has no Steps at all and the prompt card is dismissed. */
@Composable
fun EmptyCanvasHint(onAddStep: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    Column(modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(KaivoIcons.icon("bolt"), null, tint = colors.inkMuted, modifier = Modifier.size(32.dp))
        Spacer(Modifier.height(12.dp))
        Text(
            "Tap + to add a Spark, then chain Steps below it.",
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )
        Spacer(Modifier.height(16.dp))
        GoldButton(text = "Add a Step", icon = "add", onClick = onAddStep)
    }
}

@Composable
fun FlowRenameDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(currentName) }
    val colors = KaivoTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceAtelier,
        title = {
            Text("Rename Flow", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
        },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Flow Name", color = colors.inkSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (name.isNotBlank()) onSave(name.trim())
                    onDismiss()
                },
            ) {
                Text("Save", color = colors.royalGold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.inkSecondary)
            }
        },
    )
}

@Composable
fun FlowInfoDialog(
    flowId: String,
    flowName: String,
    stepCount: Int,
    streamCount: Int,
    isActive: Boolean,
    lastSavedAt: Long?,
    onDismiss: () -> Unit,
    errorFlowId: String? = null,
    errorFlowChoices: List<com.kaivoflow.core.model.ParamOption> = emptyList(),
    onErrorFlowChange: (String?) -> Unit = {},
) {
    val colors = KaivoTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceAtelier,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(KaivoIcons.icon("info"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Flow Overview", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(flowName, style = androidx.compose.material3.MaterialTheme.typography.titleLarge, color = colors.inkPrimary)
                Spacer(Modifier.height(4.dp))
                InfoRow("Status", if (isActive) "Active (24/7 background worker)" else "Manual trigger only")
                InfoRow("Steps", "$stepCount nodes")
                InfoRow("Streams", "$streamCount connections")
                InfoRow("Storage", "Internal storage (files/flows/$flowId.json)")
                if (lastSavedAt != null) {
                    val date = java.text.SimpleDateFormat("dd MMM yyyy, HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(lastSavedAt))
                    InfoRow("Last Saved", date)
                }
                ErrorFlowPicker(errorFlowId, errorFlowChoices, onErrorFlowChange)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = colors.royalGold)
            }
        },
    )
}

/**
 * n8n's error workflow, one choice per Flow: which Flow runs when an automatic Run of this one fails. The chosen Flow should
 * start with "When a Flow fails"; it receives the error, the failed Step and the Run id.
 */
@Composable
private fun ErrorFlowPicker(
    selectedId: String?,
    choices: List<com.kaivoflow.core.model.ParamOption>,
    onChange: (String?) -> Unit,
) {
    val colors = KaivoTheme.colors
    var open by remember { mutableStateOf(false) }
    val selectedLabel = choices.firstOrNull { it.value == selectedId }?.label ?: if (selectedId == null) "None" else "A deleted Flow"
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(KaivoShapes.chip)
            .background(colors.surfaceElevated.copy(alpha = 0.6f))
            .padding(12.dp),
    ) {
        Text("If an automatic run fails", style = androidx.compose.material3.MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
        Text(
            "Run another Flow that starts with \"When a Flow fails\" to alert you or clean up. Manual runs never trigger it.",
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
        )
        Spacer(Modifier.height(8.dp))
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(KaivoShapes.chip)
                    .border(1.dp, colors.hairline, KaivoShapes.chip)
                    .clickable { open = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(KaivoIcons.icon("error"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(selectedLabel, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f))
                Icon(KaivoIcons.icon("unfoldMore"), contentDescription = null, tint = colors.inkMuted, modifier = Modifier.size(16.dp))
            }
            androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("None") }, onClick = { open = false; onChange(null) })
                choices.forEach { option ->
                    androidx.compose.material3.DropdownMenuItem(text = { Text(option.label) }, onClick = { open = false; onChange(option.value) })
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.inkMuted)
        Text(value, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
    }
}

@Composable
fun StickyNoteEditDialog(
    note: StickyNote,
    onDismiss: () -> Unit,
    onSave: (StickyNote) -> Unit,
    onDelete: () -> Unit,
) {
    var title by remember { mutableStateOf(note.title) }
    var content by remember { mutableStateOf(note.content) }
    var color by remember { mutableStateOf(note.color) }
    val colors = KaivoTheme.colors

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceAtelier,
        title = {
            Text("Edit Sticky Note", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text("Title", color = colors.inkSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    minLines = 3,
                    maxLines = 6,
                    label = { Text("Note Content", color = colors.inkSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Accent Tone", style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.inkMuted)
                ColorTonePicker(selected = color, onSelect = { color = it })
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(note.copy(title = title.trim(), content = content.trim(), color = color))
                },
            ) {
                Text("Save", color = colors.royalGold)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) {
                    Text("Delete", color = colors.statusError)
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            }
        },
    )
}

@Composable
fun FlowGroupEditDialog(
    group: FlowGroup,
    onDismiss: () -> Unit,
    onSave: (FlowGroup) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember { mutableStateOf(group.name) }
    var color by remember { mutableStateOf(group.color) }
    val colors = KaivoTheme.colors

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceAtelier,
        title = {
            Text("Edit Group", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Group Name", color = colors.inkSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Frame Tone", style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.inkMuted)
                ColorTonePicker(selected = color, onSelect = { color = it })
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(group.copy(name = name.trim(), color = color))
                },
            ) {
                Text("Save", color = colors.royalGold)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) {
                    Text("Ungroup", color = colors.statusError)
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            }
        },
    )
}

@Composable
fun CreateGroupDialog(
    steps: List<StepNodeUiModel>,
    onDismiss: () -> Unit,
    onCreate: (name: String, color: String, stepIds: List<String>) -> Unit,
) {
    var name by remember { mutableStateOf("New Group") }
    var color by remember { mutableStateOf("amber") }
    var selectedIds by remember { mutableStateOf(steps.map { it.id }.toSet()) }
    val colors = KaivoTheme.colors

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceAtelier,
        title = {
            Text("Create Step Group", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Group Name", color = colors.inkSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Frame Tone", style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.inkMuted)
                ColorTonePicker(selected = color, onSelect = { color = it })
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onCreate(name.trim(), color, selectedIds.toList())
                },
            ) {
                Text("Create", color = colors.royalGold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.inkSecondary)
            }
        },
    )
}

@Composable
private fun ColorTonePicker(selected: String, onSelect: (String) -> Unit) {
    val tones = listOf("amber", "amethyst", "emerald", "sapphire", "rose", "gold")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        tones.forEach { tone ->
            val toneColor = jewelToneColor(tone)
            val isSelected = selected.equals(tone, ignoreCase = true)
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(toneColor)
                    .border(if (isSelected) 2.5.dp else 1.dp, if (isSelected) Color.White else Color.Transparent, CircleShape)
                    .clickable { onSelect(tone) },
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(KaivoIcons.icon("check"), null, tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}
