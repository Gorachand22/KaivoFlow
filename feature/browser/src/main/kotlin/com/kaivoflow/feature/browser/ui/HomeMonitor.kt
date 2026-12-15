package com.kaivoflow.feature.browser.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.browser.formatBytes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.monitor.MonitorSnapshot

/** Everything the home dashboard shows: the live readings plus the browser's own counts. */
@Immutable
internal data class MonitorData(
    val live: MonitorSnapshot = MonitorSnapshot(),
    val tabs: Int = 0,
    val privateTabs: Int = 0,
    val awake: Int = 0,
    val asleep: Int = 0,
    val downloading: Int = 0,
    val waiting: Int = 0,
    val downloadBps: Long = 0,
    val sitesToday: Int = 0,
    /** Pages opened on each of the last seven days, oldest first. */
    val pagesWeek: List<Int> = emptyList(),
    /** The sites visited most this week, most first. */
    val topSites: List<Pair<String, Int>> = emptyList(),
)

/** An average blocked ad or tracker request: used only for the "≈ saved" estimate. */
private const val AVG_BLOCKED_BYTES = 18L * 1024

private fun speedParts(bps: Long): Pair<String, String> {
    if (bps < 1024) return "0" to "KB/s"
    val (v, u) = if (bps < 1024 * 1024) bps / 1024.0 to "KB/s" else bps / (1024.0 * 1024) to "MB/s"
    return (if (v >= 100) "%.0f".format(v) else if (v >= 10) "%.1f".format(v) else "%.2f".format(v)) to u
}

private fun speed(bps: Long): String = speedParts(bps).let { "${it.first} ${it.second}" }

private fun compact(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
    n >= 10_000 -> "%.0fK".format(n / 1000.0)
    n >= 1_000 -> "%.1fK".format(n / 1000.0)
    else -> n.toString()
}

private fun duration(sec: Long): String = when {
    sec >= 3600 -> "${sec / 3600}h ${sec % 3600 / 60}m"
    sec >= 60 -> "${sec / 60}m"
    else -> "${sec}s"
}

private val DAY_LETTERS = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
private fun dayLabel(epochDay: Long): String = DAY_LETTERS[(((epochDay + 4) % 7) + 7).toInt() % 7] // 1970-01-01 was a Thursday

/**
 * The home dashboard. "Live" shows what the browser is doing this second (network, memory, storage, tabs,
 * downloads, the blocker); "This week" shows how it was used (pages, data, blocked by day, top sites, top trackers).
 * All of it is counted on the phone and never leaves it.
 */
@Composable
internal fun MonitorCard(data: MonitorData, blocking: Boolean, accent: Color, actions: StartPageActions) {
    val colors = KaivoTheme.colors
    var week by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Dashboard", color = colors.inkPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(colors.statusSuccess))
                    Spacer(Modifier.width(6.dp))
                    Text(if (week) "Last 7 days · on this phone only" else "Live · updates every second", color = colors.inkMuted, fontSize = 11.sp)
                }
            }
            Segmented(listOf("Live", "Week"), if (week) 1 else 0, accent) { week = it == 1 }
        }
        Spacer(Modifier.height(10.dp))
        AnimatedContent(week, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "dash") { showWeek ->
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showWeek) WeekView(data, accent) else LiveView(data, blocking, accent, actions)
            }
        }
    }
}

// region Live

