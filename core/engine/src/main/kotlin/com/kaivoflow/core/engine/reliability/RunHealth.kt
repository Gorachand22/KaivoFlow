package com.kaivoflow.core.engine.reliability

import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus

/** What the health dashboard knows about one Flow besides its Runs. */
data class RunHealthFlow(
    val id: String,
    val name: String,
    /** Published and listening for its trigger. */
    val active: Boolean,
    val hasErrorFlow: Boolean = false,
)

enum class RunHealthState(val label: String) {
    Failing("Failing"),
    Degraded("Unstable"),
    Healthy("Healthy"),
    Idle("No runs yet"),
    Paused("Not active"),
}

data class RunHealthRow(
    val flowId: String,
    val name: String,
    val state: RunHealthState,
    val runs24h: Int,
    val failures24h: Int,
    /** Share of the last [RunHealth.RECENT_RUNS] finished Runs that succeeded; null with no finished Run. */
    val successRate: Double?,
    val lastRunAt: Long?,
    val lastStatus: RunStatus?,
    val lastError: String?,
    /** Failed Runs in a row, newest first. */
    val failureStreak: Int,
    val avgDurationMs: Long?,
    val hasErrorFlow: Boolean,
)

data class RunHealthReport(
    val rows: List<RunHealthRow>,
    val activeFlows: Int,
    val runs24h: Int,
    val failures24h: Int,
    /** 0..100: share of successful Runs in the last 24 hours, 100 when nothing ran. */
    val score: Int,
) {
    val failing: Int get() = rows.count { it.state == RunHealthState.Failing }
}

/**
 * The health dashboard for automatic Runs, as a pure function of Flows and their stored Runs.
 *
 * Rules: an inactive Flow is Paused, an active Flow without a finished Run is Idle, three failures in a row (or a failed last
 * Run with fewer than half of the recent Runs succeeding) is Failing, a failed last Run or under 90% recent success is
 * Unstable, anything else is Healthy. Running, queued and canceled Runs never count as a success or a failure.
 */
object RunHealth {
    const val RECENT_RUNS = 20
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun report(flows: List<RunHealthFlow>, runs: List<RunRecord>, now: Long): RunHealthReport {
        val byFlow = runs.groupBy { it.flowId }
        val rows = flows.map { flow -> row(flow, byFlow[flow.id].orEmpty(), now) }
            .sortedWith(compareBy<RunHealthRow> { it.state.ordinal }.thenByDescending { it.lastRunAt ?: 0L })
        val recent = runs.filter { now - it.startedAt in 0..DAY_MS && it.status.isFinal() }
        val ok = recent.count { it.status.isSuccess() }
        val failed = recent.count { it.status == RunStatus.Failed }
        val score = if (ok + failed == 0) 100 else (ok * 100.0 / (ok + failed)).toInt()
        return RunHealthReport(rows, flows.count { it.active }, recent.size, failed, score)
    }

    private fun row(flow: RunHealthFlow, runs: List<RunRecord>, now: Long): RunHealthRow {
        val finished = runs.filter { it.status.isFinal() }.sortedByDescending { it.startedAt }
        val window = finished.take(RECENT_RUNS)
        val rate = if (window.isEmpty()) null else window.count { it.status.isSuccess() }.toDouble() / window.size
        val streak = finished.takeWhile { it.status == RunStatus.Failed }.size
        val last = finished.firstOrNull()
        val day = finished.filter { now - it.startedAt in 0..DAY_MS }
        val durations = window.mapNotNull { r -> r.finishedAt?.let { it - r.startedAt }?.takeIf { it >= 0 } }
        val state = when {
            !flow.active -> RunHealthState.Paused
            last == null -> RunHealthState.Idle
            streak >= 3 || (last.status == RunStatus.Failed && (rate ?: 0.0) < 0.5) -> RunHealthState.Failing
            last.status == RunStatus.Failed || (rate ?: 1.0) < 0.9 -> RunHealthState.Degraded
            else -> RunHealthState.Healthy
        }
        return RunHealthRow(
            flowId = flow.id,
            name = flow.name,
            state = state,
            runs24h = day.size,
            failures24h = day.count { it.status == RunStatus.Failed },
            successRate = rate,
            lastRunAt = last?.startedAt,
            lastStatus = last?.status,
            lastError = finished.firstOrNull { it.status == RunStatus.Failed }?.error,
            failureStreak = streak,
            avgDurationMs = durations.takeIf { it.isNotEmpty() }?.average()?.toLong(),
            hasErrorFlow = flow.hasErrorFlow,
        )
    }

    private fun RunStatus.isSuccess() = this == RunStatus.Succeeded || this == RunStatus.PartialSuccess
    private fun RunStatus.isFinal() = isSuccess() || this == RunStatus.Failed
}
