package com.kaivoflow.core.nodes.data.items

import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.LogLevel
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.OptionSource
import com.kaivoflow.core.model.ParamDef
import com.kaivoflow.core.model.ParamKind
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.withKinds
import com.kaivoflow.core.nodes.selectOptions
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/*
 * n8n's item helpers that KaivoFlow lacked: Aggregate, Summarize, Rename Keys, Execution Data and Debug Helper.
 * Field names accept dot paths (customer.name) everywhere.
 */

/** [root] without the field at the dot [path]; parents stay. */
private fun removePath(root: Map<String, Any?>, path: String): Map<String, Any?> {
    val head = path.substringBefore('.')
    if (!path.contains('.')) return root - head
    val child = root[head] as? Map<*, *> ?: return root
    @Suppress("UNCHECKED_CAST")
    return root + (head to removePath(child as Map<String, Any?>, path.substringAfter('.')))
}

private fun fieldList(text: String): List<String> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }

private fun textRow(key: String, label: String, placeholder: String? = null) =
    ParamDef(key, label, ParamKind.Text(), placeholder = placeholder)

private fun choiceRow(key: String, label: String, vararg options: Pair<String, String>) =
    ParamDef(key, label, ParamKind.Choice(OptionSource.Static(options.map { ParamOption(it.first, it.second) }.toImmutableList())))

/** n8n Aggregate: many items into one, either chosen fields as lists or every item as one list. */
class AggregateItemsNode : StepExecutor {
    override val spec = NodeSpec(
        id = "data.aggregate",
        title = "Aggregate",
        category = StepCategory.Transform,
        subtitle = "Combine many items into one item with lists",
        iconKey = "sum",
        params = persistentListOf(
            ParamSpec(
                "mode", "Combine", ParamType.Select, default = "fields",
                options = selectOptions("fields" to "Chosen fields into lists", "all" to "Every item into one list"),
            ),
            ParamSpec("fields", "Fields", ParamType.Text, placeholder = "email, amount", showWhen = mapOf("mode" to listOf("fields")),
                hint = "Each field becomes a list with that field from every item"),
            ParamSpec("outputField", "Put the list in", ParamType.Text, default = "data", showWhen = mapOf("mode" to listOf("all"))),
            ParamSpec("unique", "Remove duplicates", ParamType.Boolean, default = false),
            ParamSpec("skipEmpty", "Skip empty values", ParamType.Boolean, default = true),
        ),
        keywords = persistentListOf("aggregate", "combine", "collect", "list", "array", "merge items", "gather"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val unique = Values.asBoolean(p["unique"] ?: false)
        val skipEmpty = Values.asBoolean(p["skipEmpty"] ?: true)
        fun clean(values: List<Any?>): List<Any?> {
            val kept = if (skipEmpty) values.filterNot { Values.isBlank(it) } else values
            return if (unique) kept.distinct() else kept
        }
        val json: Map<String, Any?> = if (Values.asString(p["mode"], "fields") == "all") {
            val field = Values.asString(p["outputField"], "data").ifBlank { "data" }
            mapOf(field to clean(ctx.input.map { it.json }))
        } else {
            val fields = fieldList(Values.asString(p["fields"]))
            if (fields.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "name at least one field to collect")
            fields.associate { f -> f.substringAfterLast('.') to clean(ctx.input.map { Values.deepGet(it.json, f) }) }
        }
        ctx.log("Combined ${ctx.input.size} items into one.")
        return ctx.output(listOf(FlowData(json)))
    }
}

/** n8n Summarize: group items and count, sum, average, min, max or join fields per group. */
class SummarizeNode : StepExecutor {
    override val spec = NodeSpec(
        id = "data.summarize",
        title = "Summarize",
        category = StepCategory.Transform,
        subtitle = "Group items and count, total or average them",
        iconKey = "sum",
        params = persistentListOf(
            ParamSpec("summaries", "Summaries", ParamType.Json, hint = "One row per number you want, e.g. Sum of amount"),
            ParamSpec("groupBy", "Group by", ParamType.Text, placeholder = "merchant, category", hint = "Leave empty for one total row"),
        ),
        keywords = persistentListOf("summarize", "group by", "pivot", "sum", "count", "average", "min", "max", "report", "totals"),
    ).withKinds(
        "summaries" to ParamKind.Repeater(
            persistentListOf(
                choiceRow(
                    "operation", "Operation",
                    "count" to "Count", "countUnique" to "Count unique", "sum" to "Sum", "average" to "Average",
                    "min" to "Minimum", "max" to "Maximum", "concatenate" to "Join text", "append" to "List of values",
                ),
                textRow("field", "Field", "amount"),
            ),
            minItems = 1,
        ),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val rows = (p["summaries"] as? List<*>).orEmpty().mapNotNull { Values.asMap(it).takeIf { m -> m.isNotEmpty() } }
            .ifEmpty { listOf(mapOf("operation" to "count", "field" to "")) }
        val groupBy = fieldList(Values.asString(p["groupBy"]))
        val groups = LinkedHashMap<List<Any?>, MutableList<FlowData>>()
        ctx.input.forEach { item -> groups.getOrPut(groupBy.map { Values.deepGet(item.json, it) }) { mutableListOf() } += item }
        if (groups.isEmpty() && groupBy.isEmpty()) groups[emptyList()] = mutableListOf()

        val out = groups.map { (key, items) ->
            val json = LinkedHashMap<String, Any?>()
            groupBy.forEachIndexed { i, f -> json[f.substringAfterLast('.')] = key[i] }
            rows.forEach { row ->
                val op = Values.asString(row["operation"], "count")
                val field = Values.asString(row["field"]).trim()
                val values = if (field.isEmpty()) items.map { it.json } else items.map { Values.deepGet(it.json, field) }
                val numbers = values.mapNotNull { Values.asDouble(it) }
                val name = if (field.isEmpty()) op else "${op}_${field.substringAfterLast('.')}"
                json[name] = when (op) {
                    "countUnique" -> values.filterNot { Values.isBlank(it) }.distinct().size
                    "sum" -> numbers.sum().tidy()
                    "average" -> if (numbers.isEmpty()) null else numbers.average().tidy()
                    "min" -> numbers.minOrNull()?.tidy()
                    "max" -> numbers.maxOrNull()?.tidy()
                    "concatenate" -> values.filterNot { Values.isBlank(it) }.joinToString(", ") { Values.asString(it) }
                    "append" -> values.filterNot { Values.isBlank(it) }
                    else -> values.count { field.isEmpty() || !Values.isBlank(it) }
                }
            }
            FlowData(json)
        }
        ctx.log("Summarized ${ctx.input.size} items into ${out.size} rows.")
        return ctx.output(out)
    }

