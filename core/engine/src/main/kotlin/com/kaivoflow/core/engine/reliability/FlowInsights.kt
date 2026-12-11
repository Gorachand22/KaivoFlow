package com.kaivoflow.core.engine.reliability

import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.StepRunStatus
import java.util.Calendar
import java.util.TimeZone

/** One day of the activity chart. [dayStart] is local midnight in epoch millis. */
data class DayBucket(val dayStart: Long, val succeeded: Int, val failed: Int, val other: Int) {
    val total: Int get() = succeeded + failed + other
}

/** How one Step behaves across the analysed Runs. */
data class StepInsight(
    val stepId: String,
    val name: String,
    val executions: Int,
    val failures: Int,
    val avgMs: Long?,
    val maxMs: Long?,
    val lastError: String?,
) {
    val failureRate: Double get() = if (executions == 0) 0.0 else failures.toDouble() / executions
}

/** The same failure seen more than once, so the person fixes one cause instead of reading ten runs. */
data class ErrorGroup(val message: String, val count: Int, val lastSeen: Long, val stepName: String?)

data class FlowInsightReport(
    val total: Int,
    val succeeded: Int,
    val failed: Int,
    val canceled: Int,
    /** Succeeded share of finished Runs (0..1); null when nothing finished. */
    val successRate: Double?,
    val avgMs: Long?,
    val p50Ms: Long?,
    val p95Ms: Long?,
    val days: List<DayBucket>,
    val triggers: List<Pair<String, Int>>,
    val steps: List<StepInsight>,
    val errors: List<ErrorGroup>,
    val failureStreak: Int,
    val lastRun: RunRecord?,
    val lastSuccessAt: Long?,
    val lastFailureAt: Long?,
    /** Plain sentences on what stands out, most important first. */
    val findings: List<String>,
)

/**
 * The per-Flow (and per-agent) monitor, as a pure function of its stored Runs: totals, speed percentiles, a day-by-day
 * activity chart, which trigger starts it, which Steps fail or are slow, grouped error messages and plain findings.
 */
object FlowInsights {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun analyze(runs: List<RunRecord>, now: Long, days: Int = 14, zone: TimeZone = TimeZone.getDefault()): FlowInsightReport {
        val sorted = runs.sortedByDescending { it.startedAt }
        val finished = sorted.filter { it.status.isFinished() }
        val ok = finished.count { it.status.isSuccess() }
        val failed = finished.count { it.status == RunStatus.Failed }
        val canceled = sorted.count { it.status == RunStatus.Canceled }
        val durations = finished.mapNotNull { r -> r.finishedAt?.let { it - r.startedAt }?.takeIf { it >= 0 } }.sorted()

        val buckets = dayBuckets(sorted, now, days, zone)
        val triggers = sorted.groupingBy { it.trigger.ifBlank { "manual" }.lowercase() }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key to it.value }

        val stepAcc = LinkedHashMap<String, MutableList<com.kaivoflow.core.model.StepRun>>()
        sorted.forEach { r -> r.stepRuns.forEach { s -> stepAcc.getOrPut(s.stepId) { mutableListOf() }.add(s) } }
        val steps = stepAcc.map { (id, list) ->
            val times = list.mapNotNull { it.durationMs?.takeIf { d -> d >= 0 } }
            StepInsight(
                stepId = id,
                name = list.first().stepName,
                executions = list.count { it.status != StepRunStatus.Skipped && it.status != StepRunStatus.Pending },
                failures = list.count { it.status == StepRunStatus.Failed },
                avgMs = times.takeIf { it.isNotEmpty() }?.average()?.toLong(),
                maxMs = times.maxOrNull(),
                lastError = list.firstOrNull { it.status == StepRunStatus.Failed }?.error,
            )
        }.sortedWith(compareByDescending<StepInsight> { it.failures }.thenByDescending { it.avgMs ?: 0L })

        val errors = sorted.filter { it.status == RunStatus.Failed }
            .mapNotNull { r ->
                val step = r.stepRuns.lastOrNull { it.status == StepRunStatus.Failed }
                val msg = (step?.error ?: r.error)?.let(::normalize) ?: return@mapNotNull null
                Triple(msg, r.startedAt, step?.stepName)
            }
            .groupBy { it.first }
            .map { (msg, list) -> ErrorGroup(msg, list.size, list.maxOf { it.second }, list.first().third) }
            .sortedWith(compareByDescending<ErrorGroup> { it.count }.thenByDescending { it.lastSeen })

