package com.kaivoflow.feature.rpa.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.model.FILE_KIND
import com.kaivoflow.core.rpa.model.FOLDER_KIND
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asText

/** Accent per action group, so a step's group reads at a glance (Variables = gold, like the {x} badge). */
@Composable
fun groupAccent(group: String?): Color {
    val c = KaivoTheme.colors
    return when (group) {
        "Variables" -> c.royalGold
        "Conditionals", "Loops", "Flow control" -> c.imperialAmethyst
        "UI automation", "Mouse and keyboard" -> c.velvetRose
        "File", "Folder", "Compression" -> c.stepDevice
        "HTTP", "Browser automation" -> c.stepSaas
        else -> c.stepTransform
    }
}

@Composable
fun IconBadge(icon: String, accent: Color, size: Int = 34) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 3).dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        Icon(KaivoIcons.icon(icon), null, tint = accent, modifier = Modifier.size((size * 0.55f).dp))
    }
}

@Composable
fun RoundIconButton(icon: ImageVector, description: String, onClick: () -> Unit, tint: Color = KaivoTheme.colors.inkSecondary, enabled: Boolean = true, filled: Color? = null, size: Int = 40) {
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .then(if (filled != null) Modifier.background(if (enabled) filled else filled.copy(alpha = 0.3f)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = if (enabled) tint else tint.copy(alpha = 0.35f), modifier = Modifier.size((size * 0.55f).dp))
    }
}

/** A small rounded label ("Text value", "3 items"…). */
@Composable
fun Tag(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** blue variable chip, in our gold: a produced variable name. */
@Composable
fun VariableChip(name: String, onClick: (() -> Unit)? = null, off: Boolean = false) {
    val c = KaivoTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(if (off) c.surfaceCard else c.royalGold.copy(alpha = 0.16f))
            .border(1.dp, if (off) c.hairline else c.royalGold.copy(alpha = 0.6f), RoundedCornerShape(50))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("{x}", color = if (off) c.inkMuted else c.royalGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(5.dp))
        Text(name, color = if (off) c.inkMuted else c.inkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Short description of a value for lists ("3 items", "2 rows × 3 columns", the text itself…). */
fun RpaValue.preview(max: Int = 60): String = when (this) {
    RpaValue.Blank -> "(blank)"
    is RpaValue.Text -> if (value.isEmpty()) "(empty text)" else value.replace('\n', ' ').let { if (it.length > max) it.take(max) + "…" else it }
    is RpaValue.Num, is RpaValue.Bool -> asText()
    is RpaValue.ListV -> "${items.size} item${if (items.size == 1) "" else "s"}" + if (items.isNotEmpty()) ": " + items.take(4).joinToString(", ") { it.preview(16) } + if (items.size > 4) "…" else "" else ""
    is RpaValue.Table -> "${rows.size} row${if (rows.size == 1) "" else "s"} × ${columns.size} column${if (columns.size == 1) "" else "s"}"
    is RpaValue.Row -> cells.take(4).joinToString(", ") { it.preview(16) }
    // Files and folders show their name (and size for files), the way a file manager does.
    is RpaValue.Obj -> when (kind) {
        FILE_KIND -> fields["Name"]?.asText().orEmpty() + (fields["SizeText"]?.asText()?.let { " ($it)" } ?: "")
        FOLDER_KIND -> fields["Name"]?.asText().orEmpty() + " (folder)"
        else -> "{ " + fields.keys.take(4).joinToString(", ") + if (fields.size > 4) ", … }" else " }"
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = KaivoTheme.colors.inkMuted, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = modifier)
}

@Composable
fun EmptyHint(title: String, body: String, icon: String = "variable", modifier: Modifier = Modifier) {
    val c = KaivoTheme.colors
    androidx.compose.foundation.layout.Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        IconBadge(icon, c.royalGold, 52)
        Text(title, style = MaterialTheme.typography.titleMedium, color = c.inkPrimary, fontWeight = FontWeight.SemiBold)
        Text(body, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
