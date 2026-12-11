package com.kaivoflow.feature.browser.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.HistoryEntry
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.PageState
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The browser's top bar: tab counter, address pill, captured-files badge and menu.
 *
 * The pill shows the host while browsing and turns into a full editor when tapped, with suggestions from
 * bookmarks and history. Swiping the pill sideways switches tabs.
 */
@Composable
internal fun AddressBar(
    page: PageState,
    tabCount: Int,
    incognito: Boolean,
    captureCount: Int,
    capturePulse: Int,
    pulseEnabled: Boolean,
    selectOnFocus: Boolean,
    swipeToSwitch: Boolean,
    focusRequest: Int,
    suggest: (String) -> List<HistoryEntry>,
    onSubmit: (String) -> Unit,
    onOpenTabs: () -> Unit,
    onNewTab: () -> Unit,
    onOpenCaptured: () -> Unit,
    onOpenMenu: () -> Unit,
    onReloadOrStop: () -> Unit,
    onSwipeTab: (Int) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onOpenSite: () -> Unit = {},
) {
    val colors = KaivoTheme.colors
    var focused by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // The text field exists only while editing. A focusable field that is always present gets focus handed
    // back to it by Compose whenever the WebView releases focus, which reopened the keyboard after every page load.
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(focusRequest) { if (focusRequest > 0) editing = true }
    LaunchedEffect(editing) {
        if (editing) runCatching { focusRequester.requestFocus() }
        else if (focused) { focused = false; onFocusChange(false) }
    }

    val accent = if (incognito) colors.imperialAmethyst else colors.royalGold

    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(colors.surfaceAtelier, colors.canvasVoid)))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedVisibility(visible = !focused, enter = fadeIn() + scaleIn(initialScale = 0.8f), exit = fadeOut() + scaleOut(targetScale = 0.8f)) {
                TabCounter(tabCount, incognito, onClick = onOpenTabs, onLongClick = onNewTab)
            }
            Spacer(Modifier.width(6.dp))

            // Address pill
            val pillBorder by animateColorAsState(if (focused) accent else colors.hairline, label = "pill-border")
            var dragTotal by remember { mutableStateOf(0f) }
            Row(
                Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(23.dp))
                    .background(if (incognito) colors.imperialAmethyst.copy(alpha = 0.14f) else colors.surfaceCard)
                    .border(1.dp, pillBorder, RoundedCornerShape(23.dp))
                    .then(
                        if (swipeToSwitch && !focused) Modifier.pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragTotal = 0f },
                                onDragEnd = { if (abs(dragTotal) > 120f) onSwipeTab(if (dragTotal < 0) 1 else -1); dragTotal = 0f },
                                onHorizontalDrag = { _, delta -> dragTotal += delta },
                            )
                        } else Modifier
                    )
                    .clickable(enabled = !focused) { editing = true }
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val leading = when {
                    focused -> Icons.Rounded.Search
                    page.isStartPage -> Icons.Rounded.Search
                    page.secure -> Icons.Rounded.Lock
                    else -> Icons.Rounded.LockOpen
                }
                val leadingTint = when {
                    focused || page.isStartPage -> colors.inkSecondary
                    page.secure -> colors.statusSuccess
                    else -> colors.statusWarning
                }
                // The lock opens the site panel (blocked count, permissions, per-site settings).
                Box(
                    Modifier.size(30.dp).clip(CircleShape).then(if (!focused && !page.isStartPage) Modifier.clickable(onClick = onOpenSite) else Modifier),
                    contentAlignment = Alignment.Center,
                ) { Icon(leading, "Site settings", tint = leadingTint, modifier = Modifier.size(18.dp)) }
                Spacer(Modifier.width(2.dp))
                Box(Modifier.weight(1f)) {
                    if (!editing) {
                        val shown = displayText(page)
                        Text(
                            shown.ifEmpty { if (incognito) "Private search or address" else "Search or type a web address" },
                            color = if (shown.isEmpty()) colors.inkMuted else colors.inkPrimary,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else BasicTextField(
                        value = field,
                        onValueChange = { field = it },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.inkPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onGo = {
                            val text = field.text
                            focusManager.clearFocus()
                            keyboard?.hide()
                            editing = false
                            if (text.isNotBlank()) onSubmit(text)
                        }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onFocusChanged { state ->
                                if (state.isFocused != focused) {
                                    focused = state.isFocused
                                    onFocusChange(focused)
                                    if (focused) {
                                        val text = if (page.isStartPage) "" else page.url
                                        field = TextFieldValue(text, if (selectOnFocus) TextRange(0, text.length) else TextRange(text.length))
                                    } else {
                                        editing = false
                                    }
                                }
                            },
                    )
                }
                if (focused) {
                    if (field.text.isNotEmpty()) BrowserIconButton(Icons.Rounded.Close, "Clear", { field = TextFieldValue("") }, size = 38, tint = colors.inkSecondary)
                } else if (!page.isStartPage) {
                    ReloadButton(page.loading, onReloadOrStop)
                }
            }

            AnimatedVisibility(visible = !focused, enter = fadeIn(), exit = fadeOut()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(2.dp))
                    CaptureBadge(captureCount, capturePulse, pulseEnabled, onOpenCaptured)
                    BrowserIconButton(Icons.Rounded.MoreVert, "Browser menu", onOpenMenu)
                }
            }
            if (focused) {
                Text(
                    "Cancel",
                    color = accent,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { focusManager.clearFocus(); keyboard?.hide(); editing = false }.padding(horizontal = 10.dp, vertical = 10.dp),
                )
            }
        }

        // Suggestions while typing
        val suggestions = if (focused) suggest(field.text) else emptyList()
        AnimatedVisibility(visible = focused && (suggestions.isNotEmpty() || field.text.isNotBlank()), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(top = 6.dp).clip(RoundedCornerShape(18.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(18.dp))) {
                if (field.text.isNotBlank()) {
                    SuggestionRow(Icons.Rounded.Search, field.text, "Search or go", accent) {
                        val text = field.text; focusManager.clearFocus(); keyboard?.hide(); editing = false; onSubmit(text)
                    }
                }
                suggestions.forEach { s ->
                    SuggestionRow(Icons.Rounded.History, s.title.ifBlank { s.url }, UrlResolver.hostOf(s.url) ?: s.url, colors.inkSecondary) {
                        focusManager.clearFocus(); keyboard?.hide(); editing = false; onSubmit(s.url)
                    }
                }
            }
        }
    }
}

