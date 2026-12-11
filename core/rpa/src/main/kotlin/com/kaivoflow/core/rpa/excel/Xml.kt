package com.kaivoflow.core.rpa.excel

/** The little XML handling spreadsheet files need: escaping, attributes, and a fast tag scanner. */
internal object Xml {
    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) when {
            ch == '&' -> sb.append("&amp;")
            ch == '<' -> sb.append("&lt;")
            ch == '>' -> sb.append("&gt;")
            ch == '"' -> sb.append("&quot;")
            ch == '\t' || ch == '\n' || ch == '\r' -> sb.append(ch)
            ch.code < 0x20 || ch == '￾' || ch == '￿' -> sb.append("_x").append(String.format("%04X", ch.code)).append('_')
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);")
    private val ESCAPED_CHAR = Regex("_x([0-9A-Fa-f]{4})_")

    fun unesc(s: String): String {
        if (s.indexOf('&') < 0 && s.indexOf("_x") < 0) return s
        val a = if (s.indexOf('&') < 0) s else ENTITY.replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                else -> String(Character.toChars(if (e.startsWith("#x")) e.substring(2).toInt(16) else e.substring(1).toInt()))
            }
        }
        return if (a.indexOf("_x") < 0) a else ESCAPED_CHAR.replace(a) { it.groupValues[1].toInt(16).toChar().toString() }
    }

    private val ATTR = Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    /** Attributes of a start tag ("<c r=\"A1\" t=\"s\">"), names without namespace prefixes. */
    fun attrs(tag: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val body = tag.substringAfter('<').let { t -> val sp = t.indexOfFirst { it.isWhitespace() }; if (sp < 0) "" else t.substring(sp) }
        for (m in ATTR.findAll(body)) {
            val name = m.groupValues[1]
            val v = unesc(m.groups[2]?.value ?: m.groups[3]?.value ?: "")
            out[name] = v
            if (':' in name && !name.startsWith("xmlns")) out.putIfAbsent(name.substringAfter(':'), v)
        }
        return out
    }

    /** One step of [Scanner]: a start tag, an end tag, or text between tags. */
    class Tok(val kind: Int, val name: String, val raw: String, val selfClosing: Boolean) {
        companion object { const val START = 0; const val END = 1; const val TEXT = 2 }
    }

    /** Walks through XML text tag by tag (comments and declarations skipped, names without prefixes). */
    class Scanner(private val s: String, private var i: Int = 0, private val end: Int = s.length) {
        fun next(): Tok? {
            while (i < end) {
                if (s[i] != '<') {
                    val e = s.indexOf('<', i).let { if (it < 0 || it > end) end else it }
                    val t = Tok(Tok.TEXT, "", s.substring(i, e), false); i = e; return t
                }
                when {
                    s.startsWith("<!--", i) -> { i = s.indexOf("-->", i).let { if (it < 0) end else it + 3 } }
                    s.startsWith("<![CDATA[", i) -> {
                        val e = s.indexOf("]]>", i).let { if (it < 0) end else it }
                        val t = Tok(Tok.TEXT, "", esc(s.substring(i + 9, e)), false); i = e + 3; return t
                    }
                    s.startsWith("<?", i) || s.startsWith("<!", i) -> { i = s.indexOf('>', i).let { if (it < 0) end else it + 1 } }
                    else -> {
                        val e = tagEnd(i)
                        val raw = s.substring(i, e + 1)
                        i = e + 1
                        val closing = raw.startsWith("</")
                        var nameEnd = if (closing) 2 else 1
                        while (nameEnd < raw.length && !raw[nameEnd].isWhitespace() && raw[nameEnd] != '>' && raw[nameEnd] != '/') nameEnd++
                        val name = raw.substring(if (closing) 2 else 1, nameEnd).substringAfter(':')
                        return Tok(if (closing) Tok.END else Tok.START, name, raw, !closing && raw.endsWith("/>"))
                    }
                }
            }
            return null
        }

        /** The '>' closing the tag at [from], skipping quoted attribute values. */
        private fun tagEnd(from: Int): Int {
            var j = from; var q = 0.toChar()
            while (j < end) {
                val ch = s[j]
                if (q != 0.toChar()) { if (ch == q) q = 0.toChar() }
                else if (ch == '"' || ch == '\'') q = ch
                else if (ch == '>') return j
                j++
            }
            return end - 1
        }

        /** Collects the text inside the element just started (up to its matching end), entities decoded. */
        fun textUntilEnd(name: String): String {
            val sb = StringBuilder(); var depth = 1
            while (true) {
                val t = next() ?: break
                when (t.kind) {
                    Tok.TEXT -> sb.append(t.raw)
                    Tok.START -> if (!t.selfClosing && t.name == name) depth++
                    Tok.END -> if (t.name == name && --depth == 0) break
                }
            }
            return unesc(sb.toString())
        }

        /** Skips to the end of the element just started; returns its raw inner text. */
        fun skipInner(name: String, startRaw: String): String {
            val from = i; var depth = 1
            while (true) {
                val before = i
                val t = next() ?: return s.substring(from, end)
                if (t.kind == Tok.START && !t.selfClosing && t.name == name) depth++
                if (t.kind == Tok.END && t.name == name && --depth == 0) return s.substring(from, before)
            }
        }
    }
}
