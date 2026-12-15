package com.kaivoflow.feature.browser.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Stream
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.design.KaivoTheme

/** Icon and accent colour per media kind, used by every list that shows captured files. */
internal fun MediaKind.icon(): ImageVector = when (this) {
    MediaKind.Video -> Icons.Rounded.Movie
    MediaKind.Audio -> Icons.Rounded.Audiotrack
    MediaKind.Stream -> Icons.Rounded.Stream
    MediaKind.Image -> Icons.Rounded.Image
    MediaKind.Subtitle -> Icons.Rounded.Subtitles
    MediaKind.Document -> Icons.Rounded.Description
    MediaKind.Archive -> Icons.Rounded.Archive
    MediaKind.App -> Icons.Rounded.Android
    MediaKind.Other -> Icons.Rounded.InsertDriveFile
}

@Composable
internal fun MediaKind.accent(): Color {
    val c = KaivoTheme.colors
    return when (this) {
        MediaKind.Video, MediaKind.Stream -> c.velvetRose
        MediaKind.Audio -> c.imperialAmethyst
        MediaKind.Image -> c.stepSaas
        MediaKind.Document, MediaKind.Subtitle -> c.stepTransform
        MediaKind.Archive, MediaKind.App -> c.stepDevice
        MediaKind.Other -> c.inkSecondary
    }
}

/** Shrinks slightly while pressed, springs back on release. The browser's tactile feel comes from this. */
@Composable
internal fun Modifier.pressScale(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val reduce = !KaivoTheme.motionPolicy.animationsEnabled
    val scale by animateFloatAsState(if (pressed && !reduce) 0.92f else 1f, spring(dampingRatio = 0.55f, stiffness = 700f), label = "press")
    return this.scale(scale)
}

/** A round icon button with press feedback. */
@Composable
internal fun BrowserIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = KaivoTheme.colors.inkPrimary,
    size: Int = 44,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(size.dp)
            .pressScale(interaction)
            .clip(CircleShape)
            .clickable(interaction, indication = androidx.compose.foundation.LocalIndication.current, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = if (enabled) tint else KaivoTheme.colors.inkMuted.copy(alpha = 0.5f), modifier = Modifier.size((size * 0.5f).dp))
    }
}

/** A settings-style row with a switch. */
@Composable
internal fun ToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val colors = KaivoTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (checked) colors.royalGold else colors.inkSecondary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) colors.inkPrimary else colors.inkMuted)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = colors.royalGold,
                uncheckedThumbColor = colors.inkSecondary,
                uncheckedTrackColor = colors.surfaceElevated,
                uncheckedBorderColor = colors.hairline,
            ),
        )
    }
}

/** A tappable action row inside sheets. */
@Composable
internal fun ActionRow(icon: ImageVector, title: String, onClick: () -> Unit, subtitle: String? = null, tint: Color = KaivoTheme.colors.inkPrimary, trailing: (@Composable () -> Unit)? = null) {
    val colors = KaivoTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

/** Selectable pill, used for filters and segmented choices. */
@Composable
internal fun Pill(text: String, selected: Boolean, onClick: () -> Unit, icon: ImageVector? = null, accent: Color = KaivoTheme.colors.royalGold) {
    val colors = KaivoTheme.colors
    val bg by animateColorAsState(if (selected) accent else colors.surfaceCard, label = "pill-bg")
    val fg by animateColorAsState(if (selected) Color.Black else colors.inkPrimary, label = "pill-fg")
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, if (selected) accent else colors.hairline, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(15.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun SheetTitle(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null) {
    val colors = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
            }
        }
        trailing?.invoke()
    }
}

/** A coloured letter tile for sites without a favicon. */
@Composable
internal fun LetterTile(label: String, modifier: Modifier = Modifier, size: Int = 48) {
    val colors = KaivoTheme.colors
    val palette = listOf(colors.royalGold, colors.velvetRose, colors.imperialAmethyst, colors.stepSaas, colors.stepTransform, colors.stepDevice, colors.stepAi)
    val letter = label.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: '•'
    val tint = palette[(label.hashCode() and 0x7fffffff) % palette.size]
    Box(
        modifier.size(size.dp).clip(RoundedCornerShape((size * 0.32f).dp)).background(tint.copy(alpha = 0.18f)).border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape((size * 0.32f).dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(letter.toString(), color = tint, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}
