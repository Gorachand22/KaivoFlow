package com.kaivoflow.core.rpa.excel

import com.kaivoflow.core.rpa.model.formatNumber
import java.text.DateFormat
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The workbook's cell formats (styles.xml): which number format each cell uses (to tell dates from numbers and
 * show "formatted" text) and fill colours. Only the parts this changes are rewritten; the rest stays as it was.
 */
class Styles(private var xml: String) {
    private val numFmts = HashMap<Int, String>()
    private val xfs = ArrayList<String>()
    private val fills = ArrayList<String>()
    private val fillCache = HashMap<Pair<Int, String>, Int>()
    var modified = false
        private set

    init {
        Regex("""<(?:\w+:)?numFmt\b[^>]*/?>""").findAll(section("numFmts")).forEach { m ->
            val a = Xml.attrs(m.value)
            a["numFmtId"]?.toIntOrNull()?.let { numFmts[it] = a["formatCode"].orEmpty() }
        }
        xfs += elements(section("cellXfs"), "xf")
        fills += elements(section("fills"), "fill")
    }

    private fun section(name: String): String =
        Regex("""<(?:\w+:)?$name\b[^>]*?(?:/>|>.*?</(?:\w+:)?$name>)""", RegexOption.DOT_MATCHES_ALL).find(xml)?.value.orEmpty()

    private fun elements(block: String, name: String): List<String> =
        Regex("""<(?:\w+:)?$name\b[^>]*?(?:/>|>.*?</(?:\w+:)?$name>)""", RegexOption.DOT_MATCHES_ALL).findAll(block.substringAfter('>', "")).map { it.value }.toList()

    /** The number format code a cell with style [xf] uses ("General" when none). */
    fun formatOf(xf: Int): String {
        val id = xfs.getOrNull(xf)?.let { Xml.attrs(it.substringBefore('>'))["numFmtId"]?.toIntOrNull() } ?: 0
        return numFmts[id] ?: NumberFormat.BUILT_IN[id] ?: "General"
    }

    fun isDate(xf: Int): Boolean = NumberFormat.isDate(formatOf(xf))

    /** A style like [xf] but with a solid background of [rgb] ("FF0000"), or no fill when [rgb] is null. */
    fun withFill(xf: Int, rgb: String?): Int {
        val key = xf to (rgb ?: "")
        fillCache[key]?.let { return it }
        val fillId = if (rgb == null) 0 else {
            val fill = """<fill><patternFill patternType="solid"><fgColor rgb="FF${rgb.uppercase()}"/><bgColor indexed="64"/></patternFill></fill>"""
            fills.indexOf(fill).takeIf { it >= 0 } ?: run { fills += fill; fills.lastIndex }
        }
        val base = xfs.getOrNull(xf) ?: """<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>"""
        val head = base.substringBefore('>').removeSuffix("/")
        var newHead = setAttr(head, "fillId", fillId.toString())
        newHead = setAttr(newHead, "applyFill", "1")
        val rest = base.substring(base.indexOf('>') + 1)
        val selfClosing = base.substringBefore('>').endsWith("/")
        val xfText = if (selfClosing) "$newHead/>" else "$newHead>$rest"
        val idx = xfs.indexOf(xfText).takeIf { it >= 0 } ?: run { xfs += xfText; xfs.lastIndex }
        modified = true
        fillCache[key] = idx
        return idx
    }

