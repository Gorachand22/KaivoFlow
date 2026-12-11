package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.J
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.StepTools
import com.kaivoflow.core.ai.ToolRisk
import com.kaivoflow.core.engine.SparkSamples
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.StepNode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Runs one Step of a draft for a test and returns the items of every output port. The app binds this to the Flow engine. */
fun interface StepTester {
    suspend fun test(flow: Flow, stepId: String, input: List<FlowData>, upstream: Map<String, Map<Int, List<FlowData>>>): StepTestResult
}

data class StepTestResult(val ok: Boolean, val error: String?, val ports: Map<Int, List<FlowData>>, val durationMs: Long? = null)

/**
 * The assistant's sandbox for a draft: it runs Steps the way the real run would feed them, so the model sees the actual data
 * each Step receives and returns and can write the next Step's settings against real field names.
 *
 *  - Real input. A Step is tested with what its parents really produce: their outputs are computed first (and cached), a
 *    Trigger gives its sample event, and items are taken from the exact output port each connection leaves, so an if/switch
 *    sends them down the branch the real run would take. `$step("Name")` references see the outputs of earlier Steps too.
 *  - Nothing acts on the world by default. A Step that would send, post, write or delete is simulated: its input passes
 *    through, marked, and the report says what it would have done. A real run of such a Step happens only when the model asks
 *    for it with `realRun`, and then the approval policy asks the person first ([riskFor]). Deleting is never really run.
 *  - Steps that read private data on the phone (location, contacts) are not read for real either, because the result would
 *    be sent to the AI provider; they return a realistic sample shaped like the real output.
 *  - Pinned outputs. Like n8n's pin data, `mockOutputs` fixes what a Step returns for one test (by Step id or name), so every
 *    branch can be tested: pin the location at home to test the "at home" branch, elsewhere to test the other.
 *  - Results stay valid only while nothing they depend on changes: change a Step's settings or wiring, or anything upstream,
 *    and it is computed again.
 */
