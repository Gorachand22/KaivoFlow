package com.kaivoflow.core.rpa.excel

import com.kaivoflow.core.rpa.model.formatNumber
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Spreadsheet formulas: moving their cell references when rows, columns or sheets change, and working out their
 * results for the common functions (sums, counts, IF, lookups, text and date functions). A formula using a
 * function this doesn't know keeps the result saved in the file; the file is marked so the spreadsheet app
 * works everything out again when it opens it.
 */
object Formula {
    /** Thrown when a formula uses something this can't work out (its saved result is used instead). */
    class Unsupported(what: String) : Exception(what, null, false, false)

    // region References in formula text

    private data class P(val colAbs: Boolean, val col: Int, val rowAbs: Boolean, val row: Int) {
        fun text() = (if (colAbs) "$" else "") + CellRefs.colName(col) + (if (rowAbs) "$" else "") + row
    }

    /** A reference found in formula text: one cell, a range of cells, or whole columns ("A:C"). */
    private class Ref(val sheet: String?, val a: P, val b: P?, val wholeCols: Pair<String, String>? = null)

    private val CELL = Regex("""(\$?)([A-Za-z]{1,3})(\$?)([0-9]{1,7})""")
    private val COLS = Regex("""(\$?)([A-Za-z]{1,3})""")

    private fun cellOf(token: String): P? {
        val m = CELL.matchEntire(token) ?: return null
        val c = CellRefs.colNumber(m.groupValues[2]) ?: return null
        val r = m.groupValues[4].toInt()
        if (r !in 1..CellRefs.MAX_ROWS) return null
        return P(m.groupValues[1] == "$", c, m.groupValues[3] == "$", r)
    }

    private fun isIdent(ch: Char) = ch.isLetterOrDigit() || ch == '_' || ch == '.' || ch == '$'

    /**
     * Calls [map] for every reference in [text] (outside quoted strings) and puts its answer in place of the
     * reference; null keeps it. The sheet is null when the reference names none.
     */
    private fun mapRefs(text: String, map: (Ref) -> String?): String {
        val out = StringBuilder()
        var i = 0
        val n = text.length
        fun readIdent(from: Int): Int { var j = from; while (j < n && isIdent(text[j])) j++; return j }
        // Parses a reference starting at [from]; returns it and where it ends, or null.
        fun readRef(from: Int, sheet: String?): Pair<Ref, Int>? {
            val e1 = readIdent(from)
            val t1 = text.substring(from, e1)
            val p1 = cellOf(t1)
            if (p1 != null) {
                if (e1 < n && text[e1] == ':') {
                    val e2 = readIdent(e1 + 1)
                    cellOf(text.substring(e1 + 1, e2))?.let { return Ref(sheet, p1, it) to e2 }
                }
                if (e1 < n && text[e1] == '(') return null
                return Ref(sheet, p1, null) to e1
            }
            if (COLS.matches(t1) && e1 < n && text[e1] == ':') {
                val e2 = readIdent(e1 + 1)
                val t2 = text.substring(e1 + 1, e2)
                if (COLS.matches(t2) && CellRefs.colNumber(t1.replace("$", "")) != null && CellRefs.colNumber(t2.replace("$", "")) != null)
                    return Ref(sheet, P(false, 0, false, 0), null, t1 to t2) to e2
            }
            return null
        }
        fun emit(ref: Ref, original: String) { out.append(map(ref) ?: original) }
        while (i < n) {
            val ch = text[i]
            when {
                ch == '"' -> {
                    var j = i + 1
                    while (j < n) { if (text[j] == '"') { if (j + 1 < n && text[j + 1] == '"') j += 2 else break } else j++ }
                    out.append(text, i, minOf(j + 1, n)); i = j + 1
                }
                ch == '\'' -> {
                    var j = i + 1
                    val name = StringBuilder()
                    while (j < n) { if (text[j] == '\'') { if (j + 1 < n && text[j + 1] == '\'') { name.append('\''); j += 2 } else break } else { name.append(text[j]); j++ } }
                    if (j + 1 < n && text[j + 1] == '!') {
                        val r = readRef(j + 2, name.toString())
                        if (r != null) { emit(r.first, text.substring(i, r.second)); i = r.second; continue }
                    }
                    out.append(text, i, minOf(j + 1, n)); i = j + 1
                }
                (ch.isLetter() || ch == '$' || ch == '_') && (i == 0 || !isIdent(text[i - 1])) -> {
                    val e = readIdent(i)
                    if (e < n && text[e] == '!') {
                        val r = readRef(e + 1, text.substring(i, e))
                        if (r != null) { emit(r.first, text.substring(i, r.second)); i = r.second; continue }
                        out.append(text, i, e + 1); i = e + 1; continue
                    }
                    val r = readRef(i, null)
                    if (r != null) { emit(r.first, text.substring(i, r.second)); i = r.second; continue }
                    out.append(text, i, e); i = e
                }
                else -> { out.append(ch); i++ }
            }
        }
        return out.toString()
    }

    private fun prefixOf(sheet: String?) = if (sheet == null) "" else sheetPrefix(sheet)

