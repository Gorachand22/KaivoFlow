package com.kaivoflow.feature.canvas.inspector.params

/**
 * When a fixed field turns into an expression because the person typed `{{`, the matching `}}` is added right after it,
 * as n8n does, so the expression is valid at once and the caret work stays inside the braces.
 */
object ExprAutoClose {
    fun close(text: String): String {
        val open = text.lastIndexOf("{{")
        if (open < 0) return text
        val after = text.substring(open + 2)
        return if (after.contains("}}")) text else text.substring(0, open + 2) + " " + after.trimStart() + (if (after.isBlank()) "" else " ") + "}}"
    }
}
