package com.kaivoflow.feature.flows.ai.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaivoflow.core.data.FlowSummary
import com.kaivoflow.core.design.KaivoIcons
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.model.CredentialItem
import com.kaivoflow.core.model.ExprFieldCodec
import com.kaivoflow.core.model.ExprInputModes
import com.kaivoflow.core.model.ParamValue
import com.kaivoflow.feature.canvas.input.ExpressionScopeProvider
import com.kaivoflow.feature.canvas.input.GlobalExpressionScope
import com.kaivoflow.feature.canvas.input.KaivoInputField
import com.kaivoflow.feature.flows.ai.AiProvider
import com.kaivoflow.feature.flows.ai.TinkeringPill
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AgentBuilderScreen(
    viewModel: AgentBuilderViewModel,
    onNavigateBack: () -> Unit,
    /** Opens Ask AI with a prepared request about this agent (saved first, so Ask AI reads the latest version). */
    onAskAi: (prompt: String) -> Unit = {},
    /** Opens this agent's monitor dashboard. */
    onOpenMonitor: (agentId: String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    val colors = KaivoTheme.colors

    var showAddTriggerDialog by remember { mutableStateOf(false) }
    var showAddToolDialog by remember { mutableStateOf(false) }
    var showAddWorkflowDialog by remember { mutableStateOf(false) }
    var showAddSubAgentDialog by remember { mutableStateOf(false) }
    var showAddKnowledgeDialog by remember { mutableStateOf(false) }
    var showAddSkillDialog by remember { mutableStateOf(false) }
    var showIconPickerDialog by remember { mutableStateOf(false) }
    // Spec P3: agent text fields take expressions against the global scope ($vars, $now, flow info), never item data.
    val exprScope: ExpressionScopeProvider = remember(state.workspaceVars, state.agent.id, state.agent.name) {
        GlobalExpressionScope(state.workspaceVars, flowId = state.agent.id, flowName = state.agent.name)
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        color = colors.canvasVoid,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar with Test agent & Publish
            AgentBuilderTopBar(
                agent = state.agent,
                isSaving = state.isSaving,
                isLive = state.liveState.isLive,
                onBack = onNavigateBack,
                onTestClick = { viewModel.toggleTestSheet(true) },
                onPublishClick = { viewModel.publishAgent(onPublished = onNavigateBack) },
            )

            // Agent Header (Icon & Editable Title)
            AgentHeaderCard(
                agent = state.agent,
                onNameChange = viewModel::updateName,
                onIconClick = { showIconPickerDialog = true },
                onTestClick = { viewModel.toggleTestSheet(true) },
            )

            AskAiAgentBanner(
                onClick = {
                    val agent = state.agent
                    if (state.availableAgents.any { it.id == agent.id }) {
                        // A saved agent: save the latest edits, then let Ask AI review and improve that exact agent.
                        viewModel.saveAgent {
                            onAskAi(
                                "Review my agent \"${agent.name}\" (agentId: ${agent.id}): its instructions, tools and last tests. " +
                                    "Tell me what would make it better, then make those changes and test it once.",
                            )
                        }
                    } else {
                        // A blank draft is never saved just to open Ask AI; Ask AI designs the agent with the person instead.
                        onAskAi("Help me design a new AI agent. Ask me what it should do, then build it with the right tools and test it once.")
                    }
                },
            )

            state.credentialError?.let { msg ->
                Text(
                    text = msg,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = colors.statusError,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            // Tabs: Build | Knowledge | Sessions | Settings
            AgentTabRow(
                selectedTab = state.currentTab,
                onTabSelected = viewModel::setTab,
            )

            // Content per active Tab
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (state.currentTab) {
                    AgentBuilderTab.Build -> {
                        AgentBuildTabView(
                            agent = state.agent,
                            templates = state.templates,
                            selectedTemplateId = state.selectedTemplateId,
                            onSelectTemplate = viewModel::applyTemplate,
                            credentials = state.credentials,
                            selectedCredentialId = state.agent.credentialId,
                            onSelectCredential = viewModel::selectCredential,
                            availableModels = state.effectiveModels,
                            isDiscoveringModels = state.isDiscoveringModels,
                            onModelChange = { provider, model -> viewModel.updateModel(provider, model) },
                            onInstructionsChange = viewModel::updateInstructions,
                            exprScope = exprScope,
                            onToggleTrigger = viewModel::toggleTrigger,
                            onDeleteTrigger = viewModel::removeTrigger,
                            onAddTrigger = { showAddTriggerDialog = true },
                            onToggleTool = viewModel::toggleTool,
                            onToggleToolUnattended = viewModel::setToolUnattended,
                            onDeleteTool = viewModel::removeTool,
                            onAddTool = { showAddToolDialog = true },
                            onAddWorkflow = { showAddWorkflowDialog = true },
                            onAddSubAgent = { showAddSubAgentDialog = true },
                            onToggleSubAgent = viewModel::toggleSubAgent,
                            onRemoveSubAgent = viewModel::removeSubAgent,
                            onAddSkill = { showAddSkillDialog = true },
                            onRemoveSkill = viewModel::removeSkill,
                            onToggleSkill = viewModel::toggleSkill,
                            onToggleWebSearch = viewModel::toggleWebSearch,
                            onToggleCrossSessionMemory = viewModel::toggleCrossSessionMemory,
                        )
                    }
                    AgentBuilderTab.Knowledge -> {
                        AgentKnowledgeTabView(
                            knowledge = state.agent.knowledge,
                            onAddKnowledge = { showAddKnowledgeDialog = true },
                            onDeleteKnowledge = viewModel::removeKnowledge,
                        )
                    }
                    AgentBuilderTab.Sessions -> {
                        AgentSessionsTabView(
                            sessions = state.allSessions,
                            onTestClick = { viewModel.toggleTestSheet(true) },
                            onOpenMonitor = { viewModel.saveAgent { onOpenMonitor(state.agent.id) } },
                        )
                    }
                    AgentBuilderTab.Settings -> {
                        AgentSettingsTabView(
                            settings = state.agent.settings,
                            subAgents = state.agent.subAgents,
                            agentModel = state.agent.model,
                            availableModels = state.providerConfig.effectiveModels,
                            onSettingsChange = viewModel::updateSettings,
                            onSubAgentsChange = viewModel::updateSubAgentSettings,
                        )
                    }
                }
            }
        }
    }

    // Dialogs & Sheets
    state.publishNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = viewModel::dismissPublishNotice,
            title = { Text(notice.title, color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    notice.lines.forEach { line ->
                        Text(line, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                    }
                }
            },
            confirmButton = {
                if (notice.canAcknowledge) {
                    Button(
                        onClick = { viewModel.publishAgent(acknowledge = true, onPublished = onNavigateBack) },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = Color.Black),
                        shape = KaivoShapes.chip,
                    ) { Text("Publish anyway", fontWeight = FontWeight.Bold) }
                } else {
                    TextButton(onClick = viewModel::dismissPublishNotice) { Text("OK", color = colors.royalGold) }
                }
            },
            dismissButton = {
                if (notice.canAcknowledge) TextButton(onClick = viewModel::dismissPublishNotice) { Text("Cancel", color = colors.inkSecondary) }
            },
            containerColor = colors.canvasVoid,
        )
    }

    if (state.showTestSheet) {
        AgentTestSheet(
            isTesting = state.isTesting,
            prompt = state.testPrompt,
            output = state.testSessionOutput,
            onPromptChange = viewModel::setTestPrompt,
            onRun = { viewModel.runTestAgent(state.testPrompt) },
            onDismiss = { viewModel.toggleTestSheet(false) },
            approvals = viewModel.approvalRelay,
        )
    }

    if (showAddTriggerDialog) {
        AddTriggerDialog(
            onDismiss = { showAddTriggerDialog = false },
            onAdd = { trigger ->
                viewModel.addTrigger(trigger)
                showAddTriggerDialog = false
            },
        )
    }

    if (showAddToolDialog) {
        AddToolDialog(
            onDismiss = { showAddToolDialog = false },
            onAdd = { tool ->
                viewModel.addTool(tool)
                showAddToolDialog = false
            },
        )
    }

    if (showAddWorkflowDialog) {
        AddWorkflowDialog(
            availableWorkflows = state.availableWorkflows,
            onDismiss = { showAddWorkflowDialog = false },
            onAdd = { flowId, name, useWhen ->
                viewModel.addWorkflowTool(flowId, name, useWhen)
                showAddWorkflowDialog = false
            },
        )
    }

    if (showAddSubAgentDialog) {
        AddSubAgentDialog(
            availableAgents = state.availableAgents,
            currentAgentId = state.agent.id,
            onDismiss = { showAddSubAgentDialog = false },
            onAdd = { subAgentItem ->
                viewModel.addSubAgent(subAgentItem)
                showAddSubAgentDialog = false
            },
        )
    }

    if (showAddKnowledgeDialog) {
        AddKnowledgeDialog(
            exprScope = exprScope,
            onDismiss = { showAddKnowledgeDialog = false },
            onAdd = { title, content ->
                viewModel.addKnowledge(title, content)
                showAddKnowledgeDialog = false
            },
        )
    }

    if (showAddSkillDialog) {
        AddSkillDialog(
            onDismiss = { showAddSkillDialog = false },
            onAdd = { skillName, description, instructions ->
                viewModel.addSkill(skillName, description, instructions)
                showAddSkillDialog = false
            },
        )
    }

    if (showIconPickerDialog) {
        IconPickerDialog(
            currentEmoji = state.agent.iconEmoji,
            currentColorHex = state.agent.iconColorHex,
            onDismiss = { showIconPickerDialog = false },
            onSelect = { emoji, colorHex ->
                viewModel.updateIcon(emoji, colorHex)
                showIconPickerDialog = false
            },
        )
    }
}