    /** "Sheet1!" or "'My sheet'!" — how a formula names a sheet. */
    fun sheetPrefix(name: String): String {
        val plain = name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == '.' } && !name[0].isDigit() && cellOf(name) == null
        return if (plain) "$name!" else "'" + name.replace("'", "''") + "'!"
    }

    /** Moves references after rows/columns are inserted or deleted ([op]); references to deleted cells become #REF!. */
    fun adjust(text: String, ownSheet: String, op: RefShift, namesOnlyQualified: Boolean = false): String = mapRefs(text) { ref ->
        val target = ref.sheet ?: if (namesOnlyQualified) null else ownSheet
        if (target == null || !target.equals(op.sheet, true) || ref.wholeCols != null && op.rows) return@mapRefs null
        val delEnd = if (op.n < 0) op.at - op.n - 1 else -1
        fun move(i: Int): Int? = when { i < op.at -> i; op.n < 0 && i <= delEnd -> null; else -> i + op.n }
        if (ref.wholeCols != null) {
            val a = CellRefs.colNumber(ref.wholeCols.first.replace("$", ""))!!
            val b = CellRefs.colNumber(ref.wholeCols.second.replace("$", ""))!!
            val na = move(a) ?: op.at; val nb = move(b) ?: (op.at - 1)
            if (nb < na) return@mapRefs prefixOf(ref.sheet) + "#REF!"
            return@mapRefs prefixOf(ref.sheet) + CellRefs.colName(na) + ":" + CellRefs.colName(nb)
        }
        fun idx(p: P) = if (op.rows) p.row else p.col
        fun with(p: P, i: Int) = if (op.rows) p.copy(row = i) else p.copy(col = i)
        if (ref.b == null) {
            val m = move(idx(ref.a)) ?: return@mapRefs prefixOf(ref.sheet) + "#REF!"
            prefixOf(ref.sheet) + with(ref.a, m).text()
        } else {
            val ma = move(idx(ref.a)) ?: op.at
            val mb = move(idx(ref.b)) ?: (op.at - 1)
            if (mb < ma) prefixOf(ref.sheet) + "#REF!"
            else prefixOf(ref.sheet) + with(ref.a, ma).text() + ":" + with(ref.b, mb).text()
        }
    }

    /** Moves the relative parts of every reference by [dRow] rows and [dCol] columns (copying a formula elsewhere). */
    fun shift(text: String, dRow: Int, dCol: Int): String = mapRefs(text) { ref ->
        if (ref.wholeCols != null) return@mapRefs null
        fun mv(p: P): P? {
            val r = if (p.rowAbs) p.row else p.row + dRow
            val c = if (p.colAbs) p.col else p.col + dCol
            return if (r in 1..CellRefs.MAX_ROWS && c in 1..CellRefs.MAX_COLS) P(p.colAbs, c, p.rowAbs, r) else null
        }
        val a = mv(ref.a) ?: return@mapRefs prefixOf(ref.sheet) + "#REF!"
        val b = ref.b?.let { mv(it) ?: return@mapRefs prefixOf(ref.sheet) + "#REF!" }
        prefixOf(ref.sheet) + a.text() + (b?.let { ":" + it.text() } ?: "")
    }

    fun renameSheet(text: String, old: String, new: String): String = mapRefs(text) { ref ->
        if (ref.sheet == null || !ref.sheet.equals(old, true)) return@mapRefs null
        sheetPrefix(new) + (ref.wholeCols?.let { "${it.first}:${it.second}" } ?: (ref.a.text() + (ref.b?.let { ":" + it.text() } ?: "")))
    }

    // endregion

    // region Working out results

    private sealed class Node {
        data class Lit(val v: Any?) : Node()
        data class RefN(val sheet: String?, val area: Area) : Node()
        data class Name(val name: String) : Node()
        data class Un(val op: Char, val x: Node) : Node()
        data class Bin(val op: String, val a: Node, val b: Node) : Node()
        data class Call(val name: String, val args: List<Node?>) : Node()
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun peek(t: String): Boolean { ws(); return s.startsWith(t, i) }
        fun eat(t: String): Boolean { if (peek(t)) { i += t.length; return true }; return false }

        fun parse(): Node { val n = cmp(); ws(); if (i < s.length) throw Unsupported("unexpected '${s.substring(i)}'"); return n }

        fun cmp(): Node {
            var a = cat()
            while (true) {
                val op = listOf("<=", ">=", "<>", "=", "<", ">").firstOrNull { peek(it) } ?: return a
                i += op.length; a = Node.Bin(op, a, cat())
            }
        }
        fun cat(): Node { var a = add(); while (eat("&")) a = Node.Bin("&", a, add()); return a }
        fun add(): Node {
            var a = mul()
            while (true) { a = when { eat("+") -> Node.Bin("+", a, mul()); eat("-") -> Node.Bin("-", a, mul()); else -> return a } }
        }
        fun mul(): Node {
            var a = pow()
            while (true) { a = when { eat("*") -> Node.Bin("*", a, pow()); eat("/") -> Node.Bin("/", a, pow()); else -> return a } }
        }
        fun pow(): Node { var a = un(); while (eat("^")) a = Node.Bin("^", a, un()); return a }
        fun un(): Node = when { eat("-") -> Node.Un('-', un()); eat("+") -> un(); else -> post() }
        fun post(): Node { var a = prim(); while (eat("%")) a = Node.Un('%', a); return a }

        fun prim(): Node {
            ws()
            if (i >= s.length) throw Unsupported("formula ends early")
            val ch = s[i]
            when {
                ch == '(' -> { i++; val n = cmp(); if (!eat(")")) throw Unsupported("missing )"); return n }
                ch == '"' -> {
                    val sb = StringBuilder(); i++
                    while (i < s.length) { if (s[i] == '"') { if (i + 1 < s.length && s[i + 1] == '"') { sb.append('"'); i += 2 } else break } else sb.append(s[i++]) }
                    i++; return Node.Lit(sb.toString())
                }
                ch.isDigit() || ch == '.' -> {
                    val m = Regex("""[0-9]*\.?[0-9]+(?:[eE][+-]?[0-9]+)?|[0-9]+\.""").find(s, i)!!
                    i = m.range.last + 1; return Node.Lit(m.value.toDouble())
                }
                ch == '#' -> {
                    val code = listOf("#N/A", "#DIV/0!", "#VALUE!", "#REF!", "#NAME?", "#NUM!", "#NULL!").firstOrNull { s.startsWith(it, i, true) } ?: throw Unsupported("error literal")
                    i += code.length; return Node.Lit(CellError(code))
                }
                ch == '\'' -> {
                    val sb = StringBuilder(); i++
                    while (i < s.length) { if (s[i] == '\'') { if (i + 1 < s.length && s[i + 1] == '\'') { sb.append('\''); i += 2 } else break } else sb.append(s[i++]) }
                    i++
                    if (!eat("!")) throw Unsupported("sheet name")
                    return ref(sb.toString()) ?: throw Unsupported("reference")
                }
                ch.isLetter() || ch == '_' || ch == '$' -> {
                    val start = i
                    while (i < s.length && isIdent(s[i])) i++
                    val id = s.substring(start, i)
                    if (i < s.length && s[i] == '!') { i++; return ref(id) ?: throw Unsupported("reference") }
                    ws()
                    if (i < s.length && s[i] == '(') {
                        i++
                        val args = ArrayList<Node?>()
                        if (!eat(")")) {
                            while (true) {
                                ws()
                                args += if (peek(",") || peek(";") || peek(")")) null else cmp()
                                if (eat(",") || eat(";")) continue
                                if (eat(")")) break
                                throw Unsupported("function arguments")
                            }
                        }
                        return Node.Call(id.uppercase().removePrefix("_XLFN.").removePrefix("_XLWS."), args)
                    }
                    i = start
                    ref(null)?.let { return it }
                    i = start + id.length
                    return when (id.uppercase()) { "TRUE" -> Node.Lit(true); "FALSE" -> Node.Lit(false); else -> Node.Name(id) }
                }
                else -> throw Unsupported("'$ch'")
            }
        }

        fun ref(sheet: String?): Node? {
            val start = i
            while (i < s.length && isIdent(s[i])) i++
            val t1 = s.substring(start, i)
            val p1 = CellRefs.parse(t1)
            if (p1 != null && !(i < s.length && s[i] == '(')) {
                if (i < s.length && s[i] == ':') {
                    val s2 = i + 1; var e = s2
                    while (e < s.length && isIdent(s[e])) e++
                    CellRefs.parse(s.substring(s2, e))?.let { p2 -> i = e; return Node.RefN(sheet, Area.of(p1.first, p1.second, p2.first, p2.second)) }
                }
                return Node.RefN(sheet, Area.cell(p1.first, p1.second))
            }
            val c1 = CellRefs.colNumber(t1.replace("$", ""))
            if (c1 != null && i < s.length && s[i] == ':') {
                val s2 = i + 1; var e = s2
                while (e < s.length && isIdent(s[e])) e++
                CellRefs.colNumber(s.substring(s2, e).replace("$", ""))?.let { c2 -> i = e; return Node.RefN(sheet, Area.of(1, c1, CellRefs.MAX_ROWS, c2)) }
            }
            i = start
            return null
        }
    }

    private val parsed = object : LinkedHashMap<String, Node>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Node>?) = size > 2000
    }

    private fun parse(text: String): Node = synchronized(parsed) { parsed.getOrPut(text) { Parser(text).parse() } }

    /** True when every function in [text] is one this can work out. */
    fun canWorkOut(text: String): Boolean = runCatching { parse(text) }.map { calls(it) }.getOrNull() ?: false

    private fun calls(n: Node): Boolean = when (n) {
        is Node.Call -> n.name in FUNCTIONS && n.args.all { it == null || calls(it) }
        is Node.Un -> calls(n.x)
        is Node.Bin -> calls(n.a) && calls(n.b)
        else -> true
    }

    private class Err(val e: CellError) : Exception(e.code, null, false, false)
    private class RangeV(val sheet: Sheet, val area: Area)

    private class Ctx(val wb: Workbook, val sheet: Sheet, val row: Int, val col: Int)

    /** The result of [text] written in cell ([row], [col]) of [sheet]: a number, text, true/false, an error or null. */
    internal fun evaluate(text: String, wb: Workbook, sheet: Sheet, row: Int, col: Int): Any? {
        val node = parse(text)
        if (!calls(node)) throw Unsupported("function")
        val ctx = Ctx(wb, sheet, row, col)
        return try {
            when (val v = ev(node, ctx)) {
                is RangeV -> scalar(v, ctx)
                is Double -> if (v.isNaN() || v.isInfinite()) CellError("#NUM!") else v
                else -> v
            }
        } catch (e: Err) { e.e }
    }

    private fun ev(n: Node, ctx: Ctx): Any? = when (n) {
        is Node.Lit -> n.v
        is Node.RefN -> {
            val sh = if (n.sheet == null) ctx.sheet else ctx.wb.sheet(n.sheet) ?: throw Err(CellError("#REF!"))
            RangeV(sh, n.area)
        }
        is Node.Name -> ctx.wb.named(n.name, ctx.sheet)?.let { RangeV(it.first, it.second) } ?: throw Err(CellError("#NAME?"))
        is Node.Un -> when (n.op) {
            '-' -> -num(ev(n.x, ctx), ctx)
            else -> num(ev(n.x, ctx), ctx) / 100
        }
        is Node.Bin -> bin(n, ctx)
        is Node.Call -> call(n, ctx)
    }

    private fun bin(n: Node.Bin, ctx: Ctx): Any? {
        val a = ev(n.a, ctx); val b = ev(n.b, ctx)
        return when (n.op) {
            "+" -> num(a, ctx) + num(b, ctx)
            "-" -> num(a, ctx) - num(b, ctx)
            "*" -> num(a, ctx) * num(b, ctx)
            "/" -> { val d = num(b, ctx); val x = num(a, ctx); if (d == 0.0) throw Err(CellError("#DIV/0!")) else x / d }
            "^" -> num(a, ctx).pow(num(b, ctx))
            "&" -> text(a, ctx) + text(b, ctx)
            else -> {
                val c = compare(scalar(a, ctx).also { if (it is CellError) throw Err(it) }, scalar(b, ctx).also { if (it is CellError) throw Err(it) })
                when (n.op) { "=" -> c == 0; "<>" -> c != 0; "<" -> c < 0; ">" -> c > 0; "<=" -> c <= 0; else -> c >= 0 }
            }
        }
    }

    /** Excel's ordering: numbers < text < true/false; text ignores case; an empty cell counts as 0, "" or FALSE. */
    fun compare(a0: Any?, b0: Any?): Int {
        val a = a0 ?: when (b0) { is String -> ""; is Boolean -> false; else -> 0.0 }
        val b = b0 ?: when (a) { is String -> ""; is Boolean -> false; else -> 0.0 }
        fun rank(v: Any?) = when (v) { is Double -> 0; is String -> 1; is Boolean -> 2; else -> 3 }
        if (rank(a) != rank(b)) return rank(a).compareTo(rank(b))
        return when (a) {
            is Double -> a.compareTo(b as Double)
            is String -> a.compareTo(b as String, ignoreCase = true)
            is Boolean -> a.compareTo(b as Boolean)
            else -> 0
        }
    }

    private fun scalar(v: Any?, ctx: Ctx): Any? {
        if (v !is RangeV) return v
        val a = v.area
        return when {
            a.rows == 1 && a.cols == 1 -> ctx.wb.valueOf(v.sheet, a.r1, a.c1)
            a.cols == 1 && ctx.row in a.r1..a.r2 -> ctx.wb.valueOf(v.sheet, ctx.row, a.c1)
            a.rows == 1 && ctx.col in a.c1..a.c2 -> ctx.wb.valueOf(v.sheet, a.r1, ctx.col)
            else -> CellError("#VALUE!")
        }
    }

    private fun num(v0: Any?, ctx: Ctx): Double = when (val v = scalar(v0, ctx)) {
        null -> 0.0
        is Double -> v
        is Boolean -> if (v) 1.0 else 0.0
        is String -> if (v.isBlank()) throw Err(CellError("#VALUE!")) else v.trim().replace(",", "").toDoubleOrNull() ?: throw Err(CellError("#VALUE!"))
        is CellError -> throw Err(v)
        else -> throw Err(CellError("#VALUE!"))
    }

    private fun text(v0: Any?, ctx: Ctx): String = when (val v = scalar(v0, ctx)) {
        null -> ""
        is Double -> formatNumber(v)
        is Boolean -> if (v) "TRUE" else "FALSE"
        is String -> v
        is CellError -> throw Err(v)
        else -> v.toString()
    }

    private fun bool(v0: Any?, ctx: Ctx): Boolean = when (val v = scalar(v0, ctx)) {
        null -> false
        is Double -> v != 0.0
        is Boolean -> v
        is String -> when (v.trim().uppercase()) { "TRUE" -> true; "FALSE" -> false; else -> throw Err(CellError("#VALUE!")) }
        is CellError -> throw Err(v)
        else -> false
    }

    /** The area clipped to the cells the sheet uses (so A:A doesn't mean a million rows). */
    private fun clip(r: RangeV): Area? {
        val used = r.sheet.usedArea() ?: return null
        val a = r.area
        val x = Area(maxOf(a.r1, 1), maxOf(a.c1, 1), minOf(a.r2, used.r2), minOf(a.c2, used.c2))
        return if (x.r2 < x.r1 || x.c2 < x.c1) null else x
    }

    /** The values of a range's non-empty cells, row by row. */
    private fun values(r: RangeV, ctx: Ctx): List<Any?> {
        val a = clip(r) ?: return emptyList()
        val out = ArrayList<Any?>()
        for ((row, cells) in r.sheet.rows.subMap(a.r1, true, a.r2, true)) for (c in cells.subMap(a.c1, true, a.c2, true).keys) {
            val v = ctx.wb.valueOf(r.sheet, row, c)
            if (v != null && v != "") out += v
        }
        return out
    }

    /** Every cell of a range as a grid (empty cells as null), clipped to the used cells. */
    private fun grid(r: RangeV, ctx: Ctx): List<List<Any?>> {
        val a = if (r.area.r2 == CellRefs.MAX_ROWS || r.area.c2 == CellRefs.MAX_COLS) clip(r) ?: return emptyList() else r.area
        return (a.r1..a.r2).map { row -> (a.c1..a.c2).map { c -> ctx.wb.valueOf(r.sheet, row, c) } }
    }

    /** Numbers for SUM-like functions: from ranges only numbers count; typed values convert. */
    private fun nums(args: List<Node?>, ctx: Ctx): List<Double> {
        val out = ArrayList<Double>()
        for (a in args) {
            if (a == null) continue
            when (val v = ev(a, ctx)) {
                is RangeV -> values(v, ctx).forEach { x -> when (x) { is Double -> out += x; is CellError -> throw Err(x) } }
                null -> {}
                else -> out += num(v, ctx)
            }
        }
        return out
    }

    private fun arg(args: List<Node?>, i: Int, ctx: Ctx): Any? = args.getOrNull(i)?.let { ev(it, ctx) }
    private fun need(args: List<Node?>, min: Int, max: Int = min) { if (args.size < min || args.size > max) throw Err(CellError("#VALUE!")) }

    private fun round(x: Double, digits: Int, mode: RoundingMode): Double =
        BigDecimal(formatNumber(x).let { if (it.contains('E')) x.toString() else it }).setScale(digits, mode).toDouble()

    /** A criterion like ">5", "<>done", "a*" or 10, as a test on a cell value. */
    private fun criterion(c: Any?): (Any?) -> Boolean {
        if (c is Double) return { it is Double && it == c }
        if (c is Boolean) return { it == c }
        val s = c?.toString().orEmpty()
        val op = listOf("<=", ">=", "<>", "=", "<", ">").firstOrNull { s.startsWith(it) } ?: ""
        val rest = s.substring(op.length)
        val n = rest.trim().toDoubleOrNull()
        if (n != null) return { v ->
            val d = v as? Double ?: (v as? String)?.trim()?.toDoubleOrNull()
            d != null && when (op) { "<" -> d < n; ">" -> d > n; "<=" -> d <= n; ">=" -> d >= n; "<>" -> d != n; else -> d == n }
        }
        val rx = wildcard(rest)
        return { v ->
            val t = when (v) { null -> ""; is Double -> formatNumber(v); is Boolean -> if (v) "TRUE" else "FALSE"; else -> v.toString() }
            when (op) {
                "<>" -> !rx.matches(t)
                "<" -> v is String && t.compareTo(rest, true) < 0
                ">" -> v is String && t.compareTo(rest, true) > 0
                "<=" -> v is String && t.compareTo(rest, true) <= 0
                ">=" -> v is String && t.compareTo(rest, true) >= 0
                else -> if (rest.isEmpty()) v == null || v == "" else rx.matches(t)
            }
        }
    }

    /** "a*" / "b?c" with ~ as escape, case-insensitive. */
    fun wildcard(p: String): Regex {
        val sb = StringBuilder()
        var i = 0
        while (i < p.length) {
            val ch = p[i]
            when {
                ch == '~' && i + 1 < p.length -> { sb.append(Regex.escape(p[i + 1].toString())); i++ }
                ch == '*' -> sb.append(".*")
                ch == '?' -> sb.append('.')
                else -> sb.append(Regex.escape(ch.toString()))
            }
            i++
        }
        return Regex(sb.toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }

    private fun matches(cell: Any?, wanted: Any?): Boolean =
        if (wanted is String && cell is String) wildcard(wanted).matches(cell) else cell != null && compare(cell, wanted) == 0

    /** Position (0-based) for an approximate match: the last item not greater than [v], in a sorted list. */
    fun approximate(items: List<Any?>, v: Any?): Int {
        var found = -1
        for ((i, x) in items.withIndex()) {
            if (x == null || (x is Double) != (v is Double)) continue
            if (compare(x, v) <= 0) found = i else break
        }
        return found
    }

    private val EPOCH: LocalDate = LocalDate.of(1899, 12, 30)
    fun serial(d: LocalDateTime): Double = ChronoUnit.DAYS.between(EPOCH, d.toLocalDate()) + d.toLocalTime().toSecondOfDay() / 86400.0
    fun dateOf(serial: Double): LocalDateTime = EPOCH.atStartOfDay().plusSeconds(Math.round(serial * 86400))

    private val FUNCTIONS = setOf(
        "SUM", "AVERAGE", "MIN", "MAX", "COUNT", "COUNTA", "COUNTBLANK", "PRODUCT", "IF", "IFERROR", "IFNA", "AND", "OR", "NOT", "XOR",
        "ROUND", "ROUNDUP", "ROUNDDOWN", "INT", "ABS", "MOD", "POWER", "SQRT", "SIGN", "PI", "CONCATENATE", "CONCAT", "TEXTJOIN",
        "LEN", "UPPER", "LOWER", "PROPER", "TRIM", "LEFT", "RIGHT", "MID", "SUBSTITUTE", "REPT", "EXACT", "FIND", "SEARCH", "VALUE",
        "TEXT", "SUMIF", "COUNTIF", "AVERAGEIF", "VLOOKUP", "HLOOKUP", "INDEX", "MATCH", "LOOKUP", "ISBLANK", "ISNUMBER", "ISTEXT",
        "ISERROR", "ISNA", "TODAY", "NOW", "DATE", "YEAR", "MONTH", "DAY", "HOUR", "MINUTE", "SECOND", "TRUE", "FALSE", "CHAR", "CODE",
    )

    private fun call(n: Node.Call, ctx: Ctx): Any? {
        val a = n.args
        return when (n.name) {
            "SUM" -> nums(a, ctx).sum()
            "PRODUCT" -> nums(a, ctx).fold(1.0) { x, y -> x * y }
            "AVERAGE" -> nums(a, ctx).let { if (it.isEmpty()) throw Err(CellError("#DIV/0!")) else it.average() }
            "MIN" -> nums(a, ctx).minOrNull() ?: 0.0
            "MAX" -> nums(a, ctx).maxOrNull() ?: 0.0
            "COUNT" -> a.sumOf { x ->
                when (val v = x?.let { ev(it, ctx) }) {
                    is RangeV -> values(v, ctx).count { it is Double }
                    is Double -> 1
                    is String -> if (v.trim().toDoubleOrNull() != null) 1 else 0
                    is Boolean -> 1
                    else -> 0
                }
            }.toDouble()
            "COUNTA" -> a.sumOf { x -> when (val v = x?.let { ev(it, ctx) }) { is RangeV -> values(v, ctx).size; null -> 0; else -> 1 } }.toDouble()
            "COUNTBLANK" -> { val r = arg(a, 0, ctx) as? RangeV ?: throw Err(CellError("#VALUE!")); (r.area.rows.toLong() * r.area.cols - values(r, ctx).size).toDouble() }
            "IF" -> { need(a, 1, 3); if (bool(arg(a, 0, ctx), ctx)) (a.getOrNull(1)?.let { scalar(ev(it, ctx), ctx) } ?: if (a.size > 1) 0.0 else true) else (a.getOrNull(2)?.let { scalar(ev(it, ctx), ctx) } ?: false) }
            "IFERROR", "IFNA" -> {
                need(a, 2)
                val v = try { scalar(arg(a, 0, ctx), ctx) } catch (e: Err) { e.e }
                if (v is CellError && (n.name == "IFERROR" || v.code == "#N/A")) scalar(arg(a, 1, ctx), ctx) else v
            }
            "AND" -> a.filterNotNull().all { bool(ev(it, ctx), ctx) }
            "OR" -> a.filterNotNull().any { bool(ev(it, ctx), ctx) }
            "XOR" -> a.filterNotNull().count { bool(ev(it, ctx), ctx) } % 2 == 1
            "NOT" -> { need(a, 1); !bool(arg(a, 0, ctx), ctx) }
            "TRUE" -> true
            "FALSE" -> false
            "ROUND" -> round(num(arg(a, 0, ctx), ctx), num(arg(a, 1, ctx), ctx).toInt(), RoundingMode.HALF_UP)
            "ROUNDUP" -> round(num(arg(a, 0, ctx), ctx), num(arg(a, 1, ctx), ctx).toInt(), RoundingMode.UP)
            "ROUNDDOWN" -> round(num(arg(a, 0, ctx), ctx), num(arg(a, 1, ctx), ctx).toInt(), RoundingMode.DOWN)
            "INT" -> floor(num(arg(a, 0, ctx), ctx))
            "ABS" -> abs(num(arg(a, 0, ctx), ctx))
            "SIGN" -> Math.signum(num(arg(a, 0, ctx), ctx))
            "PI" -> Math.PI
            "MOD" -> { val x = num(arg(a, 0, ctx), ctx); val d = num(arg(a, 1, ctx), ctx); if (d == 0.0) throw Err(CellError("#DIV/0!")) else x - d * floor(x / d) }
            "POWER" -> num(arg(a, 0, ctx), ctx).pow(num(arg(a, 1, ctx), ctx))
            "SQRT" -> num(arg(a, 0, ctx), ctx).let { if (it < 0) throw Err(CellError("#NUM!")) else sqrt(it) }
            "CONCATENATE", "CONCAT" -> buildString {
                for (x in a) when (val v = x?.let { ev(it, ctx) }) {
                    is RangeV -> grid(v, ctx).flatten().forEach { append(text(it, ctx)) }
                    else -> append(text(v, ctx))
                }
            }
            "TEXTJOIN" -> {
                val sep = text(arg(a, 0, ctx), ctx); val skip = bool(arg(a, 1, ctx), ctx)
                a.drop(2).flatMap { x -> when (val v = x?.let { ev(it, ctx) }) { is RangeV -> grid(v, ctx).flatten().map { text(it, ctx) }; else -> listOf(text(v, ctx)) } }
                    .filter { !skip || it.isNotEmpty() }.joinToString(sep)
            }
            "LEN" -> text(arg(a, 0, ctx), ctx).length.toDouble()
            "UPPER" -> text(arg(a, 0, ctx), ctx).uppercase()
            "LOWER" -> text(arg(a, 0, ctx), ctx).lowercase()
            "PROPER" -> text(arg(a, 0, ctx), ctx).lowercase().replace(Regex("(^|[^\\p{L}])(\\p{L})")) { it.groupValues[1] + it.groupValues[2].uppercase() }
            "TRIM" -> text(arg(a, 0, ctx), ctx).trim().replace(Regex(" +"), " ")
            "LEFT" -> text(arg(a, 0, ctx), ctx).let { it.take(if (a.size > 1) num(arg(a, 1, ctx), ctx).toInt().coerceAtLeast(0) else 1) }
            "RIGHT" -> text(arg(a, 0, ctx), ctx).let { it.takeLast(if (a.size > 1) num(arg(a, 1, ctx), ctx).toInt().coerceAtLeast(0) else 1) }
            "MID" -> { val t = text(arg(a, 0, ctx), ctx); val st = num(arg(a, 1, ctx), ctx).toInt(); val len = num(arg(a, 2, ctx), ctx).toInt()
                if (st < 1 || len < 0) throw Err(CellError("#VALUE!")) else t.drop(st - 1).take(len) }
            "SUBSTITUTE" -> { val t = text(arg(a, 0, ctx), ctx); val old = text(arg(a, 1, ctx), ctx); val new = text(arg(a, 2, ctx), ctx)
                if (old.isEmpty()) t else if (a.size > 3) {
                    val nth = num(arg(a, 3, ctx), ctx).toInt(); var idx = -1
                    repeat(nth) { idx = t.indexOf(old, idx + 1); if (idx < 0) return@repeat }
                    if (idx < 0) t else t.substring(0, idx) + new + t.substring(idx + old.length)
                } else t.replace(old, new) }
            "REPT" -> text(arg(a, 0, ctx), ctx).repeat(num(arg(a, 1, ctx), ctx).toInt().coerceAtLeast(0))
            "EXACT" -> text(arg(a, 0, ctx), ctx) == text(arg(a, 1, ctx), ctx)
            "FIND", "SEARCH" -> {
                val what = text(arg(a, 0, ctx), ctx); val inText = text(arg(a, 1, ctx), ctx)
                val from = if (a.size > 2) num(arg(a, 2, ctx), ctx).toInt() - 1 else 0
                val idx = if (n.name == "FIND") inText.indexOf(what, from) else wildcard(what).find(inText, from.coerceIn(0, inText.length))?.range?.first ?: -1
                if (idx < 0) throw Err(CellError("#VALUE!")) else (idx + 1).toDouble()
            }
            "VALUE" -> num(text(arg(a, 0, ctx), ctx), ctx)
            "CHAR" -> num(arg(a, 0, ctx), ctx).toInt().toChar().toString()
            "CODE" -> text(arg(a, 0, ctx), ctx).firstOrNull()?.code?.toDouble() ?: throw Err(CellError("#VALUE!"))
            "TEXT" -> when (val v = scalar(arg(a, 0, ctx), ctx)) {
                is Double -> NumberFormat.format(v, text(arg(a, 1, ctx), ctx))
                is CellError -> throw Err(v)
                else -> text(v, ctx).let { t -> t.trim().toDoubleOrNull()?.let { NumberFormat.format(it, text(arg(a, 1, ctx), ctx)) } ?: t }
            }
            "SUMIF", "COUNTIF", "AVERAGEIF" -> {
                val range = arg(a, 0, ctx) as? RangeV ?: throw Err(CellError("#VALUE!"))
                val test = criterion(scalar(arg(a, 1, ctx), ctx))
                val g = grid(range, ctx)
                val sumG = (a.getOrNull(2)?.let { ev(it, ctx) as? RangeV })?.let { s -> grid(RangeV(s.sheet, Area(s.area.r1, s.area.c1, s.area.r1 + range.area.rows - 1, s.area.c1 + range.area.cols - 1)), ctx) } ?: g
                val hits = ArrayList<Any?>()
                g.forEachIndexed { i, row -> row.forEachIndexed { j, v -> if (test(v)) hits += sumG.getOrNull(i)?.getOrNull(j) } }
                when (n.name) {
                    "COUNTIF" -> hits.size.toDouble()
                    "SUMIF" -> hits.filterIsInstance<Double>().sum()
                    else -> hits.filterIsInstance<Double>().let { if (it.isEmpty()) throw Err(CellError("#DIV/0!")) else it.average() }
                }
            }
            "VLOOKUP", "HLOOKUP" -> {
                need(a, 3, 4)
                val v = scalar(arg(a, 0, ctx), ctx)
                val range = arg(a, 1, ctx) as? RangeV ?: throw Err(CellError("#VALUE!"))
                val idx = num(arg(a, 2, ctx), ctx).toInt()
                val approx = if (a.size > 3 && a[3] != null) bool(arg(a, 3, ctx), ctx) else true
                val g = grid(range, ctx)
                val vertical = n.name == "VLOOKUP"
                val keys = if (vertical) g.map { it.firstOrNull() } else g.firstOrNull().orEmpty()
                val width = if (vertical) range.area.cols else range.area.rows
                if (idx < 1 || idx > width) throw Err(CellError("#REF!"))
                val pos = if (approx) approximate(keys, v) else keys.indexOfFirst { matches(it, v) }
                if (pos < 0) throw Err(CellError("#N/A"))
                if (vertical) g[pos].getOrNull(idx - 1) else g.getOrNull(idx - 1)?.getOrNull(pos)
            }
            "MATCH" -> {
                val v = scalar(arg(a, 0, ctx), ctx)
                val range = arg(a, 1, ctx) as? RangeV ?: throw Err(CellError("#N/A"))
                val type = if (a.size > 2) num(arg(a, 2, ctx), ctx).toInt() else 1
                val items = grid(range, ctx).flatten()
                val pos = when {
                    type == 0 -> items.indexOfFirst { matches(it, v) }
                    type > 0 -> approximate(items, v)
                    else -> { var f = -1; for ((i, x) in items.withIndex()) { if (x != null && compare(x, v) >= 0) f = i else break }; f }
                }
                if (pos < 0) throw Err(CellError("#N/A")) else (pos + 1).toDouble()
            }
            "INDEX" -> {
                val range = arg(a, 0, ctx) as? RangeV ?: throw Err(CellError("#VALUE!"))
                val r = num(arg(a, 1, ctx), ctx).toInt()
                val c = if (a.size > 2) num(arg(a, 2, ctx), ctx).toInt() else 0
                val ar = range.area
                val (rr, cc) = when {
                    a.size <= 2 && ar.rows == 1 -> 1 to r
                    a.size <= 2 -> r to 1
                    else -> r to c
                }
                if (rr < 1 || cc < 1 || rr > ar.rows || cc > ar.cols) throw Err(CellError("#REF!"))
                ctx.wb.valueOf(range.sheet, ar.r1 + rr - 1, ar.c1 + cc - 1)
            }
            "LOOKUP" -> {
                val v = scalar(arg(a, 0, ctx), ctx)
                val r1 = arg(a, 0 + 1, ctx) as? RangeV ?: throw Err(CellError("#N/A"))
                val r2 = arg(a, 2, ctx) as? RangeV
                lookup(v, grid(r1, ctx), r2?.let { grid(it, ctx) }) ?: throw Err(CellError("#N/A"))
            }
            "ISBLANK" -> scalar(arg(a, 0, ctx), ctx) == null
            "ISNUMBER" -> scalar(arg(a, 0, ctx), ctx) is Double
            "ISTEXT" -> scalar(arg(a, 0, ctx), ctx) is String
            "ISERROR" -> (try { scalar(arg(a, 0, ctx), ctx) } catch (e: Err) { e.e }) is CellError
            "ISNA" -> (try { scalar(arg(a, 0, ctx), ctx) } catch (e: Err) { e.e }).let { it is CellError && it.code == "#N/A" }
            "TODAY" -> floor(serial(LocalDateTime.now()))
            "NOW" -> serial(LocalDateTime.now())
            "DATE" -> serial(LocalDate.of(num(arg(a, 0, ctx), ctx).toInt(), 1, 1).plusMonths(num(arg(a, 1, ctx), ctx).toLong() - 1).plusDays(num(arg(a, 2, ctx), ctx).toLong() - 1).atStartOfDay())
            "YEAR" -> dateOf(num(arg(a, 0, ctx), ctx)).year.toDouble()
            "MONTH" -> dateOf(num(arg(a, 0, ctx), ctx)).monthValue.toDouble()
            "DAY" -> dateOf(num(arg(a, 0, ctx), ctx)).dayOfMonth.toDouble()
            "HOUR" -> dateOf(num(arg(a, 0, ctx), ctx)).hour.toDouble()
            "MINUTE" -> dateOf(num(arg(a, 0, ctx), ctx)).minute.toDouble()
            "SECOND" -> dateOf(num(arg(a, 0, ctx), ctx)).second.toDouble()
            else -> throw Unsupported(n.name)
        }
    }

    /**
     * The spreadsheet LOOKUP: with [result] (vector form) finds the last item of [lookIn] not greater than [v] and
     * returns the item at the same place in [result]; without it (array form) looks in the first row or column of
     * [lookIn] (whichever is longer) and returns from the last row or column. Null when nothing fits.
     */
    fun lookup(v: Any?, lookIn: List<List<Any?>>, result: List<List<Any?>>?): Any? {
        if (lookIn.isEmpty()) return null
        if (result != null) {
            val keys = lookIn.flatten()
            val pos = approximate(keys, v).takeIf { it >= 0 } ?: return null
            return result.flatten().getOrNull(pos)
        }
        val rows = lookIn.size; val cols = lookIn[0].size
        return if (cols > rows) {
            val pos = approximate(lookIn[0], v).takeIf { it >= 0 } ?: return null
            lookIn[rows - 1].getOrNull(pos)
        } else {
            val pos = approximate(lookIn.map { it.firstOrNull() }, v).takeIf { it >= 0 } ?: return null
            lookIn[pos].getOrNull(cols - 1)
        }
    }

    // endregion
}

