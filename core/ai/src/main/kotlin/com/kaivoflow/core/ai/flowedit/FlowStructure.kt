package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.model.Flow

/** One thing wrong with the shape of a Flow, in words the assistant can act on. [stepIds] are the Steps involved. */
data class StructureIssue(val message: String, val stepIds: List<String> = emptyList())

/**
 * Checks the shape of a draft: is there exactly one Trigger, is anything duplicated, can every Step be reached from the
 * Trigger. The app's own validator checks settings Step by Step; this is what it does not look at, and what a person sees at
 * a glance on the canvas and a model reading a list of settings does not.
 *
 * Pure and cheap: it runs after every build, so the assistant cannot hand over a Flow whose second "Low Battery Alert" is
 * connected to nothing and think it is done.
 */
object FlowStructure {
    fun check(flow: Flow): List<StructureIssue> {
        val out = ArrayList<StructureIssue>()
        if (flow.steps.isEmpty()) return out

        val triggers = flow.steps.filter { it.isTrigger }
        when {
            triggers.isEmpty() ->
                out += StructureIssue("The Flow has no Trigger, so nothing starts it. Add exactly one Trigger Step and connect it to the first action.")
            triggers.size > 1 ->
                out += StructureIssue(
                    "The Flow has ${triggers.size} Triggers (${triggers.joinToString { "\"${it.name}\" ${it.id}" }}). A Flow starts from exactly one. " +
                        "Keep one with remove_step on the others and check the other condition with a Step (for example a read Step then flow.if).",
                    triggers.map { it.id },
                )
        }

        // The same Step twice is almost always a repeated add_step, and a name that appears twice cannot be addressed by name.
        flow.steps.groupBy { it.type to it.name.trim().lowercase() }.values.filter { it.size > 1 }.forEach { dupes ->
            out += StructureIssue(
                "\"${dupes.first().name}\" (${dupes.first().type}) exists ${dupes.size} times: ${dupes.joinToString { it.id }}. " +
                    "Keep one: remove_step the extra by id, or give it a different name if you really need both.",
                dupes.map { it.id },
            )
        }

        // Everything must be reachable from a Trigger, or it can never run.
        if (triggers.isNotEmpty()) {
            val reached = HashSet<String>()
            val queue = ArrayDeque(triggers.map { it.id })
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                if (!reached.add(id)) continue
                flow.streams.filter { it.fromStepId == id }.forEach { queue.addLast(it.toStepId) }
            }
            flow.steps.filter { it.id !in reached && !it.isTrigger }.forEach { s ->
                val hasInput = flow.streams.any { it.toStepId == s.id }
                out += StructureIssue(
                    "\"${s.name}\" (${s.id}) is not reachable from the Trigger" +
                        (if (hasInput) ", it only hangs off other Steps that are not connected either." else ", it has no input connection.") +
                        " Connect it with connect_steps, or remove_step it if it is not needed.",
                    listOf(s.id),
                )
            }
        }
        return out
    }

    /** The issues as one block of text for a tool result, or null when the shape is fine. */
    fun report(flow: Flow): String? =
        check(flow).takeIf { it.isNotEmpty() }?.joinToString("\n") { "- ${it.message}" }
}

/**
 * A short, exact picture of the draft for an agent that did not make the latest edits itself: every Step with its id and where it
 * leads, then what is still wrong. A coordinator reads this after a sub-agent worked, so it never plans on a draft that changed.
 */
object DraftReport {
    fun of(flow: Flow): String = buildString {
        if (flow.steps.isEmpty()) { append("The draft has no Steps."); return@buildString }
        appendLine("Draft now (${flow.steps.size} Steps, ${flow.streams.size} connections):")
        flow.steps.forEach { s ->
            val outs = flow.streams.filter { it.fromStepId == s.id }.joinToString { it.toStepId + if (it.fromPort != 0) "@${it.fromPort}" else "" }
            appendLine("- ${s.id} \"${s.name}\" (${s.type})" + if (outs.isNotEmpty()) " -> $outs" else "")
        }
        val problems = FlowStructure.check(flow)
        if (problems.isEmpty()) append("Shape check: no problems.") else {
            appendLine("Shape problems still open:")
            problems.forEach { appendLine("- ${it.message}") }
        }
    }.trimEnd()
}
