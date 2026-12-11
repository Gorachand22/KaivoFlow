package com.kaivoflow.feature.canvas.render

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.rememberKaivoHaptics

/** What the node toolbar can do with the selected Step. */
class NodeActions(
    val onTest: () -> Unit,
    val onToggleDisabled: () -> Unit,
    val onDelete: () -> Unit,
    val onOpen: () -> Unit,
    val onRename: () -> Unit,
    val onDuplicate: () -> Unit,
    val onAddAfter: () -> Unit,
    val onConvertToSubflow: (() -> Unit)? = null,
)

/**
 * The floating toolbar over the selected Step, like n8n's: test it, switch it off, delete it, and a menu with everything
 * else. Big touch targets for a phone; nothing here acts without the person tapping it.
 */
@Composable
fun NodeToolbar(disabled: Boolean, isTrigger: Boolean, actions: NodeActions, modifier: Modifier = Modifier) {
    val colors = KaivoTheme.colors
    val haptics = rememberKaivoHaptics()
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(colors.surfaceElevated)
                .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolIcon("play", if (isTrigger) "Test trigger" else "Test this step", colors.statusSuccess) { haptics.tick(); actions.onTest() }
            ToolIcon("power", if (disabled) "Turn step on" else "Turn step off", if (disabled) colors.inkMuted else colors.royalGold) { actions.onToggleDisabled() }
            ToolIcon("add", "Add a step after this", colors.inkPrimary) { actions.onAddAfter() }
            ToolIcon("delete", "Delete step", colors.statusError) { actions.onDelete() }
            Box {
                ToolIcon("more", "More actions", colors.inkPrimary) { menu = true }
                DropdownMenu(
                    expanded = menu,
                    onDismissRequest = { menu = false },
                    containerColor = Color(0xFF18181F),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    fun item(label: String, icon: String, tint: Color = colors.inkPrimary, onClick: () -> Unit): @Composable () -> Unit = {
                        DropdownMenuItem(
                            text = { Text(label, color = tint, style = MaterialTheme.typography.bodyLarge) },
                            leadingIcon = { Icon(KaivoIcons.icon(icon), null, tint = tint, modifier = Modifier.size(18.dp)) },
                            onClick = { menu = false; onClick() },
                        )
                    }
                    item("Open", "external", onClick = actions.onOpen)()
                    item(if (isTrigger) "Test trigger" else "Execute step", "play", onClick = actions.onTest)()
                    item("Rename", "rename", onClick = actions.onRename)()
                    item(if (disabled) "Activate" else "Deactivate", "power", onClick = actions.onToggleDisabled)()
                    item("Duplicate", "copy", onClick = actions.onDuplicate)()
                    HorizontalDivider(color = colors.hairline)
                    actions.onConvertToSubflow?.let { item("Convert to sub-workflow", "flow", onClick = it)() }
                    item("Add step after", "add", onClick = actions.onAddAfter)()
                    HorizontalDivider(color = colors.hairline)
                    item("Delete", "delete", tint = colors.statusError, onClick = actions.onDelete)()
                }
            }
        }
    }
}

@Composable
private fun ToolIcon(icon: String, label: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(KaivoIcons.icon(icon), null, tint = tint, modifier = Modifier.size(20.dp))
    }
    Spacer(Modifier.width(0.dp))
}
