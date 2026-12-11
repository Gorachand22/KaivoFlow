package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentOutcome
import com.kaivoflow.core.ai.AgentResult

/**
 * When a building agent that ran out of steps may carry on.
 *
 * n8n stops an agent at its iteration limit with an error, however close it was to done. A fixed "continue twice" is not
 * better: a big Flow needs more, and a stuck agent should not get even one more round. So the rule is about progress, not a
 * count: the agent may continue as long as its last round moved the draft forward (a successful edit, or fewer open problems).
 * A round that changed nothing ends the work, and a hard cap and the turn's token budget bound it in any case.
 */
object ContinuationPolicy {
    /** Upper bound on extra rounds in one turn, however much progress is made. */
    const val MAX_ROUNDS = 8

    /** How far the draft is: edits that worked, and problems still open. */
    data class Snapshot(val okEdits: Int, val problems: Int)

    fun snapshot(draft: FlowDraft, problems: Int): Snapshot = Snapshot(draft.edits.count { it.ok }, problems)

    fun ranOutOfSteps(r: AgentResult): Boolean = r.outcome == AgentOutcome.IterationLimit || r.outcome == AgentOutcome.ToolCallLimit

    fun madeProgress(before: Snapshot, after: Snapshot): Boolean = after.okEdits > before.okEdits || after.problems < before.problems

    /** True when one more round is worth it: limits hit, the last round moved, and the cap is not reached. */
    fun shouldContinue(r: AgentResult, before: Snapshot, after: Snapshot, roundsDone: Int): Boolean =
        ranOutOfSteps(r) && roundsDone < MAX_ROUNDS && madeProgress(before, after)
}