private fun displayText(page: PageState): String = when {
    page.isStartPage -> ""
    else -> UrlResolver.hostOf(page.url)?.let { host -> host + page.url.substringAfter(host, "").substringBefore('?').takeIf { it.length in 2..40 }.orEmpty() } ?: page.url
}

@Composable
private fun SuggestionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, tint: Color, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = colors.inkMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ArrowOutward, null, tint = colors.inkMuted, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun TabCounter(count: Int, incognito: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = KaivoTheme.colors
    val accent = if (incognito) colors.imperialAmethyst else colors.inkPrimary
    val interaction = remember { MutableInteractionSource() }
    val bump = remember { Animatable(1f) }
    LaunchedEffect(count) {
        bump.snapTo(1.18f)
        bump.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = 500f))
    }
    Box(
        Modifier
            .size(44.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(interactionSource = interaction, indication = androidx.compose.foundation.LocalIndication.current, onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.scale(bump.value).size(28.dp).border(2.dp, accent, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (count > 99) ":D" else count.toString(), color = accent, fontSize = if (count > 9) 11.sp else 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ReloadButton(loading: Boolean, onClick: () -> Unit) {
    val rotation by animateFloatAsState(if (loading) 90f else 0f, tween(260, easing = FastOutSlowInEasing), label = "reload")
    BrowserIconButton(
        if (loading) Icons.Rounded.Close else Icons.Rounded.Refresh,
        if (loading) "Stop" else "Reload",
        onClick,
        size = 38,
        tint = KaivoTheme.colors.inkSecondary,
        modifier = Modifier.drawBehind { }.scale(1f + rotation / 900f),
    )
}

/** Download icon with a live count. Pops and glows each time something new is found on the page. */
@Composable
private fun CaptureBadge(count: Int, pulse: Int, pulseEnabled: Boolean, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    val scale = remember { Animatable(1f) }
    val glow = remember { Animatable(0f) }
    val animate = pulseEnabled && KaivoTheme.motionPolicy.animationsEnabled
    LaunchedEffect(pulse) {
        if (pulse == 0 || !animate) return@LaunchedEffect
        scale.snapTo(1.25f)
        glow.snapTo(1f)
        kotlinx.coroutines.coroutineScope {
            launch { scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = 400f)) }
            launch { glow.animateTo(0f, tween(900)) }
        }
    }
    val tint = if (count > 0) colors.royalGold else colors.inkPrimary
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(40.dp).drawBehind {
                if (glow.value > 0f) drawRoundRect(colors.royalGold.copy(alpha = 0.35f * glow.value), cornerRadius = CornerRadius(size.minDimension / 2))
            }
        )
        BrowserIconButton(Icons.Rounded.Download, "Files found on this page", onClick, tint = tint, modifier = Modifier.scale(scale.value))
        AnimatedVisibility(
            visible = count > 0,
            enter = scaleIn(spring(dampingRatio = 0.5f)) + fadeIn(),
            exit = scaleOut() + fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd).offset(x = (-2).dp, y = 4.dp),
        ) {
            Box(
                Modifier.clip(CircleShape).background(colors.velvetRose).padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (count > 99) "99+" else count.toString(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Thin animated progress line under the bar. Fades away when the page finishes. */
@Composable
internal fun PageProgress(progress: Int, loading: Boolean, incognito: Boolean) {
    val colors = KaivoTheme.colors
    val animated by animateFloatAsState((progress.coerceIn(0, 100)) / 100f, tween(220), label = "progress")
    val alpha by animateFloatAsState(if (loading) 1f else 0f, tween(if (loading) 120 else 500), label = "progress-alpha")
    val accent = if (incognito) colors.imperialAmethyst else colors.royalGold
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .drawBehind {
                if (alpha > 0f) {
                    drawRect(
                        brush = Brush.horizontalGradient(listOf(accent.copy(alpha = 0.4f * alpha), accent.copy(alpha = alpha), colors.velvetRose.copy(alpha = alpha))),
                        size = size.copy(width = size.width * animated),
                    )
                }
            }
    )
}

/** Small shield chip that appears in the bar when ads were blocked on this page. */
@Composable
internal fun BlockedChip(count: Int, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    AnimatedVisibility(count > 0, enter = fadeIn() + scaleIn(), exit = fadeOut(), modifier = modifier) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(colors.statusSuccess.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Rounded.Shield, null, tint = colors.statusSuccess, modifier = Modifier.size(12.dp))
            Text("$count blocked", color = colors.statusSuccess, fontSize = 11.sp)
        }
    }
}

@Composable
internal fun Favicon(page: PageState?, label: String, size: Int = 20) {
    val icon = page?.favicon
    if (icon != null) {
        Image(icon.asImageBitmap(), null, modifier = Modifier.size(size.dp).clip(RoundedCornerShape((size / 4).dp)))
    } else {
        LetterTile(label, size = size)
    }
}
