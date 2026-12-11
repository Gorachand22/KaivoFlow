package com.kaivoflow.feature.rpa.device.recorder

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.rpa.ui.RpaType

@Composable
internal fun RoundIcon(icon: ImageVector, description: String, tint: Color = KaivoTheme.colors.inkPrimary, enabled: Boolean = true, size: Int = 40, onClick: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, description, tint = if (enabled) tint else tint.copy(alpha = 0.3f), modifier = Modifier.size((size * 0.52f).dp))
    }
}
@Composable
internal fun GoldButton(text: String, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Text(text, style = RpaType.label.copy(fontWeight = FontWeight.Bold), color = Color.Black,
        modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(c.royalGold).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp))
}
@Composable
internal fun QuickChip(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (enabled) c.royalGold else c.inkMuted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = RpaType.caption.copy(fontWeight = FontWeight.Medium), color = if (enabled) c.inkPrimary else c.inkMuted, maxLines = 1)
    }
}
@Composable
internal fun Choice(label: String, on: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) c.royalGold.copy(alpha = 0.18f) else c.surfaceCard)
            .border(1.dp, if (on) c.royalGold else c.hairline, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = if (on) c.royalGold else c.inkSecondary, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(5.dp)) }
        Text(label, style = RpaType.caption.copy(fontWeight = FontWeight.Medium), color = if (on) c.royalGold else c.inkPrimary, maxLines = 1)
    }
}
@Composable
internal fun Tile(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = c.royalGold, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = RpaType.caption, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
@Composable
internal fun SheetButton(text: String, modifier: Modifier, primary: Boolean = false, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    val bg = when { !enabled -> c.surfaceCard; primary -> c.royalGold; danger -> c.velvetRose.copy(alpha = 0.16f); else -> c.surfaceCard }
    val fg = when { !enabled -> c.inkMuted; primary -> Color.Black; danger -> c.velvetRose; else -> c.inkPrimary }
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(bg).border(1.dp, if (primary && enabled) Color.Transparent else c.hairline, RoundedCornerShape(14.dp))
        .clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, style = RpaType.label.copy(fontWeight = FontWeight.SemiBold), color = fg)
    }
}

// endregion
