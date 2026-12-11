package com.kaivoflow.core.nodes.ai.chains

import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.ExprMode
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.OptionSource
import com.kaivoflow.core.model.ParamDef
import com.kaivoflow.core.model.ParamKind
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.ParamValue
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.withKinds
import com.kaivoflow.core.nodes.ai.shared.AiSlots
import com.kaivoflow.core.nodes.ai.shared.ChatModelFactory
import com.kaivoflow.core.nodes.ai.shared.OneShot
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

private fun rows(raw: Any?): List<Map<String, Any?>> =
    (AiSlots.asList(AiSlots.unwrap(raw)) ?: emptyList()).mapNotNull { AiSlots.asObject(it) }

/**
 * Text Classifier: sends each item to the branch of its category. Categories are rows with a name and a description of
 * when they apply, so the model decides like a person would. Up to five categories, plus "other". With "several allowed"
 * an item may go out of more than one branch (a message can be both a complaint and a refund request).
 */
class TextClassifierNode(private val factory: ChatModelFactory = ChatModelFactory.Default) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.text_classifier",
        title = "Text Classifier",
        category = StepCategory.Ai,
        subtitle = "Sort messages into your categories",
        iconKey = "sort",
        outputs = 6,
        outputLabels = persistentListOf("category 1", "category 2", "category 3", "category 4", "category 5", "other"),
        params = (AiSlots.modelParams() + listOf(
            ParamSpec("text", "Text", ParamType.Multiline, required = true, placeholder = "{{ \$json.message }}"),
            ParamSpec("categories", "Categories", ParamType.Json, required = true, supportsExpression = false,
                hint = "Each row is one branch, in order. Say when it applies, e.g. Order: the person wants to buy something."),
            ParamSpec("multiple", "An item may fit several categories", ParamType.Boolean, default = false, advanced = true),
            ParamSpec("instructions", "Extra rules", ParamType.Multiline, advanced = true, placeholder = "Messages in Hindi or Hinglish are normal"),
            ParamSpec("outputField", "Put the category in", ParamType.Text, default = "category"),
        )).toImmutableList(),
        keywords = listOf("classify", "classifier", "categorize", "route", "intent", "label", "triage", "sort messages").toImmutableList(),
    ).withKinds(
        "categories" to ParamKind.Repeater(persistentListOf(
            ParamDef("name", "Category", ParamKind.Text(), required = true, placeholder = "Order", expr = ExprMode.Never),
            ParamDef("description", "When it applies", ParamKind.Text(multiline = true), placeholder = "The person wants to buy or asks for a price", expr = ExprMode.Never),
        ), minItems = 1, maxItems = 5, itemLabelKey = "name"),
    )

    override val requiresNetwork: Boolean get() = true

    override suspend fun execute(ctx: StepContext): StepResult {
        val cats = rows(ctx.step.params["categories"]).mapNotNull { r ->
            r["name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { it to r["description"]?.toString().orEmpty().trim() }
        }.distinctBy { it.first.lowercase() }.take(5)
        if (cats.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "add at least one category")
        val ai = OneShot.of(ctx, factory)
        val multiple = ctx.resolved().bool("multiple", false)
        val outputs = MutableList(6) { mutableListOf<FlowData>() }
        val list = cats.joinToString("\n") { (n, d) -> "- $n" + if (d.isNotEmpty()) ": $d" else "" }
        val schema = mapOf("categories" to mapOf("type" to "array", "items" to mapOf("type" to "string")), "reason" to mapOf("type" to listOf("string", "null")))
        ctx.input.forEachIndexed { index, item ->
            val row = ctx.resolvedFor(index)
            val r = ai.ask(
                "You sort text into categories.\nCategories:\n$list\n" +
                    (if (multiple) "Pick every category that applies." else "Pick exactly one category.") +
                    " If none applies, give an empty list. Use the category names exactly." +
                    row.string("instructions", "").let { if (it.isBlank()) "" else "\n$it" },
                "Sort the text in the data.", row.string("text", "").take(12_000), mapOf("type" to "object", "properties" to schema, "required" to listOf("categories")),
            )
            val picked = Values.asList(Values.asMap(r.structured)["categories"]).map { it.toString().trim().lowercase() }
            val hits = cats.indices.filter { i -> cats[i].first.lowercase() in picked }.let { if (multiple) it else it.take(1) }
            val reason = Values.asMap(r.structured)["reason"]?.toString().orEmpty()
            val field = row.string("outputField", "category")
            if (hits.isEmpty()) outputs[5] += item.copy(json = item.json + (field to "other") + ("categoryReason" to reason))
            else hits.forEach { i ->
                val value: Any = if (multiple) hits.map { cats[it].first } else cats[i].first
                outputs[i] += item.copy(json = item.json + (field to value) + ("categoryReason" to reason))
            }
        }
        return StepResult(outputs.mapIndexed { i, l -> i to l.toList() }.toMap())
    }
}

