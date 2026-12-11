package com.kaivoflow.core.rpa.run

import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.catalog.Summary
import com.kaivoflow.core.rpa.catalog.SummaryTokens
import com.kaivoflow.core.rpa.expr.RpaExpressions
import com.kaivoflow.core.rpa.model.RpaStep

/**
 * A step's one-line description, the way designer writes it: plain words, parameter values as
 * quoted text ('Hello '), numbers as they are, and variables as pills (no percent signs). The designer draws
 * these parts; [plain] is the same sentence as text (search, accessibility, tests).
 */
object StepSummary {

    sealed interface Part {
        val text: String
        /** Sentence words ("Assign to variable"). */
        data class Words(override val text: String) : Part
        /** Text typed into a parameter, shown in quotes. */
        data class Literal(override val text: String) : Part
        /** A number or an operator inside an expression (shown as is). */
        data class Code(override val text: String) : Part
        /** A variable name (drawn as a pill). */
        data class Variable(override val text: String) : Part
        /** A UI element's name (drawn like a link). */
        data class Element(override val text: String) : Part
    }

    fun parts(step: RpaStep): List<Part> {
        val spec = RpaCatalog.spec(step.action) ?: return listOf(Part.Words(step.action))
        val sentence = runCatching { spec.summary(Summary(spec, step)) }.getOrDefault("").ifBlank { spec.name }
        val out = ArrayList<Part>()
        var last = 0
        for (m in SummaryTokens.REGEX.findAll(sentence)) {
            if (m.range.first > last) out += Part.Words(sentence.substring(last, m.range.first))
            val (kind, key) = m.destructured
            if (kind == "e") {
                out += Part.Element(step.params[key].orEmpty())
            } else if (kind == "o") {
                out += Part.Variable(step.outputs[key] ?: spec.outputs.firstOrNull { it.key == key }?.defaultName ?: key)
            } else {
                val p = spec.param(key)
                val raw = step.params[key] ?: p?.default ?: ""
                out += when (p?.type) {
                    ParamType.Choice -> listOf(Part.Words(p.options.firstOrNull { it.value == raw }?.label ?: raw))
                    ParamType.Bool -> listOf(Part.Words(if (raw.equals("true", true)) "on" else "off"))
                    else -> valueParts(raw)
                }
            }
            last = m.range.last + 1
        }
        if (last < sentence.length) out += Part.Words(sentence.substring(last))
        return merge(out)
    }

    fun plain(step: RpaStep): String = parts(step).joinToString("") { p -> if (p is Part.Literal) "'${p.text}'" else p.text }

    private val NUMBER = Regex("-?[0-9]+(\\.[0-9]+)?")
    private val IDENT = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val KEYWORDS = setOf("and", "or", "not", "mod", "xor", "true", "false")

    /** A parameter's text: literal runs in quotes (numbers bare), %expressions% as variables and code. */
    fun valueParts(raw: String): List<Part> {
        if (raw.isEmpty()) return listOf(Part.Literal(""))
        val pieces = runCatching { RpaExpressions.split(raw) }.getOrElse { return listOf(Part.Literal(raw)) }
        val out = ArrayList<Part>()
        for (piece in pieces) when (piece) {
            is RpaExpressions.Part.Literal -> if (pieces.size == 1 && NUMBER.matches(piece.text.trim())) out += Part.Code(piece.text.trim()) else if (piece.text.isNotEmpty()) out += Part.Literal(piece.text)
            is RpaExpressions.Part.Expr -> out += exprParts(piece.source)
        }
        return out
    }

    /** Variables in an expression become pills; property names after '.' and the rest stay code. */
    private fun exprParts(src: String): List<Part> {
        val out = ArrayList<Part>()
        var i = 0
        var quote: Char? = null
        val code = StringBuilder()
        fun flush() { if (code.isNotEmpty()) { out += Part.Code(code.toString()); code.clear() } }
        while (i < src.length) {
            val c = src[i]
            if (quote != null) { code.append(c); if (c == quote) quote = null; i++; continue }
            if (c == '\'' || c == '"') { quote = c; code.append(c); i++; continue }
            val m = IDENT.matchAt(src, i)
            if (m != null) {
                val name = m.value
                val prev = src.substring(0, i).trimEnd().lastOrNull()
                if (prev != '.' && name.lowercase() !in KEYWORDS) { flush(); out += Part.Variable(name) } else code.append(name)
                i += name.length
                continue
            }
            code.append(c); i++
        }
        flush()
        // Tidy spacing around operators ("Count + 1").
        val tidy = out.map { if (it is Part.Code) Part.Code(it.text.trim().let { t -> if (t.isEmpty()) t else " $t " }.replace(Regex(" +"), " ")) else it }
            .filterNot { it is Part.Code && it.text.isBlank() }.toMutableList()
        (tidy.firstOrNull() as? Part.Code)?.let { tidy[0] = Part.Code(it.text.trimStart()) }
        (tidy.lastOrNull() as? Part.Code)?.let { tidy[tidy.lastIndex] = Part.Code(it.text.trimEnd()) }
        return tidy
    }

    private fun merge(parts: List<Part>): List<Part> {
        val out = ArrayList<Part>()
        for (p in parts) {
            val prev = out.lastOrNull()
            if (prev is Part.Words && p is Part.Words) out[out.lastIndex] = Part.Words(prev.text + p.text) else out += p
        }
        return out
    }
}
