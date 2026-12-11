package com.kaivoflow.core.nodes

import com.kaivoflow.core.engine.FlowValidator
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StreamEdge
import com.kaivoflow.core.nodes.data.items.AggregateItemsNode
import com.kaivoflow.core.nodes.data.items.DebugHelperNode
import com.kaivoflow.core.nodes.data.items.RenameKeysNode
import com.kaivoflow.core.nodes.data.items.SummarizeNode
import com.kaivoflow.core.nodes.security.crypto.JwtNode
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HelperNodesTest {
    private val buys = listOf(
        item("merchant" to "Zomato", "amount" to 250, "user" to mapOf("email" to "a@x.in")),
        item("merchant" to "Zomato", "amount" to 150, "user" to mapOf("email" to "b@x.in")),
        item("merchant" to "Uber", "amount" to 99.5, "user" to mapOf("email" to "a@x.in")),
    )

    @Test fun `aggregate turns chosen fields into lists or every item into one list`() = runBlocking {
        val fields = AggregateItemsNode().execute(ctx(stepOf("data.aggregate", params = mapOf("mode" to "fields", "fields" to "merchant, user.email", "unique" to true)), buys))
        val one = fields.port(0).single().json
        assertEquals(listOf("Zomato", "Uber"), one["merchant"])
        assertEquals(listOf("a@x.in", "b@x.in"), one["email"])
        val all = AggregateItemsNode().execute(ctx(stepOf("data.aggregate", params = mapOf("mode" to "all", "outputField" to "rows")), buys))
        assertEquals(3, (all.port(0).single().json["rows"] as List<*>).size)
    }

    @Test fun `summarize groups and totals`() = runBlocking {
        val r = SummarizeNode().execute(
            ctx(
                stepOf(
                    "data.summarize",
                    params = mapOf(
                        "groupBy" to "merchant",
                        "summaries" to listOf(mapOf("operation" to "sum", "field" to "amount"), mapOf("operation" to "count", "field" to "")),
                    ),
                ),
                buys,
            ),
        ).port(0).map { it.json }
        assertEquals(mapOf("merchant" to "Zomato", "sum_amount" to 400L, "count" to 2), r[0])
        assertEquals(99.5, r[1]["sum_amount"])
    }

    @Test fun `rename keys moves values, also inside objects`() = runBlocking {
        val r = RenameKeysNode().execute(
            ctx(stepOf("data.rename_keys", params = mapOf("renames" to listOf(mapOf("from" to "user.email", "to" to "email"), mapOf("from" to "merchant", "to" to "shop")))), buys.take(1)),
        ).port(0).single().json
        assertEquals("a@x.in", r["email"])
        assertEquals("Zomato", r["shop"])
        assertTrue("merchant" !in r)
        assertEquals(emptyMap<String, Any?>(), r["user"])
    }

    @Test fun `test data makes items and fails on purpose`() = runBlocking {
        val people = DebugHelperNode().execute(ctx(stepOf("data.debug", params = mapOf("mode" to "people", "count" to 3)), emptyList())).port(0)
        assertEquals(3, people.size)
        assertTrue((people.first().json["email"] as String).endsWith("@example.com"))
        val err = runCatching { DebugHelperNode().execute(ctx(stepOf("data.debug", params = mapOf("mode" to "fail", "message" to "boom")), emptyList())) }.exceptionOrNull()
        assertTrue(err is StepExecutionException && err.message!!.contains("boom"))
    }

    @Test fun `jwt signs, verifies and catches a wrong secret`() = runBlocking {
        val signed = JwtNode().execute(ctx(stepOf("security.jwt", params = mapOf("operation" to "sign", "payload" to "{\"sub\":\"42\"}", "secret" to "s3cret")), emptyList()))
        val token = signed.port(0).single().json["jwt"] as String
        assertEquals(3, token.split('.').size)
        val ok = JwtNode().execute(ctx(stepOf("security.jwt", params = mapOf("operation" to "verify", "token" to token, "secret" to "s3cret")), emptyList()))
        val okJson = ok.port(0).single().json["jwt"] as Map<*, *>
        assertEquals(true, okJson["valid"])
        assertEquals("42", (okJson["payload"] as Map<*, *>)["sub"])
        val bad = JwtNode().execute(ctx(stepOf("security.jwt", params = mapOf("operation" to "verify", "token" to token, "secret" to "wrong")), emptyList()))
        assertEquals(false, (bad.port(0).single().json["jwt"] as Map<*, *>)["valid"])
    }

    @Test fun `a step that reads a switched-off step gets a warning`() {
        val flow = Flow(
            id = "f", name = "F",
            steps = persistentListOf(
                StepNode("t", "spark.manual", "Start"),
                StepNode("b", "data.set", "Add tax", disabled = true),
                StepNode("c", "device.notify", "Tell me", params = persistentMapOf("body" to "Total {{ \$step(\"Add tax\").first.total }}")),
            ),
            streams = persistentListOf(StreamEdge("1", "t", "b"), StreamEdge("2", "b", "c")),
        )
        val issues = FlowValidator(NodeCatalog.registry()).validate(flow).issues
        val warn = issues.single { it.code == "uses_disabled_step" }
        assertEquals("c", warn.stepId)
        assertTrue(warn.message.contains("Add tax"))
    }
}