@Composable
private fun AgentBuilderTopBar(
    agent: CustomAgent,
    isSaving: Boolean,
    isLive: Boolean,
    onBack: () -> Unit,
    onTestClick: () -> Unit,
    onPublishClick: () -> Unit,
) {
    val colors = KaivoTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                KaivoIcons.icon("back"),
                contentDescription = "Back",
                tint = colors.inkPrimary,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Test Agent Action (Flask/Beaker style)
            OutlinedButton(
                onClick = onTestClick,
                shape = KaivoShapes.chip,
                border = BorderStroke(1.dp, colors.hairline),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.inkPrimary),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "🧪 Test agent",
                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.inkPrimary,
                )
            }

            // Publish Action
            Button(
                onClick = onPublishClick,
                shape = KaivoShapes.chip,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.royalGold,
                    contentColor = Color.Black,
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                enabled = !isSaving,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (isSaving) "Publishing…" else if (isLive) "Publish changes" else "Publish",
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Icon(
                        KaivoIcons.icon("dropdown"),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = Color.Black,
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentHeaderCard(
    agent: CustomAgent,
    onNameChange: (String) -> Unit,
    onIconClick: () -> Unit,
    onTestClick: () -> Unit,
) {
    val colors = KaivoTheme.colors
    var isEditingName by remember { mutableStateOf(false) }
    var editNameText by remember(agent.name) { mutableStateOf(agent.name) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Sparkle badge
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(agent.iconColorHex))
                .clickable { onIconClick() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = agent.iconEmoji,
                fontSize = 24.sp,
            )
        }

        // Agent Title
        Column(modifier = Modifier.weight(1f)) {
            if (isEditingName) {
                OutlinedTextField(
                    value = editNameText,
                    onValueChange = { editNameText = it },
                    trailingIcon = {
                        IconButton(onClick = {
                            onNameChange(editNameText.trim().ifBlank { "Agent" })
                            isEditingName = false
                        }) {
                            Icon(KaivoIcons.icon("check"), contentDescription = "Done", tint = colors.royalGold)
                        }
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.royalGold,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { isEditingName = true },
                ) {
                    Text(
                        text = agent.name,
                        style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.inkPrimary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        KaivoIcons.icon("edit"),
                        contentDescription = "Edit name",
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentTabRow(
    selectedTab: AgentBuilderTab,
    onTabSelected: (AgentBuilderTab) -> Unit,
) {
    val colors = KaivoTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(width = 0.5.dp, color = colors.hairline)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        AgentBuilderTab.entries.forEach { tab ->
            val isSelected = tab == selectedTab
            Column(
                modifier = Modifier
                    .clickable { onTabSelected(tab) }
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = tab.name,
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) Color.White else colors.inkSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .height(2.dp)
                        .width(42.dp)
                        .background(if (isSelected) Color.White else Color.Transparent),
                )
            }
        }
    }
}

@Composable
private fun AgentBuildTabView(
    agent: CustomAgent,
    templates: List<AgentTemplate>,
    selectedTemplateId: String?,
    onSelectTemplate: (AgentTemplate) -> Unit,
    credentials: List<CredentialItem>,
    selectedCredentialId: String?,
    onSelectCredential: (String) -> Unit,
    availableModels: List<String>,
    isDiscoveringModels: Boolean,
    onModelChange: (AiProvider, String) -> Unit,
    onInstructionsChange: (String) -> Unit,
    exprScope: ExpressionScopeProvider,
    onToggleTrigger: (String) -> Unit,
    onDeleteTrigger: (String) -> Unit,
    onAddTrigger: () -> Unit,
    onToggleTool: (String) -> Unit,
    onToggleToolUnattended: (String, Boolean) -> Unit,
    onDeleteTool: (String) -> Unit,
    onAddTool: () -> Unit,
    onAddWorkflow: () -> Unit,
    onAddSubAgent: () -> Unit,
    onToggleSubAgent: (String, Boolean) -> Unit,
    onRemoveSubAgent: (String) -> Unit,
    onAddSkill: () -> Unit,
    onRemoveSkill: (String) -> Unit,
    onToggleSkill: (String) -> Unit,
    onToggleWebSearch: (Boolean) -> Unit,
    onToggleCrossSessionMemory: (Boolean) -> Unit,
) {
    val colors = KaivoTheme.colors
    var showModelMenu by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Section 0: Starter Templates Selector
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Start from a ready agent",
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Tap one to fill everything in, then change what you like",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                    )
                }

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(templates) { tmpl ->
                        val isSelected = tmpl.id == selectedTemplateId
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) Color(tmpl.colorHex).copy(alpha = 0.2f) else colors.surfaceCard)
                                .border(
                                    1.dp,
                                    if (isSelected) Color(tmpl.colorHex) else colors.hairline,
                                    RoundedCornerShape(12.dp),
                                )
                                .clickable { onSelectTemplate(tmpl) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(tmpl.emoji, fontSize = 20.sp)
                                Column {
                                    Text(
                                        text = tmpl.name,
                                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                        color = if (isSelected) colors.inkPrimary else colors.inkSecondary,
                                    )
                                    Text(
                                        text = tmpl.description,
                                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                        color = colors.inkSecondary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Section 1: Model & instructions (matching Reference)
        item {
            CardSection(title = "Brain and instructions") {
                val selectedCred = credentials.find { it.id == selectedCredentialId }
                    ?: credentials.firstOrNull { it.type.contains("openai", ignoreCase = true) }
                    ?: credentials.firstOrNull()

                // Model Field (Matching sovereign reference design)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Model",
                            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.inkPrimary,
                        )
                        Text(text = " *", color = colors.royalGold, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = if (isDiscoveringModels) "Finding the models your key can use…" else "The AI model that thinks for this agent",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = if (isDiscoveringModels) colors.royalGold else colors.inkSecondary,
                    )
                    Spacer(Modifier.height(4.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(KaivoShapes.medallion)
                            .background(colors.surfaceCard)
                            .border(1.dp, colors.hairline, KaivoShapes.medallion)
                            .clickable { showModelMenu = true }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                Icon(
                                    KaivoIcons.icon("sparkles"),
                                    contentDescription = null,
                                    tint = colors.royalGold,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = agent.model.ifBlank { "Select Model" },
                                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(KaivoShapes.chip)
                                        .background(colors.canvasVoid)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = selectedCred?.name ?: agent.provider.displayName,
                                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.royalGold,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Icon(
                                KaivoIcons.icon("dropdown"),
                                contentDescription = null,
                                tint = colors.inkSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }

                        DropdownMenu(
                            expanded = showModelMenu,
                            onDismissRequest = { showModelMenu = false },
                            modifier = Modifier.background(colors.surfaceCard),
                        ) {
                            if (credentials.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "YOUR SAVED KEYS",
                                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.inkSecondary,
                                        )
                                    },
                                    onClick = {},
                                    enabled = false,
                                )
                                credentials.forEach { cred ->
                                    val isCur = cred.id == selectedCredentialId
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    cred.name,
                                                    fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (isCur) colors.royalGold else colors.inkPrimary,
                                                )
                                                Text(
                                                    cred.type,
                                                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                                    color = colors.inkSecondary,
                                                )
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                KaivoIcons.icon("key"),
                                                contentDescription = null,
                                                tint = if (isCur) colors.royalGold else colors.inkSecondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        onClick = {
                                            onSelectCredential(cred.id)
                                        },
                                    )
                                }
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(colors.hairline)
                                )
                            }

                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "MODELS (${availableModels.size})",
                                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.inkSecondary,
                                    )
                                },
                                onClick = {},
                                enabled = false,
                            )
                            availableModels.forEach { modelName ->
                                val isSelected = modelName == agent.model
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            modelName,
                                            color = if (isSelected) colors.royalGold else colors.inkPrimary,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    },
                                    leadingIcon = if (isSelected) {
                                        { Icon(KaivoIcons.icon("check"), null, tint = colors.royalGold, modifier = Modifier.size(16.dp)) }
                                    } else null,
                                    onClick = {
                                        val provider = selectedCred?.type?.let { AiProvider.fromKey(it) } ?: agent.provider
                                        onModelChange(provider, modelName)
                                        showModelMenu = false
                                    },
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Instructions Field
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Instructions",
                            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.inkPrimary,
                        )
                        Text(text = " *", color = colors.royalGold, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = "Instructions",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                    Spacer(Modifier.height(4.dp))

                    KaivoInputField(
                        value = ExprFieldCodec.decode(agent.instructions),
                        onValueChange = { onInstructionsChange(ExprFieldCodec.encode(it)) },
                        label = "Instructions",
                        fieldId = "agent.instructions",
                        scope = exprScope,
                        multiline = true,
                        minLines = 4,
                        maxLines = 8,
                        placeholder = "Example: You are the assistant of Sharma Kirana Store. Answer stock and price questions in Hinglish, keep it short, never promise delivery times.",
                        showLabel = false,
                    )
                }
            }
        }

        // Section 2: Skills
        item {
            CardSection(
                title = "Skills",
                subtitle = "Ready-made know-how, like writing a polite reply or reading an invoice. The agent opens a skill only when a task needs it. Tap to switch one on or off.",
                headerBadge = if (agent.skills.isEmpty()) null else "${agent.skills.count { it.isEnabled && it.instructions.isNotBlank() }} active",
            ) {
                if (agent.skills.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(agent.skills) { skill ->
                            val usable = skill.isEnabled && skill.instructions.isNotBlank()
                            Row(
                                modifier = Modifier
                                    .clip(KaivoShapes.chip)
                                    .background(colors.canvasVoid)
                                    .border(1.dp, if (usable) colors.royalGold else colors.hairline, KaivoShapes.chip)
                                    .clickable { onToggleSkill(skill.id) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = if (skill.instructions.isBlank()) "${skill.name} (no instructions)" else skill.name,
                                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                    color = if (usable) colors.inkPrimary else colors.inkSecondary,
                                )
                                Icon(
                                    KaivoIcons.icon("close"),
                                    contentDescription = "Remove skill",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clickable { onRemoveSkill(skill.id) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                OutlinedButton(
                    onClick = onAddSkill,
                    shape = KaivoShapes.chip,
                    border = BorderStroke(1.dp, colors.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.inkPrimary),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("+ Add skill", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Section 3: Triggers
        item {
            CardSection(
                title = "Triggers",
                subtitle = "What starts this agent: a time, a message, a phone event or a web call",
                headerBadge = "🧪",
            ) {
                OutlinedButton(
                    onClick = onAddTrigger,
                    shape = KaivoShapes.chip,
                    border = BorderStroke(1.dp, colors.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.inkPrimary),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("+ Add channel", fontWeight = FontWeight.SemiBold)
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Schedules",
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.inkPrimary,
                    )

                    // Morning news brief schedule pill
                    agent.triggers.forEach { trigger ->
                        Row(
                            modifier = Modifier
                                .clip(KaivoShapes.chip)
                                .background(colors.canvasVoid)
                                .border(1.dp, colors.hairline, KaivoShapes.chip)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                KaivoIcons.icon("schedule"),
                                contentDescription = null,
                                tint = colors.royalGold,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = trigger.name,
                                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                color = colors.inkPrimary,
                            )
                            Icon(
                                KaivoIcons.icon("close"),
                                contentDescription = "Remove",
                                tint = colors.inkSecondary,
                                modifier = Modifier
                                    .size(12.dp)
                                    .clickable { onDeleteTrigger(trigger.id) },
                            )
                        }
                    }

                    IconButton(
                        onClick = onAddTrigger,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(KaivoIcons.icon("add"), contentDescription = "Add schedule", tint = colors.inkSecondary)
                    }
                }
            }
        }

        // Section 4: Capabilities
        item {
            CardSection(
                title = "Capabilities",
                subtitle = "Actions this agent may take, like sending a notification or reading a table",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onAddTool,
                        shape = KaivoShapes.chip,
                        border = BorderStroke(1.dp, colors.hairline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.inkPrimary),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("+ Add tool", style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onAddWorkflow,
                        shape = KaivoShapes.chip,
                        border = BorderStroke(1.dp, colors.hairline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.inkPrimary),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("+ Workflow", style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onAddSubAgent,
                        shape = KaivoShapes.chip,
                        border = BorderStroke(1.dp, colors.hairline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.inkPrimary),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("+ Sub-agent", style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
                    }
                }

                if (agent.tools.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        agent.tools.forEach { tool ->
                            val real = tool.type in AgentFlowCompiler.STEP_FOR_TYPE
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(KaivoShapes.chip)
                                    .background(colors.canvasVoid)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(tool.name, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
                                    Text(
                                        text = when {
                                            !real -> "This tool cannot run on this phone. Remove it to publish."
                                            tool.allowUnattended -> "May act on its own when the agent runs 24/7"
                                            else -> "Asks you first. Skipped when the agent runs 24/7"
                                        },
                                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                        color = if (real) colors.inkSecondary else colors.statusError,
                                    )
                                }
                                if (real) {
                                    Switch(
                                        checked = tool.allowUnattended,
                                        onCheckedChange = { onToggleToolUnattended(tool.id, it) },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = colors.royalGold,
                                            checkedTrackColor = colors.royalGold.copy(alpha = 0.4f),
                                        ),
                                    )
                                }
                                Icon(
                                    KaivoIcons.icon("close"),
                                    contentDescription = "Remove tool",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(14.dp).clickable { onDeleteTool(tool.id) },
                                )
                            }
                        }
                    }
                }

                // Sub-agents list
                if (agent.subAgents.agents.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Helper agents (${agent.subAgents.agents.size})",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.inkSecondary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        agent.subAgents.agents.forEach { subAgent ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(KaivoShapes.chip)
                                    .background(colors.canvasVoid)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(subAgent.iconEmoji, fontSize = 16.sp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(subAgent.name, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
                                    Text(
                                        text = if (subAgent.useWhen.isNotBlank()) subAgent.useWhen else "Helper agent",
                                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                        color = colors.inkSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = subAgent.isEnabled,
                                    onCheckedChange = { onToggleSubAgent(subAgent.id, it) },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = colors.royalGold,
                                        checkedTrackColor = colors.royalGold.copy(alpha = 0.4f),
                                    ),
                                )
                                Icon(
                                    KaivoIcons.icon("close"),
                                    contentDescription = "Remove sub-agent",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(14.dp).clickable { onRemoveSubAgent(subAgent.id) },
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Web search capability toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(KaivoShapes.chip)
                        .background(colors.canvasVoid)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Web search",
                            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Looks up quick facts and answers on the web (DuckDuckGo). Off by default.",
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(KaivoShapes.chip)
                            .background(if (agent.webSearchEnabled) colors.royalGold else colors.surfaceCard)
                            .border(1.dp, colors.hairline, KaivoShapes.chip)
                            .clickable { onToggleWebSearch(!agent.webSearchEnabled) }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = if (agent.webSearchEnabled) "On" else "Off",
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (agent.webSearchEnabled) Color.Black else colors.inkPrimary,
                        )
                    }
                }
            }
        }

        // Section 5: Session memory
        item {
            CardSection(
                title = "Memory",
            ) {
                Text(
                    text = "Without memory, every conversation starts fresh.",
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Remember conversations",
                            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Keeps each person's chat history on this phone, so the agent remembers what they said last time. Forgotten after 30 days without use.",
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }
                    Switch(
                        checked = agent.crossSessionMemoryEnabled,
                        onCheckedChange = { onToggleCrossSessionMemory(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.royalGold,
                            checkedTrackColor = colors.royalGold.copy(alpha = 0.4f),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentKnowledgeTabView(
    knowledge: List<AgentKnowledgeItem>,
    onAddKnowledge: () -> Unit,
    onDeleteKnowledge: (String) -> Unit,
) {
    val colors = KaivoTheme.colors
    var advancedExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Card 1: Knowledge base
        item {
            CardSection(
                title = "Knowledge base",
                subtitle = "Facts the agent should know: price lists, FAQs, policies, timings. Small notes go with every question; long ones are searched.",
            ) {
                // Dashed border upload area
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .drawBehind {
                            drawRoundRect(
                                color = colors.hairline,
                                cornerRadius = CornerRadius(12.dp.toPx()),
                                style = Stroke(
                                    width = 1.5.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 12f), 0f),
                                ),
                            )
                        }
                        .padding(vertical = 32.dp, horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            KaivoIcons.icon("folder"),
                            contentDescription = null,
                            tint = colors.inkSecondary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "No notes yet",
                            style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Paste your price list, FAQ or shop rules. The agent answers from them instead of guessing.",
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                        Spacer(Modifier.height(6.dp))

                        Button(
                            onClick = onAddKnowledge,
                            shape = KaivoShapes.chip,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White,
                                contentColor = Color.Black,
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Text("Add a note", fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // If user added knowledge items, display them below
                if (knowledge.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        knowledge.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(KaivoShapes.chip)
                                    .background(colors.canvasVoid)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.title, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
                                    Text(ExprFieldCodec.displayText(item.content), style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary, maxLines = 1)
                                }
                                IconButton(onClick = { onDeleteKnowledge(item.id) }) {
                                    Icon(KaivoIcons.icon("delete"), contentDescription = "Delete", tint = colors.inkSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Card 2: Memory
        item {
            CardSection(
                title = "Memory",
                subtitle = "Saved on this phone, never on a server",
            ) {
                Text(
                    text = "Switch on Remember conversations in the Build tab. Each person or chat gets its own history, and nothing is shared between agents.",
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
        }

        // Card 3: Advanced Accordion
        item {
            CardSection(
                title = "Advanced",
                headerBadge = if (advancedExpanded) "▲" else "▼",
                onHeaderClick = { advancedExpanded = !advancedExpanded },
            ) {
                AnimatedVisibility(
                    visible = advancedExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Short notes go with every request. When your notes add up to more than 6,000 characters, the agent searches them and reads only the parts that match the question.",
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentSessionsTabView(
    sessions: List<AgentSession>,
    onTestClick: () -> Unit,
    onOpenMonitor: () -> Unit = {},
) {
    val colors = KaivoTheme.colors
    val dateFormat = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }
    val ok = sessions.count { it.status.equals("Success", true) }
    val failed = sessions.size - ok
    val avgMs = sessions.map { it.durationMs }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()?.toLong()
    val lastError = sessions.firstOrNull { !it.status.equals("Success", true) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Runs & tests",
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Every test and every real run of this agent",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
                Button(
                    onClick = onTestClick,
                    shape = KaivoShapes.chip,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Test", fontWeight = FontWeight.Bold)
                }
            }
        }

        if (sessions.isNotEmpty()) {
            // At-a-glance health: success rate, volume, speed, and the newest failure.
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(KaivoShapes.medallion)
                        .background(colors.surfaceCard)
                        .border(1.dp, colors.hairline, KaivoShapes.medallion)
                        .padding(14.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        MonitorStat("Success", "${ok * 100 / sessions.size}%", if (failed == 0) colors.statusSuccess else if (ok >= failed) colors.royalGold else colors.statusError)
                        MonitorStat("Runs", sessions.size.toString(), colors.inkPrimary)
                        MonitorStat("Failed", failed.toString(), if (failed == 0) colors.inkSecondary else colors.statusError)
                        MonitorStat("Avg time", avgMs?.let { if (it < 1000) "${it}ms" else String.format(Locale.US, "%.1fs", it / 1000.0) } ?: "-", colors.inkPrimary)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Open full monitor",
                        style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                        color = colors.royalGold,
                        modifier = Modifier.clip(KaivoShapes.chip).clickable(onClick = onOpenMonitor).padding(vertical = 4.dp),
                    )
                    if (lastError != null) {
                        Spacer(Modifier.height(10.dp))
                        Text("Latest failure · ${dateFormat.format(Date(lastError.timestamp))}", style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = colors.statusError)
                        Text(lastError.response, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary, maxLines = 3)
                    }
                }
            }
        }

        if (sessions.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Nothing yet. Tap Test to try this agent.",
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
            }
        } else {
            items(sessions, key = { it.id }) { s -> SessionCard(s, dateFormat) }
        }
    }
}

@Composable
private fun MonitorStat(label: String, value: String, tint: Color) {
    val colors = KaivoTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = androidx.compose.material3.MaterialTheme.typography.titleLarge, color = tint, fontWeight = FontWeight.Bold)
        Text(label, style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = colors.inkMuted)
    }
}

@Composable
private fun SessionCard(s: AgentSession, dateFormat: SimpleDateFormat) {
    val colors = KaivoTheme.colors
    val success = s.status.equals("Success", true)
    val tint = if (success) colors.statusSuccess else colors.statusError
    var open by remember(s.id) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(KaivoShapes.medallion)
            .background(colors.surfaceCard)
            .border(1.dp, if (success) colors.hairline else colors.statusError.copy(alpha = 0.4f), KaivoShapes.medallion)
            .clickable { open = !open }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .clip(KaivoShapes.chip)
                    .background(tint.copy(alpha = 0.15f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(if (success) "Success" else "Failed", style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = tint, fontWeight = FontWeight.Bold)
            }
            Text(
                if (s.durationMs < 1000) "${s.durationMs}ms" else String.format(Locale.US, "%.1fs", s.durationMs / 1000.0),
                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                color = colors.inkSecondary,
            )
            Spacer(Modifier.weight(1f))
            Text(dateFormat.format(Date(s.timestamp)), style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = colors.inkSecondary)
        }
        Text(s.prompt, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary, maxLines = if (open) 20 else 2)
        Text(s.response, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary, maxLines = if (open) 60 else 3)
    }
}

/** One tap to let Ask AI review, improve and test this agent, the same way it builds Flows. */
@Composable
private fun AskAiAgentBanner(onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(KaivoShapes.medallion)
            .background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    listOf(colors.royalGold.copy(alpha = 0.16f), colors.imperialAmethyst.copy(alpha = 0.16f)),
                ),
            )
            .border(1.dp, colors.royalGold.copy(alpha = 0.35f), KaivoShapes.medallion)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(KaivoIcons.icon("sparkles"), contentDescription = null, tint = colors.royalGold, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Improve with Ask AI", style = androidx.compose.material3.MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
            Text("Ask AI reads the setup, fixes weak spots and tests it once", style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = colors.inkSecondary)
        }
        Icon(KaivoIcons.icon("chevronRight"), contentDescription = null, tint = colors.inkMuted, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun AgentSettingsTabView(
    settings: AgentSettings,
    subAgents: SubAgentsConfig,
    agentModel: String,
    availableModels: List<String>,
    onSettingsChange: (AgentSettings) -> Unit,
    onSubAgentsChange: (maxChildren: Int, customModelRouting: Boolean, lowModel: String, medModel: String, highModel: String) -> Unit,
) {
    val colors = KaivoTheme.colors
    var customModelRouting by remember(subAgents.customModelRoutingEnabled) { mutableStateOf(subAgents.customModelRoutingEnabled) }
    var lowModel by remember(subAgents.lowDifficultyModel) { mutableStateOf(subAgents.lowDifficultyModel) }
    var medModel by remember(subAgents.mediumDifficultyModel) { mutableStateOf(subAgents.mediumDifficultyModel) }
    var highModel by remember(subAgents.highDifficultyModel) { mutableStateOf(subAgents.highDifficultyModel) }
    var maxParallelSubAgents by remember(subAgents.maxChildren) { mutableStateOf(subAgents.maxChildren.toString()) }
    var toolConcurrency by remember { mutableStateOf(settings.toolCallConcurrency.toString()) }
    var maxIterations by remember { mutableStateOf(settings.maxIterations.toString()) }
    var tokenBudget by remember { mutableStateOf(settings.maxTotalTokens.toString()) }
    var maxToolCalls by remember { mutableStateOf(settings.maxToolCalls.toString()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {

        // Helper agents
        item {
            CardSection(
                title = "Helper agents",
                subtitle = "How this agent hands work to its helper agents",
            ) {
                SettingInputRow(
                    label = "Helper tasks per run",
                    subtitle = "How many tasks it may hand to helpers in one run (1 to 20). Helpers share the same token limit.",
                    value = maxParallelSubAgents,
                    onValueChange = { input ->
                        maxParallelSubAgents = input
                        val parsed = input.toIntOrNull()?.coerceIn(1, 20) ?: 10
                        onSubAgentsChange(parsed, customModelRouting, lowModel, medModel, highModel)
                    },
                    enabled = true,
                )
                SettingToggleRow(
                    label = "Pick a model by difficulty",
                    subtitle = "Save money: a cheap model for easy work, a strong one for hard work",
                    checked = customModelRouting,
                    onCheckedChange = { checked ->
                        customModelRouting = checked
                        val parsed = maxParallelSubAgents.toIntOrNull()?.coerceIn(1, 20) ?: 10
                        onSubAgentsChange(parsed, checked, lowModel, medModel, highModel)
                    },
                    enabled = true,
                )
                if (customModelRouting) {
                    Spacer(Modifier.height(4.dp))
                    DifficultyModelPicker(
                        label = "Easy tasks",
                        subtitle = "Quick lookups and copying details",
                        currentModel = lowModel,
                        availableModels = availableModels,
                        onSelect = { selected ->
                            lowModel = selected
                            val parsed = maxParallelSubAgents.toIntOrNull()?.coerceIn(1, 20) ?: 10
                            onSubAgentsChange(parsed, customModelRouting, selected, medModel, highModel)
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    DifficultyModelPicker(
                        label = "Normal tasks",
                        subtitle = "Summaries and reshaping data",
                        currentModel = medModel,
                        availableModels = availableModels,
                        onSelect = { selected ->
                            medModel = selected
                            val parsed = maxParallelSubAgents.toIntOrNull()?.coerceIn(1, 20) ?: 10
                            onSubAgentsChange(parsed, customModelRouting, lowModel, selected, highModel)
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    DifficultyModelPicker(
                        label = "Hard tasks",
                        subtitle = "Careful thinking and writing code",
                        currentModel = highModel,
                        availableModels = availableModels,
                        onSelect = { selected ->
                            highModel = selected
                            val parsed = maxParallelSubAgents.toIntOrNull()?.coerceIn(1, 20) ?: 10
                            onSubAgentsChange(parsed, customModelRouting, lowModel, medModel, selected)
                        },
                    )
                }
            }
        }


        // Card 4: Advanced
        item {
            CardSection(
                title = "Advanced",
                subtitle = "Limits and thinking",
            ) {
                Spacer(Modifier.height(6.dp))

                SettingToggleRow(
                    label = "Reasoning",
                    subtitle = "The model thinks before it answers. Better on hard tasks, costs more tokens. Models without thinking ignore it",
                    checked = settings.reasoningEnabled,
                    onCheckedChange = { onSettingsChange(settings.copy(reasoningEnabled = it)) },
                )
                if (settings.reasoningEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("Low", "Medium", "High").forEach { level ->
                            val selected = settings.reasoningEffort.equals(level, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .clip(KaivoShapes.chip)
                                    .background(if (selected) colors.royalGold else colors.canvasVoid)
                                    .border(1.dp, if (selected) colors.royalGold else colors.hairline, KaivoShapes.chip)
                                    .clickable { onSettingsChange(settings.copy(reasoningEffort = level)) }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = level,
                                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) Color.Black else colors.inkPrimary,
                                )
                            }
                        }
                    }
                }


                SettingInputRow(
                    label = "Tools at the same time",
                    subtitle = "How many look-up tools may run together (1 to 8). Tools that change something always run one at a time.",
                    value = toolConcurrency,
                    onValueChange = {
                        toolConcurrency = it
                        it.toIntOrNull()?.let { n -> onSettingsChange(settings.copy(toolCallConcurrency = n.coerceIn(1, 8))) }
                    },
                )

                SettingInputRow(
                    label = "Word budget per run (tokens)",
                    subtitle = "A run stops when it reaches this, question and answer together (1,000 to 1,000,000).",
                    value = tokenBudget,
                    onValueChange = {
                        tokenBudget = it
                        it.toIntOrNull()?.let { n -> onSettingsChange(settings.copy(maxTotalTokens = n)) }
                    },
                )

                SettingInputRow(
                    label = "Max tool calls",
                    subtitle = "A run stops after this many tool uses (0 to 200).",
                    value = maxToolCalls,
                    onValueChange = {
                        maxToolCalls = it
                        it.toIntOrNull()?.let { n -> onSettingsChange(settings.copy(maxToolCalls = n)) }
                    },
                )

                SettingInputRow(
                    label = "Max thinking rounds",
                    subtitle = "How many think-then-act rounds one run may take (1 to 200).",
                    value = maxIterations,
                    onValueChange = {
                        maxIterations = it
                        it.toIntOrNull()?.let { iter -> onSettingsChange(settings.copy(maxIterations = iter)) }
                    },
                )
            }
        }
    }
}

@Composable
private fun CardSection(
    title: String,
    subtitle: String? = null,
    headerBadge: String? = null,
    onHeaderClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = KaivoTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(KaivoShapes.medallion)
            .background(colors.surfaceCard)
            .border(1.dp, colors.hairline, KaivoShapes.medallion)
            .clickable(enabled = onHeaderClick != null) { onHeaderClick?.invoke() }
            .padding(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.inkPrimary,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }
                }

                if (headerBadge != null) {
                    Box(
                        modifier = Modifier
                            .clip(KaivoShapes.chip)
                            .background(colors.canvasVoid)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = headerBadge,
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }

            content()
        }
    }
}

@Composable
private fun SettingRowAction(
    label: String,
    subtitle: String,
    actionText: String,
    onClick: () -> Unit,
) {
    val colors = KaivoTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
            Text(subtitle, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        }
        Text(actionText, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.inkSecondary)
    }
}

@Composable
private fun SettingToggleRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val colors = KaivoTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.royalGold,
                checkedTrackColor = colors.royalGold.copy(alpha = 0.4f),
            ),
        )
    }
}

@Composable
private fun SettingInputRow(
    label: String,
    subtitle: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
) {
    val colors = KaivoTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold, color = colors.inkPrimary)
            Text(subtitle, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
        }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            shape = KaivoShapes.chip,
            modifier = Modifier.width(70.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.royalGold,
                unfocusedBorderColor = colors.hairline,
                focusedTextColor = colors.inkPrimary,
                unfocusedTextColor = colors.inkPrimary,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentTestSheet(
    isTesting: Boolean,
    prompt: String,
    output: String?,
    onPromptChange: (String) -> Unit,
    onRun: () -> Unit,
    onDismiss: () -> Unit,
    approvals: com.kaivoflow.core.ai.ApprovalRelay,
) {
    val colors = KaivoTheme.colors
    // A tool that acts on the phone asks here, inside the sheet, before it runs (Test Run is a single-Step test).
    com.kaivoflow.feature.flows.ai.AttachApprovalPresenter(approvals, inline = true)
    val pendingApproval by approvals.pending.collectAsStateWithLifecycle()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.canvasVoid,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            pendingApproval?.let { request ->
                com.kaivoflow.feature.flows.ai.ApprovalCard(
                    request = request,
                    onApprove = { approvals.respond(true) },
                    onDeny = { approvals.respond(false) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "🧪 Test Agent",
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.inkPrimary,
                )
                IconButton(onClick = onDismiss) {
                    Icon(KaivoIcons.icon("close"), contentDescription = "Close", tint = colors.inkSecondary)
                }
            }

            OutlinedTextField(
                value = prompt,
                onValueChange = onPromptChange,
                placeholder = { Text("Type a message as if you were a customer, e.g. Do you have Amul butter?", color = colors.inkSecondary) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.royalGold,
                    unfocusedBorderColor = colors.hairline,
                    focusedTextColor = colors.inkPrimary,
                    unfocusedTextColor = colors.inkPrimary,
                    cursorColor = colors.royalGold,
                ),
                shape = KaivoShapes.medallion,
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )

            // Animated Tinkering Pill when testing!
            if (isTesting) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        com.kaivoflow.feature.flows.ai.ThinkingOrb()
                        Spacer(Modifier.width(8.dp))
                        Text("The agent is working…", style = androidx.compose.material3.MaterialTheme.typography.bodyMedium, color = colors.royalGold)
                    }
                }
            } else {
                Button(
                    onClick = onRun,
                    enabled = prompt.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.royalGold,
                        contentColor = Color.Black,
                    ),
                    shape = KaivoShapes.chip,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Run Test",
                        style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // Output Display
            if (output != null) {
                Text(
                    text = "Answer",
                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.royalGold,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(KaivoShapes.medallion)
                        .background(colors.surfaceCard)
                        .border(1.dp, colors.hairline, KaivoShapes.medallion)
                        .padding(14.dp),
                ) {
                    Text(
                        text = output,
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddTriggerDialog(
    onDismiss: () -> Unit,
    onAdd: (AgentTrigger) -> Unit,
) {
    val colors = KaivoTheme.colors
    // Only types the engine can really arm are clickable. A manual trigger runs from the app only; it does not run 24/7.
    data class Option(val type: String, val name: String, val desc: String, val config: Map<String, String> = emptyMap(), val real: Boolean = true)
    val triggerOptions = listOf(
        Option("schedule", "Daily schedule", "Every day at 09:00 (device time zone)", AgentTriggerConfig.dailyAt("09:00")),
        Option("manual", "Manual", "Runs only when you tap Run in the app"),
        Option("webhook", "Webhook", "Starts when another app or website calls this phone"),
        Option("phone_event", "SMS arrives", "Reads the message and replies or acts, one memory per sender", mapOf("event" to "sms")),
        Option("phone_event", "Missed call", "Acts when you miss a call, e.g. sends an SMS back", mapOf("event" to "call", "callEvent" to "missed")),
        Option("phone_event", "App notification", "Acts on a notification from an app you choose", mapOf("event" to "notification")),
        Option("phone_event", "Phone unlocked", "Runs when you unlock the phone, e.g. a morning brief", mapOf("event" to "screen", "screenEvent" to "unlocked")),
        Option("phone_event", "Charger connected", "Runs when you plug the phone in", mapOf("event" to "power", "powerEvent" to "connected")),
        Option("phone_event", "NFC tag tapped", "Runs when you tap the phone on an NFC tag", mapOf("event" to "nfc")),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What should start this agent?", color = colors.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                triggerOptions.forEach { o ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (o.real) 1f else 0.5f)
                            .clip(KaivoShapes.medallion)
                            .background(colors.surfaceCard)
                            .border(1.dp, colors.hairline, KaivoShapes.medallion)
                            .clickable(enabled = o.real) {
                                onAdd(AgentTrigger(type = o.type, name = o.name, description = o.desc, config = o.config))
                            }
                            .padding(12.dp),
                    ) {
                        Column {
                            Text(o.name, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
                            Text(o.desc, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.royalGold) }
        },
        containerColor = colors.canvasVoid,
    )
}

@Composable
private fun AddToolDialog(
    onDismiss: () -> Unit,
    onAdd: (AgentTool) -> Unit,
) {
    val colors = KaivoTheme.colors
    val toolOptions = listOf(
        Triple("device", "Phone notification", "Shows a notification on this phone"),
        Triple("knowledge", "Search my knowledge base", "Finds answers in a knowledge base your Flows filled, like today's price list"),
        Triple("table", "Read and write a table", "Looks up or saves rows in a KaivoFlow table, like orders or stock"),
        Triple("calendar", "Add to calendar", "Puts a reminder or meeting in your calendar"),
        Triple("contacts", "Find a contact", "Looks up a name or number in your contacts"),
        Triple("http", "Call a web address", "Fetches or sends data to a website or API"),
        Triple("web_search", "Web search", "Looks up quick facts on the web"),
        Triple("code", "Run a small script", "Does maths or reshapes data with JavaScript, inside a safe sandbox"),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Give the agent a tool", color = colors.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                toolOptions.forEach { (type, name, desc) ->
                    val real = type in AgentFlowCompiler.STEP_FOR_TYPE
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (real) 1f else 0.5f)
                            .clip(KaivoShapes.medallion)
                            .background(colors.surfaceCard)
                            .border(1.dp, colors.hairline, KaivoShapes.medallion)
                            .clickable(enabled = real) {
                                onAdd(AgentTool(type = type, name = name, description = desc))
                            }
                            .padding(12.dp),
                    ) {
                        Column {
                            Text(name, fontWeight = FontWeight.Bold, color = colors.inkPrimary)
                            Text(desc, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.royalGold) }
        },
        containerColor = colors.canvasVoid,
    )
}

@Composable
private fun AddSkillDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, description: String, instructions: String) -> Unit,
) {
    val colors = KaivoTheme.colors
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf("") }
    val presets = remember { com.kaivoflow.core.ai.skills.BuiltInSkills.defaultSkills }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.royalGold,
        unfocusedBorderColor = colors.hairline,
        focusedTextColor = colors.inkPrimary,
        unfocusedTextColor = colors.inkPrimary,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a skill", color = colors.inkPrimary, fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 460.dp)) {
                item {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name", color = colors.inkSecondary) },
                        singleLine = true,
                        colors = fieldColors,
                        shape = KaivoShapes.chip,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("When should the agent use it?", color = colors.inkSecondary) },
                        singleLine = true,
                        colors = fieldColors,
                        shape = KaivoShapes.chip,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    OutlinedTextField(
                        value = instructions,
                        onValueChange = { instructions = it },
                        label = { Text("Instructions", color = colors.inkSecondary) },
                        placeholder = { Text("What the agent should do once it loads this skill", color = colors.inkSecondary) },
                        minLines = 4,
                        maxLines = 8,
                        colors = fieldColors,
                        shape = KaivoShapes.chip,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Text(
                        text = "Or start from a ready-made skill:",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                    )
                }
                items(presets) { preset ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(KaivoShapes.chip)
                            .background(colors.surfaceCard)
                            .border(1.dp, colors.hairline, KaivoShapes.chip)
                            .clickable {
                                name = preset.name
                                description = preset.description
                                instructions = preset.instructions
                            }
                            .padding(10.dp),
                    ) {
                        Column {
                            Text(preset.name, fontWeight = FontWeight.Medium, color = colors.inkPrimary, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                            Text(preset.description, color = colors.inkSecondary, style = androidx.compose.material3.MaterialTheme.typography.labelSmall, maxLines = 2)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onAdd(name.trim(), description.trim(), instructions.trim()) },
                enabled = name.isNotBlank() && instructions.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = Color.Black),
                shape = KaivoShapes.chip,
            ) {
                Text("Add Skill", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) }
        },
        containerColor = colors.canvasVoid,
    )
}

@Composable
private fun AddKnowledgeDialog(
    exprScope: ExpressionScopeProvider,
    onDismiss: () -> Unit,
    onAdd: (String, String) -> Unit,
) {
    val colors = KaivoTheme.colors
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf<ParamValue>(ParamValue.Fixed("")) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a note", color = colors.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title, e.g. Price list") },
                    placeholder = { Text("e.g. News Guidelines / Topics") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.royalGold,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                KaivoInputField(
                    value = content,
                    onValueChange = { content = it },
                    label = "What the agent should know",
                    fieldId = "agent.knowledge.content",
                    scope = exprScope,
                    multiline = true,
                    minLines = 4,
                    placeholder = "Paste prices, timings, FAQs or rules. Plain text is fine.",
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (title.isNotBlank()) onAdd(title.trim(), ExprFieldCodec.encode(ExprInputModes.withText(content, ExprInputModes.text(content).trim()))) },
                enabled = title.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = Color.Black),
            ) {
                Text("Save note")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) }
        },
        containerColor = colors.canvasVoid,
    )
}

