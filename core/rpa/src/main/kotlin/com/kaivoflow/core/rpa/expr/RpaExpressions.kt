package com.kaivoflow.core.rpa.expr

import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asBoolOrNull
import com.kaivoflow.core.rpa.model.asNumberOrNull
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.model.sameAs

/**
 * variable syntax. A parameter is text in which `%…%` holds an expression:
 *
 *  - `Hello %Name%!` → text with the value put in
 *  - `%Count + 1%` → keeps its type (a number) when the whole parameter is one expression
 *  - `%%` is a literal percent sign
 *
 * Expressions: numbers, 'text' or "text", True/False, variables, `[1, 2, 3]` lists, `( )`, `+ - * / mod`,
 * `= <> < <= > >=`, `and or not`, indexing `List[0]`, `List[1:3]`, `Table[0]['Name']`, `Text[0]`, and properties
 * `.Count .Length .IsEmpty .IsNotEmpty .RowsCount .ColumnsCount .ColumnHeadersRow .ToUpper .ToLower .Trimmed`,
 * plus custom-object fields `Obj.name` / `Obj['name']`.
 */
object RpaExpressions {

    /** Variables an expression environment can read. */
    fun interface Scope { fun get(name: String): RpaValue? }

    /** Evaluates a whole parameter (template). */
    fun evaluate(template: String, scope: Scope): RpaValue {
        val parts = split(template)
        if (parts.size == 1 && parts[0] is Part.Expr) return eval((parts[0] as Part.Expr).source, scope)
        if (parts.all { it is Part.Literal }) return RpaValue.Text(parts.joinToString("") { (it as Part.Literal).text })
        return RpaValue.Text(parts.joinToString("") { p -> when (p) { is Part.Literal -> p.text; is Part.Expr -> eval(p.source, scope).asText() } })
    }

    /** Evaluates one expression (what is between the percent signs). */
    fun eval(source: String, scope: Scope): RpaValue = Parser(source, scope).parseAll()

    /** The variable names an expression or template reads, for checking a flow before it runs. */
    fun referencedVariables(template: String): Set<String> {
        val out = LinkedHashSet<String>()
        for (p in runCatching { split(template) }.getOrDefault(emptyList())) {
            if (p !is Part.Expr) continue
            val toks = runCatching { Lexer(p.source).all() }.getOrDefault(emptyList())
            toks.forEachIndexed { i, tok ->
                if (tok.kind == Tok.IDENT && toks.getOrNull(i - 1)?.text != "." && tok.text.lowercase() !in KEYWORDS) out += tok.text
            }
        }
        return out
    }

    /** `%Name%` → Name (a plain variable reference), else null. */
    fun variableName(template: String): String? {
        val t = template.trim()
        if (t.length < 3 || !t.startsWith('%') || !t.endsWith('%')) return null
        val inner = t.substring(1, t.length - 1).trim()
        return inner.takeIf { NAME.matches(it) }
    }

    fun isValidName(name: String) = NAME.matches(name) && name.lowercase() !in KEYWORDS

    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val KEYWORDS = setOf("and", "or", "not", "mod", "true", "false", "xor")

    // region Template splitting

    sealed interface Part {
        data class Literal(val text: String) : Part
        data class Expr(val source: String) : Part
    }

    fun split(template: String): List<Part> {
        val out = ArrayList<Part>()
        val lit = StringBuilder()
        var i = 0
        while (i < template.length) {
            val c = template[i]
            if (c == '%') {
                if (i + 1 < template.length && template[i + 1] == '%') { lit.append('%'); i += 2; continue }
                val end = findClosing(template, i + 1)
                    ?: throw RpaError.expression("A '%' is not closed. Write %% for a percent sign.")
                if (lit.isNotEmpty()) { out += Part.Literal(lit.toString()); lit.clear() }
                val src = template.substring(i + 1, end)
                if (src.isBlank()) throw RpaError.expression("Empty %% expression.")
                out += Part.Expr(src)
                i = end + 1
                continue
            }
            lit.append(c); i++
        }
        if (lit.isNotEmpty() || out.isEmpty()) out += Part.Literal(lit.toString())
        return out
    }

    /** The closing %, skipping percent signs inside quoted text. */
    private fun findClosing(s: String, from: Int): Int? {
        var quote: Char? = null
        var i = from
        while (i < s.length) {
            val c = s[i]
            if (quote != null) { if (c == quote) quote = null }
            else if (c == '\'' || c == '"') quote = c
            else if (c == '%') return i
            i++
        }
        return null
    }

    // endregion

    // region Lexer

    private enum class Tok { NUM, STR, IDENT, OP, END }
    private data class Token(val kind: Tok, val text: String, val pos: Int)

