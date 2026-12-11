package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.engine.FlowValidator
import com.kaivoflow.core.engine.NodeRegistry
import com.kaivoflow.core.engine.ValidationIssue
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.Lifecycle
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeRole
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory

/**
 * Result of a weighted relevance search in the node catalog.
 */
data class CatalogSearchResult(
    val spec: NodeSpec,
    val score: Int,
    val matchReason: String,
)

/**
 * What the Ask AI assistant may put into a Flow, read from the real Step catalog so the prompt, the
 * tools and the validator can never disagree with what the app can run (audit 7.3).
 *
 * New Steps are limited to Stable and Beta main Steps. Legacy, Hidden and Removed Steps are not offered
 * and not accepted for new additions; a Step already in the open Flow stays untouched whatever its type.
 * [aliases] maps old ids to current ones (the host passes the catalog's rename table), so an old id the model
 * remembers is fixed instead of rejected.
 */
class AssistantCatalog(private val registry: NodeRegistry, private val aliases: Map<String, String> = emptyMap()) {
    private val specsById: Map<String, NodeSpec> = registry.specs.associateBy { it.id }

    /** Specs the assistant may add, in a stable order (path, then title). */
    val offered: List<NodeSpec> = specsById.values
        .filter { it.role == NodeRole.Main && it.lifecycle in setOf(Lifecycle.Stable, Lifecycle.Beta) }
        .sortedWith(compareBy({ it.categoryPath.ifEmpty { "~" } }, { it.title }))

    val offeredIds: Set<String> = offered.map { it.id }.toSet()

    fun spec(id: String): NodeSpec? = specsById[id]

    /** The same check the canvas and publishing use, so the assistant and the app never disagree about "valid". */
    fun validate(flow: Flow): List<ValidationIssue> = FlowValidator(registry).validate(flow).issues

    /** The current id for [typed]: itself when known, the alias target, else null. */
    fun canonicalId(typed: String): String? {
        val t = typed.trim()
        if (t in specsById) return t
        return aliases[t]?.takeIf { it in specsById }
    }

    fun isOffered(id: String): Boolean = canonicalId(id) in offeredIds

    /** Closest offered ids for an unknown one, for the error message. */
    fun suggest(typed: String, max: Int = 3): List<String> {
        val t = typed.trim().lowercase()
        if (t.isEmpty()) return emptyList()
        val tail = t.substringAfterLast('.')
        val direct = offeredIds.filter { it.contains(t) || t.contains(it.substringAfterLast('.')) || it.endsWith(".$tail") }.sorted()
        if (direct.isNotEmpty()) return direct.take(max)
        // Same family (for example `code.script` when only `code.javascript` exists), but only when the family is small enough to be a real hint.
        val family = offeredIds.filter { it.startsWith(t.substringBefore('.') + ".") }.sorted()
        return if (family.size <= max) family else emptyList()
    }

    /** Keys the assistant may write for [id]: every non-secret param. */
    fun writableKeys(id: String): Set<String> = specsById[id]?.params?.filter { it.type != ParamType.Secret }?.map { it.key }?.toSet().orEmpty()

    fun secretKeys(id: String): Set<String> = specsById[id]?.params?.filter { it.type == ParamType.Secret }?.map { it.key }?.toSet().orEmpty()