        val streak = finished.takeWhile { it.status == RunStatus.Failed }.size
        val report = FlowInsightReport(
            total = sorted.size,
            succeeded = ok,
            failed = failed,
            canceled = canceled,
            successRate = if (finished.isEmpty()) null else ok.toDouble() / finished.size,
            avgMs = durations.takeIf { it.isNotEmpty() }?.average()?.toLong(),
            p50Ms = percentile(durations, 0.50),
            p95Ms = percentile(durations, 0.95),
            days = buckets,
            triggers = triggers,
            steps = steps,
            errors = errors,
            failureStreak = streak,
            lastRun = sorted.firstOrNull(),
            lastSuccessAt = finished.firstOrNull { it.status.isSuccess() }?.startedAt,
            lastFailureAt = finished.firstOrNull { it.status == RunStatus.Failed }?.startedAt,
            findings = emptyList(),
        )
        return report.copy(findings = findings(report, finished, now))
    }

    private fun findings(r: FlowInsightReport, finished: List<RunRecord>, now: Long): List<String> {
        val out = mutableListOf<String>()
        if (r.total == 0) return listOf("No runs yet. Run it once to start collecting insights.")
        if (r.failureStreak >= 2) out += "The last ${r.failureStreak} runs failed in a row."
        r.steps.firstOrNull { it.failures > 0 }?.let { s ->
            out += "\"${s.name}\" failed ${s.failures} of ${s.executions} times" + (s.lastError?.let { ": ${it.take(120)}" } ?: ".")
        }
        r.errors.firstOrNull { it.count >= 2 }?.let { e -> out += "The same error happened ${e.count} times: ${e.message.take(120)}" }
        // Speed: this week against the week before, when both have enough runs.
        val thisWeek = finished.filter { now - it.startedAt in 0..7 * DAY_MS }.mapNotNull { it.duration() }
        val lastWeek = finished.filter { now - it.startedAt in 7 * DAY_MS..14 * DAY_MS }.mapNotNull { it.duration() }
        if (thisWeek.size >= 3 && lastWeek.size >= 3) {
            val a = thisWeek.average()
            val b = lastWeek.average()
            if (b > 0 && a / b >= 1.5) out += "Runs are ${"%.1f".format(a / b)}× slower than the week before."
            else if (a > 0 && b / a >= 1.5) out += "Runs got ${"%.1f".format(b / a)}× faster than the week before."
        }
        r.steps.filter { it.failures == 0 && (it.avgMs ?: 0) > 0 }.maxByOrNull { it.avgMs ?: 0 }?.let { slow ->
            val share = r.avgMs?.takeIf { it > 0 }?.let { (slow.avgMs ?: 0).toDouble() / it }
            if (share != null && share >= 0.5 && (slow.avgMs ?: 0) >= 500) out += "\"${slow.name}\" takes most of the time (about ${formatMs(slow.avgMs ?: 0)} per run)."
        }
        if (out.isEmpty()) {
            out += if ((r.successRate ?: 0.0) >= 0.999) "Every finished run succeeded. Nothing needs attention." else "No single cause stands out."
        }
        return out
    }

    private fun dayBuckets(runs: List<RunRecord>, now: Long, days: Int, zone: TimeZone): List<DayBucket> {
        val cal = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val todayStart = cal.timeInMillis
        val starts = (days - 1 downTo 0).map { back ->
            Calendar.getInstance(zone).apply { timeInMillis = todayStart; add(Calendar.DAY_OF_YEAR, -back) }.timeInMillis
        }
        return starts.mapIndexed { i, start ->
            val end = if (i == starts.lastIndex) Long.MAX_VALUE else starts[i + 1]
            val inDay = runs.filter { it.startedAt in start until end }
            DayBucket(
                dayStart = start,
                succeeded = inDay.count { it.status.isSuccess() },
                failed = inDay.count { it.status == RunStatus.Failed },
                other = inDay.count { !it.status.isSuccess() && it.status != RunStatus.Failed },
            )
        }
    }

    /** Errors that differ only by ids, numbers or quotes count as one cause. */
    internal fun normalize(message: String): String = message.trim()
        .replace(Regex("\\b[0-9a-f]{8}-[0-9a-f-]{27,}\\b"), "<id>")
        .replace(Regex("\\d{3,}"), "<n>")
        .lines().first().take(200)

    private fun percentile(sorted: List<Long>, p: Double): Long? {
        if (sorted.isEmpty()) return null
        val idx = ((sorted.size - 1) * p).let { kotlin.math.round(it).toInt() }.coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun RunRecord.duration(): Long? = finishedAt?.let { it - startedAt }?.takeIf { it >= 0 }
    private fun RunStatus.isSuccess() = this == RunStatus.Succeeded || this == RunStatus.PartialSuccess
    private fun RunStatus.isFinished() = isSuccess() || this == RunStatus.Failed

    fun formatMs(ms: Long): String = when {
        ms < 1000 -> "${ms}ms"
        ms < 60_000 -> "%.1fs".format(ms / 1000.0)
        else -> "${ms / 60_000}m ${(ms / 1000) % 60}s"
    }
}
