package com.kaivoflow.core.rpa.ui

/**
 * Selectors written as text, for people who want to read or fine-tune them, in a CSS-like form:
 *
 *     List[Id="chats"] > View:eq(2) Button[Text="Send"]
 *     html > body > div:eq(1) > a[Text^="Sign in"][Href*="login"]
 *
 * - A step is a kind (an app role like Button, or a web tag like a; `*` = any kind) with conditions in brackets.
 * - `>` between steps: the next one is a direct child. A space: it may be anywhere inside.
 * - Conditions: `=` is, `!=` is not, `*=` contains, `^=` starts with, `$=` ends with, `@=` matches a pattern.
 *   `#x` is short for `[Id="x"]` and `.x` for `[Class*="x"]`.
 * - `:eq(n)` takes the n-th match inside the same parent (0 = first).
 * - Starting with `:root >` means the path starts at the top of the screen or page (not anywhere).
 * Unticked steps and conditions aren't written; values may hold %variables%.
 */
object SelectorText {
    class ParseError(message: String, val position: Int) : IllegalArgumentException(message)

    fun format(selector: UiSelector): String {
        val sb = StringBuilder()
        if (!selector.anywhere) sb.append(":root > ")
        var first = true
        for (level in selector.levels) {
            if (!level.enabled) continue
            if (!first) sb.append(if (level.child) " > " else " ")
            first = false
            sb.append(step(level))
        }
        return sb.toString()
    }

    private fun step(level: UiLevel): String = buildString {
        append(level.role.ifBlank { "*" })
        for (c in level.conditions) {
            if (!c.enabled) continue
            val key = if (c.attribute == UiAttribute.Custom) c.name.ifBlank { "attr" } else c.attribute.key
            append('[').append(key).append(c.operator.symbol).append('"').append(escape(c.value)).append("\"]")
        }
        if (level.ordinal >= 0) append(":eq(").append(level.ordinal).append(')')
    }

    /** A quote gets a backslash; a backslash only before a quote, another backslash or the end (so \d stays \d). */
    private fun escape(v: String): String {
        val sb = StringBuilder()
        for ((i, ch) in v.withIndex()) when {
            ch == '"' -> sb.append("\\\"")
            ch == '\\' && (i + 1 == v.length || v[i + 1] == '"' || v[i + 1] == '\\') -> sb.append("\\\\")
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    /**
     * Reads a selector written as text. [web] decides which attribute names are allowed (a web element can use any
     * attribute; an app element only the ones apps have). Keeps [name] and marks everything ticked.
     */
    fun parse(text: String, web: Boolean, name: String = "Custom"): UiSelector = Parser(text, web).parse(name)

    private class Parser(val s: String, val web: Boolean) {
        var i = 0

        fun fail(msg: String): Nothing = throw ParseError("$msg (at character ${i + 1})", i)

        fun ws(): Boolean { val start = i; while (i < s.length && s[i].isWhitespace()) i++; return i > start }

        fun parse(name: String): UiSelector {
            ws()
            var anywhere = true
            if (s.startsWith(":root", i, ignoreCase = true)) {
                i += 5; anywhere = false; ws()
                if (i < s.length && s[i] == '>') { i++; ws() }
            }
            val levels = ArrayList<UiLevel>()
            var child = false
            while (true) {
                if (i >= s.length) break
                levels += step().copy(child = child && levels.isNotEmpty())
                val spaced = ws()
                if (i >= s.length) break
                child = if (s[i] == '>') { i++; ws(); true } else if (spaced) false else fail("Expected '>' or a space between steps")
                if (i >= s.length) fail("A step is missing after '>'")
            }
            if (levels.isEmpty()) fail("The selector is empty")
            return UiSelector(name = name, levels = levels, anywhere = anywhere)
        }

        fun ident(): String {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '-')) i++
            return s.substring(start, i)
        }

        fun step(): UiLevel {
            var role = ""
            var star = false
            if (i < s.length && s[i] == '*') { i++; star = true }
            else if (i < s.length && (s[i].isLetter() || s[i] == '_')) role = ident()
            val conds = ArrayList<UiCondition>()
            var ordinal = -1
            loop@ while (i < s.length) {
                when (s[i]) {
                    '#' -> { i++; val id = ident(); if (id.isEmpty()) fail("Expected an id after '#'"); conds += UiCondition(UiAttribute.Id, UiOperator.Equals, id) }
                    '.' -> { i++; val c = ident(); if (c.isEmpty()) fail("Expected a class name after '.'"); conds += UiCondition(UiAttribute.ClassName, UiOperator.Contains, c) }
                    '[' -> { i++; conds += condition() }
                    ':' -> {
                        i++
                        val pseudo = ident().lowercase()
                        if (i >= s.length || s[i] != '(') fail("Expected '(' after :$pseudo")
                        i++; ws()
                        val start = i
                        while (i < s.length && s[i].isDigit()) i++
                        val n = s.substring(start, i).toIntOrNull() ?: fail("Expected a number in :$pseudo()")
                        ws(); if (i >= s.length || s[i] != ')') fail("Expected ')'"); i++
                        when (pseudo) {
                            "eq" -> ordinal = n
                            "nth-child" -> conds += UiCondition(UiAttribute.Index, UiOperator.Equals, (n - 1).coerceAtLeast(0).toString())
                            else -> fail("Unknown ':$pseudo' (use :eq(n))")
                        }
                    }
                    else -> break@loop
                }
            }
            if (role.isEmpty() && !star && conds.isEmpty() && ordinal < 0) fail("Expected a kind, '*', '#', '.' or '['")
            return UiLevel(role = role, conditions = conds, ordinal = ordinal)
        }

        fun condition(): UiCondition {
            ws()
            val key = ident()
            if (key.isEmpty()) fail("Expected an attribute name after '['")
            ws()
            val op = UiOperator.entries.sortedByDescending { it.symbol.length }.firstOrNull { s.startsWith(it.symbol, i) }
            val attr = attribute(key)
            if (op == null) {
                // [name] alone: the attribute is there and not empty.
                if (i < s.length && s[i] == ']') { i++; return attr.copy(operator = UiOperator.NotEquals, value = "") }
                fail("Expected an operator (=, !=, *=, ^=, \$=, @=) after '$key'")
            }
            i += op.symbol.length
            ws()
            val value = value()
            ws()
            if (i >= s.length || s[i] != ']') fail("Expected ']'")
            i++
            return attr.copy(operator = op, value = value)
        }

        fun attribute(key: String): UiCondition {
            val known = UiAttribute.forKey(key)
            if (known != null && (if (web) known.forWeb else known.forApps)) return UiCondition(known)
            if (web) return UiCondition(UiAttribute.Custom, name = key)
            val allowed = UiAttribute.entries.filter { it.forApps }.joinToString(", ") { it.key }
            fail("'$key' isn't an attribute of app elements (use $allowed)")
        }

        fun value(): String {
            if (i < s.length && (s[i] == '"' || s[i] == '\'')) {
                val q = s[i++]
                val sb = StringBuilder()
                while (i < s.length && s[i] != q) {
                    // Only a backslash before the quote or another backslash escapes; patterns like \d stay as written.
                    if (s[i] == '\\' && i + 1 < s.length && (s[i + 1] == q || s[i + 1] == '\\')) { sb.append(s[i + 1]); i += 2 } else sb.append(s[i++])
                }
                if (i >= s.length) fail("A quoted value isn't closed")
                i++
                return sb.toString()
            }
            val start = i
            while (i < s.length && s[i] != ']') i++
            return s.substring(start, i).trim()
        }
    }
}