    private class Lexer(val s: String) {
        var i = 0
        fun all(): List<Token> { val out = ArrayList<Token>(); while (true) { val t = next(); out += t; if (t.kind == Tok.END) return out } }
        fun next(): Token {
            while (i < s.length && s[i].isWhitespace()) i++
            if (i >= s.length) return Token(Tok.END, "", i)
            val start = i
            val c = s[i]
            if (c.isDigit() || (c == '.' && i + 1 < s.length && s[i + 1].isDigit())) {
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                return Token(Tok.NUM, s.substring(start, i), start)
            }
            if (c == '\'' || c == '"') {
                i++
                val sb = StringBuilder()
                while (i < s.length) {
                    if (s[i] == c) { if (i + 1 < s.length && s[i + 1] == c) { sb.append(c); i += 2; continue }; break }
                    sb.append(s[i]); i++
                }
                if (i >= s.length) throw RpaError.expression("Text in quotes is not closed.")
                i++
                return Token(Tok.STR, sb.toString(), start)
            }
            if (c.isLetter() || c == '_') {
                while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                return Token(Tok.IDENT, s.substring(start, i), start)
            }
            val two = if (i + 1 < s.length) s.substring(i, i + 2) else ""
            if (two in setOf("<>", "<=", ">=", "!=", "==")) { i += 2; return Token(Tok.OP, two, start) }
            if (c in "+-*/=<>()[],.:{}^") { i++; return Token(Tok.OP, c.toString(), start) }
            throw RpaError.expression("Unexpected '$c' in expression.")
        }
    }

    // endregion

    // region Parser + evaluator (evaluates while parsing; expressions are small)

    private class Parser(source: String, val scope: Scope) {
        val toks = Lexer(source).all()
        var p = 0
        val src = source

        fun peek() = toks[p]
        fun take() = toks[p++]
        fun isOp(t: String) = peek().kind == Tok.OP && peek().text == t
        fun isWord(w: String) = peek().kind == Tok.IDENT && peek().text.equals(w, ignoreCase = true)
        fun expectOp(t: String) { if (!isOp(t)) throw RpaError.expression("Expected '$t' in %$src%."); p++ }

        fun parseAll(): RpaValue {
            val v = or()
            if (peek().kind != Tok.END) throw RpaError.expression("Unexpected '${peek().text}' in %$src%.")
            return v
        }

        fun or(): RpaValue {
            var l = and()
            while (isWord("or") || isWord("xor")) {
                val xor = take().text.equals("xor", true)
                val r = and()
                l = RpaValue.Bool(if (xor) bool(l) xor bool(r) else bool(l) || bool(r))
            }
            return l
        }

        fun and(): RpaValue {
            var l = not()
            while (isWord("and")) { take(); val r = not(); l = RpaValue.Bool(bool(l) && bool(r)) }
            return l
        }

        fun not(): RpaValue = if (isWord("not")) { take(); RpaValue.Bool(!bool(not())) } else compare()

        fun compare(): RpaValue {
            val l = add()
            val op = peek().takeIf { it.kind == Tok.OP && it.text in setOf("=", "==", "<>", "!=", "<", "<=", ">", ">=") }?.text ?: return l
            take()
            val r = add()
            return RpaValue.Bool(when (op) {
                "=", "==" -> equal(l, r)
                "<>", "!=" -> !equal(l, r)
                else -> {
                    val c = order(l, r)
                    when (op) { "<" -> c < 0; "<=" -> c <= 0; ">" -> c > 0; else -> c >= 0 }
                }
            })
        }

        fun add(): RpaValue {
            var l = mul()
            while (isOp("+") || isOp("-")) {
                val op = take().text
                val r = mul()
                l = if (op == "+") plus(l, r) else RpaValue.Num(num(l) - num(r))
            }
            return l
        }

        fun mul(): RpaValue {
            var l = unary()
            while (isOp("*") || isOp("/") || isWord("mod")) {
                val op = take().text.lowercase()
                val r = unary()
                l = when (op) {
                    "*" -> RpaValue.Num(num(l) * num(r))
                    "/" -> { val d = num(r); if (d == 0.0) throw RpaError.expression("Division by zero."); RpaValue.Num(num(l) / d) }
                    else -> { val d = num(r); if (d == 0.0) throw RpaError.expression("Division by zero."); RpaValue.Num(num(l) % d) }
                }
            }
            return l
        }

        fun unary(): RpaValue = when {
            isOp("-") -> { take(); RpaValue.Num(-num(unary())) }
            isOp("+") -> { take(); RpaValue.Num(num(unary())) }
            else -> postfix(primary())
        }

