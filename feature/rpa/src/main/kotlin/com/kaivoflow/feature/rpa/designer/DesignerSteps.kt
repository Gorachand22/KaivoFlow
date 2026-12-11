@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.kaivoflow.feature.rpa.designer

import com.kaivoflow.feature.rpa.ui.StepSummaryText
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.core.rpa.run.StepSummary
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.kaivoflow.core.rpa.actions.FlowActions
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.feature.rpa.ui.IconBadge
import com.kaivoflow.feature.rpa.ui.RoundIconButton
import com.kaivoflow.feature.rpa.ui.groupAccent

/**
 * The picture of the element a step works on (recorded or picked, with its red box), so the list shows at a
 * glance where each step taps, types or reads; the action's icon sits on its corner.
 */
@Composable
private fun StepPicture(path: String, icon: String, accent: Color, disabled: Boolean) {
    val c = KaivoTheme.colors
    val bmp by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
                android.graphics.BitmapFactory.decodeFile(path, o)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(52.dp, 40.dp)) {
        Box(Modifier.size(48.dp, 36.dp).clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(10.dp))) {
            bmp?.let { androidx.compose.foundation.Image(it, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, alpha = if (disabled) 0.4f else 1f, modifier = Modifier.fillMaxSize()) }
        }
        Box(Modifier.align(Alignment.BottomEnd).size(20.dp).clip(CircleShape).background(Color(0xFF15131F)).border(1.dp, accent.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(com.kaivoflow.core.design.KaivoIcons.icon(icon), null, tint = if (disabled) c.inkMuted else accent, modifier = Modifier.size(12.dp))
        }
    }
}
@Composable
internal fun DropLine() {
    val c = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(c.royalGold))
        Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(c.royalGold))
    }
}
@Composable
internal fun EmptyWorkspace(dragging: Boolean, onOpenActions: () -> Unit) {
    val c = KaivoTheme.colors
    val pulse by rememberInfiniteTransition(label = "empty").animateFloat(0.6f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "p")
    Column(Modifier.fillMaxSize().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(
            Modifier.size(84.dp).graphicsLayer { scaleX = if (dragging) pulse else 1f; scaleY = if (dragging) pulse else 1f }
                .clip(RoundedCornerShape(26.dp))
                .background(Brush.linearGradient(listOf(c.royalGold.copy(alpha = 0.25f), c.imperialAmethyst.copy(alpha = 0.18f)))),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.PlayCircle, null, tint = c.royalGold, modifier = Modifier.size(42.dp)) }
        Spacer(Modifier.height(16.dp))
        Text(if (dragging) "Drop it here" else "You don't have any actions here yet", style = MaterialTheme.typography.titleMedium, color = c.inkPrimary, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text("Hold an action in the Actions pane and drag it here, or tap it to add it.", color = c.inkSecondary, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        if (!dragging) Row(Modifier.clip(RoundedCornerShape(50)).background(c.royalGold).clickable(onClick = onOpenActions).padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Add, null, tint = Color.Black)
            Spacer(Modifier.width(6.dp))
            Text("Add an action", color = Color.Black, fontWeight = FontWeight.Bold)
        }
    }
}
@Composable
internal fun StepRow(
    index: Int, step: RpaStep, depth: Int, picture: String, collapsed: Boolean?, onToggleCollapse: () -> Unit, selected: Boolean, breakpoint: Boolean, current: Boolean, paused: Boolean, failed: Boolean, issue: String?,
    beingMoved: Boolean, menuOpen: Boolean,
    onClick: () -> Unit, onDoubleClick: () -> Unit, onToggleBreakpoint: () -> Unit, onMenu: () -> Unit, onMenuDismiss: () -> Unit,
    onEdit: () -> Unit, onTest: () -> Unit, onRunFromHere: () -> Unit, onRepair: (() -> Unit)?, onToggleDisabled: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit,
    onBounds: (androidx.compose.ui.geometry.Rect) -> Unit,
    onDragStart: (Offset) -> Unit, onDrag: (Offset) -> Unit, onDragEnd: () -> Unit, onDragCancel: () -> Unit,
) {
    val c = KaivoTheme.colors
    val spec = RpaCatalog.spec(step.action)
    val accent = groupAccent(spec?.group)
    var bounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    val glow by rememberInfiniteTransition(label = "run").animateFloat(0.25f, 0.7f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "g")
    val border by animateColorAsState(
        when { failed -> c.statusError; current -> c.royalGold; selected -> c.royalGold.copy(alpha = 0.6f); else -> c.hairline }, label = "b",
    )
    val role = spec?.block ?: BlockRole.None
    // End, Else, Default case, Exit loop and Next loop have nothing to show but their name: a compact row.
    val compact = spec != null && spec.params.isEmpty() && spec.outputs.isEmpty() && role != BlockRole.None
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 8.dp, vertical = if (compact) 2.dp else 3.dp).alpha(if (beingMoved) 0.35f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Number gutter: tap for a breakpoint (red dot).
        Box(Modifier.width(40.dp).heightIn(min = if (compact) 36.dp else 48.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onToggleBreakpoint), contentAlignment = Alignment.Center) {
            if (breakpoint) Box(Modifier.size(22.dp).clip(CircleShape).background(c.statusError), contentAlignment = Alignment.Center) {
                Text("${index + 1}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            } else Text("${index + 1}", color = if (current) c.royalGold else c.inkMuted, fontSize = 13.sp, fontWeight = if (current) FontWeight.Bold else FontWeight.Normal)
            if (current) Text("▶", color = c.royalGold, fontSize = 10.sp, modifier = Modifier.align(Alignment.CenterStart))
            if (issue != null && !breakpoint) Box(Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 2.dp).size(15.dp).clip(CircleShape).background(c.statusError), contentAlignment = Alignment.Center) {
                Text("!", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (depth > 0) BlockGuides(depth)
        Row(
            Modifier.weight(1f)
                .onGloballyPositioned { bounds = it.boundsInRoot(); onBounds(bounds) }
                .graphicsLayer { if (current && !paused) shadowElevation = 6f }
                .clip(RoundedCornerShape(if (compact) 12.dp else 16.dp))
                .then(when {
                    current -> Modifier.background(c.royalGold.copy(alpha = if (paused) 0.14f else glow * 0.3f))
                    failed -> Modifier.background(c.statusError.copy(alpha = 0.12f))
                    // Glass: lighter at the top, like light falling on it.
                    else -> Modifier.background(Brush.verticalGradient(listOf(Color.White.copy(alpha = if (compact) 0.06f else 0.10f), Color.White.copy(alpha = if (compact) 0.02f else 0.035f))))
                })
                .border(if (current || failed || selected || issue != null) 1.5.dp else 1.dp, if (issue != null && !current && !failed) c.statusError.copy(alpha = 0.7f) else border, RoundedCornerShape(if (compact) 12.dp else 16.dp))
                .pointerInput(step.id, index) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { o -> onDragStart(bounds.topLeft + o) },
                        onDrag = { ch, amount -> ch.consume(); onDrag(amount) },
                        onDragEnd = onDragEnd, onDragCancel = onDragCancel,
                    )
                }
                .combinedClickable(onClick = onClick, onDoubleClick = onDoubleClick)
                .then(regionColor(step.params["Color"]).takeIf { role == BlockRole.Region || role == BlockRole.EndRegion }?.let { stripe ->
                    Modifier.drawBehind { drawRect(stripe, size = androidx.compose.ui.geometry.Size(4.dp.toPx(), size.height)) }
                } ?: Modifier)
                .padding(start = 10.dp, top = if (compact) 2.dp else 9.dp, bottom = if (compact) 2.dp else 9.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (collapsed != null) {
                val turn by animateFloatAsState(if (collapsed) 0f else 90f, label = "region")
                Icon(Icons.Rounded.ChevronRight, if (collapsed) "Expand region" else "Collapse region", tint = regionColor(step.params["Color"]) ?: c.inkSecondary,
                    modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onToggleCollapse).padding(4.dp).rotate(turn))
            } else if (picture.isNotBlank() && !compact) StepPicture(picture, spec?.icon ?: "touch", accent, step.disabled)
            else IconBadge(spec?.icon ?: "error", if (step.disabled) c.inkMuted else accent, if (compact) 26 else 32)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(spec?.name ?: step.action, style = RpaType.bodyStrong, color = if (step.disabled) c.inkMuted else c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (step.disabled) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.VisibilityOff, "Disabled", tint = c.inkMuted, modifier = Modifier.size(14.dp)) }
                    if (!step.onError.isDefault) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.Shield, "Has On error handling", tint = c.statusWarning, modifier = Modifier.size(14.dp)) }
                }
                if (step.action == FlowActions.comment.spec.id) {
                    // Comments read as notes, not as actions.
                    Text(step.params["Comment"].orEmpty().ifBlank { "Empty comment" }, style = RpaType.secondary, color = c.statusSuccess.copy(alpha = if (step.disabled) 0.45f else 0.9f),
                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, maxLines = 4, overflow = TextOverflow.Ellipsis)
                } else if (!compact) {
                    Spacer(Modifier.height(2.dp))
                    val parts = remember(step) { StepSummary.parts(step) }
                    StepSummaryText(parts, style = RpaType.secondary, maxLines = 2, dim = step.disabled)
                }
                if (step.note.isNotBlank()) Text(step.note, style = RpaType.caption, color = c.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                if (issue != null) Text(issue, style = RpaType.caption, color = c.statusError, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            Box {
                RoundIconButton(Icons.Rounded.MoreVert, "Step actions", onMenu, size = 36)
                NearMenu(menuOpen, onMenuDismiss) {
                    val wholeBlock = role.opensBlock || role == BlockRole.End || role == BlockRole.Region || role == BlockRole.EndRegion
                    if (spec?.params?.isNotEmpty() == true || spec?.outputs?.isNotEmpty() == true) DropdownMenuItem(text = { Text(if (role == BlockRole.Region) "Rename region" else "Edit") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = onEdit)
                    if (spec?.isTestable == true) {
                        DropdownMenuItem(text = { Text("Test this step") }, leadingIcon = { Icon(Icons.Rounded.Science, null) }, onClick = onTest)
                    }
                    DropdownMenuItem(text = { Text("Run from here") }, leadingIcon = { Icon(Icons.Rounded.PlayArrow, null) }, onClick = onRunFromHere)
                    if (onRepair != null) DropdownMenuItem(text = { Text("Repair element") }, leadingIcon = { Icon(Icons.Rounded.Build, null) }, onClick = onRepair)
                    DropdownMenuItem(text = { Text((if (step.disabled) "Enable " else "Disable ") + if (wholeBlock) "block" else "action") }, leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null) }, onClick = onToggleDisabled)
                    DropdownMenuItem(text = { Text(if (wholeBlock) "Duplicate block" else "Duplicate") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = onDuplicate)
                    DropdownMenuItem(text = { Text(if (wholeBlock) "Delete block" else "Delete", color = c.velvetRose) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = c.velvetRose) }, onClick = onDelete)
                }
            }
        }
    }
}
/** region colours (Region's "Color"); null for the default. */
private fun regionColor(key: String?): Color? = when (key) {
    "DarkOrange" -> Color(0xFFCA5010); "Peach" -> Color(0xFFF7A57A); "Brass" -> Color(0xFFB19C3D); "Lime" -> Color(0xFF8CBD18)
    "Seafoam" -> Color(0xFF4FB79A); "RoyalBlue" -> Color(0xFF4F6BED); "Lavender" -> Color(0xFFA28BD9); "DarkBrown" -> Color(0xFF8E562E)
    "Beige" -> Color(0xFFD8C7A6); "Silver" -> Color(0xFFA8ABAF)
    else -> null
}
/** Vertical guide lines that show which block a step belongs to (one per nesting level). */
@Composable
private fun BlockGuides(depth: Int) {
    val line = KaivoTheme.colors.royalGold.copy(alpha = 0.28f)
    Box(Modifier.width((depth * GUIDE_STEP).dp).fillMaxHeight().drawBehind {
        val step = GUIDE_STEP.dp.toPx()
        val w = 1.5.dp.toPx()
        repeat(depth) { level -> val x = step * level + step / 2; drawLine(line, Offset(x, 0f), Offset(x, size.height), strokeWidth = w) }
    })
}

private const val GUIDE_STEP = 16

/**
 * A menu that opens next to its button and stays beside its row: below the button when it fits, otherwise moved up
 * only as far as needed (the stock menu jumps to the top of the screen and hides the row it belongs to).
 */
@Composable
internal fun NearMenu(open: Boolean, onDismiss: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    if (!open) return
    val c = KaivoTheme.colors
    val margin = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
    val place = remember(margin) {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize): androidx.compose.ui.unit.IntOffset {
                val x = (anchorBounds.right - popupContentSize.width).coerceIn(margin, maxOf(margin, windowSize.width - popupContentSize.width - margin))
                val y = minOf(anchorBounds.bottom, windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin)
                return androidx.compose.ui.unit.IntOffset(x, y)
            }
        }
    }
    androidx.compose.ui.window.Popup(popupPositionProvider = place, onDismissRequest = onDismiss, properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
        androidx.compose.material3.Surface(shape = RoundedCornerShape(12.dp), color = c.surfaceElevated, shadowElevation = 8.dp, tonalElevation = 0.dp) {
            Column(Modifier.width(IntrinsicSize.Max).padding(vertical = 6.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()), content = content)
        }
    }
}