    private fun setAttr(tag: String, name: String, value: String): String {
        val r = Regex("""\s$name="[^"]*"""")
        return if (r.containsMatchIn(tag)) tag.replace(r, """ $name="$value"""") else "$tag $name=\"$value\""
    }

    /** styles.xml with the fills and cell formats this added. */
    fun toXml(): String {
        if (!modified) return xml
        var out = xml
        out = replaceSection(out, "fills", "<fills count=\"${fills.size}\">${fills.joinToString("")}</fills>")
        out = replaceSection(out, "cellXfs", "<cellXfs count=\"${xfs.size}\">${xfs.joinToString("")}</cellXfs>")
        return out
    }

    private fun replaceSection(text: String, name: String, with: String): String {
        val r = Regex("""<(?:\w+:)?$name\b[^>]*?(?:/>|>.*?</(?:\w+:)?$name>)""", RegexOption.DOT_MATCHES_ALL)
        return if (r.containsMatchIn(text)) r.replaceFirst(text, Regex.escapeReplacement(with))
        else text.replace(Regex("""</(?:\w+:)?styleSheet>"""), Regex.escapeReplacement(with) + "</styleSheet>")
    }

    companion object {
        const val BLANK = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="1"><font><sz val="11"/><color theme="1"/><name val="Calibri"/><family val="2"/><scheme val="minor"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>"""
    }
}

/** Shows numbers the way a cell's number format says ("#,##0.00", "0%", "dd-mm-yyyy", "₹#,##0"…). */
object NumberFormat {
    val BUILT_IN: Map<Int, String> = mapOf(
        0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
        12 to "# ?/?", 13 to "# ??/??", 14 to "SHORTDATE", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM",
        19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "SHORTDATE h:mm", 37 to "#,##0 ;(#,##0)", 38 to "#,##0 ;[Red](#,##0)",
        39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)", 45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss.0", 48 to "##0.0E+0", 49 to "@",
    )

    /** Strips quoted text, escapes and [..] parts, so only the format letters remain. */
    private fun bare(code: String) = code.replace(Regex("\"[^\"]*\"|\\\\.|\\[[^\\]]*\\]|_.|\\*."), "")

    fun isDate(code: String): Boolean {
        if (code == "General" || code == "@") return false
        if (code.contains("SHORTDATE")) return true
        val b = bare(code.substringBefore(';'))
        return b.any { it in "dDmMyYhHsS" } && !b.contains('0') && !b.contains('#') || Regex("[dDyYhH]").containsMatchIn(b)
    }

    fun format(v: Double, code0: String): String {
        val code = code0.ifBlank { "General" }
        if (code.equals("General", true)) return formatNumber(v)
        if (code == "@") return formatNumber(v)
        val sections = splitSections(code)
        val section = when {
            v < 0 && sections.size > 1 -> sections[1]
            v == 0.0 && sections.size > 2 -> sections[2]
            else -> sections[0]
        }
        val value = if (v < 0 && sections.size > 1) -v else v
        if (isDate(section)) return date(value, section)
        return number(value, section)
    }

    private fun splitSections(code: String): List<String> {
        val out = ArrayList<String>(); val sb = StringBuilder(); var q = false
        for (ch in code) { if (ch == '"') q = !q; if (ch == ';' && !q) { out += sb.toString(); sb.clear() } else sb.append(ch) }
        out += sb.toString(); return out
    }

    /** Turns the literal parts of a format into text: quoted text, \x escapes, [$₹-4009] currency, _x spacing. */
    private fun literal(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch == '"' -> { val e = s.indexOf('"', i + 1).let { if (it < 0) s.length else it }; sb.append(s, i + 1, e); i = e }
                ch == '\\' && i + 1 < s.length -> { sb.append(s[i + 1]); i++ }
                ch == '[' -> { val e = s.indexOf(']', i).let { if (it < 0) s.length - 1 else it }; val inner = s.substring(i + 1, e)
                    if (inner.startsWith("$")) sb.append(inner.drop(1).substringBefore('-')); i = e }
                ch == '_' -> { sb.append(' '); i++ }
                ch == '*' -> i++
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    private fun number(v: Double, section: String): String {
        // Split the section into the literal text before, the number pattern, and the text after.
        val chars = section
        var start = -1; var end = -1; var i = 0; var q = false
        while (i < chars.length) {
            val ch = chars[i]
            if (ch == '"') q = !q
            else if (!q && ch == '[') { i = chars.indexOf(']', i).let { if (it < 0) chars.length else it } }
            else if (!q && ch == '\\') i++
            else if (!q && (ch in "0#?" || (start >= 0 && ch in ",.Ee+-" && end == i - 1))) { if (start < 0) start = i; end = i }
            i++
        }
        if (start < 0) return literal(section)
        val pattern = chars.substring(start, end + 1)
        val before = literal(chars.substring(0, start))
        val after = literal(chars.substring(end + 1))
        var x = v
        val percent = (before + after).count { it == '%' }
        repeat(percent) { x *= 100 }
        val body = if (pattern.contains('E', true)) {
            val dec = pattern.substringAfter('.', "").takeWhile { it in "0#" }.length
            String.format(Locale.US, "%.${dec}E", x)
        } else {
            val intPart = pattern.substringBefore('.')
            val decPat = if (pattern.contains('.')) pattern.substringAfter('.').filter { it in "0#?" } else ""
            val group = intPart.contains(',')
            val trailingCommas = intPart.length - intPart.trimEnd(',').length
            repeat(trailingCommas) { x /= 1000 }
            val required = decPat.count { it == '0' }
            val scaled = java.math.BigDecimal(abs(x)).setScale(decPat.length, java.math.RoundingMode.HALF_UP)
            var s = scaled.toPlainString()
            var ip = s.substringBefore('.'); var dp = if (s.contains('.')) s.substringAfter('.') else ""
            dp = dp.trimEnd('0').padEnd(required, '0')
            val minInt = intPart.count { it == '0' }
            if (ip == "0" && minInt == 0) ip = ""
            ip = ip.padStart(minInt, '0')
            if (group && ip.isNotEmpty()) ip = ip.reversed().chunked(3).joinToString(",").reversed()
            s = if (dp.isEmpty()) ip.ifEmpty { "0" }.takeIf { decPat.isEmpty() || ip.isNotEmpty() } ?: "" else "$ip.$dp"
            (if (x < 0 && scaled.signum() != 0) "-" else "") + s
        }
        return before + body + after
    }

    private fun date(v: Double, section: String): String {
        val d = Formula.dateOf(v)
        if (section.contains("SHORTDATE")) {
            val day = DateFormat.getDateInstance(DateFormat.SHORT, Locale.getDefault()).format(java.util.Date.from(d.atZone(java.time.ZoneId.systemDefault()).toInstant()))
            return section.replace("SHORTDATE", day).let { if (it.contains("h")) date(v, it.replace(day, "\"$day\"")) else it }
        }
        val ampm = Regex("AM/PM|A/P", RegexOption.IGNORE_CASE).containsMatchIn(section)
        val sb = StringBuilder(); var i = 0
        val s = section
        var lastWasHour = false
        fun ahead(from: Int): Boolean { // a minute "m" follows h or precedes s
            var j = from; while (j < s.length && s[j] in "m M") j++
            while (j < s.length && s[j] in ":. ") j++
            return j < s.length && s[j] in "sS"
        }
        while (i < s.length) {
            val ch = s[i]
            fun run(c: Char): Int { var j = i; while (j < s.length && s[j].equals(c, true)) j++; return j - i }
            when {
                ch == '"' -> { val e = s.indexOf('"', i + 1).let { if (it < 0) s.length else it }; sb.append(s, i + 1, e); i = e + 1 }
                ch == '\\' && i + 1 < s.length -> { sb.append(s[i + 1]); i += 2 }
                ch == '[' -> { val e = s.indexOf(']', i).let { if (it < 0) s.length - 1 else it }; val inner = s.substring(i + 1, e).lowercase()
                    when { inner.startsWith("h") -> sb.append((v * 24).toLong()); inner.startsWith("m") -> sb.append((v * 1440).toLong()); inner.startsWith("s") -> sb.append((v * 86400).roundToLong()) }
                    i = e + 1 }
                ch.equals('y', true) -> { val n = run('y'); sb.append(if (n <= 2) (d.year % 100).toString().padStart(2, '0') else d.year.toString()); i += n; lastWasHour = false }
                ch.equals('d', true) -> { val n = run('d'); sb.append(when (n) { 1 -> d.dayOfMonth.toString(); 2 -> d.dayOfMonth.toString().padStart(2, '0'); 3 -> d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()); else -> d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) }); i += n; lastWasHour = false }
                ch.equals('h', true) -> { val n = run('h'); val h = if (ampm) (d.hour % 12).let { if (it == 0) 12 else it } else d.hour; sb.append(if (n >= 2) h.toString().padStart(2, '0') else h.toString()); i += n; lastWasHour = true }
                ch.equals('m', true) -> { val n = run('m')
                    if (lastWasHour || ahead(i)) sb.append(if (n >= 2) d.minute.toString().padStart(2, '0') else d.minute.toString())
                    else sb.append(when (n) { 1 -> d.monthValue.toString(); 2 -> d.monthValue.toString().padStart(2, '0'); 3 -> d.month.getDisplayName(TextStyle.SHORT, Locale.getDefault()); 5 -> d.month.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(1); else -> d.month.getDisplayName(TextStyle.FULL, Locale.getDefault()) })
                    i += n; lastWasHour = false }
                ch.equals('s', true) -> { val n = run('s'); sb.append(if (n >= 2) d.second.toString().padStart(2, '0') else d.second.toString()); i += n; lastWasHour = false }
                s.startsWith("AM/PM", i, true) -> { sb.append(if (d.hour < 12) "AM" else "PM"); i += 5 }
                s.startsWith("A/P", i, true) -> { sb.append(if (d.hour < 12) "A" else "P"); i += 3 }
                ch == '_' -> { sb.append(' '); i += 2 }
                ch == '*' -> i += 2
                ch == '0' -> { val n = run('0'); val frac = (d.nano / 1e9); sb.append(String.format(Locale.US, "%.${n}f", frac).substringAfter('.')); i += n }
                else -> { sb.append(ch); i++ }
            }
        }
        return sb.toString()
    }
}
