package com.kaivoflow.core.rpa.data

import com.kaivoflow.core.rpa.model.RpaValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Stores any value as tagged JSON and reads it back with its exact kind (a number stays a number, a data table
 * keeps its columns). Used for values saved between runs.
 */
object ValueCodec {

    fun encode(v: RpaValue): String = toElement(v).toString()

    fun decode(text: String): RpaValue = fromElement(Json.parseToJsonElement(text))

    private fun toElement(v: RpaValue): JsonElement = when (v) {
        RpaValue.Blank -> JsonObject(mapOf("t" to JsonPrimitive("blank")))
        is RpaValue.Text -> tagged("text", JsonPrimitive(v.value))
        is RpaValue.Num -> tagged("num", JsonPrimitive(v.value))
        is RpaValue.Bool -> tagged("bool", JsonPrimitive(v.value))
        is RpaValue.ListV -> tagged("list", JsonArray(v.items.map(::toElement)))
        is RpaValue.Obj -> JsonObject(mapOf("t" to JsonPrimitive("obj"), "k" to JsonPrimitive(v.kind), "v" to JsonObject(v.fields.mapValues { toElement(it.value) })))
        is RpaValue.Row -> JsonObject(mapOf("t" to JsonPrimitive("row"), "c" to JsonArray(v.columns.map(::JsonPrimitive)), "v" to JsonArray(v.cells.map(::toElement))))
        is RpaValue.Table -> JsonObject(mapOf("t" to JsonPrimitive("table"), "c" to JsonArray(v.columns.map(::JsonPrimitive)), "v" to JsonArray(v.rows.map { r -> JsonArray(r.map(::toElement)) })))
    }

    private fun tagged(tag: String, value: JsonElement) = JsonObject(mapOf("t" to JsonPrimitive(tag), "v" to value))

    private fun fromElement(e: JsonElement): RpaValue {
        if (e is JsonNull) return RpaValue.Blank
        val o = e.jsonObject
        val v = o["v"]
        return when (o["t"]?.jsonPrimitive?.content) {
            "text" -> RpaValue.Text(v!!.jsonPrimitive.content)
            "num" -> RpaValue.Num(v!!.jsonPrimitive.double)
            "bool" -> RpaValue.Bool(v!!.jsonPrimitive.boolean)
            "list" -> RpaValue.ListV(v!!.jsonArray.map(::fromElement))
            "obj" -> RpaValue.Obj(LinkedHashMap<String, RpaValue>().apply { v!!.jsonObject.forEach { (k, x) -> put(k, fromElement(x)) } }, o["k"]?.jsonPrimitive?.content ?: "Custom object")
            "row" -> RpaValue.Row(o["c"]!!.jsonArray.map { it.jsonPrimitive.content }, v!!.jsonArray.map(::fromElement))
            "table" -> RpaValue.Table(o["c"]!!.jsonArray.map { it.jsonPrimitive.content }, v!!.jsonArray.map { r -> r.jsonArray.map(::fromElement) })
            else -> RpaValue.Blank
        }
    }
}
