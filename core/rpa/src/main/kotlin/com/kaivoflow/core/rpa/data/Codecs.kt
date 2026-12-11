package com.kaivoflow.core.rpa.data

import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.model.formatNumber
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** JSON ⇄ custom object, as "Convert JSON to custom object" / "Convert custom object to JSON" do. */
object JsonCodec {
    private val pretty = Json { prettyPrint = true }

    fun parse(json: String): RpaValue {
        val el = runCatching { Json.parseToJsonElement(json) }.getOrElse { throw RpaError("ParseJsonError", "The JSON could not be read: ${it.message?.substringBefore('\n')}") }
        return fromElement(el)
    }

    fun fromElement(el: JsonElement): RpaValue = when (el) {
        JsonNull -> RpaValue.Blank
        is JsonObject -> RpaValue.Obj(LinkedHashMap<String, RpaValue>().apply { el.forEach { (k, v) -> put(k, fromElement(v)) } })
        is JsonArray -> RpaValue.ListV(el.map(::fromElement))
        is JsonPrimitive -> when {
            el.isString -> RpaValue.Text(el.content)
            el.booleanOrNull != null -> RpaValue.Bool(el.booleanOrNull!!)
            el.doubleOrNull != null -> RpaValue.Num(el.doubleOrNull!!)
            else -> RpaValue.Text(el.content)
        }
    }

    fun toElement(v: RpaValue): JsonElement = when (v) {
        RpaValue.Blank -> JsonNull
        is RpaValue.Text -> JsonPrimitive(v.value)
        is RpaValue.Num -> if (v.value == Math.rint(v.value) && kotlin.math.abs(v.value) < 1e15) JsonPrimitive(v.value.toLong()) else JsonPrimitive(v.value)
        is RpaValue.Bool -> JsonPrimitive(v.value)
        is RpaValue.ListV -> JsonArray(v.items.map(::toElement))
        is RpaValue.Obj -> JsonObject(v.fields.mapValues { toElement(it.value) })
        is RpaValue.Row -> JsonObject(v.columns.zip(v.cells).associate { (k, c) -> k to toElement(c) })
        is RpaValue.Table -> JsonArray(v.rows.map { r -> JsonObject(v.columns.zip(r).associate { (k, c) -> k to toElement(c) }) })
    }

    fun toJson(v: RpaValue, pretty: Boolean = true): String =
        if (pretty) this.pretty.encodeToString(JsonElement.serializer(), toElement(v)) else toElement(v).toString()
}

/** CSV ⇄ data table ("Read from CSV text variable" / "Convert data table to text"). RFC 4180 quoting. */
object CsvCodec {

    fun read(
        text: String,
        separator: String = ",",
        firstLineHeaders: Boolean = false,
        trim: Boolean = true,
        asText: Boolean = false,
        fixedWidths: List<Int>? = null,
    ): RpaValue.Table {
        val lines = if (fixedWidths != null) readFixed(text, fixedWidths) else parse(text, separator)
        if (lines.isEmpty()) return RpaValue.Table(emptyList(), emptyList())
        val cleaned = lines.map { row -> row.map { if (trim) it.trim() else it } }
        val width = cleaned.maxOf { it.size }
        val header = if (firstLineHeaders) cleaned.first() else null
        val dataRows = if (firstLineHeaders) cleaned.drop(1) else cleaned
        val columns = (0 until width).map { i -> header?.getOrNull(i)?.takeIf { it.isNotBlank() } ?: "Column${i + 1}" }.let(::uniqueNames)
        val rows = dataRows.map { r -> (0 until width).map { i -> cell(r.getOrNull(i) ?: "", asText) } }
        return RpaValue.Table(columns, rows)
    }

    private fun cell(s: String, asText: Boolean): RpaValue {
        if (asText) return RpaValue.Text(s)
        // Numbers become numbers; codes with leading zeros ("007") stay text so nothing is lost.
        if (NUMBER.matches(s)) s.toDoubleOrNull()?.let { return RpaValue.Num(it) }
        return when (s.lowercase()) { "true" -> RpaValue.Bool(true); "false" -> RpaValue.Bool(false); else -> RpaValue.Text(s) }
    }

    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?")

    fun uniqueNames(names: List<String>): List<String> {
        val seen = HashMap<String, Int>()
        return names.map { n ->
            val k = seen.getOrDefault(n, 0)
            seen[n] = k + 1
            if (k == 0) n else "$n (${k + 1})"
        }
    }

    /** Splits CSV text into rows of fields; quoted fields may hold separators, quotes ("") and line breaks. */
    fun parse(text: String, separator: String): List<List<String>> {
        if (separator.isEmpty()) throw RpaError("ReadFromCSVError", "The column separator is empty.")
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        var any = false
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { field.append('"'); i += 2; continue }
                    quoted = false; i++; continue
                }
                field.append(c); i++; continue
            }
            when {
                c == '"' && field.isEmpty() -> { quoted = true; any = true; i++ }
                text.startsWith(separator, i) -> { row += field.toString(); field.clear(); any = true; i += separator.length }
                c == '\r' || c == '\n' -> {
                    row += field.toString(); field.clear()
                    if (any || row.size > 1 || row[0].isNotEmpty()) rows += row
                    row = ArrayList(); any = false
                    i += if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') 2 else 1
                }
                else -> { field.append(c); any = true; i++ }
            }
        }
        if (quoted) throw RpaError("ReadFromCSVError", "A quoted field is not closed.")
        if (any || field.isNotEmpty() || row.isNotEmpty()) { row += field.toString(); rows += row }
        return rows
    }

    private fun readFixed(text: String, widths: List<Int>): List<List<String>> {
        if (widths.isEmpty() || widths.any { it <= 0 }) throw RpaError("ReadFromCSVError", "Fixed column widths must be positive numbers.")
        return text.lines().filter { it.isNotEmpty() }.map { line ->
            var pos = 0
            widths.map { w -> val s = line.substring(pos.coerceAtMost(line.length), (pos + w).coerceAtMost(line.length)); pos += w; s }
        }
    }

    fun write(table: RpaValue.Table, separator: String = ",", includeHeaders: Boolean = false): String {
        if (separator.isEmpty()) throw RpaError("ConvertToCSVError", "The column separator is empty.")
        fun esc(s: String) = if (s.contains(separator) || s.contains('"') || s.contains('\n') || s.contains('\r')) "\"" + s.replace("\"", "\"\"") + "\"" else s
        val lines = ArrayList<String>()
        if (includeHeaders) lines += table.columns.joinToString(separator) { esc(it) }
        table.rows.forEach { r -> lines += r.joinToString(separator) { esc(if (it is RpaValue.Num) formatNumber(it.value) else it.asText()) } }
        return lines.joinToString("\r\n")
    }
}
