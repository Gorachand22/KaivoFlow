package com.kaivoflow.app.hub

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PrecisionManufacturing
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.kaivoPressable
import com.kaivoflow.feature.flows.FlowListViewModel
import com.kaivoflow.feature.flows.HomeAmbientBackground
import com.kaivoflow.feature.flows.HomeHeader
import com.kaivoflow.feature.flows.homeEntrance
import com.kaivoflow.feature.rpa.RpaHomeViewModel

/**
 * KaivoFlow's front door: a hub of automation platforms, each in its own box.
 *
 *  - FlowForge: the visual workflow platform (workflows, agents, credentials, variables, data tables, Ask AI,
 *    import) — the original home, unchanged inside.
 *  - Browser: the download-grade browser.
 *  - RPA studio: step-by-step automation of the apps on the phone.
 *
 * Global settings stay one tap away in the header (each platform keeps its own tab inside Settings).
 */
@Composable
fun HubScreen(
    onOpenForge: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenRpa: () -> Unit,
    onOpenSettings: () -> Unit,
    flows: FlowListViewModel = hiltViewModel(),
    rpa: RpaHomeViewModel = hiltViewModel(),
) {
    val c = KaivoTheme.colors
    val state by flows.state.collectAsStateWithLifecycle()
    val agents by flows.agents.collectAsStateWithLifecycle()
    val rpaFlows by rpa.flows.collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize().background(c.canvasVoid).statusBarsPadding().navigationBarsPadding()) {
        HomeAmbientBackground()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            HomeHeader(
                flowCount = state.flows.size,
                agentCount = agents.size,
                liveCount = state.flows.count { it.lifecycle == com.kaivoflow.core.engine.LifecycleState.Published },
                onOpenSettings = onOpenSettings,
            )
            Text(
                "Your automation platforms",
                style = MaterialTheme.typography.labelLarge, color = c.inkSecondary,
                modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 10.dp).homeEntrance(160),
            )
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PlatformCard(
                    title = "FlowForge",
                    tagline = "Visual workflows, AI agents and data",
                    detail = listOf(
                        plural(state.flows.size, "workflow"),
                        plural(agents.size, "agent"),
                    ).joinToString("  ·  "),
                    chips = listOf("Workflows", "Agents", "Credentials", "Variables", "Data tables", "Ask AI"),
                    icon = Icons.Rounded.AccountTree,
                    accent = c.royalGold,
                    secondAccent = c.velvetRose,
                    onClick = onOpenForge,
                    modifier = Modifier.homeEntrance(220),
                )
                PlatformCard(
                    title = "Browser",
                    tagline = "Fast private browsing with a download engine",
                    detail = "Grab videos, files and pages",
                    chips = listOf("Downloads", "Media grabber", "Ad blocker", "Tab groups"),
                    icon = Icons.Rounded.Language,
                    accent = c.stepSaas,
                    secondAccent = c.imperialAmethyst,
                    onClick = onOpenBrowser,
                    modifier = Modifier.homeEntrance(280),
                )
                PlatformCard(
                    title = "RPA studio",
                    tagline = "Automate the apps on your phone, step by step",
                    detail = plural(rpaFlows.size, "RPA flow"),
                    chips = listOf("Designer", "Debugger", "Variables", "Data tables"),
                    icon = Icons.Rounded.PrecisionManufacturing,
                    accent = c.stepTransform,
                    secondAccent = c.royalGold,
                    onClick = onOpenRpa,
                    modifier = Modifier.homeEntrance(340),
                )
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

private fun plural(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"

@Composable
private fun PlatformCard(
    title: String,
    tagline: String,
    detail: String,
    chips: List<String>,
    icon: ImageVector,
    accent: Color,
    secondAccent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = KaivoTheme.colors
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier.fillMaxWidth()
            .kaivoPressable(onClick = onClick, cornerRadius = 24.dp)
            .clip(shape)
            .background(Brush.linearGradient(listOf(accent.copy(alpha = 0.16f), secondAccent.copy(alpha = 0.06f), c.surfaceCard)))
            .border(1.dp, Brush.linearGradient(listOf(accent.copy(alpha = 0.55f), c.hairline)), shape)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge, color = c.inkPrimary, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(tagline, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Open $title", tint = accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(detail, color = accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}
