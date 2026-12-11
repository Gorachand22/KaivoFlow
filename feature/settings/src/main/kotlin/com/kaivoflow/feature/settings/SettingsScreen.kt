package com.kaivoflow.feature.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kaivoflow.core.design.BadgeKind
import com.kaivoflow.core.design.GhostButton
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.SectionHeader
import com.kaivoflow.core.design.StatusBadge
import com.kaivoflow.core.work.BatteryHealth
import com.kaivoflow.feature.permissions.KaivoPermission
import com.kaivoflow.feature.permissions.PermissionToggleList
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val batteryHealth: BatteryHealth,
) : ViewModel() {
    private val _checks = MutableStateFlow<List<BatteryHealth.Check>>(emptyList())
    val checks: StateFlow<List<BatteryHealth.Check>> = _checks.asStateFlow()

    fun refresh() {
        _checks.value = batteryHealth.checks()
    }
}

/** The Settings tabs, in order. */
internal enum class SettingsTab(val title: String, val icon: String) {
    General("General", "settings"),
    Browser("Browser settings", "globe"),
    Permissions("Permissions", "shield"),
    Mcp("Instance MCP", "api"),
    Security("Security & policies", "lock"),
    About("About", "info"),
}

/**
 * Settings: one screen, five tabs. General (reliability, battery, motion, data), Permissions (every switch, nothing hidden),
 * Instance MCP (let AI tools run chosen workflows), Security & policies (plain-language promises) and About.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenCredentials: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenReliability: () -> Unit = {},
    onRequestPermission: (KaivoPermission) -> Unit = { onOpenPermissions() },
    onOpenAppSettings: () -> Unit = {},
    initialTab: String? = null,
    // The browser lives in its own module; the app hands its settings pane in, so Settings never depends on it.
    browserSettingsPane: @Composable () -> Unit = {},
) {
    val colors = KaivoTheme.colors
    var tab by rememberSaveable {
        mutableIntStateOf(SettingsTab.entries.indexOfFirst { it.name.equals(initialTab, ignoreCase = true) }.coerceAtLeast(0))
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.surfaceAtelier, colors.canvasVoid, colors.canvasVoid)))
            .statusBarsPadding(),
    ) {
        // Header
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) { Icon(KaivoIcons.icon("back"), "Back", tint = colors.inkPrimary) }
            Spacer(Modifier.width(4.dp))
            Column {
                Text("Settings", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
                Text("Your phone, your rules", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
            }
        }
        Spacer(Modifier.height(14.dp))

        // Tabs
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsTab.entries.forEachIndexed { i, t ->
                val selected = i == tab
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (selected) colors.royalGold else colors.surfaceCard)
                        .border(1.dp, if (selected) colors.royalGold else colors.hairline, RoundedCornerShape(50))
                        .clickable { tab = i }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(KaivoIcons.icon(t.icon), null, tint = if (selected) Color.Black else colors.inkSecondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        t.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) Color.Black else colors.inkPrimary,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        AnimatedContent(
            targetState = tab,
            transitionSpec = { (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 24 }) togetherWith fadeOut(tween(120)) },
            label = "settings-tab",
            modifier = Modifier.fillMaxSize(),
        ) { current ->
            Column(
                // The last card must clear the navigation bar, or its switch sits under the gesture area and cannot be tapped.
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 48.dp),
            ) {
                when (SettingsTab.entries[current]) {
                    SettingsTab.General -> GeneralPane(onOpenReliability, onOpenPrivacy, onOpenCredentials, onOpenHistory)
                    SettingsTab.Browser -> browserSettingsPane()
                    SettingsTab.Permissions -> PermissionToggleList(onRequest = onRequestPermission, onOpenAppSettings = onOpenAppSettings)
                    SettingsTab.Mcp -> McpPane()
                    SettingsTab.Security -> SecurityPane(onOpenPrivacy)
                    SettingsTab.About -> AboutPane()
                }
            }
        }
    }
}

@Composable
private fun GeneralPane(onOpenReliability: () -> Unit, onOpenPrivacy: () -> Unit, onOpenCredentials: () -> Unit, onOpenHistory: () -> Unit) {
    val context = LocalContext.current
    val colors = KaivoTheme.colors
    val viewModel: SettingsViewModel = hiltViewModel()
    val checks by viewModel.checks.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel.refresh() }

    SettingRow("Reliability Center", "Health score, run success per Flow, checks, event log and self-test", "shield", onOpenReliability)
    SettingRow("Run history", "Every Run, with what each Step received and returned", "history", onOpenHistory)
    SettingRow("Credentials", "API keys, encrypted with the Android Keystore", "key", onOpenCredentials)
    SettingRow("Privacy centre", "What is stored, and what leaves the phone", "fingerprint", onOpenPrivacy)

    Spacer(Modifier.height(20.dp))
    SectionHeader(title = "Battery health", subtitle = "Keep scheduled Flows alive on this phone")
    Spacer(Modifier.height(10.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        checks.forEach { check ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(KaivoShapes.stepCard)
                    .background(colors.surfaceCard)
                    .border(1.dp, colors.hairline, KaivoShapes.stepCard)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(check.title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(8.dp))
                        StatusBadge(if (check.ok) "OK" else "Action needed", if (check.ok) BadgeKind.Success else BadgeKind.Warning)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(check.explanation, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                }
                if (!check.ok) {
                    Spacer(Modifier.width(8.dp))
                    GhostButton(text = "Open", onClick = {
                        check.action?.let { intent -> runCatching { context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                    })
                }
            }
        }
    }
    Spacer(Modifier.height(20.dp))
    com.kaivoflow.core.design.MotionSettingsSection()
}

@Composable
internal fun SettingRow(title: String, subtitle: String, icon: String, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clip(KaivoShapes.stepCard)
            .background(colors.surfaceCard)
            .border(1.dp, colors.hairline, KaivoShapes.stepCard)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(colors.royalGold.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(KaivoIcons.icon(icon), null, tint = colors.royalGold, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        }
        Icon(KaivoIcons.icon("forward"), null, tint = colors.inkMuted, modifier = Modifier.size(18.dp))
    }
}

/** A titled card for the text tabs. */
@Composable
internal fun InfoCard(title: String, icon: String, accent: Color = KaivoTheme.colors.royalGold, content: @Composable () -> Unit) {
    val colors = KaivoTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(KaivoShapes.stepCard)
            .background(colors.surfaceCard)
            .border(1.dp, colors.hairline, KaivoShapes.stepCard)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                Icon(KaivoIcons.icon(icon), null, tint = accent, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(10.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
internal fun Bullet(text: String) {
    val colors = KaivoTheme.colors
    Row(Modifier.padding(vertical = 3.dp)) {
        Text("•", color = colors.royalGold, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        Text(text, color = colors.inkSecondary, style = MaterialTheme.typography.bodyMedium)
    }
}
