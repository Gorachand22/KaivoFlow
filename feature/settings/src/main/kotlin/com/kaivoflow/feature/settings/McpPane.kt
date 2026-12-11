package com.kaivoflow.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.data.FlowSummary
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.work.McpServer
import com.kaivoflow.core.work.McpSettingsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import java.net.Inet4Address
import java.net.NetworkInterface
import javax.inject.Inject

@HiltViewModel
class McpSettingsViewModel @Inject constructor(
    private val store: McpSettingsStore,
    private val server: McpServer,
    flows: FlowRepository,
) : ViewModel() {
    val settings: StateFlow<McpSettingsStore.Settings> = store.state
    val status: StateFlow<McpServer.Status> = server.status
    val workflows: StateFlow<List<FlowSummary>> = flows.observeSummaries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setEnabled(on: Boolean) { store.setEnabled(on); server.apply() }
    fun setLan(on: Boolean) { store.setLanAccess(on); server.apply() }
    fun regenerate() = store.regenerateToken()
    fun expose(id: String, on: Boolean) = store.setExposed(id, on)

    /** The phone's address on the local network, for clients on another device. */
    fun lanAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}

@Composable
internal fun McpPane() {
    val colors = KaivoTheme.colors
    val vm: McpSettingsViewModel = hiltViewModel()
    val s by vm.settings.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val workflows by vm.workflows.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    var showToken by remember { mutableStateOf(false) }
    val host = if (s.lanAccess) vm.lanAddress() ?: "your-phone-ip" else "127.0.0.1"
    val url = "http://$host:${McpServer.PORT}/mcp"

    // Hero
    Column(
        Modifier
            .fillMaxWidth()
            .clip(KaivoShapes.stepCard)
            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(colors.imperialAmethyst.copy(alpha = 0.35f), colors.surfaceCard)))
            .border(1.dp, colors.imperialAmethyst.copy(alpha = 0.4f), KaivoShapes.stepCard)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Instance-level MCP", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Let MCP clients like Claude, Cursor, Lovable and other AI tools discover and run the workflows you choose.",
                    style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(checked = s.enabled, onCheckedChange = vm::setEnabled, colors = goldSwitch())
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(when {
                status.running -> colors.statusSuccess
                status.error != null -> colors.statusError
                else -> colors.inkMuted
            }))
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    status.running -> "Running · ${if (s.lanAccess) "reachable on your Wi-Fi" else "this phone only"}"
                    status.error != null -> "Could not start: ${status.error}"
                    else -> "Off · no app can reach your workflows"
                },
                style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary,
            )
        }
    }

    if (s.enabled) {
        InfoCard("Server address", "globe") {
            CopyField(url, onCopy = { clipboard.setText(AnnotatedString(url)) })
            Spacer(Modifier.height(10.dp))
            Text("Access token", style = MaterialTheme.typography.labelMedium, color = colors.inkMuted)
            Spacer(Modifier.height(4.dp))
            CopyField(if (showToken) s.token else "•".repeat(24) + s.token.takeLast(4), onCopy = { clipboard.setText(AnnotatedString(s.token)) })
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallAction(if (showToken) "Hide" else "Show", "eye") { showToken = !showToken }
                SmallAction("New token", "refresh") { vm.regenerate() }
            }
            Text(
                "A new token disconnects every client using the old one.",
                style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, modifier = Modifier.padding(top = 6.dp),
            )
        }

        InfoCard("Who can connect", "security", accent = colors.velvetRose) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow devices on my Wi-Fi", style = MaterialTheme.typography.titleSmall, color = colors.inkPrimary)
                    Text(
                        "Off: only apps on this phone can connect. On: a computer on the same Wi-Fi can connect with the token. Never turn this on in public Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(checked = s.lanAccess, onCheckedChange = vm::setLan, colors = goldSwitch())
            }
        }

        InfoCard("Connect a client", "plug") {
            Text("Add this to your MCP client's servers (Claude, Cursor and others accept a URL with a header):", style = MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
            Spacer(Modifier.height(8.dp))
            val config = "{\n  \"mcpServers\": {\n    \"kaivoflow\": {\n      \"url\": \"$url\",\n      \"headers\": { \"Authorization\": \"Bearer ${if (showToken) s.token else "<your token>"}\" }\n    }\n  }\n}"
            CodeBlock(config) { clipboard.setText(AnnotatedString(config.replace("<your token>", s.token))) }
            Spacer(Modifier.height(8.dp))
            Bullet("From a computer over USB: run  adb forward tcp:${McpServer.PORT} tcp:${McpServer.PORT}  and use http://127.0.0.1:${McpServer.PORT}/mcp.")
            Bullet("Tools offered: search_workflows, get_workflow_details, execute_workflow.")
        }
    }

    Spacer(Modifier.height(8.dp))
    val exposed = workflows.count { it.id in s.exposed }
    Text("WORKFLOWS AVAILABLE IN MCP · $exposed of ${workflows.size}", style = MaterialTheme.typography.labelMedium, color = colors.royalGold)
    Text(
        "Nothing is visible to AI tools until you switch it on here, one workflow at a time.",
        style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
    )
    if (workflows.isEmpty()) {
        Text("You have no workflows yet.", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
    }
    workflows.forEach { w ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .clip(KaivoShapes.stepCard)
                .background(colors.surfaceCard)
                .border(1.dp, if (w.id in s.exposed) colors.royalGold.copy(alpha = 0.4f) else colors.hairline, KaivoShapes.stepCard)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(KaivoIcons.icon("flow"), null, tint = colors.royalGold, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(w.name, style = MaterialTheme.typography.titleSmall, color = colors.inkPrimary)
                Text("${w.stepCount} steps", style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
            }
            Switch(checked = w.id in s.exposed, onCheckedChange = { vm.expose(w.id, it) }, colors = goldSwitch())
        }
    }
}

@Composable
private fun goldSwitch() = SwitchDefaults.colors(
    checkedThumbColor = Color.Black,
    checkedTrackColor = KaivoTheme.colors.royalGold,
    uncheckedThumbColor = KaivoTheme.colors.inkMuted,
    uncheckedTrackColor = KaivoTheme.colors.surfaceElevated,
    uncheckedBorderColor = KaivoTheme.colors.hairline,
)

@Composable
private fun CopyField(text: String, onCopy: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.canvasVoid).border(1.dp, colors.hairline, RoundedCornerShape(10.dp))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = colors.inkPrimary, maxLines = 1, modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()))
        Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onCopy), contentAlignment = Alignment.Center) {
            Icon(KaivoIcons.icon("copy"), "Copy", tint = colors.royalGold, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun CodeBlock(text: String, onCopy: () -> Unit) {
    val colors = KaivoTheme.colors
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF0B0B10)).border(1.dp, colors.hairline, RoundedCornerShape(10.dp))) {
        Text(
            text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, color = Color(0xFFCAD4E0),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
        )
        Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(36.dp).clip(CircleShape).clickable(onClick = onCopy), contentAlignment = Alignment.Center) {
            Icon(KaivoIcons.icon("copy"), "Copy", tint = colors.royalGold, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun SmallAction(label: String, icon: String, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(colors.surfaceElevated).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(KaivoIcons.icon(icon), null, tint = colors.inkPrimary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.inkPrimary)
    }
}
