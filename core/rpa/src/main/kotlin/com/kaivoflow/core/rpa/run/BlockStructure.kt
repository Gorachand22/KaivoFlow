package com.kaivoflow.core.rpa.run

import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.model.RpaStep

/**
 * The block layout of a subflow's flat step list (If … Else if … Else … End, Switch … Case … Default case … End,
 * Loop / For each / Loop condition … End): where each block ends, where its branches are, how deep each step
 * is indented, and structure errors (its exact messages). Used by the run, the validator and
 * the designer's indentation. Pure.
 */
class BlockStructure private constructor(
    /** Indentation level of each step (branches and End sit at their opener's level). */
    val depth: IntArray,
    private val endOf: Map<Int, Int>,
    private val openerOf: Map<Int, Int>,
    private val nextBranchOf: Map<Int, Int>,
    private val loopOf: Map<Int, Int>,
    private val errorBlockOf: Map<Int, Int>,
    private val regionEndOf: Map<Int, Int>,
    val issues: List<Issue>,
) {
    data class Issue(val index: Int, val message: String)

    /** The End of the block opened at [opener], or null when it is missing. */
    fun endOf(opener: Int): Int? = endOf[opener]

    /** The opener a branch or End belongs to. */
    fun openerOf(index: Int): Int? = openerOf[index]

    /** From an If / Else if / Switch / Case: the next branch of the same block, or its End. */
    fun nextBranch(index: Int): Int? = nextBranchOf[index]

    /** The innermost loop around [index] (for Exit loop / Next loop). */
    fun loopAround(index: Int): Int? = loopOf[index]

    /** The innermost On block error around [index]. */
    fun errorBlockAround(index: Int): Int? = errorBlockOf[index]

    /** The End region of the Region at [index]. */
    fun regionEnd(region: Int): Int? = regionEndOf[region]

    /** Steps from [opener] to its End inclusive (the opener alone when End is missing). */
    fun blockRange(opener: Int): IntRange = opener..(endOf[opener] ?: opener)

    val isValid: Boolean get() = issues.isEmpty()

    companion object {
        fun roleOf(step: RpaStep): BlockRole = RpaCatalog.spec(step.action)?.block ?: BlockRole.None

        fun of(steps: List<RpaStep>): BlockStructure {
            val depth = IntArray(steps.size)
            val endOf = HashMap<Int, Int>()
            val openerOf = HashMap<Int, Int>()
            val nextBranch = HashMap<Int, Int>()
            val loopOf = HashMap<Int, Int>()
            val errorBlockOf = HashMap<Int, Int>()
            val regionEndOf = HashMap<Int, Int>()
            val issues = ArrayList<Issue>()

            class Open(val index: Int, val role: BlockRole) {
                var lastBranch = index
                var sawElse = false
                var sawDefault = false
                var sawCase = false
            }
            val stack = ArrayDeque<Open>()
            fun innermostLoop() = stack.lastOrNull { it.role == BlockRole.Loop }?.index
            fun innermostErrorBlock() = stack.lastOrNull { it.role == BlockRole.ErrorBlock }?.index

            /** An open Region and the block it was opened in (it must close in the same block). */
            class OpenRegion(val index: Int, val blockDepth: Int, val block: Open?)
            val regions = ArrayDeque<OpenRegion>()
            val intersect = "A region must start and end inside the same block."

            steps.forEachIndexed { i, step ->
                val role = roleOf(step)
                val top = stack.lastOrNull()
                depth[i] = stack.size + regions.size
                // Inside a Switch, only Case / Default case (and End) may sit directly in the switch scope.
                if (top?.role == BlockRole.Switch && !top.sawCase && !top.sawDefault && role != BlockRole.Case && role != BlockRole.DefaultCase && role != BlockRole.End) {
                    issues += Issue(i, "Inside a Switch, actions must sit under a Case or Default case.")
                }
                innermostLoop()?.let { loopOf[i] = it }
                innermostErrorBlock()?.let { errorBlockOf[i] = it }
                when (role) {
                    BlockRole.If, BlockRole.Switch, BlockRole.Loop, BlockRole.SafeStop, BlockRole.ErrorBlock -> stack.addLast(Open(i, role))
                    BlockRole.Region -> regions.addLast(OpenRegion(i, stack.size, top))
                    BlockRole.EndRegion -> {
                        val r = regions.removeLastOrNull()
                        if (r == null) issues += Issue(i, "This End region has no Region to close.")
                        else {
                            depth[i] = stack.size + regions.size
                            regionEndOf[r.index] = i
                            if (r.blockDepth != stack.size || r.block !== top) issues += Issue(i, intersect)
                        }
                    }
                    BlockRole.ElseIf, BlockRole.Else -> {
                        if (top == null || top.role != BlockRole.If) {
                            issues += Issue(i, if (role == BlockRole.Else) "Else must be inside an If block." else "Else if must be inside an If block.")
                        } else {
                            depth[i] = stack.size - 1 + regions.size
                            when {
                                role == BlockRole.ElseIf && top.sawElse -> issues += Issue(i, "Else if must come before Else.")
                                role == BlockRole.Else && top.sawElse -> issues += Issue(i, "This If already has an Else.")
                            }
                            if (role == BlockRole.Else) top.sawElse = true
                            nextBranch[top.lastBranch] = i
                            top.lastBranch = i
                            openerOf[i] = top.index
                        }
                    }
                    BlockRole.Case, BlockRole.DefaultCase -> {
                        if (top == null || top.role != BlockRole.Switch) {
                            issues += Issue(i, if (role == BlockRole.Case) "Case must be inside a Switch block." else "Default case must be inside a Switch block.")
                        } else {
                            depth[i] = stack.size - 1 + regions.size
                            when {
                                role == BlockRole.Case && top.sawDefault -> issues += Issue(i, "Case must come before Default case.")
                                role == BlockRole.DefaultCase && top.sawDefault -> issues += Issue(i, "This Switch already has a Default case.")
                            }
                            if (role == BlockRole.Case) top.sawCase = true else top.sawDefault = true
                            nextBranch[top.lastBranch] = i
                            top.lastBranch = i
                            openerOf[i] = top.index
                        }
                    }
                    BlockRole.End -> {
                        if (top == null) {
                            issues += Issue(i, "This End has no block to close.")
                        } else {
                            stack.removeLast()
                            if (regions.any { it.block === top }) issues += Issue(i, intersect)
                            depth[i] = stack.size + regions.size
                            endOf[top.index] = i
                            openerOf[i] = top.index
                            nextBranch[top.lastBranch] = i
                            loopOf.remove(i)
                            stack.lastOrNull { it.role == BlockRole.Loop }?.let { loopOf[i] = it.index }
                            errorBlockOf.remove(i)
                            stack.lastOrNull { it.role == BlockRole.ErrorBlock }?.let { errorBlockOf[i] = it.index }
                        }
                    }
                    BlockRole.ExitLoop -> if (innermostLoop() == null) issues += Issue(i, "Exit loop must be inside a loop.")
                    BlockRole.NextLoop -> if (innermostLoop() == null) issues += Issue(i, "Next loop must be inside a loop.")
                    else -> Unit
                }
            }
            stack.forEach { issues += Issue(it.index, "This block has no End.") }
            regions.forEach { issues += Issue(it.index, "This region has no End region.") }
            return BlockStructure(depth, endOf, openerOf, nextBranch, loopOf, errorBlockOf, regionEndOf, issues.sortedBy { it.index })
        }
    }
}
