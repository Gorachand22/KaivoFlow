package com.kaivoflow.feature.rpa.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.run.StepSummary

/** Colours for variable pills and quoted values (blue pills, in KaivoFlow's palette). */
data class TokenColors(val pillText: Color, val pillBorder: Color, val pillFill: Color, val literal: Color, val words: Color, val code: Color)

@Composable
fun tokenColors(): TokenColors {
    val c = KaivoTheme.colors
    return TokenColors(
        pillText = c.royalGold, pillBorder = c.royalGold.copy(alpha = 0.55f), pillFill = c.royalGold.copy(alpha = 0.10f),
        literal = c.stepSaas, words = c.inkSecondary, code = c.inkPrimary,
    )
}

private const val PILL = "pill"

/**
 * A step's sentence as the designer draws it: words, 'quoted values', and variables as outlined pills (no %).
 * Pills are drawn behind the text from its layout, so they wrap and scale with the font like the rest.
 */
@Composable
fun StepSummaryText(parts: List<StepSummary.Part>, style: TextStyle = RpaType.secondary, maxLines: Int = 3, dim: Boolean = false, modifier: Modifier = Modifier) {
    val t = tokenColors()
    val alpha = if (dim) 0.45f else 1f
    val text = remember(parts, t, dim) {
        buildAnnotatedString {
            parts.forEach { p ->
                when (p) {
                    is StepSummary.Part.Words -> pushStyle(SpanStyle(color = t.words.copy(alpha = alpha))).also { append(p.text); pop() }
                    is StepSummary.Part.Code -> pushStyle(SpanStyle(color = t.code.copy(alpha = alpha))).also { append(p.text); pop() }
                    is StepSummary.Part.Element -> pushStyle(SpanStyle(color = t.words.copy(alpha = alpha), fontWeight = FontWeight.SemiBold, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)).also { append(p.text); pop() }
                    is StepSummary.Part.Literal -> pushStyle(SpanStyle(color = t.literal.copy(alpha = alpha))).also { append("'" + p.text + "'"); pop() }
                    is StepSummary.Part.Variable -> {
                        append(" ")
                        val start = length
                        pushStyle(SpanStyle(color = t.pillText.copy(alpha = alpha), fontWeight = FontWeight.SemiBold)); append(p.text); pop()
                        addStringAnnotation(PILL, p.text, start, length)
                        append(" ")
                    }
                }
            }
        }
    }
    PillText(text, style, maxLines, t, modifier)
}

/** Text whose "pill" annotations get a rounded outline drawn behind them. */
@Composable
fun PillText(text: AnnotatedString, style: TextStyle, maxLines: Int, colors: TokenColors = tokenColors(), modifier: Modifier = Modifier) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it },
        modifier = modifier.drawPills({ layout }, colors),
    )
}

/** Draws a rounded outline behind each "pill" range of the laid-out text (works for Text and text fields). */
fun Modifier.drawPills(layout: () -> TextLayoutResult?, colors: TokenColors, padX: Dp = 2.dp): Modifier = drawBehind {
    val l = layout() ?: return@drawBehind
    val text = l.layoutInput.text
    val px = padX.toPx(); val padY = 1.5.dp.toPx(); val r = CornerRadius(7.dp.toPx())
    text.getStringAnnotations(PILL, 0, text.length).forEach { a ->
        if (a.end > text.length || a.start >= a.end) return@forEach
        val lineStart = l.getLineForOffset(a.start); val lineEnd = l.getLineForOffset(a.end - 1)
        for (line in lineStart..lineEnd) {
            val s = if (line == lineStart) a.start else l.getLineStart(line)
            val e = if (line == lineEnd) a.end else l.getLineEnd(line, visibleEnd = true)
            if (e <= s) continue
            val left = l.getHorizontalPosition(s, true); val right = l.getHorizontalPosition(e, true)
            // A pill cut off by the "…" of a shortened line collapses to a sliver: leave it out.
            if (kotlin.math.abs(right - left) < 6.dp.toPx()) continue
            val top = l.getLineTop(line); val bottom = l.getLineBottom(line)
            val tl = Offset(minOf(left, right) - px, top + padY)
            val size = Size(kotlin.math.abs(right - left) + px * 2, bottom - top - padY * 2)
            drawRoundRect(colors.pillFill, tl, size, r)
            drawRoundRect(colors.pillBorder, tl, size, r, style = Stroke(1.dp.toPx()))
        }
    }
}

/**
 * Shows %Name% as a highlighted Name while you edit (the percent signs stay in the saved text, so the engine
 * reads them). A % you are still typing stays visible until the variable is closed. Expressions like
 * %Count + 1% show their inside highlighted too.
 */
class VariableTokenTransformation(private val pill: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val src = text.text
        val hidden = BooleanArray(src.length)
        val ranges = ArrayList<IntRange>() // inner ranges in the original text
        var i = 0
        while (i < src.length) {
            if (src[i] == '%') {
                if (i + 1 < src.length && src[i + 1] == '%') { i += 2; continue }
                var j = i + 1
                var quote: Char? = null
                while (j < src.length) {
                    val ch = src[j]
                    if (quote != null) { if (ch == quote) quote = null } else if (ch == '\'' || ch == '"') quote = ch else if (ch == '%') break
                    j++
                }
                if (j < src.length && j > i + 1) { hidden[i] = true; hidden[j] = true; ranges += (i + 1) until j; i = j + 1; continue }
                break // unclosed: show as typed
            }
            i++
        }
        if (ranges.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        // Each enclosing % shows as a thin space, so the text keeps its length (cursor positions map 1:1)
        // and every variable gets a little room for its pill.
        val out = buildAnnotatedString {
            append(String(CharArray(src.length) { if (hidden[it]) ' ' else src[it] }))
            ranges.forEach { r ->
                addStyle(SpanStyle(color = pill, fontWeight = FontWeight.SemiBold), r.first, r.last + 1)
                addStringAnnotation(PILL, "", r.first, r.last + 1)
            }
        }
        return TransformedText(out, OffsetMapping.Identity)
    }
}