@Composable
private fun LiveView(data: MonitorData, blocking: Boolean, accent: Color, actions: StartPageActions) {
    val colors = KaivoTheme.colors
    val live = data.live
    val upTint = colors.stepTransform

    GlassCard(accent) {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Legend("Download", accent)
                val (v, u) = speedParts(live.downBps)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(v, color = colors.inkPrimary, fontWeight = FontWeight.Black, fontSize = 30.sp, lineHeight = 30.sp)
                    Spacer(Modifier.width(4.dp))
                    Text(u, color = colors.inkSecondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 3.dp))
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Legend("Upload", upTint)
                Text(speed(live.upBps), color = colors.inkPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        SpeedChart(live.downHistory, live.upHistory, accent, upTint, Modifier.fillMaxWidth().height(118.dp))
        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            Text("60 s ago", color = colors.inkMuted, fontSize = 10.sp, modifier = Modifier.weight(1f))
            Text("now", color = colors.inkMuted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(10.dp))
        Divider()
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth()) {
            Stat("Peak", speed(live.peakBps), Modifier.weight(1f))
            Stat("Average", speed(live.avgBps), Modifier.weight(1f))
            Stat("Data today", formatBytes(live.dataToday), Modifier.weight(1f))
            Stat("Time today", duration(live.timeToday), Modifier.weight(1f))
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val ramUsed = if (live.deviceTotalMb > 0) 1f - live.deviceFreeMb.toFloat() / live.deviceTotalMb else 0f
        val tight = ramUsed > 0.88f
        GaugeCard(
            title = "Memory",
            fraction = ramUsed,
            tint = if (tight) colors.velvetRose else colors.imperialAmethyst,
            center = "${(ramUsed * 100).toInt()}%",
            line1 = if (live.appMemoryMb > 0) "Browser ${live.appMemoryMb} MB" else "Browser …",
            line2 = "%.1f GB free".format(live.deviceFreeMb / 1024.0),
            action = "Free up",
            onAction = actions.onFreeMemory,
            modifier = Modifier.weight(1f),
        )
        val diskUsed = if (live.storageTotal > 0) 1f - live.storageFree.toFloat() / live.storageTotal else 0f
        GaugeCard(
            title = "Storage",
            fraction = diskUsed,
            tint = if (diskUsed > 0.9f) colors.velvetRose else colors.stepSaas,
            center = "${(diskUsed * 100).toInt()}%",
            line1 = formatBytes(live.storageFree) + " free",
            line2 = "of " + formatBytes(live.storageTotal),
            action = "Downloads",
            onAction = actions.onOpenDownloads,
            modifier = Modifier.weight(1f),
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MiniTile(
            Icons.Rounded.Tab, colors.stepSaas, "${data.tabs}", "Tabs",
            if (data.asleep > 0) "${data.awake} awake · ${data.asleep} asleep" else "${data.awake} loaded",
            Modifier.weight(1f), actions.onOpenTabs,
        )
        MiniTile(
            Icons.Rounded.Download, colors.stepTransform, "${data.downloading}", "Downloads",
            when {
                data.downloading > 0 -> speed(data.downloadBps)
                data.waiting > 0 -> "${data.waiting} waiting"
                else -> "Idle"
            },
            Modifier.weight(1f), actions.onOpenDownloads,
        )
        MiniTile(
            Icons.Rounded.Shield, if (blocking) colors.statusSuccess else colors.inkMuted, compact(live.blockedSession.toLong()), "Blocked",
            if (!blocking) "Blocking off" else if (live.blockedSession > 0) "≈ ${formatBytes(live.blockedSession * AVG_BLOCKED_BYTES)} saved" else "This session",
            Modifier.weight(1f), null,
        )
    }
}

/** Download as a filled area, upload as a thin line, with a scale and a marker on the latest reading. */
@Composable
private fun SpeedChart(down: List<Long>, up: List<Long>, downTint: Color, upTint: Color, modifier: Modifier) {
    val colors = KaivoTheme.colors
    val grid = colors.hairline
    val peak = (maxOf(down.maxOrNull() ?: 0L, up.maxOrNull() ?: 0L)).coerceAtLeast(128 * 1024L)
    // Round the scale to a tidy number so the labels read cleanly.
    val scale = niceCeil(peak)
    Box(modifier) {
        Canvas(Modifier.fillMaxWidth().fillMaxHeight()) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 10f))
            for (i in 0..3) {
                val y = size.height * i / 3f
                drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.5f, pathEffect = if (i == 3) null else dash)
            }
            val step = size.width / 59f
            fun pathOf(points: List<Long>): Path? {
                if (points.size < 2) return null
                val x0 = size.width - step * (points.size - 1)
                return Path().apply {
                    points.forEachIndexed { i, v ->
                        val x = x0 + step * i
                        val y = size.height - (v.toFloat() / scale) * size.height
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                }
            }
            pathOf(down)?.let { line ->
                val x0 = size.width - step * (down.size - 1)
                val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(x0, size.height); close() }
                drawPath(area, Brush.verticalGradient(listOf(downTint.copy(alpha = 0.42f), downTint.copy(alpha = 0.02f))))
                drawPath(line, downTint, style = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                val y = size.height - (down.last().toFloat() / scale) * size.height
                drawCircle(downTint.copy(alpha = 0.25f), radius = 14f, center = Offset(size.width - 2f, y))
                drawCircle(downTint, radius = 6f, center = Offset(size.width - 2f, y))
            }
            pathOf(up)?.let { drawPath(it, upTint, style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        }
        // Scale labels on the grid lines.
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            Text(speed(scale), color = colors.inkMuted, fontSize = 9.sp)
            Text(speed(scale * 2 / 3), color = colors.inkMuted, fontSize = 9.sp)
            Text(speed(scale / 3), color = colors.inkMuted, fontSize = 9.sp)
            Spacer(Modifier.height(1.dp))
        }
    }
}