@Composable
private fun IconPickerDialog(
    currentEmoji: String,
    currentColorHex: Long,
    onDismiss: () -> Unit,
    onSelect: (String, Long) -> Unit,
) {
    val colors = KaivoTheme.colors
    val emojis = listOf("☀️", "🤖", "⚡", "🧠", "📰", "🔍", "📈", "🛡️", "💬", "⚙️", "🚀", "📊")
    val palette = listOf(0xFFFF8A00, 0xFF4CAF50, 0xFF2196F3, 0xFF9C27B0, 0xFFE91E63, 0xFFFFC107)

    var selectedEmoji by remember { mutableStateOf(currentEmoji) }
    var selectedColor by remember { mutableStateOf(currentColorHex) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Icon and colour", color = colors.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Icon", style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.inkPrimary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(emojis) { emoji ->
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(if (emoji == selectedEmoji) colors.royalGold.copy(alpha = 0.3f) else colors.surfaceCard)
                                .clickable { selectedEmoji = emoji },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(emoji, fontSize = 20.sp)
                        }
                    }
                }

                Text("Colour", style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.inkPrimary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(palette) { colorHex ->
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(colorHex))
                                .border(
                                    2.dp,
                                    if (colorHex == selectedColor) Color.White else Color.Transparent,
                                    CircleShape,
                                )
                                .clickable { selectedColor = colorHex },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSelect(selectedEmoji, selectedColor) },
                colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = Color.Black),
            ) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) }
        },
        containerColor = colors.canvasVoid,
    )
}