    /**
     * Searches nodes using weighted relevance matching (Tier 2 on-demand discovery).
     * Keys: ID exact/prefix, Title, Keywords, Subtitle/Description, and Category.
     */
    fun search(query: String = "", categoryFilter: String? = null, limit: Int = 10): List<CatalogSearchResult> {
        val q = query.trim().lowercase()
        val cat = categoryFilter?.trim()?.lowercase()

        val matches = mutableListOf<CatalogSearchResult>()
        for (spec in offered) {
            val catName = spec.category.name.lowercase()
            val catLabel = spec.category.label.lowercase()
            val catPath = spec.categoryPath.lowercase()

            if (!cat.isNullOrBlank()) {
                val matchesCat = catName.contains(cat) || catLabel.contains(cat) || catPath.contains(cat)
                if (!matchesCat) continue
            }

            if (q.isBlank()) {
                matches += CatalogSearchResult(spec, 10, spec.subtitle)
                continue
            }

            val id = spec.id.lowercase()
            val title = spec.title.lowercase()
            val subtitle = spec.subtitle.lowercase()
            val keywords = spec.keywords.map { it.lowercase() }

            var score = 0
            var matchReason = ""

            when {
                id == q -> {
                    score += 100
                    matchReason = "Exact ID match"
                }
                title == q -> {
                    score += 90
                    matchReason = "Exact title match"
                }
                id.startsWith(q) || id.endsWith(".$q") -> {
                    score += 80
                    matchReason = "ID match"
                }
                title.contains(q) -> {
                    score += 70
                    matchReason = "Title match"
                }
                keywords.any { it == q } -> {
                    score += 65
                    matchReason = "Keyword match"
                }
                keywords.any { it.contains(q) } -> {
                    score += 55
                    matchReason = "Keyword partial match"
                }
                subtitle.contains(q) -> {
                    score += 40
                    matchReason = "Description match"
                }
                id.contains(q) -> {
                    score += 30
                    matchReason = "Partial ID match"
                }
                else -> {
                    val tokens = q.split(" ").filter { it.isNotBlank() }
                    if (tokens.size > 1) {
                        val fullText = "$id $title $subtitle ${keywords.joinToString(" ")}"
                        val matchedTokens = tokens.count { fullText.contains(it) }
                        if (matchedTokens > 0) {
                            score += (matchedTokens * 20)
                            matchReason = "Multi-word match ($matchedTokens/${tokens.size})"
                        }
                    }
                }
            }

            if (score > 0) {
                matches += CatalogSearchResult(spec, score, if (matchReason.isNotEmpty()) "$matchReason: ${spec.subtitle}" else spec.subtitle)
            }
        }

        return matches.sortedByDescending { it.score }.take(limit)
    }

    /**
     * Formats search results into a clean, structured summary with category, kind, summary, and action tip.
     */
    fun formatSearchResults(results: List<CatalogSearchResult>, query: String, category: String? = null): String {
        if (results.isEmpty()) {
            val catHint = if (!category.isNullOrBlank()) " in category '$category'" else ""
            return "No nodes found matching query '$query'$catHint. Use list_categories to see valid categories."
        }
        return buildString {
            appendLine("Found matching nodes:")
            for (r in results) {
                val s = r.spec
                appendLine("- id: \"${s.id}\", title: \"${s.title}\", category: ${s.category.name}, kind: ${s.kind.name}. Summary: ${s.subtitle}")
            }
            appendLine("Call get_node_schema(stepId) to get parameters and configuration for any node.")
        }.trim()
    }