class DraftTestBench(
    private val draft: FlowDraft,
    private val tester: StepTester?,
    private val redactor: Redactor = Redactor(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val key: Int, val ports: Map<Int, List<FlowData>>, val ok: Boolean, val note: String, val simulated: Boolean)

    private val cache = HashMap<String, Entry>()
    private val lock = Mutex()

    /** Outputs pinned for the call in progress (by Step id or lower-case name). Calls are serialized by [lock]. */
    private var pinned: Map<String, Map<String, Any?>> = emptyMap()

    private fun pin(mocks: Map<String, Map<String, Any?>>) {
        pinned = mocks.entries.associate { (k, v) -> k.trim().lowercase() to v }
    }

    private fun pinnedFor(step: StepNode): Map<String, Any?>? = pinned[step.id.lowercase()] ?: pinned[step.name.trim().lowercase()]

    /** The risk of a test call: a sandbox test reads only; a real run is as risky as the riskiest Step it would run. */
    fun riskFor(stepRef: String?, realRun: Boolean): ToolRisk {
        if (!realRun) return ToolRisk.Read
        val flow = draft.flow
        val steps = if (stepRef == null) flow.steps else listOfNotNull(draft.find(stepRef))
        return steps.filter { !it.isTrigger && !StepTools.isSafeToTest(it.type, it.params) }
            .map { StepTools.riskOf(it.type, it.params) }.maxByOrNull { it.ordinal } ?: ToolRisk.Read
    }

    /** Tests one Step with [inputData] or, when null, with what its parents really produce. */
    suspend fun testStep(
        stepRef: String,
        inputData: Map<String, Any?>?,
        realRun: Boolean,
        mockOutputs: Map<String, Map<String, Any?>> = emptyMap(),
    ): Report = lock.withLock {
        pin(mockOutputs)
        val flow = draft.flow
        val step = draft.find(stepRef) ?: return@withLock Report(false, draft.missing(stepRef))
        val memo = HashMap<String, Entry>()
        val entry = if (inputData != null) {
            val upstream = upstreamOf(flow, step, realRun, memo)
            runStep(flow, step, listOf(FlowData(json = inputData)), upstream, realRun, key = 0).also { cache.remove(step.id) }
        } else {
            outputOf(flow, step, realRun, memo, depth = 0)
        }
        val input = if (inputData != null) listOf(FlowData(json = inputData)) else inputOf(flow, step, realRun, memo)
        Report(entry.ok, buildString {
            appendLine("Test of \"${step.name}\" (${step.id}, ${step.type}): ${if (entry.ok) "OK" else "FAILED"}${if (entry.simulated) ", simulated" else ""}")
            if (entry.note.isNotBlank()) appendLine(entry.note)
            appendLine("Input (${input.size} item(s)):")
            appendLine(items(input))
            appendLine(ports(step, entry.ports))
        }.trimEnd())
    }

    /** Walks the whole draft from its Trigger, in the order a real run would, and reports what each Step received and returned. */
    suspend fun testFlow(
        inputData: Map<String, Any?>?,
        realRun: Boolean,
        mockOutputs: Map<String, Map<String, Any?>> = emptyMap(),
    ): Report = lock.withLock {
        pin(mockOutputs)
        val flow = draft.flow
        val trigger = flow.steps.firstOrNull { it.isTrigger } ?: return@withLock Report(false, "The draft has no Trigger to start a test from. Add one first.")
        val memo = HashMap<String, Entry>()
        if (inputData != null) {
            memo[trigger.id] = Entry(0, mapOf(0 to listOf(FlowData(json = inputData))), true, "test input given by you", false)
        }
        val order = topologicalFrom(flow, trigger.id)
        var allOk = true
        val text = buildString {
            appendLine("Sandbox test of the whole draft (${order.size} reachable Steps)${if (realRun) ", real run" else ", side effects simulated"}:")
            order.forEach { id ->
                val s = flow.step(id) ?: return@forEach
                val e = outputOf(flow, s, realRun, memo, depth = 0)
                if (!e.ok) allOk = false
                val out = e.ports.entries.sortedBy { it.key }.joinToString(", ") { (p, list) -> "port $p: ${list.size}" }.ifEmpty { "no items" }
                appendLine("- \"${s.name}\" (${s.id}, ${s.type}): ${if (e.ok) "OK" else "FAILED"}${if (e.simulated) " (simulated)" else ""}; $out" +
                    if (e.note.isNotBlank()) ". ${e.note.lineSequence().first().take(220)}" else "")
            }
            val unreached = flow.steps.filter { it.id !in order }
            if (unreached.isNotEmpty()) appendLine("Not reachable from the Trigger, so never run: ${unreached.joinToString { "\"${it.name}\" ${it.id}" }}")
            val last = order.lastOrNull()?.let { memo[it] }
            if (last != null) {
                appendLine("Data at the end of the run:")
                appendLine(items(last.ports.entries.sortedBy { it.key }.flatMap { it.value }))
            }
        }
        Report(allOk, text.trimEnd())
    }

    /** What a Step will receive: each parent's real output with its fields and the exact expressions to use them. */
    suspend fun dataFor(stepRef: String): Report = lock.withLock {
        pin(emptyMap())
        val flow = draft.flow
        val step = draft.find(stepRef) ?: return@withLock Report(false, draft.missing(stepRef))
        val memo = HashMap<String, Entry>()
        val incoming = flow.streams.filter { it.toStepId == step.id }
        if (incoming.isEmpty()) return@withLock Report(true, "\"${step.name}\" has no input connection${if (step.isTrigger) " (it is the Trigger)" else ""}, so it receives no items. Connect it first.")
        Report(true, buildString {
            appendLine("Data arriving at \"${step.name}\" (${step.id}), computed in the sandbox:")
            incoming.forEach { e ->
                val parent = flow.step(e.fromStepId) ?: return@forEach
                val out = outputOf(flow, parent, false, memo, depth = 0)
                val list = out.ports[e.fromPort].orEmpty()
                appendLine("From \"${parent.name}\" (${parent.type}) port ${e.fromPort}: ${list.size} item(s)${if (out.simulated) ", simulated" else ""}")
                val first = list.firstOrNull()?.json
                if (first == null || first.isEmpty()) appendLine("  (no fields)") else fields(first).forEach { (path, sample) ->
                    appendLine("  - {{ \$json.$path }}  or  {{ \$step(\"${parent.name}\").first.$path }}  e.g. $sample")
                }
            }
        }.trimEnd())
    }

    data class Report(val ok: Boolean, val text: String)

    // ------------------------------------------------------------------------------------------------------------ engine

    private suspend fun outputOf(flow: Flow, step: StepNode, realRun: Boolean, memo: MutableMap<String, Entry>, depth: Int): Entry {
        memo[step.id]?.let { return it }
        pinnedFor(step)?.let { out ->
            val e = Entry(0, mapOf(0 to listOf(FlowData(json = out))), true, "Pinned test output (mockOutputs).", false)
            memo[step.id] = e
            return e
        }
        if (depth > MAX_DEPTH) return Entry(0, emptyMap(), false, "The chain above this Step is too long or loops; test it with inputData.", false)
        val input = inputOf(flow, step, realRun, memo, depth)
        val key = keyOf(step, input)
        cache[step.id]?.takeIf { it.key == key && (!realRun || !it.simulated) }?.let { memo[step.id] = it; return it }
        val upstream = memo.filterValues { it.ok }.mapValues { it.value.ports }
        val entry = runStep(flow, step, input, upstream, realRun, key)
        cache[step.id] = entry
        memo[step.id] = entry
        return entry
    }

    private suspend fun inputOf(flow: Flow, step: StepNode, realRun: Boolean, memo: MutableMap<String, Entry>, depth: Int = 0): List<FlowData> {
        if (step.isTrigger) return emptyList()
        return flow.streams.filter { it.toStepId == step.id }.flatMap { e ->
            val parent = flow.step(e.fromStepId) ?: return@flatMap emptyList()
            outputOf(flow, parent, realRun, memo, depth + 1).ports[e.fromPort].orEmpty()
        }
    }

    private suspend fun upstreamOf(flow: Flow, step: StepNode, realRun: Boolean, memo: MutableMap<String, Entry>): Map<String, Map<Int, List<FlowData>>> {
        inputOf(flow, step, realRun, memo)
        return memo.filterValues { it.ok }.mapValues { it.value.ports }
    }

    private suspend fun runStep(flow: Flow, step: StepNode, input: List<FlowData>, upstream: Map<String, Map<Int, List<FlowData>>>, realRun: Boolean, key: Int): Entry {
        if (step.disabled) return Entry(key, mapOf(0 to input), true, "This Step is switched off; items pass through it unchanged.", false)
        if (step.isTrigger) {
            val sample = SparkSamples.payload(step, clock(), "", "test")
            return Entry(key, mapOf(0 to listOf(FlowData(json = sample))), true, "Sample event of this Trigger (what a real event looks like).", false)
        }
        val hasInputs = flow.streams.any { it.toStepId == step.id }
        if (hasInputs && input.isEmpty()) {
            return Entry(key, emptyMap(), true, "No items reached this Step in the test (the branch before it was not taken, or a parent produced nothing).", false)
        }
        val risk = StepTools.riskOf(step.type, step.params)
        val safe = StepTools.isSafeToTest(step.type, step.params)
        if (!safe && (risk == ToolRisk.Destructive || !realRun)) {
            sampleFor(step, input)?.let { sample ->
                return Entry(key, mapOf(0 to sample), true,
                    "It reads private data from the phone, so a realistic sample was used instead of the real value. " +
                        "To test a specific case (for example at home), pin this Step's output with mockOutputs.", true)
            }
            val shown = step.params.entries.take(6).joinToString(", ") { (k, v) -> "$k=" + redactor.redact(v?.toString().orEmpty()).take(80) }
            val marked = input.ifEmpty { listOf(FlowData()) }.map { it.copy(json = it.json + ("_sandbox" to "simulated")) }
            val why = if (risk == ToolRisk.Destructive) "Deleting is never run in a test." else "It would act on the world, so it was simulated (pass realRun to run it for real after the person approves)."
            return Entry(key, mapOf(0 to marked), true, "$why It would run with: $shown", true)
        }
        val t = tester ?: return Entry(key, emptyMap(), false, "The test engine is not available here.", false)
        return try {
            val r = t.test(flow, step.id, input, upstream)
            Entry(key, r.ports, r.ok, r.error?.let { "Error: ${redactor.redact(it).take(400)}" }.orEmpty(), false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Entry(key, emptyMap(), false, "Error: ${redactor.redact(e.message ?: e::class.java.simpleName).take(300)}", false)
        }
    }

    /**
     * A sample shaped exactly like the real output of a Step that reads private data, so the Steps after it see the fields they
     * expect. Null for Steps that act on the world: those pass their input through.
     */
    private fun sampleFor(step: StepNode, input: List<FlowData>): List<FlowData>? {
        fun field(default: String) = step.params["outputField"]?.toString()?.trim()?.takeIf { it.isNotEmpty() && !it.contains("{{") } ?: default
        return when (step.type) {
            "device.location" -> listOf(FlowData(json = mapOf(field("location") to mapOf(
                "available" to true, "latitude" to 28.6139, "longitude" to 77.209, "accuracyMeters" to 20.0,
                "provider" to "sample", "timestamp" to clock(),
            ))))
            "device.contact" -> input.ifEmpty { listOf(FlowData()) }.map {
                it.copy(json = it.json + mapOf(field("contact") to mapOf("found" to true, "name" to "Sample Contact", "phone" to "+910000000000"), "found" to true))
            }
            else -> null
        }
    }

    private fun keyOf(step: StepNode, input: List<FlowData>): Int =
        listOf(step.type, step.params, step.disabled, input.map { it.json }).hashCode()

    private fun topologicalFrom(flow: Flow, start: String): List<String> {
        val reach = HashSet<String>()
        val stack = ArrayDeque(listOf(start))
        while (stack.isNotEmpty()) {
            val id = stack.removeLast()
            if (reach.add(id)) flow.streams.filter { it.fromStepId == id }.forEach { stack.addLast(it.toStepId) }
        }
        val order = ArrayList<String>()
        val remaining = reach.toMutableSet()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { id -> flow.streams.none { it.toStepId == id && it.fromStepId in remaining } }
            if (ready.isEmpty()) { order += remaining.sorted(); break } // a cycle: run the rest in a stable order
            ready.sortedBy { flow.steps.indexOfFirst { s -> s.id == it } }.forEach { order += it; remaining -= it }
        }
        return order
    }

    // ------------------------------------------------------------------------------------------------------------ text

    private fun ports(step: StepNode, ports: Map<Int, List<FlowData>>): String = buildString {
        if (ports.isEmpty() || ports.values.all { it.isEmpty() }) { append("Output: no items."); return@buildString }
        ports.entries.sortedBy { it.key }.forEach { (p, list) ->
            appendLine("Output port $p (${list.size} item(s)):")
            appendLine(items(list))
            list.firstOrNull()?.json?.takeIf { it.isNotEmpty() }?.let { first ->
                appendLine("Fields for the next Step: " + fields(first).take(14).joinToString("; ") { (path, sample) -> "{{ \$json.$path }} e.g. $sample" })
            }
        }
    }.trimEnd()

    private fun items(list: List<FlowData>): String =
        if (list.isEmpty()) "  (none)" else list.take(2).mapIndexed { i, it ->
            val text = redactor.redact(J.write(it.json))
            "  [$i] " + if (text.length > 700) text.take(700) + "…" else text
        }.joinToString("\n") + if (list.size > 2) "\n  … and ${list.size - 2} more" else ""

    /** Field paths of an item (one level of nesting), each with a short sample value. */
    private fun fields(json: Map<String, Any?>): List<Pair<String, String>> = buildList {
        json.forEach { (k, v) ->
            if (v is Map<*, *> && v.isNotEmpty()) v.entries.take(8).forEach { (ck, cv) -> add("$k.$ck" to sample(cv)) } else add(k to sample(v))
        }
    }

    private fun sample(v: Any?): String = when (v) {
        null -> "null"
        is String -> "\"" + redactor.redact(v).take(40) + (if (v.length > 40) "…" else "") + "\""
        is Number, is Boolean -> v.toString()
        is List<*> -> "list of ${v.size}"
        is Map<*, *> -> "object"
        else -> v.toString().take(40)
    }

    private companion object { const val MAX_DEPTH = 40 }
}