@Composable
private fun DifficultyModelPicker(
    label: String,
    subtitle: String,
    currentModel: String,
    availableModels: List<String>,
    onSelect: (String) -> Unit,
) {
    val colors = KaivoTheme.colors
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(KaivoShapes.medallion)
            .background(colors.surfaceCard)
            .border(1.dp, colors.hairline, KaivoShapes.medallion)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.inkPrimary,
        )
        Text(
            text = subtitle,
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(KaivoShapes.chip)
                    .background(colors.canvasVoid)
                    .border(1.dp, colors.hairline, KaivoShapes.chip)
                    .clickable { expanded = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = currentModel.ifBlank { "Same as the agent" },
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
                    Text("▼", fontSize = 10.sp, color = colors.inkSecondary)
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(colors.surfaceCard),
            ) {
                val models = if (availableModels.isNotEmpty()) availableModels else listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash-lite")
                models.forEach { m ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = m,
                                color = if (m == currentModel) colors.royalGold else colors.inkPrimary,
                                fontWeight = if (m == currentModel) FontWeight.Bold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            onSelect(m)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AddWorkflowDialog(
    availableWorkflows: List<FlowSummary>,
    onDismiss: () -> Unit,
    onAdd: (flowId: String, name: String, useWhen: String) -> Unit,
) {
    val colors = KaivoTheme.colors
    var selectedFlow by remember { mutableStateOf<FlowSummary?>(availableWorkflows.firstOrNull()) }
    var useWhen by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Use a Flow as a tool", color = colors.inkPrimary) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (availableWorkflows.isEmpty()) {
                    Text(
                        text = "You have no saved Flows yet. Build and save one, then the agent can run it, for example to add a row to your sales sheet.",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                } else {
                    Text(
                        text = "Pick a Flow the agent may run:",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(availableWorkflows) { flow ->
                            val isSelected = flow.id == selectedFlow?.id
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(KaivoShapes.chip)
                                    .background(if (isSelected) colors.royalGold.copy(alpha = 0.15f) else colors.surfaceCard)
                                    .border(1.dp, if (isSelected) colors.royalGold else colors.hairline, KaivoShapes.chip)
                                    .clickable { selectedFlow = flow }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = flow.name,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${flow.stepCount} steps",
                                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                            color = colors.inkSecondary,
                                        )
                                    }
                                    if (isSelected) {
                                        Text("✓", color = colors.royalGold, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = useWhen,
                        onValueChange = { useWhen = it },
                        label = { Text("When should the agent use it?") },
                        placeholder = { Text("e.g. Call this workflow when order status needs updating...") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.royalGold,
                            unfocusedBorderColor = colors.hairline,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary,
                        ),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    selectedFlow?.let { flow ->
                        onAdd(flow.id, flow.name, useWhen.trim())
                    }
                },
                enabled = selectedFlow != null,
                colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = Color.Black),
                shape = KaivoShapes.chip,
            ) {
                Text("Add Flow tool", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) }
        },
        containerColor = colors.canvasVoid,
    )
}

@Composable
private fun AddSubAgentDialog(
    availableAgents: List<CustomAgent>,
    currentAgentId: String,
    onDismiss: () -> Unit,
    onAdd: (SubAgentItem) -> Unit,
) {
    val colors = KaivoTheme.colors
    val attachableAgents = remember(availableAgents, currentAgentId) {
        availableAgents.filter { it.id != currentAgentId }
    }
    var mode by remember { mutableStateOf(if (attachableAgents.isNotEmpty()) 0 else 1) } // 0 = Saved, 1 = Inline
    var selectedSavedAgent by remember { mutableStateOf(attachableAgents.firstOrNull()) }
    var inlineName by remember { mutableStateOf("") }
    var inlineEmoji by remember { mutableStateOf("🤖") }
    var useWhen by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a helper agent", color = colors.inkPrimary) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (attachableAgents.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { mode = 0 },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (mode == 0) colors.royalGold.copy(alpha = 0.2f) else Color.Transparent,
                            ),
                            border = BorderStroke(1.dp, if (mode == 0) colors.royalGold else colors.hairline),
                            shape = KaivoShapes.chip,
                        ) {
                            Text("Saved Agent", color = colors.inkPrimary, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { mode = 1 },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (mode == 1) colors.royalGold.copy(alpha = 0.2f) else Color.Transparent,
                            ),
                            border = BorderStroke(1.dp, if (mode == 1) colors.royalGold else colors.hairline),
                            shape = KaivoShapes.chip,
                        ) {
                            Text("New helper", color = colors.inkPrimary, fontSize = 12.sp)
                        }
                    }
                }

                if (mode == 0 && attachableAgents.isNotEmpty()) {
                    Text(
                        text = "Pick one of your agents to help with part of the work:",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(attachableAgents) { a ->
                            val isSelected = a.id == selectedSavedAgent?.id
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(KaivoShapes.chip)
                                    .background(if (isSelected) colors.royalGold.copy(alpha = 0.15f) else colors.surfaceCard)
                                    .border(1.dp, if (isSelected) colors.royalGold else colors.hairline, KaivoShapes.chip)
                                    .clickable { selectedSavedAgent = a }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(a.iconEmoji, fontSize = 18.sp)
                                        Column {
                                            Text(
                                                text = a.name,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = colors.inkPrimary,
                                            )
                                            Text(
                                                text = a.instructions.ifBlank { "Custom Agent" },
                                                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                                color = colors.inkSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (isSelected) {
                                        Text("✓", color = colors.royalGold, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = inlineEmoji,
                            onValueChange = { inlineEmoji = it.take(2) },
                            label = { Text("Icon") },
                            modifier = Modifier.width(64.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.royalGold,
                                unfocusedBorderColor = colors.hairline,
                                focusedTextColor = colors.inkPrimary,
                                unfocusedTextColor = colors.inkPrimary,
                            ),
                        )
                        OutlinedTextField(
                            value = inlineName,
                            onValueChange = { inlineName = it },
                            label = { Text("Helper name") },
                            placeholder = { Text("e.g. Data Analyst") },
                            modifier = Modifier.weight(1f),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.royalGold,
                                unfocusedBorderColor = colors.hairline,
                                focusedTextColor = colors.inkPrimary,
                                unfocusedTextColor = colors.inkPrimary,
                            ),
                        )
                    }
                }

                OutlinedTextField(
                    value = useWhen,
                    onValueChange = { useWhen = it },
                    label = { Text("When should the main agent ask this helper?") },
                    placeholder = { Text("e.g. Delegate deep numerical analysis and complex formula calculation here...") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.royalGold,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary,
                    ),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (mode == 0 && selectedSavedAgent != null) {
                        val sa = selectedSavedAgent!!
                        onAdd(
                            SubAgentItem(
                                agentId = sa.id,
                                name = sa.name,
                                iconEmoji = sa.iconEmoji,
                                useWhen = useWhen.trim(),
                            )
                        )
                    } else if (mode == 1 && inlineName.isNotBlank()) {
                        onAdd(
                            SubAgentItem(
                                name = inlineName.trim(),
                                iconEmoji = inlineEmoji.ifBlank { "🤖" },
                                useWhen = useWhen.trim(),
                            )
                        )
                    }
                },
                enabled = (mode == 0 && selectedSavedAgent != null) || (mode == 1 && inlineName.isNotBlank()),
                colors = ButtonDefaults.buttonColors(containerColor = colors.royalGold, contentColor = Color.Black),
                shape = KaivoShapes.chip,
            ) {
                Text("Add Sub-agent", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = colors.inkSecondary) }
        },
        containerColor = colors.canvasVoid,
    )
}