private fun niceCeil(v: Long): Long {
    var unit = 1L
    while (unit * 10 <= v) unit *= 10
    for (m in longArrayOf(1, 2, 3, 5, 10)) if (unit * m >= v) return unit * m
    return v
}

@Composable
private fun GaugeCard(
    title: String, fraction: Float, tint: Color, center: String, line1: String, line2: String,
    action: String, onAction: () -> Unit, modifier: Modifier,
) {
    val colors = KaivoTheme.colors
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(600), label = "gauge")
    Column(
        modifier.clip(RoundedCornerShape(22.dp)).background(colors.surfaceCard.copy(alpha = 0.9f))
            .border(1.dp, tint.copy(alpha = 0.28f), RoundedCornerShape(22.dp)).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = colors.inkSecondary, style = MaterialTheme.typography.labelLarge, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Box(Modifier.size(86.dp), contentAlignment = Alignment.Center) {
            val track = colors.hairline
            Canvas(Modifier.size(86.dp)) {
                val w = 10.dp.toPx()
                val inset = w / 2
                val arc = Size(size.width - w, size.height - w)
                drawArc(track, 135f, 270f, false, Offset(inset, inset), arc, style = Stroke(w, cap = StrokeCap.Round))
                drawArc(
                    Brush.sweepGradient(listOf(tint.copy(alpha = 0.55f), tint, tint.copy(alpha = 0.55f))),
                    135f, 270f * shown, false, Offset(inset, inset), arc, style = Stroke(w, cap = StrokeCap.Round),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(center, color = colors.inkPrimary, fontWeight = FontWeight.Black, fontSize = 18.sp)
                Text("used", color = colors.inkMuted, fontSize = 10.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(line1, color = colors.inkPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(line2, color = colors.inkMuted, fontSize = 11.sp, maxLines = 1)
        Spacer(Modifier.height(8.dp))
        Text(
            action, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.14f)).clickable(onClick = onAction).padding(vertical = 7.dp),
        )
    }
}

@Composable
private fun MiniTile(icon: ImageVector, tint: Color, value: String, label: String, sub: String, modifier: Modifier, onClick: (() -> Unit)?) {
    val colors = KaivoTheme.colors
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.16f), colors.surfaceCard.copy(alpha = 0.9f))))
            .border(1.dp, tint.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(6.dp))
        Text(value, color = colors.inkPrimary, fontWeight = FontWeight.Black, fontSize = 20.sp, maxLines = 1)
        Text(label, color = colors.inkSecondary, fontSize = 12.sp, maxLines = 1)
        Text(sub, color = colors.inkMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// endregion

// region Week

private enum class WeekMetric(val label: String) { Pages("Pages"), Time("Time"), Data("Data"), Blocked("Blocked") }

@Composable
private fun WeekView(data: MonitorData, accent: Color) {
    val colors = KaivoTheme.colors
    val week = data.live.week
    var metric by rememberSaveable { mutableStateOf(WeekMetric.Pages) }
    val values: List<Long> = when (metric) {
        WeekMetric.Pages -> data.pagesWeek.map { it.toLong() }
        WeekMetric.Time -> week.map { it.seconds }
        WeekMetric.Data -> week.map { it.bytes }
        WeekMetric.Blocked -> week.map { it.blocked.toLong() }
    }
    val days = week.map { it.day }
    val tint = when (metric) { WeekMetric.Pages -> accent; WeekMetric.Time -> colors.imperialAmethyst; WeekMetric.Data -> colors.stepSaas; WeekMetric.Blocked -> colors.statusSuccess }
    fun fmt(v: Long) = when (metric) { WeekMetric.Data -> formatBytes(v); WeekMetric.Time -> duration(v); else -> compact(v) }

    GlassCard(tint) {
        Segmented(WeekMetric.entries.map { it.label }, metric.ordinal, tint, small = true) { metric = WeekMetric.entries[it] }
        Spacer(Modifier.height(12.dp))
        Text("This week", color = colors.inkMuted, fontSize = 11.sp)
        Text(fmt(values.sum()), color = colors.inkPrimary, fontWeight = FontWeight.Black, fontSize = 26.sp)
        Text(
            when (metric) { WeekMetric.Pages -> "pages opened"; WeekMetric.Time -> "spent on web pages"; WeekMetric.Data -> "downloaded by the browser"; WeekMetric.Blocked -> "ads & trackers blocked" },
            color = colors.inkSecondary, fontSize = 12.sp,
        )
        Spacer(Modifier.height(12.dp))
        if (values.size == 7 && days.size == 7) WeekBars(values, days, tint, ::fmt)
        else Text("Collecting…", color = colors.inkMuted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 30.dp))
    }

    if (data.topSites.isNotEmpty()) {
        GlassCard(accent) {
            Text("Most visited this week", color = colors.inkPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            RankBars(data.topSites, accent, letters = true)
        }
    }
    if (data.live.topTime.isNotEmpty()) {
        GlassCard(colors.imperialAmethyst) {
            Text("Time spent this week", color = colors.inkPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            RankBars(data.live.topTime.map { it.first to it.second.toInt() }, colors.imperialAmethyst, letters = true, format = { duration(it.toLong()) })
        }
    }
    GlassCard(colors.statusSuccess) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Most blocked", color = colors.inkPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text("${compact(data.live.blockedTotal)} total", color = colors.inkMuted, fontSize = 11.sp)
        }
        Spacer(Modifier.height(10.dp))
        if (data.live.topBlocked.isEmpty()) Text("Nothing blocked yet. Ads and trackers the browser stops show here.", color = colors.inkMuted, fontSize = 12.sp)
        else RankBars(data.live.topBlocked, colors.statusSuccess, letters = false)
    }
}