    /** 3.0 reads as 3; 2.5 stays 2.5. */
    private fun Double.tidy(): Any = if (this % 1.0 == 0.0 && kotlin.math.abs(this) < 1e15) this.toLong() else this
}

/** n8n Rename Keys: change field names, keeping every value. */
class RenameKeysNode : StepExecutor {
    override val spec = NodeSpec(
        id = "data.rename_keys",
        title = "Rename fields",
        category = StepCategory.Transform,
        subtitle = "Give fields new names",
        iconKey = "edit",
        params = persistentListOf(
            ParamSpec("renames", "Renames", ParamType.Json, hint = "Old name → new name. Dots reach inside objects."),
        ),
        keywords = persistentListOf("rename", "rename keys", "rename fields", "map fields", "change name"),
    ).withKinds(
        "renames" to ParamKind.Repeater(persistentListOf(textRow("from", "Current name", "full_name"), textRow("to", "New name", "name")), minItems = 1),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val rows = (ctx.params()["renames"] as? List<*>).orEmpty().map { Values.asMap(it) }
            .map { Values.asString(it["from"]).trim() to Values.asString(it["to"]).trim() }
            .filter { it.first.isNotEmpty() && it.second.isNotEmpty() }
        if (rows.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "add at least one rename")
        val out = ctx.input.map { item ->
            var json: Map<String, Any?> = item.json
            rows.forEach { (from, to) ->
                if (Values.deepGet(json, from) != null || json.containsKey(from)) {
                    val value = Values.deepGet(json, from)
                    json = Values.deepSet(removePath(json, from), to, value)
                }
            }
            item.copy(json = json)
        }
        return ctx.output(out)
    }
}

/** n8n Execution Data: write key facts of this Run to its log (searchable in the monitor), items pass through. */
class ExecutionDataNode : StepExecutor {
    override val spec = NodeSpec(
        id = "flow.execution_data",
        title = "Note on this run",
        category = StepCategory.Logic,
        subtitle = "Save key facts to the run log, items pass through",
        iconKey = "history",
        params = persistentListOf(
            ParamSpec("entries", "Facts", ParamType.Json, hint = "e.g. orderId = {{ \$json.id }}"),
        ),
        keywords = persistentListOf("execution data", "log", "note", "custom data", "audit", "trace", "debug"),
    ).withKinds(
        "entries" to ParamKind.Repeater(persistentListOf(textRow("key", "Name", "orderId"), textRow("value", "Value", "{{ \$json.id }}")), minItems = 1),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val entries = (ctx.params()["entries"] as? List<*>).orEmpty().map { Values.asMap(it) }
            .map { Values.asString(it["key"]).trim() to Values.asString(it["value"]) }
            .filter { it.first.isNotEmpty() }
        if (entries.isNotEmpty()) ctx.log("Run note: " + entries.joinToString(", ") { "${it.first} = ${it.second.take(200)}" })
        return ctx.output(ctx.input)
    }
}

/** n8n Debug Helper: make sample items to build with, or fail on purpose to test error handling. */
class DebugHelperNode : StepExecutor {
    override val spec = NodeSpec(
        id = "data.debug",
        title = "Test data",
        category = StepCategory.Transform,
        subtitle = "Make sample items, or fail on purpose to test errors",
        iconKey = "code",
        params = persistentListOf(
            ParamSpec(
                "mode", "What", ParamType.Select, default = "people",
                options = selectOptions("people" to "Sample people", "numbers" to "Random numbers", "ids" to "Unique ids", "fail" to "Fail with an error"),
            ),
            ParamSpec("count", "How many items", ParamType.Number, default = 5, showWhen = mapOf("mode" to listOf("people", "numbers", "ids"))),
            ParamSpec("message", "Error message", ParamType.Text, default = "Test failure", showWhen = mapOf("mode" to listOf("fail"))),
        ),
        keywords = persistentListOf("debug", "test data", "sample", "mock", "fake data", "random", "throw error"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val p = ctx.params()
        val mode = Values.asString(p["mode"], "people")
        if (mode == "fail") throw StepExecutionException(ctx.step.id, ctx.step.name, Values.asString(p["message"], "Test failure").ifBlank { "Test failure" })
        val n = (Values.asDouble(p["count"]) ?: 5.0).toInt().coerceIn(1, 1000)
        val random = java.util.Random()
        val items = (0 until n).map { i ->
            FlowData(
                when (mode) {
                    "numbers" -> mapOf("index" to i, "value" to random.nextInt(1000), "fraction" to kotlin.math.round(random.nextDouble() * 100) / 100)
                    "ids" -> mapOf("index" to i, "id" to java.util.UUID.randomUUID().toString())
                    else -> {
                        val first = FIRST[random.nextInt(FIRST.size)]
                        val last = LAST[random.nextInt(LAST.size)]
                        mapOf(
                            "index" to i,
                            "name" to "$first $last",
                            "email" to "${first.lowercase()}.${last.lowercase()}@example.com",
                            "age" to 18 + random.nextInt(50),
                            "city" to CITY[random.nextInt(CITY.size)],
                            "active" to random.nextBoolean(),
                        )
                    }
                },
            )
        }
        ctx.log("Made $n sample items.", LogLevel.Debug)
        return ctx.output(items)
    }

    private companion object {
        val FIRST = listOf("Asha", "Ravi", "Meera", "Arjun", "Sara", "Kabir", "Nisha", "Dev", "Priya", "Rohan")
        val LAST = listOf("Das", "Mohanty", "Patel", "Iyer", "Khan", "Singh", "Rao", "Nair", "Sahu", "Gupta")
        val CITY = listOf("Bhubaneswar", "Cuttack", "Mumbai", "Delhi", "Bengaluru", "Kolkata", "Pune", "Chennai")
    }
}
