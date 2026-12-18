package com.kaivoflow.feature.browser.council

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.design.KaivoTheme

private data class CouncilProvider(
    val id: String,
    val name: String,
    val url: String,
    val mark: String,
    val tint: Color,
    val description: String,
)

private val defaultProviders = listOf(
    CouncilProvider("chatgpt", "ChatGPT", "https://chatgpt.com/", "C", Color(0xFF22A77A), "Reasoning & coordination"),
    CouncilProvider("gemini", "Gemini", "https://gemini.google.com/", "G", Color(0xFF6794F5), "Research & synthesis"),
    CouncilProvider("claude", "Claude", "https://claude.ai/", "A", Color(0xFFD58A62), "Writing & code review"),
    CouncilProvider("grok", "Grok", "https://grok.com/", "X", Color(0xFF9B83E8), "Alternative perspectives"),
)

private data class CouncilMessage(val author: String, val body: String, val mine: Boolean)

@Composable
fun CouncilScreen(
    onClose: () -> Unit,
    onOpenProvider: (name: String, url: String, prompt: String?) -> Unit,
    onOpenAll: (members: List<Triple<String, String, String>>, chairId: String?) -> Unit,
) {
    val colors = KaivoTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("browser_ai_council", android.content.Context.MODE_PRIVATE) }
    val providers = remember(prefs) {
        mutableStateListOf<CouncilProvider>().apply {
            addAll(defaultProviders)
            runCatching {
                val saved = org.json.JSONArray(prefs.getString("custom_providers", "[]"))
                repeat(saved.length()) { index ->
                    val item = saved.getJSONObject(index)
                    add(CouncilProvider(item.getString("id"), item.getString("name"), item.getString("url"), item.optString("mark", "A"), Color(0xFF8C75C7), "Custom AI workspace"))
                }
            }
        }
    }
    val selectedIds = remember {
        mutableStateListOf<String>().apply {
            val saved = prefs.getStringSet("selected", null)
            addAll(saved ?: defaultProviders.map { it.id })
        }
    }
    var chairId by remember { mutableStateOf(prefs.getString("chair", "chatgpt") ?: "chatgpt") }
    var prompt by remember { mutableStateOf("") }
    var expandedMap by remember { mutableStateOf(true) }
    var showAdd by remember { mutableStateOf(false) }
    var showCustom by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("") }
    var customUrl by remember { mutableStateOf("") }
    var roleEditor by remember { mutableStateOf<String?>(null) }
    val roles = remember {
        mutableStateListOf<Pair<String, String>>().apply {
            providers.forEach { p -> add(p.id to (prefs.getString("role_${p.id}", if (p.id == "chatgpt") "Council chair" else "Specialist") ?: "Specialist")) }
        }
    }
    val messages = remember(prefs) {
        mutableStateListOf<CouncilMessage>().apply {
            runCatching {
                val saved = org.json.JSONArray(prefs.getString("messages", "[]"))
                repeat(saved.length()) { index ->
                    val item = saved.getJSONObject(index)
                    add(CouncilMessage(item.getString("author"), item.getString("body"), item.optBoolean("mine", false)))
                }
            }
        }
    }
    val chosen = providers.filter { it.id in selectedIds }
    val chair = chosen.firstOrNull { it.id == chairId } ?: chosen.firstOrNull()

    fun persist() {
        prefs.edit()
            .putStringSet("selected", selectedIds.toSet())
            .putString("chair", chairId)
            .apply()
        roles.forEach { (id, role) -> prefs.edit().putString("role_$id", role).apply() }
    }

    LaunchedEffect(Unit) { if (chairId !in selectedIds && selectedIds.isNotEmpty()) { chairId = selectedIds.first(); persist() } }

    Column(
        Modifier.fillMaxSize().background(colors.canvasVoid),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(15.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF6D4CC4), Color(0xFFB88646)))),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Groups, null, tint = Color.White, modifier = Modifier.size(26.dp)) }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("AI Council", color = colors.inkPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("A team of AI workspaces", color = colors.inkMuted, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.Rounded.MoreVert, contentDescription = "Council options", tint = colors.inkMuted, modifier = Modifier.size(24.dp).clickable { showAdd = true }.padding(2.dp))
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Rounded.Close, contentDescription = "Close council", tint = colors.inkMuted, modifier = Modifier.size(22.dp).clickable(onClick = onClose))
        }

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            chosen.forEach { provider ->
                val isChair = provider.id == chair?.id
                Column(
                    Modifier.width(82.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (isChair) provider.tint.copy(alpha = 0.15f) else colors.surfaceCard)
                        .border(1.dp, if (isChair) provider.tint.copy(alpha = 0.7f) else colors.hairline, RoundedCornerShape(16.dp))
                        .clickable { onOpenProvider(provider.name, provider.url, null) }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(34.dp).clip(CircleShape).background(provider.tint), contentAlignment = Alignment.Center) {
                        Text(provider.mark, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(provider.name, color = colors.inkPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (isChair) Text("CHAIR", color = colors.royalGold, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    else Text("MEMBER", color = colors.inkMuted, fontSize = 9.sp)
                }
            }
            if (chosen.size < 4) {
                Box(Modifier.width(56.dp).height(92.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceCard).border(1.dp, colors.hairline, RoundedCornerShape(16.dp)).clickable { showAdd = true }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Add, "Add AI", tint = colors.inkMuted)
                }
            }
        }

        OutlinedButton(
            onClick = { onOpenAll(chosen.map { Triple(it.id, it.name, it.url) }, chair?.id) },
            enabled = chosen.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.royalGold),
        ) {
            Icon(Icons.Rounded.Workspaces, null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(8.dp))
            Text("Open all workspaces as AI_Council tabs")
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Rounded.ArrowOutward, null, modifier = Modifier.size(15.dp))
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 18.dp, top = 18.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("COUNCIL MAP", color = colors.inkMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
                Text("Live work overview", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
            }
            Text(if (expandedMap) "Collapse" else "Expand", color = colors.royalGold, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { expandedMap = !expandedMap }.padding(8.dp))
        }

        AnimatedVisibility(expandedMap) {
            CouncilMap(
                providers = chosen,
                chair = chair,
                roles = roles.associate { it },
                onRole = { roleEditor = it },
                onOpen = { p -> onOpenProvider(p.name, p.url, null) },
            )
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("COUNCIL ROOM", color = colors.inkMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f).height(1.dp).background(colors.hairline))
            Text(" ${messages.size} updates ", color = colors.inkMuted, fontSize = 10.sp)
        }

        if (messages.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = colors.royalGold, modifier = Modifier.size(30.dp))
                Spacer(Modifier.height(8.dp))
                Text("Your council starts here", color = colors.inkPrimary, fontWeight = FontWeight.SemiBold)
                Text("Give the chair a task. You can open each AI workspace and coordinate the team from here.", color = colors.inkMuted, fontSize = 12.sp, lineHeight = 18.sp)
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                messages.takeLast(30).forEach { message ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.mine) Arrangement.End else Arrangement.Start) {
                        Surface(color = if (message.mine) colors.surfaceCard else colors.surfaceAtelier, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(0.88f)) {
                            Column(Modifier.padding(12.dp)) {
                                Text(message.author, color = colors.royalGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(message.body, color = colors.inkPrimary, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
        }

        Column(Modifier.fillMaxWidth().background(colors.surfaceAtelier).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Workspaces, null, tint = colors.royalGold, modifier = Modifier.size(18.dp))
                Text("  To ${chair?.name ?: "Council"} · ${roles.firstOrNull { it.first == chair?.id }?.second ?: "Council chair"}", color = colors.inkMuted, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                Text("Human-in-the-loop", color = colors.inkMuted, fontSize = 10.sp)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.surfaceCard)
                    .border(1.dp, colors.hairline, RoundedCornerShape(22.dp)).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.royalGold),
                    decorationBox = { inner ->
                        Box {
                            if (prompt.isBlank()) Text("Give your council a task…", color = colors.inkMuted, fontSize = 13.sp)
                            inner()
                        }
                    },
                    maxLines = 4,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(42.dp).clip(CircleShape)
                        .background(if (prompt.isBlank() || chair == null) Brush.linearGradient(listOf(colors.hairline, colors.hairline)) else Brush.linearGradient(listOf(Color(0xFFB98742), Color(0xFF8C63D8))))
                        .clickable(enabled = prompt.isNotBlank() && chair != null) {
                            val task = prompt.trim()
                            messages.add(CouncilMessage("You → ${chair!!.name}", task, true))
                            val encoded = org.json.JSONArray().apply { messages.forEach { m -> put(org.json.JSONObject().put("author", m.author).put("body", m.body).put("mine", m.mine)) } }
                            prefs.edit().putString("messages", encoded.toString()).apply()
                            prompt = ""
                            onOpenProvider(chair.name, chair.url, task)
                        },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.AutoMirrored.Rounded.Send, null, tint = Color.White, modifier = Modifier.size(19.dp)) }
            }
            Text("Manual handoff · auto-dispatch is not wired yet.", color = colors.inkMuted, fontSize = 10.sp, modifier = Modifier.padding(start = 6.dp, top = 7.dp))
        }
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Council members") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    providers.forEach { provider ->
                        val enabled = provider.id in selectedIds
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            if (enabled) selectedIds.remove(provider.id) else selectedIds.add(provider.id)
                            if (chairId !in selectedIds && selectedIds.isNotEmpty()) chairId = selectedIds.first()
                            persist()
                        }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(provider.tint), contentAlignment = Alignment.Center) {
                                Text(provider.mark, color = Color.White, fontWeight = FontWeight.Bold)
                            }
                            Text(provider.name, Modifier.weight(1f).padding(start = 10.dp))
                            if (enabled) Icon(Icons.Rounded.Check, null, tint = colors.royalGold)
                        }
                    }
                    OutlinedButton(onClick = { showAdd = false; showCustom = true; customName = ""; customUrl = ""; }) { Icon(Icons.Rounded.Add, null); Text(" Add custom AI") }
                }
            },
            confirmButton = { TextButton(onClick = { showAdd = false }) { Text("Done") } },
        )
    }

    if (showCustom) {
        AlertDialog(
            onDismissRequest = { showCustom = false; customName = ""; customUrl = "" },
            title = { Text("Add AI workspace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextField(value = customName, onValueChange = { customName = it }, label = { Text("AI name") }, singleLine = true)
                    TextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text("Workspace URL") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val normalized = customUrl.trim().let { if (it.startsWith("https://") || it.startsWith("http://")) it else "https://$it" }
                    if (customName.isNotBlank() && android.util.Patterns.WEB_URL.matcher(normalized.removePrefix("https://").removePrefix("http://")).matches()) {
                        val id = "custom_${System.currentTimeMillis()}"
                        providers.add(CouncilProvider(id, customName.trim(), normalized, customName.trim().take(1).uppercase(), Color(0xFF8C75C7), "Custom AI workspace"))
                        selectedIds.add(id)
                        roles.add(id to "Specialist")
                        val custom = providers.filter { it.id.startsWith("custom_") }
                        val encoded = org.json.JSONArray().apply { custom.forEach { p -> put(org.json.JSONObject().put("id", p.id).put("name", p.name).put("url", p.url).put("mark", p.mark)) } }
                        prefs.edit().putString("custom_providers", encoded.toString()).apply()
                        persist()
                        showCustom = false
                        customName = ""; customUrl = ""
                    }
                }) { Text("Add member") }
            },
            dismissButton = { TextButton(onClick = { showCustom = false; customName = ""; customUrl = "" }) { Text("Cancel") } },
        )
    }

    roleEditor?.let { id ->
        val provider = providers.firstOrNull { it.id == id }
        if (provider != null) {
            var selectedRole by remember(id) { mutableStateOf(roles.firstOrNull { it.first == id }?.second ?: "Specialist") }
            AlertDialog(
                onDismissRequest = { roleEditor = null },
                title = { Text("Assign role · ${provider.name}") },
                text = {
                    Column {
                        listOf("Council chair", "Researcher", "Developer", "Reviewer", "Strategist", "Specialist").forEach { role ->
                            Text(role, Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { selectedRole = role }.padding(10.dp), color = if (selectedRole == role) colors.royalGold else colors.inkPrimary)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val index = roles.indexOfFirst { it.first == id }
                        if (selectedRole == "Council chair") {
                            roles.indices.forEach { roleIndex ->
                                if (roles[roleIndex].first != id && roles[roleIndex].second == "Council chair") {
                                    roles[roleIndex] = roles[roleIndex].first to "Specialist"
                                }
                            }
                            chairId = id
                        }
                        if (index >= 0) roles[index] = id to selectedRole else roles.add(id to selectedRole)
                        persist()
                        roleEditor = null
                    }) { Text("Save role") }
                },
            )
        }
    }
}