/** Seven bars, today highlighted, with a dashed line at the daily average. */
@Composable
private fun WeekBars(values: List<Long>, days: List<Long>, tint: Color, fmt: (Long) -> String) {
    val colors = KaivoTheme.colors
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val avg = values.sum().toFloat() / values.size
    val track = colors.hairline
    Column {
        Box(Modifier.fillMaxWidth().height(130.dp)) {
            Canvas(Modifier.fillMaxWidth().fillMaxHeight().padding(top = 16.dp)) {
                val slot = size.width / 7f
                val barW = slot * 0.52f
                values.forEachIndexed { i, v ->
                    val x = slot * i + (slot - barW) / 2
                    drawRoundRect(tint.copy(alpha = 0.09f), Offset(x, 0f), Size(barW, size.height), androidx.compose.ui.geometry.CornerRadius(barW / 2))
                    val h = (v.toFloat() / max) * size.height
                    if (h > 0f) {
                        val today = i == values.lastIndex
                        drawRoundRect(
                            Brush.verticalGradient(listOf(tint.copy(alpha = if (today) 1f else 0.75f), tint.copy(alpha = if (today) 0.55f else 0.3f)), startY = size.height - h, endY = size.height),
                            Offset(x, size.height - h), Size(barW, h.coerceAtLeast(barW)), androidx.compose.ui.geometry.CornerRadius(barW / 2),
                        )
                    }
                }
                if (avg > 0) {
                    val y = size.height - (avg / max) * size.height
                    drawLine(colors.inkMuted, Offset(0f, y), Offset(size.width, y), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f)))
                }
            }
            // The best day's value above its bar.
            val best = values.indexOf(values.maxOrNull() ?: 0L)
            if ((values.maxOrNull() ?: 0L) > 0) {
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { i ->
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            if (i == best) Text(fmt(values[i]), color = colors.inkPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            days.forEachIndexed { i, d ->
                Text(
                    if (i == days.lastIndex) "Today" else dayLabel(d),
                    color = if (i == days.lastIndex) tint else colors.inkMuted, fontSize = 10.sp,
                    fontWeight = if (i == days.lastIndex) FontWeight.Bold else FontWeight.Normal,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Dashed line: daily average ${fmt(avg.toLong())}", color = colors.inkMuted, fontSize = 10.sp)
    }
}

@Composable
private fun RankBars(rows: List<Pair<String, Int>>, tint: Color, letters: Boolean, format: (Int) -> String = { compact(it.toLong()) }) {
    val colors = KaivoTheme.colors
    val max = (rows.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        rows.take(5).forEach { (name, n) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (letters) { LetterTile(name, size = 26); Spacer(Modifier.width(10.dp)) }
                Column(Modifier.weight(1f)) {
                    Row {
                        Text(name, color = colors.inkPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(format(n), color = colors.inkSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(colors.hairline)) {
                        Box(Modifier.fillMaxWidth(n.toFloat() / max).height(5.dp).clip(RoundedCornerShape(3.dp)).background(Brush.horizontalGradient(listOf(tint.copy(alpha = 0.6f), tint))))
                    }
                }
            }
        }
    }
}

// endregion

// region Pieces

@Composable
private fun GlassCard(tint: Color, content: @Composable ColumnScope.() -> Unit) {
    val colors = KaivoTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.verticalGradient(listOf(colors.surfaceCard.copy(alpha = 0.94f), colors.surfaceElevated.copy(alpha = 0.8f))))
            .border(1.dp, Brush.verticalGradient(listOf(tint.copy(alpha = 0.4f), colors.hairline)), RoundedCornerShape(24.dp))
            .padding(16.dp),
        content = content,
    )
}

@Composable
private fun Segmented(options: List<String>, selected: Int, tint: Color, small: Boolean = false, onSelect: (Int) -> Unit) {
    val colors = KaivoTheme.colors
    Row(Modifier.clip(RoundedCornerShape(50)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(50)).padding(3.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Text(
                label, fontSize = if (small) 11.sp else 12.sp, fontWeight = FontWeight.SemiBold,
                color = if (on) Color.Black else colors.inkSecondary,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) tint else Color.Transparent)
                    .clickable { onSelect(i) }.padding(horizontal = if (small) 9.dp else 14.dp, vertical = if (small) 5.dp else 7.dp),
            )
        }
    }
}

@Composable
private fun Legend(label: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(tint))
        Spacer(Modifier.width(6.dp))
        Text(label.uppercase(), color = KaivoTheme.colors.inkMuted, fontSize = 10.sp, letterSpacing = 1.5.sp)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = KaivoTheme.colors.inkPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
        Text(label, color = KaivoTheme.colors.inkMuted, fontSize = 10.sp)
    }
}

@Composable
private fun Divider() = Box(Modifier.fillMaxWidth().height(1.dp).background(KaivoTheme.colors.hairline))

// endregion
