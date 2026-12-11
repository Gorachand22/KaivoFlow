package com.kaivoflow.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme

/** Security & policies: what KaivoFlow promises, in plain words. */
@Composable
internal fun SecurityPane(onOpenPrivacy: () -> Unit) {
    val colors = KaivoTheme.colors
    Column(
        Modifier.fillMaxWidth().clip(KaivoShapes.stepCard)
            .background(Brush.linearGradient(listOf(colors.statusSuccess.copy(alpha = 0.18f), colors.surfaceCard)))
            .border(1.dp, colors.statusSuccess.copy(alpha = 0.35f), KaivoShapes.stepCard)
            .padding(16.dp),
    ) {
        Text("Our promise", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
        Spacer(Modifier.height(6.dp))
        Text(
            "We do not take, sell or share your data without your permission. Your workflows, runs and keys live on your phone. " +
                "There is no KaivoFlow account and no KaivoFlow server that collects them.",
            style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary,
        )
    }

    InfoCard("What stays on your phone", "phone") {
        Bullet("Your workflows, their settings and every run's data.")
        Bullet("Your API keys and passwords, encrypted with the Android Keystore. They are never shown in logs or sent to the AI.")
        Bullet("Your AI chats with Ask AI.")
    }
    InfoCard("What can leave your phone, and only because you set it up", "globe", accent = colors.statusWarning) {
        Bullet("Requests a Step of yours makes, for example an HTTP call or a message to Telegram, go to the address you configured.")
        Bullet("Ask AI and AI Steps send your prompt and the Flow's text to the AI provider whose key you added (OpenAI, Gemini, Anthropic, a local Ollama and so on). Keys and passwords are removed first.")
        Bullet("If you turn on Instance MCP, only the workflows you switch on can be found and run by apps that have your token.")
    }
    InfoCard("Your control", "fingerprint") {
        Bullet("Every permission is optional, explained before Android asks, and can be switched off at any time in the Permissions tab.")
        Bullet("Actions that send, post, delete or write ask you first when you test them, and never run on their own in AI tests.")
        Bullet("Delete a workflow, a chat or a key and it is gone from the phone.")
    }
    InfoCard("Laws and rules we follow", "scale", accent = colors.imperialAmethyst) {
        Bullet("India: built around the Digital Personal Data Protection Act, 2023: data is used only for the purpose you give it, with your consent, and you can withdraw consent at any time.")
        Bullet("Europe: we respect the GDPR rights to know, to access, to correct and to erase. Since your data stays on your device, you hold it yourself.")
        Bullet("Google Play: we follow the User Data policy: we explain each sensitive permission in the app before asking and use it only for the feature you turned on.")
        Text(
            "This is a plain-language summary, not legal advice. Questions or a request about your data: contact the developer from the About tab.",
            style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, modifier = Modifier.padding(top = 6.dp),
        )
    }
    SettingRow("Privacy centre", "The full list of what is stored and what leaves the phone", "shield", onOpenPrivacy)
}

/** About: what KaivoFlow is, why choose it, and who builds it. */
@Composable
internal fun AboutPane() {
    val colors = KaivoTheme.colors
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(84.dp).clip(RoundedCornerShape(24.dp))
                .background(Brush.linearGradient(listOf(colors.royalGold, colors.velvetRose, colors.imperialAmethyst))),
            contentAlignment = Alignment.Center,
        ) { Icon(KaivoIcons.icon("bolt"), null, tint = Color.White, modifier = Modifier.size(44.dp)) }
        Spacer(Modifier.height(12.dp))
        Text("KaivoFlow", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
        Text("Version 1.0.0", style = MaterialTheme.typography.labelMedium, color = colors.inkMuted)
        Spacer(Modifier.height(8.dp))
        Text(
            "Visual automation for your Android phone, with an AI that builds it for you.",
            style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary, textAlign = TextAlign.Center,
        )
    }

    InfoCard("What it can do", "sparkles") {
        Bullet("Build workflows on a canvas: triggers, branches, loops, sub-workflows and 100+ Steps.")
        Bullet("React to your phone: battery, location, SMS, notifications, Wi-Fi, Bluetooth, time and webhooks.")
        Bullet("Ask AI builds, tests and fixes workflows from one sentence, and checks them in a safe sandbox first.")
        Bullet("AI Agents with tools, skills, memory, knowledge search and sub-agents, running 24/7 on the phone.")
        Bullet("Instance MCP lets Claude and other AI tools run the workflows you choose.")
    }
    InfoCard("Why choose KaivoFlow", "check", accent = colors.statusSuccess) {
        Bullet("Private by design: no account, no server, your data stays on your phone.")
        Bullet("Works offline: phone automations need no internet.")
        Bullet("Bring your own AI: OpenAI, Gemini, Anthropic, NVIDIA, Groq or a local model.")
        Bullet("Safe: actions that touch the world ask first, and AI tests never send anything for real.")
    }
    InfoCard("Developer", "edit", accent = colors.imperialAmethyst) {
        Text("Built by Gorachand with care for people who want their phone to work for them.", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.canvasVoid)
                .border(1.dp, colors.hairline, RoundedCornerShape(12.dp))
                .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Icon(KaivoIcons.icon("code"), null, tint = Color.Black, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("GitHub", style = MaterialTheme.typography.titleSmall, color = colors.inkPrimary)
                Text("github.com/Gorachand22", style = MaterialTheme.typography.bodySmall, color = colors.royalGold)
            }
            Icon(KaivoIcons.icon("external"), null, tint = colors.inkMuted, modifier = Modifier.size(16.dp))
        }
    }
}

private const val GITHUB = "https://github.com/Gorachand22"