    /**
     * Deep inspection of a node schema or a single parameter (Tier 3 inspection).
     */
    fun formatSchema(stepId: String, parameterKey: String? = null): String {
        val canonical = canonicalId(stepId) ?: stepId
        val spec = spec(canonical) ?: run {
            val suggestions = suggest(stepId).joinToString(", ") { "\"$it\"" }
            val hint = if (suggestions.isNotEmpty()) " Did you mean: $suggestions?" else ""
            return "Node type '$stepId' not found.$hint"
        }

        if (!parameterKey.isNullOrBlank()) {
            val param = spec.params.firstOrNull { it.key.equals(parameterKey.trim(), ignoreCase = true) }
            if (param == null) {
                val available = spec.params.joinToString(", ") { it.key }
                return "Parameter '$parameterKey' not found on node '${spec.id}'. Available parameters: $available"
            }
            return buildString {
                appendLine("Parameter Detail for '${spec.id}.${param.key}':")
                appendLine("Label: ${param.label}")
                appendLine("Type: ${param.type}")
                appendLine("Required: ${param.required}")
                if (param.default != null) appendLine("Default: ${param.default}")
                if (param.placeholder.isNotBlank()) appendLine("Placeholder: ${param.placeholder}")
                appendLine("Supports Expression: ${param.supportsExpression}")
                if (param.options.isNotEmpty()) {
                    appendLine("Options: " + param.options.joinToString(", ") { "${it.value} (${it.label})" })
                }
                if (param.hint.isNotBlank()) appendLine("Hint: ${param.hint}")
            }.trim()
        }

        return buildString {
            appendLine("Node Schema for '${spec.id}':")
            appendLine("Title: ${spec.title}")
            appendLine("Category: ${spec.category.name} (${spec.category.label})")
            appendLine("Kind: ${spec.kind.name}")
            appendLine("Summary: ${spec.subtitle}")
            if (spec.outputs > 1) {
                appendLine("Outputs (${spec.outputs}): " + (0 until spec.outputs).joinToString(", ") { i -> "$i (${spec.outputLabels.getOrElse(i) { "out$i" }})" })
            }
            appendLine("Parameters:")
            if (spec.params.isEmpty()) {
                appendLine("  (none)")
            } else {
                spec.params.forEach { p ->
                    val req = if (p.required) " (required)" else ""
                    val def = if (p.default != null) " (default: ${p.default})" else ""
                    val opts = if (p.options.isNotEmpty()) " [Options: ${p.options.joinToString(", ") { it.value }}]" else ""
                    // A setting that only exists in one mode must say so, or two "Message" settings look interchangeable.
                    val only = if (p.showWhen.isEmpty()) "" else " (only used when ${p.showWhen.entries.joinToString(" and ") { (k, v) -> "$k is ${v.joinToString(" or ")}" }})"
                    appendLine("  - ${p.key}: ${p.type}$req$def$opts$only. ${p.hint.ifEmpty { p.label }}")
                }
            }
        }.trim()
    }

    /**
     * Formats available categories with node counts.
     */
    fun categoriesSummary(): String = buildString {
        appendLine("Available Node Categories:")
        for (cat in StepCategory.entries) {
            val count = offered.count { it.category == cat }
            appendLine("- Category '${cat.name}': \"${cat.label}\" ($count nodes available)")
        }
        appendLine("Use search_nodes(query, category) to search nodes within a category.")
    }.trim()

    /**
     * Compact step index for the system prompt: lists IDs and summaries without dumping all parameters.
     */
    fun stepIndexCompact(): String = buildString {
        val triggers = offered.filter { it.kind == NodeKind.Trigger }
        val actions = offered.filter { it.kind != NodeKind.Trigger }
        appendLine("Triggers (a Flow starts at one of these):")
        triggers.forEach { appendLine("- `${it.id}`: ${it.title}. ${it.subtitle.trim().trimEnd('.')}.") }
        appendLine("\nSteps:")
        actions.forEach { appendLine("- `${it.id}`: ${it.title}. ${it.subtitle.trim().trimEnd('.')}.") }
    }.trimEnd()

    /**
     * The Step list for the system prompt or fallback inspection, generated from the specs: one line per Step with its id, what it
     * does, and its main settings. Secrets and advanced settings are left out; the list is capped per Step.
     */
    fun stepList(maxParamsPerStep: Int = 8): String = buildString {
        val triggers = offered.filter { it.kind == NodeKind.Trigger }
        val actions = offered.filter { it.kind != NodeKind.Trigger }
        append("Triggers (a Flow starts at one of these):\n")
        triggers.forEach { appendLine(line(it, maxParamsPerStep)) }
        append("\nSteps:\n")
        actions.forEach { appendLine(line(it, maxParamsPerStep)) }
    }.trimEnd()

    private fun line(s: NodeSpec, max: Int): String {
        val params = s.params.filter { it.type != ParamType.Secret && !it.advanced }.take(max).joinToString(", ") { paramText(it) }
        val ports = if (s.outputs > 1) " Outputs: " + (0 until s.outputs).joinToString(", ") { i -> "$i=" + (s.outputLabels.getOrNull(i) ?: "out$i") } + "." else ""
        return "- `${s.id}`: ${s.title}. ${s.subtitle.trim().trimEnd('.')}.$ports" + if (params.isNotEmpty()) " Settings: $params." else ""
    }

    private fun paramText(p: ParamSpec): String {
        val opts = if (p.type == ParamType.Select && p.options.isNotEmpty()) "=" + p.options.joinToString("|") { it.value } else ""
        return p.key + opts + if (p.required) "*" else ""
    }
}
