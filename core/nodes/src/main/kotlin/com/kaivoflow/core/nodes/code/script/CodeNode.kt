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
        val perItem = Values.asString(params["mode"], "all") == "each"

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
        }

        try {
            val results: List<FlowData> = quickJs {
                val varsJson = ParamJson.write(ctx.scope(0)["vars"] ?: ctx.scope(0)["\$vars"] ?: emptyMap<String, Any?>())

                if (perItem) {
                    ctx.input.mapIndexed { index, item ->
                        val scope = ctx.scope(index)
                        val itemJson = ParamJson.write(item.json)
                        val wrapper = """
                            var ${'$'}json = $itemJson;
                            var ${'$'}item = $itemJson;
                            var ${'$'}index = $index;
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
                    val wrapper = """
                        var ${'$'}items = $allItemsJson;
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
}