/**
 * Information Extractor: pulls the fields you list out of free text (an SMS, an email, a WhatsApp order) into clean data.
 * Each field has a type and a description; missing ones come back empty instead of invented.
 */
class InformationExtractorNode(private val factory: ChatModelFactory = ChatModelFactory.Default) : StepExecutor {
    override val spec = NodeSpec(
        id = "ai.info_extractor",
        title = "Information Extractor",
        category = StepCategory.Ai,
        subtitle = "Pull names, amounts and dates out of text",
        iconKey = "sparkles",
        params = (AiSlots.modelParams() + listOf(
            ParamSpec("text", "Text", ParamType.Multiline, required = true, placeholder = "{{ \$json.body }}"),
            ParamSpec("fields", "Fields to pull out", ParamType.Json, required = true, supportsExpression = false,
                hint = "One row per field, e.g. amount (number): the money paid, without the rupee sign."),
            ParamSpec("instructions", "Extra rules", ParamType.Multiline, advanced = true, placeholder = "Dates are in India, day comes first"),
            ParamSpec("outputField", "Put the result in", ParamType.Text, default = "extracted", hint = "Leave empty to add the fields straight to the item."),
        )).toImmutableList(),
        keywords = listOf("extract", "information extractor", "parse", "entities", "fields", "sms", "invoice", "order details", "ner").toImmutableList(),
    ).withKinds(
        "fields" to ParamKind.Repeater(persistentListOf(
            ParamDef("name", "Field", ParamKind.Text(), required = true, placeholder = "amount", expr = ExprMode.Never),
            ParamDef("type", "Type", ParamKind.Choice(OptionSource.Static(persistentListOf(
                ParamOption("string", "Text"), ParamOption("number", "Number"), ParamOption("boolean", "Yes / no"),
                ParamOption("date", "Date"), ParamOption("list", "List of text")))), default = ParamValue.Fixed("string"), expr = ExprMode.Never),
            ParamDef("description", "What it is", ParamKind.Text(), placeholder = "Money paid, without the rupee sign", expr = ExprMode.Never),
            ParamDef("required", "Must be found", ParamKind.Bool, default = ParamValue.Fixed(false), expr = ExprMode.Never),
        ), minItems = 1, itemLabelKey = "name"),
    )

    override val requiresNetwork: Boolean get() = true

    override suspend fun execute(ctx: StepContext): StepResult {
        val fields = rows(ctx.step.params["fields"]).mapNotNull { r ->
            val name = r["name"]?.toString()?.trim()?.takeIf { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) } ?: return@mapNotNull null
            Field(name, r["type"]?.toString() ?: "string", r["description"]?.toString().orEmpty(), r["required"] == true || r["required"] == "true")
        }.distinctBy { it.name }
        if (fields.isEmpty()) throw StepExecutionException(ctx.step.id, ctx.step.name, "add at least one field with a simple name like amount or customer_name")
        val schema = mapOf(
            "type" to "object",
            "properties" to fields.associate { f ->
                f.name to when (f.type) {
                    "number" -> mapOf("type" to listOf("number", "null"))
                    "boolean" -> mapOf("type" to listOf("boolean", "null"))
                    "list" -> mapOf("type" to "array", "items" to mapOf("type" to "string"))
                    else -> mapOf("type" to listOf("string", "null"))
                }
            },
            "required" to fields.map { it.name },
        )
        val described = fields.joinToString("\n") { f -> "- ${f.name} (${if (f.type == "date") "date as YYYY-MM-DD" else f.type})" + if (f.description.isNotBlank()) ": ${f.description}" else "" }
        val ai = OneShot.of(ctx, factory)
        return ctx.perItem { index, item ->
            val row = ctx.resolvedFor(index)
            val r = ai.ask(
                "Extract these fields from the text in the data:\n$described\nUse null when a field is not in the text. Never guess." +
                    row.string("instructions", "").let { if (it.isBlank()) "" else "\n$it" },
                "Extract the fields.", row.string("text", "").take(16_000), schema,
            )
            val value = Values.asMap(r.structured)
            fields.filter { it.required && value[it.name] == null }.takeIf { it.isNotEmpty() }?.let { missing ->
                throw StepExecutionException(ctx.step.id, ctx.step.name, "could not find ${missing.joinToString { it.name }} in item ${index + 1}")
            }
            val out = row.string("outputField", "extracted")
            listOf(item.copy(json = if (out.isBlank()) item.json + value else item.json + (out to value)))
        }
    }

    private data class Field(val name: String, val type: String, val description: String, val required: Boolean)
}
