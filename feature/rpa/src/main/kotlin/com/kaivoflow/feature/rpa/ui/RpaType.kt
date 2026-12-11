package com.kaivoflow.feature.rpa.ui

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The RPA studio's one type scale, so every screen reads the same (no oversized titles next to tiny labels).
 * Sizes are in sp, so the phone's font-size setting still scales them together.
 */
object RpaType {
    /** Screen titles ("RPA studio", a flow's name). */
    val title = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
    /** Dialog titles and section heads. */
    val heading = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    /** Step names, list item titles, field values. */
    val body = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal)
    val bodyStrong = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    /** Step summaries, descriptions. */
    val secondary = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
    /** Field labels, buttons. */
    val label = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium)
    /** Hints, badges, status bar. */
    val caption = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal)
    val overline = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)
}