@Composable
private fun CouncilMap(
    providers: List<CouncilProvider>,
    chair: CouncilProvider?,
    roles: Map<String, String>,
    onRole: (String) -> Unit,
    onOpen: (CouncilProvider) -> Unit,
) {
    val colors = KaivoTheme.colors
    val transition = rememberInfiniteTransition(label = "council-pulse")
    val pulse by transition.animateFloat(
        initialValue = 0.35f, targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(1700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Box(
            Modifier.fillMaxWidth().height(194.dp).clip(RoundedCornerShape(22.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF211A31), Color(0xFF151321), Color(0xFF272039))))
                .border(1.dp, Color(0xFF74529A).copy(alpha = 0.55f), RoundedCornerShape(22.dp)),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radiusX = size.width * 0.34f
                val radiusY = size.height * 0.29f
                providers.forEachIndexed { index, provider ->
                    val angle = (-Math.PI / 2.0) + (2.0 * Math.PI * index / providers.size.coerceAtLeast(1))
                    val point = Offset(center.x + kotlin.math.cos(angle).toFloat() * radiusX, center.y + kotlin.math.sin(angle).toFloat() * radiusY)
                    drawLine(provider.tint.copy(alpha = 0.18f + pulse * 0.25f), center, point, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(provider.tint.copy(alpha = 0.08f + pulse * 0.08f), 20.dp.toPx(), point)
                    drawCircle(provider.tint.copy(alpha = 0.7f), 3.dp.toPx(), point)
                }
                drawCircle(Color(0xFFD6A64C).copy(alpha = pulse * 0.18f), 38.dp.toPx(), center)
                drawCircle(Color(0xFFD6A64C).copy(alpha = 0.85f), 27.dp.toPx(), center, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()))
            }
            Column(Modifier.align(Alignment.Center).clip(RoundedCornerShape(16.dp)).background(Color(0xFF302442)).border(1.dp, Color(0xFFD6A64C).copy(alpha = 0.65f), RoundedCornerShape(16.dp)).clickable { chair?.let(onOpen) }.padding(horizontal = 18.dp, vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = Color(0xFFE6C16B), modifier = Modifier.size(20.dp))
                Text(chair?.name ?: "Choose a chair", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("COUNCIL CHAIR", color = Color(0xFFE6C16B), fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            }
            providers.forEachIndexed { index, provider ->
                val positions = when (providers.size) {
                    1 -> listOf(Alignment.TopCenter)
                    2 -> listOf(Alignment.CenterStart, Alignment.CenterEnd)
                    3 -> listOf(Alignment.CenterStart, Alignment.TopEnd, Alignment.BottomEnd)
                    else -> listOf(Alignment.CenterStart, Alignment.TopEnd, Alignment.BottomCenter, Alignment.CenterEnd)
                }
                val alignment = positions[index.coerceAtMost(positions.lastIndex)]
                Row(
                    Modifier.align(alignment).padding(10.dp).clip(RoundedCornerShape(13.dp))
                        .background(Color(0xFF171523).copy(alpha = 0.96f))
                        .border(1.dp, provider.tint.copy(alpha = 0.65f), RoundedCornerShape(13.dp))
                        .clickable { onRole(provider.id) }.padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(25.dp).clip(CircleShape).background(provider.tint), contentAlignment = Alignment.Center) {
                        Text(provider.mark, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.padding(start = 6.dp)) {
                        Text(provider.name, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(roles[provider.id] ?: "Specialist", color = Color(0xFFC2B5D8), fontSize = 8.sp, maxLines = 1)
                    }
                    if (provider.id == chair?.id) Icon(Icons.Rounded.Star, null, tint = Color(0xFFE6C16B), modifier = Modifier.size(12.dp))
                }
            }
            Text("Tap a member to assign its role", Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp), color = Color(0xFF9D91B0), fontSize = 9.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${providers.size} members selected", color = colors.inkMuted, fontSize = 11.sp)
            Text("Roles & chair are configurable", color = colors.inkMuted, fontSize = 11.sp)
        }
    }
}