        fun primary(): RpaValue {
            val t = take()
            return when (t.kind) {
                Tok.NUM -> RpaValue.Num(t.text.toDoubleOrNull() ?: throw RpaError.expression("'${t.text}' is not a number."))
                Tok.STR -> RpaValue.Text(t.text)
                Tok.IDENT -> when (t.text.lowercase()) {
                    "true" -> RpaValue.Bool(true)
                    "false" -> RpaValue.Bool(false)
                    else -> scope.get(t.text) ?: throw RpaError.variableNotFound(t.text)
                }
                Tok.OP -> when (t.text) {
                    "(" -> { val v = or(); expectOp(")"); v }
                    "[" -> {
                        val items = ArrayList<RpaValue>()
                        if (!isOp("]")) { do { items += or() } while (isOp(",").also { if (it) take() }) }
                        expectOp("]")
                        RpaValue.ListV(items)
                    }
                    "{" -> tableLiteral()
                    else -> throw RpaError.expression("Unexpected '${t.text}' in %$src%.")
                }
                Tok.END -> throw RpaError.expression("The expression %$src% ends too early.")
            }
        }

        /** `{^['Name', 'Age'], ['Ravi', 30], ['Asha', 25]}` (header row marked with ^), or `{[1, 2], [3, 4]}`. */
        fun tableLiteral(): RpaValue {
            var columns: List<String>? = null
            val rows = ArrayList<List<RpaValue>>()
            if (!isOp("}")) {
                do {
                    val header = isOp("^").also { if (it) take() }
                    val row = primary() as? RpaValue.ListV ?: throw RpaError.expression("Data table rows are written as [a, b].")
                    if (header && columns == null) columns = row.items.map { it.asText() } else rows += row.items
                } while (isOp(",").also { if (it) take() })
            }
            expectOp("}")
            val width = maxOf(columns?.size ?: 0, rows.maxOfOrNull { it.size } ?: 0)
            val cols = columns ?: (1..width).map { "Column$it" }
            return RpaValue.Table(cols, rows.map { r -> r + List(cols.size - r.size) { RpaValue.Text("") } })
        }

        fun postfix(start: RpaValue): RpaValue {
            var v = start
            while (true) {
                when {
                    isOp("[") -> {
                        take()
                        val a = if (isOp(":")) null else or()
                        if (isOp(":")) {
                            take()
                            val b = if (isOp("]")) null else or()
                            expectOp("]")
                            v = slice(v, a?.let { num(it).toInt() }, b?.let { num(it).toInt() })
                        } else {
                            expectOp("]")
                            v = index(v, a!!)
                        }
                    }
                    isOp(".") -> {
                        take()
                        val name = take().takeIf { it.kind == Tok.IDENT }?.text ?: throw RpaError.expression("A property name is missing after '.'.")
                        if (isOp("(")) { take(); expectOp(")") }
                        v = property(v, name)
                    }
                    else -> return v
                }
            }
        }

        fun index(v: RpaValue, i: RpaValue): RpaValue = when (v) {
            is RpaValue.ListV -> v.items.getOrNull(intIndex(i, v.items.size)) ?: throw RpaError.indexOutOfRange("Index ${i.asText()} is out of range (the list has ${v.items.size} items).")
            is RpaValue.Table -> {
                val r = intIndex(i, v.rows.size)
                if (r !in v.rows.indices) throw RpaError.indexOutOfRange("Row ${i.asText()} is out of range (the table has ${v.rows.size} rows).")
                v.row(r)
            }
            is RpaValue.Row -> when (i) {
                is RpaValue.Num -> v.cells.getOrNull(i.value.toInt()) ?: throw RpaError.columnIndexOutOfRange(i.value.toInt())
                else -> v[i.asText()] ?: v.columns.indexOfFirst { it.equals(i.asText(), true) }.takeIf { it >= 0 }?.let { v.cells[it] } ?: throw RpaError.columnNotFound(i.asText())
            }
            is RpaValue.Text -> v.value.getOrNull(intIndex(i, v.value.length))?.let { RpaValue.Text(it.toString()) } ?: throw RpaError.indexOutOfRange("Character ${i.asText()} is out of range.")
            is RpaValue.Obj -> v.fields[i.asText()] ?: throw RpaError.expression("The custom object has no property '${i.asText()}'.")
            else -> throw RpaError.expression("${v.typeName} can't be indexed with [ ].")
        }

        fun intIndex(i: RpaValue, size: Int): Int {
            val n = i.asNumberOrNull() ?: throw RpaError.expression("An index must be a number.")
            val k = n.toInt()
            return if (k < 0) size + k else k
        }

