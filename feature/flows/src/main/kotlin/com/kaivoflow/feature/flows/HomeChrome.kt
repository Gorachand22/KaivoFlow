package com.kaivoflow.feature.flows

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.LocalMotionPolicy
import com.kaivoflow.core.design.kaivoPressable
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin

/**
 * Slow drifting light behind the home screen: three soft glows in the brand colours that move on long, unrelated periods so
 * the pattern never visibly repeats. Drawn once per frame on the GPU, still when the person turned ambient motion off.
 */
@Composable
fun HomeAmbientBackground(modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    val policy = LocalMotionPolicy.current
    val t = if (policy.ambientLoops) {
        val transition = rememberInfiniteTransition(label = "homeAmbient")
        transition.animateFloat(0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(26_000, easing = LinearEasing)), label = "drift").value
    } else 0.6f
    Canvas(modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        fun glow(c: Color, cx: Float, cy: Float, r: Float, alpha: Float) =
            drawCircle(Brush.radialGradient(listOf(c.copy(alpha = alpha), Color.Transparent), center = Offset(cx, cy), radius = r), radius = r, center = Offset(cx, cy))
        glow(colors.royalGold, w * (0.85f + 0.08f * cos(t)), h * (0.06f + 0.03f * sin(t * 1.3f)), w * 0.75f, 0.16f)
        glow(colors.imperialAmethyst, w * (0.08f + 0.10f * sin(t * 0.7f)), h * (0.22f + 0.05f * cos(t)), w * 0.85f, 0.14f)
        glow(colors.velvetRose, w * (0.55f + 0.15f * cos(t * 0.5f)), h * (0.95f + 0.04f * sin(t)), w * 0.9f, 0.08f)
    }
}

/** Fades in and rises once, [delayMs] after the screen opens. Instant when motion is off. */
@Composable
fun Modifier.homeEntrance(delayMs: Int): Modifier {
    val policy = LocalMotionPolicy.current
    val animate = policy.ambientLoops || policy.runLoops
    val p = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (animate) {
            kotlinx.coroutines.delay(delayMs.toLong())
            p.animateTo(1f, tween(620, easing = com.kaivoflow.core.design.KaivoEaseFlowing))
        }
    }
    val rise = with(LocalDensity.current) { 18.dp.toPx() }
    return this.graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * rise
    }
}

/**
 * The brand header that replaces the old "Overview" title and its four run counters: the KaivoFlow mark with a slowly turning
 * light ring, the name in brand gold, a greeting for the time of day, and one quiet line that says what is running.
 */
@Composable
fun HomeHeader(flowCount: Int, agentCount: Int, liveCount: Int, onOpenSettings: () -> Unit) {
    val colors = KaivoTheme.colors
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Working late"
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandMark(Modifier.homeEntrance(0))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).homeEntrance(80)) {
            Text(
                greeting,
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.6.sp),
                color = colors.inkSecondary,
            )
            Text(
                "KaivoFlow",
                style = TextStyle(
                    brush = Brush.linearGradient(listOf(colors.royalGold, Color(0xFFFFE3A8), colors.velvetRose)),
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                ),
                maxLines = 1,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (liveCount > 0) {
                    LiveDot()
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    buildString {
                        append("$flowCount ${if (flowCount == 1) "workflow" else "workflows"}")
                        append(" · $agentCount ${if (agentCount == 1) "agent" else "agents"}")
                        if (liveCount > 0) append(" · $liveCount live")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            Modifier
                .homeEntrance(160)
                .size(46.dp)
                .clip(CircleShape)
                .background(colors.surfaceGlass)
                .border(1.dp, Brush.linearGradient(listOf(colors.royalGold.copy(alpha = 0.45f), colors.hairline)), CircleShape)
                .clickable(role = Role.Button, onClick = onOpenSettings)
                .semantics { contentDescription = "Settings" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(KaivoIcons.icon("settings"), null, tint = colors.inkPrimary, modifier = Modifier.size(22.dp))
        }
    }
}

/** FlowForge's header inside the hub: back to the hub, the platform name, its counts, and Settings. */
@Composable
fun ForgeHeader(flowCount: Int, agentCount: Int, liveCount: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack).semantics { contentDescription = "Back to KaivoFlow" },
            contentAlignment = Alignment.Center,
        ) { Icon(KaivoIcons.icon("back"), null, tint = colors.inkPrimary, modifier = Modifier.size(22.dp)) }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f).homeEntrance(40)) {
            Text(
                "FlowForge",
                style = TextStyle(
                    brush = Brush.linearGradient(listOf(colors.royalGold, Color(0xFFFFE3A8), colors.velvetRose)),
                    fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp,
                ),
                maxLines = 1,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (liveCount > 0) { LiveDot(); Spacer(Modifier.width(6.dp)) }
                Text(
                    buildString {
                        append("$flowCount ${if (flowCount == 1) "workflow" else "workflows"}")
                        append(" · $agentCount ${if (agentCount == 1) "agent" else "agents"}")
                        if (liveCount > 0) append(" · $liveCount live")
                    },
                    style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(colors.surfaceGlass)
                .border(1.dp, Brush.linearGradient(listOf(colors.royalGold.copy(alpha = 0.45f), colors.hairline)), CircleShape)
                .clickable(role = Role.Button, onClick = onOpenSettings).semantics { contentDescription = "Settings" },
            contentAlignment = Alignment.Center,
        ) { Icon(KaivoIcons.icon("settings"), null, tint = colors.inkPrimary, modifier = Modifier.size(22.dp)) }
    }
}

