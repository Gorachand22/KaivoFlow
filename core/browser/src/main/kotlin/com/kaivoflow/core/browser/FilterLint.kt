package com.kaivoflow.core.browser

/**
 * Checks hand-written filter rules before they are used: lines the blocker would skip or misread are reported
 * with the reason, so "my rule does nothing" never stays a mystery.
 */
object FilterLint {
    data class Issue(val line: Int, val text: String, val message: String, val error: Boolean)

    private val unsupported = setOf(
        "csp", "replace", "rewrite", "header", "permissions", "urltransform", "uritransform", "urlskip", "cookie", "stealth", "jsonprune",
        "hls", "removeheader", "network", "app", "extension", "method", "denyallow", "ipaddress", "inline-script", "inline-font",
    )
    private val known = setOf(
        "third-party", "3p", "strict3p", "first-party", "1p", "strict1p", "domain", "from", "to", "popup", "document", "doc", "elemhide", "ehide",
        "generichide", "ghide", "specifichide", "shide", "match-case", "important", "all", "redirect", "redirect-rule", "empty", "mp4",
        "removeparam", "queryprune", "badfilter",
    )
    private val cosmeticMarkers = listOf("#@?#", "#@#", "#?#", "#$#", "#%#", "##")

    fun check(text: String): List<Issue> {
        val out = ArrayList<Issue>()
        text.lineSequence().forEachIndexed { i, raw ->
            val line = raw.trim()
            val n = i + 1
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("[") || line.startsWith("!#")) return@forEachIndexed
            val marker = cosmeticMarkers.firstOrNull { line.contains(it) }
            if (marker != null) cosmetic(n, line, marker)?.let(out::add) else network(n, line)?.let(out::add)
        }
        return out
    }

    private fun cosmetic(n: Int, line: String, marker: String): Issue? {
        val body = line.substringAfter(marker)
        if (marker == "#$#" || marker == "#%#") return Issue(n, line, "AdGuard-only syntax ($marker): skipped. Use ##selector:style(…) or ##+js(…)", true)
        if (body.isBlank()) return Issue(n, line, "Nothing after $marker", true)
        if (body.startsWith("+js(")) {
            if (!body.endsWith(")")) return Issue(n, line, "Scriptlet call is missing its closing )", true)
            val name = body.removePrefix("+js(").substringBefore(',').substringBefore(')').trim()
            if (name.isEmpty()) return Issue(n, line, "Scriptlet name is empty", true)
            if (name.startsWith("trusted-")) return Issue(n, line, "trusted- scriptlets only run from trusted built-in lists", true)
            return null
        }
        if (body.startsWith("^")) return Issue(n, line, "HTML filtering (##^) isn't possible in this browser: skipped", true)
        var depth = 0
        for (c in body) { if (c == '(' || c == '[') depth++; if (c == ')' || c == ']') depth-- ; if (depth < 0) break }
        if (depth != 0) return Issue(n, line, "Brackets don't match in the selector", true)
        val domains = line.substringBefore(marker)
        if (domains.isEmpty() && (body.contains(":has-text(") || body.contains(":upward(") || body.contains(":style("))) {
            return Issue(n, line, "Procedural and :style() rules need a site in front (example.com##…)", true)
        }
        return null
    }

    private fun network(n: Int, line: String): Issue? {
        var pattern = line.removePrefix("@@")
        val dollar = pattern.lastIndexOf('$').takeIf { it >= 0 && (!pattern.startsWith("/") || it > pattern.lastIndexOf('/')) } ?: -1
        if (dollar >= 0) {
            val opts = pattern.substring(dollar + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
            pattern = pattern.substring(0, dollar)
            for (o in opts) {
                val name = o.lowercase().removePrefix("~").substringBefore('=')
                when {
                    name in unsupported -> return Issue(n, line, "\$$name isn't supported: the whole rule is skipped", true)
                    name in known || ResourceType.fromOption(name) != null -> Unit
                    else -> return Issue(n, line, "Unknown option \$$name", true)
                }
                if ((name == "domain" || name == "from") && o.substringAfter('=').split('|').any { it.trim().removePrefix("~").startsWith("/") }) {
                    return Issue(n, line, "Regex domains in \$domain aren't supported: skipped", true)
                }
                if (name == "removeparam" && o.substringAfter('=', "").let { it.startsWith("/") || it.contains('|') }) {
                    return Issue(n, line, "Only plain parameter names work in \$removeparam", true)
                }
            }
        }
        if (pattern.length > 2 && pattern.startsWith("/") && pattern.endsWith("/")) {
            val err = runCatching { Regex(pattern.substring(1, pattern.length - 1)) }.exceptionOrNull()
            if (err != null) return Issue(n, line, "Invalid regular expression: ${err.message?.lineSequence()?.firstOrNull()}", true)
            return null
        }
        if (pattern.isEmpty() || pattern == "*" || pattern == "||" || pattern == "|") return Issue(n, line, "This would match every request: skipped", true)
        if (pattern.length < 4 && !pattern.startsWith("||")) return Issue(n, line, "Very short pattern: may block far more than you mean", false)
        if (' ' in pattern) return Issue(n, line, "Spaces aren't allowed in a URL pattern", true)
        return null
    }
}