/** Works out formula results for one workbook, remembering them until the workbook changes. */
internal class FormulaEngine(private val wb: Workbook) {
    private val memo = IdentityHashMap<Cell, Any?>()
    private val busy = IdentityHashMap<Cell, Boolean>()
    private var seen = -1
    private var depth = 0

    fun valueOf(sheet: Sheet, r: Int, c: Int): Any? {
        val cell = sheet.cell(r, c) ?: return null
        val f = cell.formula ?: return cell.value
        if (seen != wb.version) { memo.clear(); seen = wb.version }
        if (memo.containsKey(cell)) return memo[cell]
        if (busy.containsKey(cell) || depth > 400) return CellError("#REF!")
        busy[cell] = true; depth++
        val v = try {
            Formula.evaluate(f, wb, sheet, r, c)
        } catch (e: Formula.Unsupported) {
            cell.value
        } catch (e: StackOverflowError) {
            CellError("#REF!")
        } finally { busy.remove(cell); depth-- }
        memo[cell] = v
        return v
    }

    /** Stores every formula's current result in its cell, so the saved file shows up-to-date values. */
    fun storeResults() {
        for (s in wb.sheets) for ((r, row) in s.rows) for ((c, cell) in row) if (cell.formula != null) {
            val v = valueOf(s, r, c)
            cell.value = v
        }
    }
}
