package com.kaivoflow.feature.browser.ui

import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.findActivity
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.abs

/**
 * The browser's own player controls over a full-screen video.
 *
 * With gestures on (default): tap shows the controls, double-tap left/right seeks, drag up/down on the left
 * changes brightness and on the right the volume, drag sideways scrubs. A toolbar adds speed, loop, mute,
 * aspect, rotate, picture-in-picture, download and a touch lock. With gestures off only a small handle shows.
 */
@Composable
internal fun VideoOverlay(
    onCommand: (String, ((String?) -> Unit)?) -> Unit,
    onDownload: () -> Unit,
    onRotate: () -> Unit,
    onExit: () -> Unit,
    onPip: () -> Unit = {},
    /** 🦅 Hawk: record this video from inside the player (it finds the playing video by itself). */
    onHawk: (() -> Unit)? = null,
    gestures: Boolean = true,
    seekSeconds: Int = 10,
) {
    val colors = KaivoTheme.colors
    val context = LocalContext.current
    val window = remember(context) { context.findActivity()?.window }
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    var open by remember { mutableStateOf(!gestures) }
    var toolbar by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var rate by remember { mutableFloatStateOf(1f) }
    var loop by remember { mutableStateOf(false) }
    // A-B repeat: first tap marks A, second marks B (then it loops), third clears.
    var abStart by remember { mutableStateOf<Float?>(null) }
    var abEnd by remember { mutableStateOf<Float?>(null) }
    var muted by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var fit by remember { mutableStateOf("contain") }
    var time by remember { mutableFloatStateOf(0f) }
    var duration by remember { mutableFloatStateOf(0f) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var touch by remember { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf<Pair<ImageVector, String>?>(null) }
    var hintTick by remember { mutableIntStateOf(0) }

    fun sync(raw: String?) {
        val o = runCatching { JSONObject(JSONTokener(raw ?: return).nextValue() as String) }.getOrNull() ?: return
        rate = o.optDouble("rate", 1.0).toFloat(); loop = o.optBoolean("loop"); muted = o.optBoolean("muted"); fit = o.optString("fit", "contain")
        paused = o.optBoolean("paused"); time = o.optDouble("t", 0.0).toFloat()
        duration = o.optDouble("d", 0.0).toFloat().takeIf { it.isFinite() && it > 0 } ?: 0f
    }
    val command by rememberUpdatedState(onCommand)
    fun show(icon: ImageVector, text: String) { hint = icon to text; hintTick++ }
    fun seekBy(sec: Int) { command("v.currentTime = Math.max(0, v.currentTime + ($sec));", ::sync); show(if (sec < 0) Icons.Rounded.FastRewind else Icons.Rounded.FastForward, "${if (sec > 0) "+" else ""}${sec}s") }

    // While controls show, keep the time and play state fresh.
    LaunchedEffect(open, locked) { while (open && !locked) { command("", ::sync); delay(700) } }
    LaunchedEffect(open, touch, scrub) { if (open && !locked && gestures && scrub == null) { delay(3_500); open = false; toolbar = false } }
    LaunchedEffect(hintTick) { if (hint != null) { delay(700); hint = null } }
    // Brightness changed with a gesture is only for this video.
    DisposableEffect(window) { onDispose { window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = -1f } } } }

    Box(Modifier.fillMaxSize()) {
        if (locked) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent().changes.forEach { it.consume() } } } })
            Box(
                Modifier.align(Alignment.CenterEnd).padding(24.dp).size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).clickable { locked = false; open = true },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.LockOpen, "Unlock", tint = Color.White) }
            return@Box
        }

        if (gestures) {
            // Gesture layer: taps, double taps and drags over the whole video.
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(seekSeconds) {
                        detectTapGestures(
                            onTap = { open = !open; touch++ },
                            onDoubleTap = { p -> when { p.x < size.width / 3f -> seekBy(-seekSeconds); p.x > size.width * 2f / 3f -> seekBy(seekSeconds); else -> { command("if (v.paused) v.play(); else v.pause();", ::sync); show(Icons.Rounded.PlayArrow, "Play / pause") } } },
                        )
                    }
                    .pointerInput(Unit) {
                        var mode = 0 // 1 = seek, 2 = brightness, 3 = volume
                        var startX = 0f
                        var acc = 0f
                        var target = 0f
                        detectDragGestures(
                            onDragStart = { p -> mode = 0; startX = p.x; acc = 0f; target = time },
                            onDragEnd = {
                                if (mode == 1) { command("v.currentTime = ${scrub ?: target};", ::sync); scrub = null }
                                mode = 0
                            },
                            onDragCancel = { scrub = null; mode = 0 },
                        ) { change, drag ->
                            change.consume()
                            if (mode == 0) mode = if (abs(drag.x) > abs(drag.y)) 1 else if (startX < size.width / 2f) 2 else 3
                            when (mode) {
                                1 -> if (duration > 0) {
                                    target = (target + drag.x / size.width * minOf(duration, 300f)).coerceIn(0f, duration)
                                    scrub = target
                                    open = true
                                }
                                2 -> window?.let { w ->
                                    val lp = w.attributes
                                    val now = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
                                    val next = (now - drag.y / size.height).coerceIn(0.02f, 1f)
                                    w.attributes = lp.apply { screenBrightness = next }
                                    show(Icons.Rounded.BrightnessMedium, "${(next * 100).toInt()}%")
                                }
                                3 -> {
                                    acc -= drag.y
                                    val step = size.height / 20f
                                    if (abs(acc) > step) {
                                        audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (acc > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
                                        acc = 0f
                                        val v = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
                                        val max = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1
                                        show(if (v == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "${v * 100 / max}%")
                                    }
                                }
                            }
                        }
                    },
            )
        }

        // Feedback bubble for gestures (seek, brightness, volume).
        AnimatedVisibility(hint != null || scrub != null, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut(), modifier = Modifier.align(Alignment.Center)) {
            Row(Modifier.clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val s = scrub
                if (s != null) Text("${clock(s)} / ${clock(duration)}", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                else hint?.let { (icon, text) -> Icon(icon, null, tint = Color.White); Spacer(Modifier.width(8.dp)); Text(text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            }
        }

        if (!gestures) {
            AnimatedVisibility(!toolbar, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)) {
                Box(Modifier.size(46.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).clickable { toolbar = true; touch++ }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Tune, "Video tools", tint = Color.White)
                }
            }
        }

        val showControls = if (gestures) open else toolbar
        // Top: tools
        AnimatedVisibility(showControls, enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)) {
            Row(
                Modifier.clip(RoundedCornerShape(22.dp)).background(Color.Black.copy(alpha = 0.62f)).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tool(Icons.Rounded.Speed, "${trim(rate)}×", colors.royalGold.takeIf { rate != 1f }) {
                    val next = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f).let { l -> l[(l.indexOf(rate).takeIf { it >= 0 } ?: 2).plus(1) % l.size] }
                    onCommand("v.playbackRate = $next;", ::sync); touch++
                }
                Tool(Icons.Rounded.Repeat, if (loop) "Loop on" else "Loop", colors.royalGold.takeIf { loop }) { onCommand("v.loop = !v.loop;", ::sync); touch++ }
                Tool(
                    Icons.Rounded.RepeatOne,
                    when { abEnd != null -> "A-B ${clock(abStart ?: 0f)}–${clock(abEnd ?: 0f)}"; abStart != null -> "Set B"; else -> "A-B" },
                    colors.royalGold.takeIf { abStart != null },
                ) {
                    val clear = "if (v.__kaivoAB) { v.removeEventListener('timeupdate', v.__kaivoAB); v.__kaivoAB = null; }"
                    when {
                        abStart == null -> { abStart = time; show(Icons.Rounded.RepeatOne, "A = ${clock(time)}") }
                        abEnd == null && time > (abStart ?: 0f) + 0.5f -> {
                            val a = abStart ?: 0f; abEnd = time
                            onCommand("$clear v.__kaivoAB = function(){ if (v.currentTime >= $time || v.currentTime < ${a - 1f}) v.currentTime = $a; }; v.addEventListener('timeupdate', v.__kaivoAB); v.currentTime = $a;", ::sync)
                            show(Icons.Rounded.RepeatOne, "Repeating ${clock(a)}–${clock(time)}")
                        }
                        abEnd == null -> show(Icons.Rounded.RepeatOne, "B must be after A")
                        else -> { abStart = null; abEnd = null; onCommand(clear, ::sync); show(Icons.Rounded.RepeatOne, "A-B off") }
                    }
                    touch++
                }
                Tool(if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, if (muted) "Muted" else "Sound", colors.velvetRose.takeIf { muted }) { onCommand("v.muted = !v.muted;", ::sync); touch++ }
                Tool(Icons.Rounded.AspectRatio, when (fit) { "cover" -> "Crop"; "fill" -> "Stretch"; else -> "Fit" }) {
                    val next = when (fit) { "contain" -> "cover"; "cover" -> "fill"; else -> "contain" }
                    onCommand("v.style.objectFit = '$next';", ::sync); touch++
                }
                Tool(Icons.Rounded.ScreenRotation, "Rotate") { onRotate(); touch++ }
                Tool(Icons.Rounded.PictureInPicture, "Pop out") { onPip() }
                Tool(Icons.Rounded.Download, "Download", colors.royalGold) { onDownload() }
                onHawk?.let { hawk -> Tool(Icons.Rounded.RadioButtonChecked, "Hawk", colors.velvetRose) { hawk(); toolbar = false; open = false } }
                Tool(Icons.Rounded.Lock, "Lock") { locked = true; open = false; toolbar = false }
                Tool(Icons.Rounded.FullscreenExit, "Exit") { onExit() }
                if (!gestures) Tool(Icons.Rounded.Tune, "Hide") { toolbar = false }
            }
        }

        if (gestures) {
            // Centre: rewind, play/pause, forward
            AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(Icons.Rounded.Replay10, 54) { seekBy(-seekSeconds); touch++ }
                    RoundButton(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, 72) { onCommand("if (v.paused) v.play(); else v.pause();", ::sync); touch++ }
                    RoundButton(Icons.Rounded.Forward10, 54) { seekBy(seekSeconds); touch++ }
                }
            }
            // Bottom: seek bar
            AnimatedVisibility(open && duration > 0, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                Column(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Slider(
                        value = (scrub ?: time).coerceIn(0f, duration.coerceAtLeast(0.1f)),
                        onValueChange = { scrub = it; touch++ },
                        onValueChangeFinished = { scrub?.let { onCommand("v.currentTime = $it;", ::sync) }; scrub = null },
                        valueRange = 0f..duration.coerceAtLeast(0.1f),
                        colors = SliderDefaults.colors(thumbColor = colors.royalGold, activeTrackColor = colors.royalGold, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
                        modifier = Modifier.height(28.dp),
                    )
                    Row {
                        Text(clock(scrub ?: time), color = Color.White, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        Text("-" + clock((duration - (scrub ?: time)).coerceAtLeast(0f)), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, size: Int, onClick: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size((size * 0.5f).dp))
    }
}

@Composable
private fun Tool(icon: ImageVector, label: String, tint: Color? = null, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = tint ?: Color.White, modifier = Modifier.size(22.dp))
        Text(label, color = tint ?: Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

private fun trim(f: Float): String = if (f % 1f == 0f) f.toInt().toString() else f.toString()

private fun clock(sec: Float): String {
    val s = sec.toInt().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
