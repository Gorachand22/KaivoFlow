package com.kaivoflow.feature.rpa.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoColorScheme
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.LocalKaivoColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The RPA studio's glass look. Inside [RpaGlass] every surface is frosted glass over a slow, soft glow of the
 * studio's jewel colours: cards and sheets let the colour through, edges catch the light, and text stays crisp
 * (secondary and muted inks are lifted for contrast on glass). Existing components pick it up through the
 * colour scheme; [glass] adds the lit edge to the surfaces that should stand out.
 */
@Composable
fun RpaGlass(content: @Composable () -> Unit) {
    val base = KaivoTheme.colors
    val glass = remember(base) { if (base.isDark) glassOf(base) else base }
    CompositionLocalProvider(LocalKaivoColors provides glass) {
        Box(Modifier.fillMaxSize().background(base.canvasVoid).glow(base)) { content() }
    }
}

/** The dark scheme as glass: see-through surfaces, brighter edges, readable inks. */
private fun glassOf(c: KaivoColorScheme) = c.copy(
    canvasVoid = Color(0x990A0912),
    surfaceAtelier = Color(0xFF110F1C),
    surfaceCard = Color(0x17FFFFFF),
    surfaceGlass = Color(0x24FFFFFF),
    surfaceElevated = Color(0xE6221E33),
    hairline = Color(0x26FFFFFF),
    inkSecondary = Color(0xFFCBC5DD),
    inkMuted = Color(0xFF9A93B0),
)

/**
 * The soft colour glow behind the glass: four large, faint lights that drift very slowly (still when the
 * person asked for less motion). Drawn behind the content only, so it never costs a recomposition.
 */
@Composable
private fun Modifier.glow(c: KaivoColorScheme): Modifier {
    val still = !KaivoTheme.motionPolicy.animationsEnabled
    val phase: State<Float> = if (still) remember { mutableFloatStateOf(0.15f) } else
        rememberInfiniteTransition(label = "glow").animateFloat(0f, 1f, infiniteRepeatable(tween(36_000, easing = LinearEasing), RepeatMode.Restart), label = "glow-phase")
    val lights = remember(c) {
        listOf(
            Light(c.imperialAmethyst, 0.18f, 0.12f, 0.62f, 0.16f),
            Light(c.royalGold, 0.86f, 0.30f, 0.50f, 0.11f),
            Light(c.velvetRose, 0.12f, 0.70f, 0.55f, 0.11f),
            Light(c.stepDevice, 0.84f, 0.88f, 0.58f, 0.10f),
        )
    }
    return drawBehind { lights.forEachIndexed { i, l -> drawLight(l, phase.value, i) } }
}

private class Light(val color: Color, val x: Float, val y: Float, val radius: Float, val alpha: Float)

private fun DrawScope.drawLight(l: Light, phase: Float, index: Int) {
    val a = (phase + index * 0.25f) * 2f * PI.toFloat()
    val cx = size.width * (l.x + 0.06f * cos(a))
    val cy = size.height * (l.y + 0.04f * sin(a))
    val r = size.minDimension * l.radius * 1.4f
    drawCircle(Brush.radialGradient(listOf(l.color.copy(alpha = l.alpha), Color.Transparent), Offset(cx, cy), r), r, Offset(cx, cy))
}

/** A glass surface with a lit top edge: frosted fill, light catching the border, deeper at the bottom. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(18.dp), strength: Float = 1f, border: Dp = 1.dp): Modifier = this
    .clip(shape)
    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f * strength), Color.White.copy(alpha = 0.035f * strength))))
    .border(border, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f * strength), Color.White.copy(alpha = 0.06f * strength))), shape)

/** A glass surface tinted with [tint] (a selected item, a primary card). */
fun Modifier.glassTint(tint: Color, shape: Shape = RoundedCornerShape(18.dp)): Modifier = this
    .clip(shape)
    .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.22f), tint.copy(alpha = 0.08f))))
    .border(1.dp, Brush.verticalGradient(listOf(tint.copy(alpha = 0.70f), tint.copy(alpha = 0.18f))), shape)

/**
 * Rises into place when first shown: fades in and slides up a little, one item after another by [index]. Runs in
 * the draw phase only; instant when the person asked for less motion.
 */
@Composable
fun Modifier.rise(index: Int = 0): Modifier {
    val enabled = KaivoTheme.motionPolicy.animationsEnabled
    val p = remember { androidx.compose.animation.core.Animatable(if (enabled) 0f else 1f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (enabled) { kotlinx.coroutines.delay((index.coerceAtMost(10) * 45).toLong()); p.animateTo(1f, tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing)) }
    }
    return graphicsLayer { alpha = p.value; translationY = (1f - p.value) * 18.dp.toPx() }
}

/** Presses in a touch when tapped (scale), for glass buttons and cards. */
@Composable
fun Modifier.pressable(interaction: androidx.compose.foundation.interaction.MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val s by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.97f else 1f, tween(120), label = "press")
    return graphicsLayer { scaleX = s; scaleY = s }
}

/**
 * The studio's dialogs: like Dialog, with surfaces solid enough to read over the dimmed screen (a see-through
 * card over a dark veil would lose its text).
 */
@Composable
fun RpaDialog(onDismissRequest: () -> Unit, properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(), content: @Composable () -> Unit) {
    val base = KaivoTheme.colors
    val solid = remember(base) {
        if (!base.isDark) base else base.copy(
            canvasVoid = Color(0xFF0C0B14), surfaceAtelier = Color(0xFF15131F), surfaceCard = Color(0xFF1D1A2B),
            surfaceGlass = Color(0xFF252136), surfaceElevated = Color(0xFF29253C),
        )
    }
    // Whatever colours the dialog took before it opened, its glass sits on a deep base: the whole screen (with
    // the glow) for full-screen dialogs, a rounded card for the others.
    val fullScreen = !properties.decorFitsSystemWindows
    androidx.compose.ui.window.Dialog(onDismissRequest, properties) {
        CompositionLocalProvider(LocalKaivoColors provides solid) {
            if (fullScreen) Box(Modifier.fillMaxSize().background(DEEP).glow(base)) { content() }
            else Box(Modifier.clip(RoundedCornerShape(20.dp)).background(DEEP)) { content() }
        }
    }
}

/** The deep base under the glass. */
private val DEEP = Color(0xFF0E0C17)

/** A choice on glass: gold when chosen (delays, days, minutes, segments). */
@Composable
fun GlassChip(label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    val shape = RoundedCornerShape(14.dp)
    androidx.compose.material3.Text(
        label, style = RpaType.label, color = if (on) c.royalGold else c.inkPrimary, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = modifier.then(if (on) Modifier.glassTint(c.royalGold, shape) else Modifier.glass(shape))
            .clickable(onClick = onClick).padding(horizontal = 13.dp, vertical = 9.dp),
    )
}

/** A dialog button on glass: gold for the main choice, rose for a destructive one, plain glass otherwise. */
@Composable
fun GlassButton(text: String, modifier: Modifier = Modifier, primary: Boolean = false, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.then(when { primary && enabled -> Modifier.clip(shape).background(c.royalGold); danger -> Modifier.glassTint(c.velvetRose, shape); else -> Modifier.glass(shape) })
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.material3.Text(text, style = RpaType.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), maxLines = 1,
            color = when { primary && enabled -> Color.Black; danger -> c.velvetRose; !enabled -> c.inkMuted; else -> c.inkPrimary })
    }
}