        fun slice(v: RpaValue, a: Int?, b: Int?): RpaValue {
            fun bounds(size: Int): IntRange {
                val from = (a ?: 0).let { if (it < 0) size + it else it }.coerceIn(0, size)
                val to = (b ?: size).let { if (it < 0) size + it else it }.coerceIn(from, size)
                return from until to
            }
            return when (v) {
                is RpaValue.ListV -> RpaValue.ListV(v.items.slice(bounds(v.items.size)))
                is RpaValue.Text -> RpaValue.Text(v.value.substring(bounds(v.value.length).first, bounds(v.value.length).last + 1))
                is RpaValue.Table -> RpaValue.Table(v.columns, v.rows.slice(bounds(v.rows.size)))
                else -> throw RpaError.expression("${v.typeName} can't be sliced.")
            }
        }

        fun property(v: RpaValue, name: String): RpaValue {
            val n = name.lowercase()
            if (v is RpaValue.Obj) v.fields[name]?.let { return it }
            if (v is RpaValue.Row && n !in setOf("columnscount", "columnnames", "count")) v[name]?.let { return it }
            return when (n) {
                "count" -> RpaValue.Num(when (v) { is RpaValue.ListV -> v.items.size; is RpaValue.Table -> v.rows.size; is RpaValue.Row -> v.cells.size; is RpaValue.Obj -> v.fields.size; else -> throw noProp(v, name) }.toDouble())
                "length" -> RpaValue.Num((v as? RpaValue.Text)?.value?.length?.toDouble() ?: throw noProp(v, name))
                "isempty" -> RpaValue.Bool(isEmpty(v))
                "isnotempty" -> RpaValue.Bool(!isEmpty(v))
                "rowscount" -> RpaValue.Num((v as? RpaValue.Table)?.rows?.size?.toDouble() ?: throw noProp(v, name))
                "columnscount" -> RpaValue.Num(when (v) { is RpaValue.Table -> v.columns.size; is RpaValue.Row -> v.columns.size; else -> throw noProp(v, name) }.toDouble())
                "columnheadersrow", "columnnames" -> RpaValue.ListV(when (v) { is RpaValue.Table -> v.columns; is RpaValue.Row -> v.columns; else -> throw noProp(v, name) }.map { RpaValue.Text(it) })
                "toupper" -> RpaValue.Text(text(v, name).uppercase())
                "tolower" -> RpaValue.Text(text(v, name).lowercase())
                "trimmed", "trim" -> RpaValue.Text(text(v, name).trim())
                "keys" -> RpaValue.ListV((v as? RpaValue.Obj)?.fields?.keys?.map { RpaValue.Text(it) } ?: throw noProp(v, name))
                else -> throw noProp(v, name)
            }
        }

        fun text(v: RpaValue, name: String) = (v as? RpaValue.Text)?.value ?: throw noProp(v, name)
        fun noProp(v: RpaValue, name: String) = RpaError.expression("${v.typeName} has no property '$name'.")

        fun isEmpty(v: RpaValue) = when (v) {
            RpaValue.Blank -> true
            is RpaValue.Text -> v.value.isEmpty()
            is RpaValue.ListV -> v.items.isEmpty()
            is RpaValue.Table -> v.rows.isEmpty()
            is RpaValue.Obj -> v.fields.isEmpty()
            else -> false
        }

        fun num(v: RpaValue): Double = v.asNumberOrNull() ?: throw RpaError.expression("'${v.asText()}' is not a number.")
        fun bool(v: RpaValue): Boolean = v.asBoolOrNull() ?: throw RpaError.expression("'${v.asText()}' is not True or False.")

        fun plus(l: RpaValue, r: RpaValue): RpaValue = when {
            l is RpaValue.Num && r is RpaValue.Num -> RpaValue.Num(l.value + r.value)
            l is RpaValue.ListV && r is RpaValue.ListV -> RpaValue.ListV(l.items + r.items)
            l is RpaValue.Num && r is RpaValue.Text && r.asNumberOrNull() != null -> RpaValue.Num(l.value + r.asNumberOrNull()!!)
            l is RpaValue.Text && r is RpaValue.Num && l.asNumberOrNull() != null -> RpaValue.Num(l.asNumberOrNull()!! + r.value)
            else -> RpaValue.Text(l.asText() + r.asText())
        }

        fun equal(l: RpaValue, r: RpaValue): Boolean {
            val ln = l.asNumberOrNull(); val rn = r.asNumberOrNull()
            if ((l is RpaValue.Num || r is RpaValue.Num) && ln != null && rn != null) return ln == rn
            return l.sameAs(r) || (l !is RpaValue.ListV && r !is RpaValue.ListV && l.asText() == r.asText())
        }

        fun order(l: RpaValue, r: RpaValue): Int {
            val ln = l.asNumberOrNull(); val rn = r.asNumberOrNull()
            if (ln != null && rn != null) return ln.compareTo(rn)
            return l.asText().compareTo(r.asText(), ignoreCase = true)
        }
    }

    // endregion
}
