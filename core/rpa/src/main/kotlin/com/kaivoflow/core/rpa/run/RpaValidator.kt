package com.kaivoflow.core.rpa.run

import com.kaivoflow.core.rpa.actions.FlowActions
import com.kaivoflow.core.rpa.actions.FlowLookup
import com.kaivoflow.core.rpa.actions.RunFlowActions
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.ErrorHandler
import com.kaivoflow.core.rpa.model.ErrorRule
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep

/**
 * Checks a flow before it runs, like Errors pane: missing required parameters, variables used
 * before any step sets them, bad %expressions%, invalid variable names. Pure.
 */
object RpaValidator {
    /** What a trigger hands the run it starts (its parts: %Trigger.Text%, %Trigger.Amount%…). */
    const val TRIGGER_VARIABLE = "Trigger"

    data class Issue(val stepId: String, val index: Int, val message: String, val warning: Boolean = false)

    fun check(flow: RpaFlow, subflow: String = RpaFlow.MAIN, flows: FlowLookup = FlowLookup.None): List<Issue> {
        val steps = flow.subflow(subflow)?.steps ?: return emptyList()
        // Input and output variables exist from the start, and %Trigger% when the flow has triggers.
        val known = flow.variables.mapTo(HashSet()) { it.name }
        if (flow.triggers.isNotEmpty()) known += TRIGGER_VARIABLE
        val issues = ArrayList<Issue>()
        BlockStructure.of(steps).issues.forEach { issues += Issue(steps[it.index].id, it.index, it.message) }
        issues += checkFlowControl(flow, subflow, steps)
        issues += checkRunFlow(flow, steps, flows)
        steps.forEachIndexed { i, step ->
            if (step.disabled) return@forEachIndexed
            issues += checkStep(step, i, known)
            issues += checkOnError(step, i, steps, flow)
            known += producedVariables(step, flows)
        }
        return issues.sortedBy { it.index }
    }

    private val SET_VAR = Regex("""\bsetVar\(\s*(['"`])([A-Za-z_][A-Za-z0-9_]*)\1""")

    /** Variables a step creates or changes (Run RPA flow: the called flow's outputs, found through [flows]). */
    fun producedVariables(step: RpaStep, flows: FlowLookup = FlowLookup.None): Set<String> {
        val spec = RpaCatalog.spec(step.action) ?: return emptySet()
        val out = HashSet<String>()
        if (step.action == RunFlowActions.runRpaFlow.spec.id && (step.params["WaitToComplete"] ?: "True").equals("true", true)) {
            flows.find(step.params["FlowId"].orEmpty())?.outputs?.forEach { v -> RunFlowActions.outputTarget(step, v)?.let(out::add) }
        }
        spec.outputs.forEach { o ->
            if (o.key in step.outputsOff) return@forEach
            if (o.visibleWhen.isNotEmpty() && !o.visibleWhen.all { (k, allowed) -> (step.params[k] ?: spec.param(k)?.default ?: "") in allowed }) return@forEach
            out += step.outputs[o.key] ?: o.defaultName
        }
        spec.params.filter { it.type == ParamType.VariableRef }.forEach { p -> RpaExpressions.variableName(step.params[p.key] ?: "")?.let(out::add) }
        // Scripts create variables with setVar('Name', …) written with a plain name.
        spec.params.filter { it.type == ParamType.Code }.forEach { p ->
            SET_VAR.findAll(step.params[p.key] ?: p.default ?: "").forEach { out += it.groupValues[2] }
        }
        step.onError.handlers.forEach { h -> h.rules.filter { it.kind == ErrorRule.Kind.SetVariable }.forEach { out += it.target } }
        return out
    }

    /**
     * Flow control's rules, with messages: label names unique, Go to targets defined, Run subflow targets
     * existing and not recursive, Exit subflow only inside a subflow.
     */
    private fun checkFlowControl(flow: RpaFlow, subflow: String, steps: List<RpaStep>): List<Issue> {
        val issues = ArrayList<Issue>()
        val labels = HashSet<String>()
        steps.forEachIndexed { i, s ->
            if (s.disabled || s.action != RpaRun.LABEL_ACTION) return@forEachIndexed
            val name = (s.params["LabelName"] ?: "").trim()
            if (name.isNotEmpty() && !labels.add(name.lowercase())) issues += Issue(s.id, i, "Another label is already called '$name'.")
        }
        val calls = callGraph(flow)
        steps.forEachIndexed { i, s ->
            if (s.disabled) return@forEachIndexed
            when (s.action) {
                FlowActions.goTo.spec.id -> {
                    val target = (s.params["Label"] ?: "").trim()
                    if (target.isNotEmpty() && target.lowercase() !in labels) issues += Issue(s.id, i, "Label '$target' doesn't exist in this subflow.")
                }
                FlowActions.runSubflow.spec.id -> if (!(s.params["InputAsExpression"] ?: "False").equals("true", true)) {
                    val target = (s.params["Function"] ?: "").trim()
                    when {
                        target.isEmpty() -> Unit
                        target == RpaFlow.MAIN || flow.subflow(target) == null -> issues += Issue(s.id, i, "Subflow '$target' doesn't exist.")
                        target == subflow || reaches(calls, target, subflow) -> issues += Issue(s.id, i, "A subflow can't run itself, directly or through other subflows.")
                    }
                }
                FlowActions.exitSubflow.spec.id -> if (subflow == RpaFlow.MAIN) issues += Issue(s.id, i, "Exit subflow only works inside a subflow, not in Main.")
            }
        }
        return issues
    }

