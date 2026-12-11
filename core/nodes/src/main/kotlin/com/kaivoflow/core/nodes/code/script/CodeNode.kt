package com.kaivoflow.core.nodes.code.script

import com.dokar.quickjs.quickJs
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.ParamJson
import kotlinx.collections.immutable.persistentListOf

/**
 * Run JavaScript for the cases the visual Steps do not cover.
 *
 * The script runs inside an embedded QuickJS engine, so:
 *  • there is no file system, network or Android API reachable from the script;
 *  • it supports full ES2020 JavaScript (variables, loops, object spread, functions);
 *  • it returns data, never side effects — side effects go through Device Steps.
 *
 * Contract: the script must return an item, an array of items, or `undefined` to pass the
 * incoming items through unchanged.
 */
class CodeNode : StepExecutor {
    override val spec = NodeSpec(
        id = "code.javascript",
        title = "Code",
        category = StepCategory.Transform,
        subtitle = "Run a small JavaScript snippet on your items",
        iconKey = "code",
        params = persistentListOf(
            ParamSpec(
                key = "mode",
                label = "Run",
                type = ParamType.Select,
                default = "all",
                options = persistentListOf(
                    ParamOption("all", "Once for all items (use ${'$'}items)"),
                    ParamOption("each", "Once per item (use ${'$'}json)"),
                ),
            ),
            ParamSpec(
                key = "code",
                label = "Script",
                type = ParamType.Code,
                required = true,
                default = "return ${'$'}items.map(item => ({ ...item, doubled: item.amount * 2 }));",
                supportsExpression = false,
            ),
        ),
        keywords = persistentListOf("code", "javascript", "script", "function", "custom"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val params = ctx.params()
        val raw = Values.asString(params["code"])
        if (raw.isBlank()) throw StepExecutionException(ctx.step.id, ctx.step.name, "the script is empty")
        // "each" is the stored value; "item"/"runOnceForEachItem" arrive from AI-built and imported Flows.
        val perItem = Values.asString(params["mode"], "all").trim().lowercase() in PER_ITEM_MODES

        fun toItems(value: Any?, fallback: List<FlowData>): List<FlowData> = when (value) {
            null -> fallback
            is List<*> -> value.mapNotNull { entry ->
                when (entry) {
                    null -> null
                    is Map<*, *> -> FlowData(Values.asMap(entry))
                    else -> FlowData(mapOf("value" to entry))
                }
            }
            is Map<*, *> -> listOf(FlowData(Values.asMap(value)))
            else -> listOf(FlowData(mapOf("value" to value)))
        }.map(::unwrapEnvelope)

        try {
            val results: List<FlowData> = quickJs {
                val varsJson = ParamJson.write(ctx.scope(0)["vars"] ?: ctx.scope(0)["\$vars"] ?: emptyMap<String, Any?>())

                if (perItem) {
                    ctx.input.mapIndexed { index, item ->
                        val scope = ctx.scope(index)
                        val itemJson = ParamJson.write(item.json)
                        val wrapper = PRELUDE + """
                            var ${'$'}json = __kaivoItem($itemJson);
                            var ${'$'}item = ${'$'}json;
                            var ${'$'}index = $index;
                            var ${'$'}items = [${'$'}json];
                            var ${'$'}input = __kaivoInput(${'$'}items, ${'$'}json);
                            var ${'$'}vars = $varsJson;
                            JSON.stringify((function() {
                                $raw
                            })());
                        """.trimIndent()
                        val evalResult = evaluate<String>(wrapper)
                        val parsed = if (evalResult != null && evalResult != "undefined") {
                            com.kaivoflow.core.nodes.MiniJson.parse(evalResult)
                        } else null
                        toItems(parsed, listOf(item)).firstOrNull() ?: item
                    }
                } else {
                    val allItemsJson = ParamJson.write(ctx.input.map { it.json })
                    val wrapper = PRELUDE + """
                        var ${'$'}items = $allItemsJson.map(__kaivoItem);
                        var ${'$'}json = ${'$'}items.length ? ${'$'}items[0] : __kaivoItem({});
                        var ${'$'}input = __kaivoInput(${'$'}items, ${'$'}json);
                        var ${'$'}vars = $varsJson;
                        JSON.stringify((function() {
                            $raw
                        })());
                    """.trimIndent()
                    val evalResult = evaluate<String>(wrapper)
                    val parsed = if (evalResult != null && evalResult != "undefined") {
                        com.kaivoflow.core.nodes.MiniJson.parse(evalResult)
                    } else null
                    toItems(parsed, ctx.input)
                }
            }
            return ctx.output(results)
        } catch (e: Exception) {
            throw StepExecutionException(ctx.step.id, ctx.step.name, e.message ?: "JavaScript execution error")
        }
    }

    private companion object {
        val PER_ITEM_MODES = setOf("each", "item", "per_item", "runonceforeachitem")

        /**
         * n8n-compatible shape, so scripts written either way run:
         *  • `item.amount` (KaivoFlow) and `item.json.amount` (n8n) both work. `.json` is a
         *    non-enumerable self-reference, so `{ ...item }` and JSON.stringify never see it.
         *  • `${'$'}input.all()`, `${'$'}input.first()`, `${'$'}input.last()`, `${'$'}input.item`.
         */
        val PRELUDE = """
            function __kaivoItem(o) {
                if (o === null || typeof o !== 'object' || Array.isArray(o)) o = { value: o };
                Object.defineProperty(o, 'json', { value: o, enumerable: false, writable: true, configurable: true });
                return o;
            }
            function __kaivoInput(items, current) {
                return {
                    all: function() { return items; },
                    first: function() { return items[0]; },
                    last: function() { return items[items.length - 1]; },
                    item: current
                };
            }
        """.trimIndent() + "\n"

        /** A returned `{ json: {...} }` (n8n style, optionally with binary/pairedItem) becomes its fields. */
        fun unwrapEnvelope(item: FlowData): FlowData {
            val inner = item.json["json"]
            val onlyEnvelopeKeys = item.json.keys.all { it in setOf("json", "binary", "pairedItem") }
            return if (inner is Map<*, *> && onlyEnvelopeKeys) FlowData(Values.asMap(inner)) else item
        }
    }
}