/** The KaivoFlow mark: a gold orb inside a slowly turning gradient ring. */
@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Int = 52) {
    val colors = KaivoTheme.colors
    val policy = LocalMotionPolicy.current
    val angle = if (policy.ambientLoops) {
        rememberInfiniteTransition(label = "brandRing").animateFloat(0f, 360f, infiniteRepeatable(tween(9_000, easing = LinearEasing)), label = "ring").value
    } else 0f
    Box(modifier.size(size.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().rotate(angle)) {
            drawCircle(
                Brush.sweepGradient(listOf(colors.royalGold, colors.velvetRose, colors.imperialAmethyst, Color.Transparent, colors.royalGold)),
                radius = this.size.minDimension / 2 - 2.dp.toPx(),
                style = Stroke(width = 2.5.dp.toPx()),
            )
        }
        Box(
            Modifier
                .size((size * 0.62f).dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(Color(0xFFFFE6B0), colors.royalGold, colors.royalGoldDeep))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(KaivoIcons.icon("bolt"), null, tint = Color(0xFF2A1C05), modifier = Modifier.size((size * 0.32f).dp))
        }
    }
}

/** A small green dot that breathes while something runs on its own. */
@Composable
private fun LiveDot() {
    val colors = KaivoTheme.colors
    val policy = LocalMotionPolicy.current
    val a = if (policy.runLoops) {
        rememberInfiniteTransition(label = "live").animateFloat(0.35f, 1f, infiniteRepeatable(tween(1_100), RepeatMode.Reverse), label = "liveAlpha").value
    } else 1f
    Box(Modifier.size(8.dp).graphicsLayer { alpha = a }.clip(CircleShape).background(colors.statusSuccess))
}

/** Section tab: gold glass when selected, quiet otherwise; colours glide between the two. */
@Composable
fun HomeTabPill(label: String, count: Int, isSelected: Boolean, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    val bg by animateColorAsState(if (isSelected) colors.royalGold.copy(alpha = 0.16f) else colors.surfaceCard.copy(alpha = 0.55f), tween(260), label = "tabBg")
    val fg by animateColorAsState(if (isSelected) colors.royalGold else colors.inkSecondary, tween(260), label = "tabFg")
    val edge by animateColorAsState(if (isSelected) colors.royalGold.copy(alpha = 0.7f) else colors.hairline, tween(260), label = "tabEdge")
    Row(
        Modifier
            .clip(KaivoShapes.pill)
            .background(bg)
            .border(1.dp, edge, KaivoShapes.pill)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium), color = fg, maxLines = 1)
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.clip(KaivoShapes.pill).background(if (isSelected) colors.royalGold.copy(alpha = 0.22f) else colors.surfaceElevated.copy(alpha = 0.7f)).padding(horizontal = 7.dp, vertical = 1.dp),
        ) {
            Text("$count", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = fg)
        }
    }
}

/**
 * Quick action card. The [primary] card (Ask AI) carries a slowly travelling gradient border so the eye finds it first;
 * the others are calm glass.
 */
@Composable
fun HomeQuickAction(title: String, subtitle: String, icon: String, primary: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    val policy = LocalMotionPolicy.current
    val shape = RoundedCornerShape(18.dp)
    val phase = if (primary && policy.ambientLoops) {
        rememberInfiniteTransition(label = "qa").animateFloat(0f, 1f, infiniteRepeatable(tween(3_200, easing = LinearEasing)), label = "qaPhase").value
    } else 0f
    val accent = when {
        primary -> colors.royalGold
        icon == "flash" -> colors.imperialAmethyst
        icon == "globe" -> colors.velvetRose
        else -> colors.stepDevice
    }
    Column(
        modifier
            .kaivoPressable(onClick = onClick, cornerRadius = 18.dp)
            .clip(shape)
            .background(
                if (primary) Brush.linearGradient(listOf(colors.royalGold.copy(alpha = 0.20f), colors.velvetRose.copy(alpha = 0.10f), colors.surfaceCard))
                else Brush.linearGradient(listOf(colors.surfaceCard, colors.surfaceAtelier)),
            )
            .drawBehind {
                if (primary) {
                    val x = size.width * (phase * 2f - 0.5f)
                    drawRect(Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.06f), Color.Transparent), start = Offset(x - 120f, 0f), end = Offset(x + 120f, size.height)))
                }
            }
            .border(
                1.dp,
                if (primary) Brush.sweepGradient(listOf(colors.royalGold, colors.velvetRose, colors.imperialAmethyst, colors.royalGold))
                else Brush.linearGradient(listOf(colors.hairline, colors.hairline)),
                shape,
            )
            .semantics { contentDescription = title }
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(KaivoIcons.icon(icon), null, tint = accent, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.labelSmall, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