    /**
     * Run RPA flow: the called flow must exist, required inputs need a value, and flows must not call each
     * other in a circle (recursion message).
     */
    private fun checkRunFlow(flow: RpaFlow, steps: List<RpaStep>, flows: FlowLookup): List<Issue> {
        val issues = ArrayList<Issue>()
        steps.forEachIndexed { i, s ->
            if (s.disabled || s.action != RunFlowActions.runRpaFlow.spec.id) return@forEachIndexed
            val id = s.params["FlowId"].orEmpty()
            if (id.isEmpty()) return@forEachIndexed
            val called = flows.find(id)
            if (called == null) { issues += Issue(s.id, i, "Parameter 'RPA flow': The flow '${s.params["FlowName"].orEmpty().ifBlank { id }}' doesn't exist anymore."); return@forEachIndexed }
            if (id == flow.id || callsFlow(called, flow.id, flows)) issues += Issue(s.id, i, RpaRun.RECURSION_MESSAGE)
            called.inputs.filter { !it.optional && it.defaultValue.isEmpty() && s.params[RunFlowActions.inputKey(it)].isNullOrEmpty() }.forEach {
                issues += Issue(s.id, i, "Parameter '${it.shownName}': Fill this in.")
            }
        }
        return issues
    }

    /** Does [from] (or any flow it runs) run the flow [target]? */
    private fun callsFlow(from: RpaFlow, target: String, flows: FlowLookup): Boolean {
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(from))
        while (queue.isNotEmpty()) {
            val f = queue.removeFirst()
            if (!seen.add(f.id)) continue
            for (sf in f.subflows) for (s in sf.steps) {
                if (s.disabled || s.action != RunFlowActions.runRpaFlow.spec.id) continue
                val id = s.params["FlowId"].orEmpty()
                if (id == target) return true
                flows.find(id)?.let(queue::add)
            }
        }
        return false
    }

    /** Which subflows each subflow runs (picked by name, not as an expression). */
    private fun callGraph(flow: RpaFlow): Map<String, Set<String>> = flow.subflows.associate { sf ->
        sf.name to sf.steps.filter { !it.disabled && it.action == FlowActions.runSubflow.spec.id && !(it.params["InputAsExpression"] ?: "False").equals("true", true) }
            .mapNotNull { it.params["Function"]?.trim()?.takeIf(String::isNotEmpty) }.toSet()
    }

    private fun reaches(calls: Map<String, Set<String>>, from: String, target: String): Boolean {
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(from))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (!seen.add(n)) continue
            for (next in calls[n].orEmpty()) { if (next == target) return true; queue += next }
        }
        return false
    }

    /** On error rules that point at something missing (a label, a subflow) or set an invalid variable name. */
    private fun checkOnError(step: RpaStep, index: Int, steps: List<RpaStep>, flow: RpaFlow): List<Issue> {
        val issues = ArrayList<Issue>()
        step.onError.handlers.forEach { h ->
            if (h.outcome == ErrorHandler.Outcome.GoToLabel && steps.none { it.action == RpaRun.LABEL_ACTION && (it.params["LabelName"] ?: "").equals(h.label, true) }) {
                issues += Issue(step.id, index, "On error: Label '${h.label}' doesn't exist in this subflow.")
            }
            h.rules.forEach { r ->
                if (r.kind == ErrorRule.Kind.RunSubflow && flow.subflow(r.target) == null) issues += Issue(step.id, index, "On error: Subflow '${r.target}' doesn't exist.")
                if (r.kind == ErrorRule.Kind.SetVariable && !RpaExpressions.isValidName(r.target)) issues += Issue(step.id, index, "On error: Variable '${r.target}': Use letters, digits and _, and don't start with a digit.")
            }
        }
        return issues
    }

    fun checkStep(step: RpaStep, index: Int, known: Set<String>): List<Issue> {
        val spec = RpaCatalog.spec(step.action) ?: return listOf(Issue(step.id, index, "This action isn't available in this version."))
        val issues = ArrayList<Issue>()
        spec.params.forEach { p ->
            if (!p.isVisible(step.params, spec)) return@forEach
            val v = step.params[p.key] ?: p.default ?: ""
            if (p.type == ParamType.Bool || p.type == ParamType.Choice) return@forEach
            if (p.type == ParamType.TableEditor || p.type == ParamType.FilterRules || p.type == ParamType.JoinRules) return@forEach
            if (v.isBlank()) {
                if (!p.optional) issues += Issue(step.id, index, "Parameter '${p.label}': Fill this in.")
                return@forEach
            }
            // Code is used as written: its % signs are the language's, not variables.
            if (p.type == ParamType.Code) return@forEach
            if (p.type == ParamType.VariableRef && RpaExpressions.variableName(v) == null) {
                issues += Issue(step.id, index, "Parameter '${p.label}': Pick a variable here.")
                return@forEach
            }
            runCatching { RpaExpressions.split(v) }.onFailure { issues += Issue(step.id, index, "Parameter '${p.label}': ${it.message}") }
            // The designer treats a variable that no earlier step creates as an error.
            RpaExpressions.referencedVariables(v).filter { it !in known }.forEach {
                issues += Issue(step.id, index, "Parameter '${p.label}': Variable '$it' doesn't exist.")
            }
        }
        spec.outputs.forEach { o ->
            val name = step.outputs[o.key] ?: o.defaultName
            if (o.key !in step.outputsOff && !RpaExpressions.isValidName(name)) issues += Issue(step.id, index, "Variable '$name': Use letters, digits and _, and don't start with a digit.")
        }
        return issues
    }
}
