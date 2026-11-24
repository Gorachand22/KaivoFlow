package com.kaivoflow.feature.flows.ai

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.data.CredentialRepository
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.ai.ApprovalRelay
import com.kaivoflow.core.ai.ApprovalRequest
import com.kaivoflow.core.ai.flowedit.ApplyPlan
import com.kaivoflow.core.ai.flowedit.AssistantCatalog
import com.kaivoflow.core.ai.flowedit.FlowSummary
import com.kaivoflow.core.ai.flowedit.ProposalApply
import com.kaivoflow.core.engine.HttpGateway
import com.kaivoflow.core.model.CredentialItem
import com.kaivoflow.core.model.Flow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

enum class AssistantViewMode {
    Chat,
    CanvasPreview,
}

data class AiAssistantUiState(
    val messages: List<AiChatMessage> = emptyList(),
    val currentFlow: Flow? = null,
    val isGenerating: Boolean = false,
    val providerConfig: AiProviderConfig = AiProviderConfig(),
    val showSettingsSheet: Boolean = false,
    val settingsInitialTabIndex: Int = 0,
    val showHistorySheet: Boolean = false,
    val showActionMenuSheet: Boolean = false,
    val attachedContextSnippet: String? = null,
    val activeProposedFlow: Flow? = null,
    val isDiscoveringModels: Boolean = false,
    val modelDiscoveryMessage: String? = null,
    val modelDiscoveryIsError: Boolean = false,
    val viewMode: AssistantViewMode = AssistantViewMode.Chat,
    val savedSessions: List<AiSession> = emptyList(),
    val savedCredentials: List<CredentialItem> = emptyList(),
    val activeSessionId: String = UUID.randomUUID().toString(),
    val preferences: AiPreferences = AiPreferences(),
    /** Dangerous or external tool awaiting user confirmation before execution. */
    val pendingApproval: ApprovalRequest? = null,
    /** The last proposal the person applied, so the card can offer Undo. Null after Undo or when nothing was applied. */
    val lastApplied: AppliedRevision? = null,
)

/**
 * One applied proposal. [before] is the exact Flow that was replaced; Undo writes it back. Null when the proposal
 * created a new Flow: there is nothing to restore, and deleting a Flow is never done on the person's behalf.
 */
data class AppliedRevision(val messageId: String, val flowId: String, val before: Flow?, val after: Flow)

private const val SNAPSHOT_EVERY_MS = 2_000L

@HiltViewModel
class AiAssistantViewModel @Inject constructor(
    private val flowRepository: FlowRepository,
    private val credentialRepository: CredentialRepository,
    private val aiSessionRepository: AiSessionRepository,
    private val http: HttpGateway,
    private val agent: AiWorkflowAgent,
    private val catalog: AssistantCatalog,
    private val vault: CredentialVaultBridge,
    /** Screens attach to this to show approve/deny cards for tools that act on the world. */
    val approvalRelay: ApprovalRelay,
    private val preferencesStore: AiPreferencesStore,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val modelDiscovery = ModelDiscoveryService(http)
    private val flowId: String? = savedStateHandle["flowId"]

    private val _uiState = MutableStateFlow(AiAssistantUiState())
    val uiState: StateFlow<AiAssistantUiState> = _uiState.asStateFlow()

    @Volatile
    private var isConfigLoaded = false

    /** The running turn, so Stop (and leaving the session) can cancel the model stream and the tool run. */
    private var turnJob: Job? = null

    @Volatile
    private var stopRequested = false

    private var detachApproval: (() -> Unit)? = null

    init {
        detachApproval = approvalRelay.attach(inline = true)
        observeApprovalRequests()
        observePreferences()
        recoverInterruptedTurns()
        observeCredentials()
        loadProviderConfig()
        observeSavedSessions()
        initSession(flowId)
    }

    private fun observeApprovalRequests() {
        viewModelScope.launch {
            approvalRelay.pending.collect { request ->
                _uiState.update { it.copy(pendingApproval = request) }
            }
        }
    }

    fun approvePendingTool(rememberForSession: Boolean = false) {
        approvalRelay.respond(approved = true, rememberForSession = rememberForSession)
    }

    fun denyPendingTool(feedback: String? = null) {
        approvalRelay.respond(approved = false, reason = "Rejected by user", feedback = feedback)
    }

    override fun onCleared() {
        super.onCleared()
        detachApproval?.invoke()
        approvalRelay.clearSessionApprovals()
        turnJob?.cancel()
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesStore.preferences.collect { prefs ->
                _uiState.update { it.copy(preferences = prefs) }
            }
        }
    }

    fun updatePreferences(newPrefs: AiPreferences) {
        preferencesStore.update { newPrefs }
    }

    private fun observeCredentials() {
        viewModelScope.launch {
            credentialRepository.observeCredentials().collect { allCreds ->
                val aiTypes = setOf("openAiApi", "geminiApi", "anthropicApi", "ollamaApi", "credential_type_openai", "credential_type_gemini", "credential_type_claude", "credential_type_ollama")
                val filtered = allCreds.filter { cred ->
                    cred.id != "ai_provider_config" && aiTypes.any { type -> cred.type.contains(type, ignoreCase = true) }
                }
                _uiState.update { it.copy(savedCredentials = filtered) }

                val currentCredId = _uiState.value.providerConfig.credentialId
                if (currentCredId != null) {
                    val matching = filtered.find { it.id == currentCredId }
                    if (matching != null && matching.name != _uiState.value.providerConfig.credentialName) {
                        _uiState.update {
                            it.copy(providerConfig = it.providerConfig.copy(credentialName = matching.name))
                        }
                    }
                } else if (isConfigLoaded && filtered.isNotEmpty() && !_uiState.value.providerConfig.isConfigured) {
                    selectCredential(filtered.first().id)
                }
            }
        }
    }

    private fun observeSavedSessions() {
        viewModelScope.launch {
            aiSessionRepository.observeSessions().collect { list ->
                _uiState.update { state ->
                    val updated = state.copy(savedSessions = list)
                    if (state.messages.isEmpty() && list.isNotEmpty()) {
                        val session = if (!flowId.isNullOrBlank()) {
                            list.firstOrNull { it.flowId == flowId }
                        } else {
                            list.firstOrNull()
                        }
                        if (session != null && session.messages.isNotEmpty()) {
                            updated.copy(
                                activeSessionId = session.id,
                                messages = session.messages,
                            )
                        } else updated
                    } else updated
                }
            }
        }
    }

    private fun loadProviderConfig() {
        viewModelScope.launch {
            val fields = credentialRepository.getFields("ai_provider_config")
            var config = AiProviderConfig.fromMap(fields)

            val credId = config.credentialId
            if (!credId.isNullOrBlank()) {
                val credType = _uiState.value.savedCredentials.firstOrNull { it.id == credId }?.type
                    ?: runCatching { credentialRepository.list().firstOrNull { it.id == credId }?.type }.getOrNull()
                // Non-secret fields may be expressions (spec P3); a bad one is shown, the config keeps its last good values.
                when (val loaded = vault.load(credId, credType)) {
                    is CredentialVaultBridge.Loaded.Failed ->
                        _uiState.update { it.copy(modelDiscoveryMessage = loaded.message, modelDiscoveryIsError = true) }
                    is CredentialVaultBridge.Loaded.Ok -> {
                        val credFields = credentialRepository.getFields(credId).orEmpty()
                        val credModel = credFields["model"]?.takeIf { it.isNotBlank() }
                        config = config.copy(
                            apiKey = loaded.credential.apiKey.ifBlank { config.apiKey },
                            baseUrl = loaded.credential.baseUrl.ifBlank { config.baseUrl.ifBlank { loaded.credential.provider.defaultBaseUrl } },
                            model = if (config.model.isBlank() || config.model == AiProvider.OpenAI.defaultModel) {
                                credModel ?: config.model
                            } else {
                                config.model
                            },
                        )
                    }
                }
            }
            _uiState.update { it.copy(providerConfig = config) }
            isConfigLoaded = true
            if (config.isConfigured) {
                discoverModels(config.provider, config.baseUrl, config.apiKey)
            } else {
                val saved = _uiState.value.savedCredentials
                if (saved.isNotEmpty()) {
                    selectCredential(saved.first().id)
                }
            }
        }
    }

    fun setViewMode(mode: AssistantViewMode) {
        _uiState.update { it.copy(viewMode = mode) }
    }

    fun toggleHistorySheet(show: Boolean) {
        _uiState.update { it.copy(showHistorySheet = show) }
    }

    /** Runs [block] once no turn is running: a running one is stopped first, so it can never write into another chat. */
    private fun afterTurnStops(block: () -> Unit) {
        val running = turnJob?.takeIf { it.isActive }
        if (running == null) { block(); return }
        stopRequested = true
        viewModelScope.launch {
            running.cancelAndJoin()
            block()
        }
    }

    /** Stop button: cancels the model stream and any running tool; the text so far stays and the turn is marked Stopped. */
    fun stopGeneration() {
        val running = turnJob?.takeIf { it.isActive } ?: return
        stopRequested = true
        running.cancel()
    }

    /**
     * A turn whose process died was saved as Running. At the next start it is marked Interrupted (its partial text
     * stays) and the event log gets the missing end entry.
     */
    private fun recoverInterruptedTurns() {
        viewModelScope.launch {
            val sessions = runCatching { aiSessionRepository.observeSessions().first() }.getOrDefault(emptyList())
            sessions.filter { s -> s.messages.any { it.status == TurnStatus.Running } }.forEach { s ->
                runCatching {
                    aiSessionRepository.saveSession(s.copy(messages = s.messages.map(AssistantTurnReducer::markInterrupted)))
                    aiSessionRepository.appendEvent(s.id, "turn_ended", TurnJson.obj("status" to "interrupted", "detail" to "found unfinished at the next start"))
                }
            }
        }
    }

    fun loadSession(session: AiSession) {
        afterTurnStops { loadSessionNow(session) }
    }

    private fun loadSessionNow(session: AiSession) {
        viewModelScope.launch {
            val flow = session.flowId?.let { flowRepository.flow(it) }
            _uiState.update {
                it.copy(
                    activeSessionId = session.id,
                    messages = session.messages,
                    currentFlow = flow,
                    activeProposedFlow = session.messages.lastOrNull { m -> m.flowProposal != null }?.flowProposal,
                    viewMode = AssistantViewMode.Chat,
                    showHistorySheet = false,
                )
            }
        }
    }

    fun newSession() {
        afterTurnStops { newSessionNow() }
    }

    private fun newSessionNow() {
        val newId = UUID.randomUUID().toString()
        _uiState.update {
            it.copy(
                activeSessionId = newId,
                messages = emptyList(),
                currentFlow = null,
                activeProposedFlow = null,
                viewMode = AssistantViewMode.Chat,
                showHistorySheet = false,
            )
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            aiSessionRepository.deleteSession(sessionId)
            if (_uiState.value.activeSessionId == sessionId) {
                newSession()
            }
        }
    }

    fun discoverModels(provider: AiProvider, baseUrl: String, apiKey: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDiscoveringModels = true,
                    modelDiscoveryMessage = null,
                    modelDiscoveryIsError = false,
                )
            }
            val result = modelDiscovery.discoverModels(provider, baseUrl, apiKey)
            result.fold(
                onSuccess = { discovered ->
                    val currentModel = _uiState.value.providerConfig.model
                    val selectedModel = if (discovered.contains(currentModel)) {
                        currentModel
                    } else if (currentModel.isNotBlank() && currentModel != AiProvider.OpenAI.defaultModel) {
                        currentModel
                    } else {
                        discovered.firstOrNull { m ->
                            val l = m.lowercase()
                            l.contains("bolt") || l.contains("instruct") || l.contains("chat")
                        } ?: discovered.firstOrNull() ?: currentModel
                    }
                    val updatedConfig = _uiState.value.providerConfig.copy(
                        provider = provider,
                        baseUrl = baseUrl,
                        apiKey = apiKey,
                        discoveredModels = discovered,
                        model = selectedModel,
                    )
                    credentialRepository.save(
                        id = "ai_provider_config",
                        type = "ai_assistant",
                        label = "AI Assistant Config",
                        fields = updatedConfig.toMap(),
                    )
                    val credId = updatedConfig.credentialId
                    if (!credId.isNullOrBlank() && selectedModel.isNotBlank()) {
                        val credFields = credentialRepository.getFields(credId).orEmpty()
                        val credItem = _uiState.value.savedCredentials.find { it.id == credId }
                        if (credItem != null && credFields["model"] != selectedModel) {
                            credentialRepository.save(
                                id = credId,
                                type = credItem.type,
                                label = credItem.name,
                                fields = credFields + ("model" to selectedModel),
                            )
                        }
                    }
                    _uiState.update { state ->
                        state.copy(
                            isDiscoveringModels = false,
                            providerConfig = updatedConfig,
                            modelDiscoveryMessage = "Discovered ${discovered.size} model(s) successfully!",
                            modelDiscoveryIsError = false,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isDiscoveringModels = false,
                            modelDiscoveryMessage = err.message ?: "Failed to connect to provider",
                            modelDiscoveryIsError = true,
                        )
                    }
                }
            )
        }
    }

    fun saveProviderConfig(config: AiProviderConfig, credentialName: String? = null) {
        viewModelScope.launch {
            val credId = config.credentialId ?: UUID.randomUUID().toString().take(16)
            val name = credentialName?.ifBlank { null }
                ?: config.credentialName?.ifBlank { null }
                ?: "${config.provider.displayName} account"

            val credFields = mapOf(
                "apiKey" to config.apiKey,
                "baseUrl" to config.baseUrl,
                "model" to config.model,
            )

            // Save or update versioned credential in sovereign repository
            credentialRepository.save(
                id = credId,
                type = config.provider.key,
                label = name,
                fields = credFields,
            )

            val updatedConfig = config.copy(
                credentialId = credId,
                credentialName = name,
            )

            // Save active AI provider configuration pointer
            credentialRepository.save(
                id = "ai_provider_config",
                type = "ai_assistant",
                label = "AI Assistant Config",
                fields = updatedConfig.toMap(),
            )

            _uiState.update {
                it.copy(
                    providerConfig = updatedConfig,
                    showSettingsSheet = false,
                    modelDiscoveryMessage = null,
                )
            }
        }
    }

    fun selectCredential(credentialId: String) {
        viewModelScope.launch {
            val cred = _uiState.value.savedCredentials.find { it.id == credentialId } ?: return@launch
            val loaded = vault.load(credentialId, cred.type, cred.name)
            if (loaded is CredentialVaultBridge.Loaded.Failed) {
                _uiState.update { it.copy(modelDiscoveryMessage = loaded.message, modelDiscoveryIsError = true) }
                return@launch
            }
            val c = (loaded as CredentialVaultBridge.Loaded.Ok).credential
            val effectiveBaseUrl = c.baseUrl.ifBlank { c.provider.defaultBaseUrl }

            val credFields = credentialRepository.getFields(credentialId).orEmpty()
            val credSavedModel = credFields["model"]?.takeIf { it.isNotBlank() }
            val existingModel = _uiState.value.providerConfig.model.takeIf {
                it.isNotBlank() && it != AiProvider.OpenAI.defaultModel
            }
            val effectiveModel = credSavedModel ?: existingModel ?: c.provider.defaultModel

            val updatedConfig = _uiState.value.providerConfig.copy(
                provider = c.provider,
                apiKey = c.apiKey,
                baseUrl = effectiveBaseUrl,
                credentialId = credentialId,
                credentialName = cred.name,
                model = effectiveModel,
            )

            // Only the pointer is stored (toMap leaves the key out); the key stays in the named credential.
            credentialRepository.save(
                id = "ai_provider_config",
                type = "ai_assistant",
                label = "AI Assistant Config",
                fields = updatedConfig.toMap(),
            )

            _uiState.update { state ->
                state.copy(providerConfig = updatedConfig)
            }
            discoverModels(c.provider, effectiveBaseUrl, c.apiKey)
        }
    }

    fun selectModel(model: String) {
        viewModelScope.launch {
            val updated = _uiState.value.providerConfig.copy(model = model)
            credentialRepository.save(
                id = "ai_provider_config",
                type = "ai_assistant",
                label = "AI Assistant Config",
                fields = updated.toMap(),
            )
            val credId = updated.credentialId
            if (!credId.isNullOrBlank()) {
                val credFields = credentialRepository.getFields(credId).orEmpty()
                val credItem = _uiState.value.savedCredentials.find { it.id == credId }
                if (credItem != null) {
                    credentialRepository.save(
                        id = credId,
                        type = credItem.type,
                        label = credItem.name,
                        fields = credFields + ("model" to model),
                    )
                }
            }
            _uiState.update { it.copy(providerConfig = updated) }
        }
    }

    suspend fun getCredentialFields(credentialId: String): Map<String, String> {
        return credentialRepository.getFields(credentialId).orEmpty()
    }

    fun toggleSettingsSheet(show: Boolean, initialTabIndex: Int = 0) {
        _uiState.update {
            it.copy(
                showSettingsSheet = show,
                settingsInitialTabIndex = initialTabIndex,
                modelDiscoveryMessage = if (!show) null else it.modelDiscoveryMessage,
            )
        }
    }

    fun toggleActionMenuSheet(show: Boolean) {
        _uiState.update { it.copy(showActionMenuSheet = show) }
    }

    fun openPreferences() {
        _uiState.update {
            it.copy(
                showActionMenuSheet = false,
                showSettingsSheet = true,
                settingsInitialTabIndex = 3,
            )
        }
    }

    fun openConnectServices() {
        _uiState.update {
            it.copy(
                showActionMenuSheet = false,
                showSettingsSheet = true,
                settingsInitialTabIndex = 0,
            )
        }
    }

    fun attachContextSnippet(label: String, content: String) {
        _uiState.update {
            it.copy(
                attachedContextSnippet = "[$label]\n$content",
                showActionMenuSheet = false,
            )
        }
    }

    fun attachWorkflowAndDiagnosticsContext() {
        val flow = _uiState.value.currentFlow
        val flowText = if (flow != null) FlowSummary.of(flow) else "No workflow is currently open."
        val content = buildString {
            appendLine("Current Workflow Context:")
            appendLine(flowText)
        }
        attachContextSnippet("Workflow Spec & Diagnostics", content)
    }

    fun clearAttachedContext() {
        _uiState.update { it.copy(attachedContextSnippet = null) }
    }

    fun detachFlow() {
        _uiState.update { it.copy(currentFlow = null, activeProposedFlow = null) }
        persistCurrentSession()
    }

    fun clearChat() {
        afterTurnStops {
            _uiState.update {
                it.copy(
                    activeSessionId = UUID.randomUUID().toString(),
                    messages = emptyList(),
                    activeProposedFlow = null,
                )
            }
        }
    }

    private fun initSession(targetFlowId: String?) {
        viewModelScope.launch {
            if (targetFlowId.isNullOrBlank()) {
                _uiState.update { it.copy(messages = emptyList(), currentFlow = null) }
            } else {
                val flow = flowRepository.flow(targetFlowId)
                _uiState.update {
                    it.copy(
                        currentFlow = flow,
                        messages = emptyList(),
                    )
                }
            }
        }
    }

    fun sendMessage(userText: String) {
        val trimmed = userText.trim()
        if (trimmed.isBlank() || _uiState.value.isGenerating) return

        val attached = _uiState.value.attachedContextSnippet
        val fullPrompt = if (!attached.isNullOrBlank()) "$attached\n\n$trimmed" else trimmed

        val userMessage = AiChatMessage(
            sender = MessageSender.User,
            text = fullPrompt,
        )

        val streamingAssistantId = UUID.randomUUID().toString()
        val initialAssistantMessage = AssistantTurnReducer.live(AssistantTurnReducer.start(System.currentTimeMillis()), streamingAssistantId, System.currentTimeMillis())

        val updatedMessages = _uiState.value.messages + userMessage + initialAssistantMessage
        val sessionId = _uiState.value.activeSessionId
        _uiState.update {
            it.copy(
                messages = updatedMessages,
                isGenerating = true,
                attachedContextSnippet = null,
            )
        }
        stopRequested = false

        fun replace(message: AiChatMessage) {
            _uiState.update { state -> state.copy(messages = state.messages.map { if (it.id == streamingAssistantId) message else it }) }
        }

        turnJob = viewModelScope.launch {
            var latest: AiChatMessage = initialAssistantMessage
            var lastSavedAt = 0L
            try {
                saveCurrentSessionSnapshot()
                val base = _uiState.value.currentFlow

                agent.executeTurnStream(
                    prompt = fullPrompt,
                    currentFlow = base,
                    config = _uiState.value.providerConfig,
                    chatHistory = updatedMessages.dropLast(1),
                    messageId = streamingAssistantId,
                    journal = { kind, payload -> aiSessionRepository.appendEvent(sessionId, kind, payload) },
                    preferences = _uiState.value.preferences,
                ).conflate().collect { event ->
                    when (event) {
                        is AgentStreamEvent.Progress -> {
                            latest = event.message
                            replace(event.message)
                            // The partial answer is saved now and then, so a dead process leaves it behind (marked Interrupted next start).
                            val now = System.currentTimeMillis()
                            if (now - lastSavedAt >= SNAPSHOT_EVERY_MS) {
                                lastSavedAt = now
                                saveCurrentSessionSnapshot()
                            }
                        }
                        is AgentStreamEvent.Finished -> {
                            val response = event.finalMessage.let { msg ->
                                if (msg.flowProposal != null) {
                                    val targetBase = base ?: flowRepository.flow(msg.flowProposal.id)
                                    msg.copy(baseUpdatedAt = targetBase?.updatedAt)
                                } else msg
                            }
                            latest = response
                            val targetFlow = base ?: response.flowProposal?.let { flowRepository.flow(it.id) }
                            _uiState.update { state ->
                                state.copy(
                                    currentFlow = state.currentFlow ?: targetFlow,
                                    messages = state.messages.map { if (it.id == streamingAssistantId) response else it },
                                    isGenerating = false,
                                    activeProposedFlow = response.flowProposal,
                                )
                            }
                            saveCurrentSessionSnapshot()
                        }
                        is AgentStreamEvent.Error -> {
                            latest = event.errorMessage
                            _uiState.update { state ->
                                state.copy(
                                    messages = state.messages.map { if (it.id == streamingAssistantId) event.errorMessage else it },
                                    isGenerating = false,
                                )
                            }
                            saveCurrentSessionSnapshot()
                        }
                    }
                }
            } catch (e: CancellationException) {
                // Stop (or the screen going away): keep what was shown, mark how it ended, and write that down even though we are cancelled.
                withContext(NonCancellable) {
                    val status = if (stopRequested) TurnStatus.Stopped else TurnStatus.Interrupted
                    if (latest.status == TurnStatus.Running) {
                        val ended = AssistantTurnReducer.markCut(latest, status)
                        latest = ended
                        replace(ended)
                    }
                    _uiState.update { it.copy(isGenerating = false) }
                    runCatching { aiSessionRepository.appendEvent(sessionId, "turn_ended", TurnJson.obj("status" to status.name.lowercase())) }
                    saveCurrentSessionSnapshot()
                }
                throw e
            } catch (e: Exception) {
                val failed = AssistantTurnReducer.markCut(latest, TurnStatus.Failed).copy(
                    text = (latest.text.takeIf { it.isNotBlank() }?.let { "$it\n\n" }.orEmpty()) + "⚠️ Assistant interrupted: ${e.message ?: "Unknown error"}",
                )
                _uiState.update { state ->
                    state.copy(messages = state.messages.map { if (it.id == streamingAssistantId) failed else it }, isGenerating = false)
                }
                saveCurrentSessionSnapshot()
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    private fun persistCurrentSession() {
        viewModelScope.launch {
            saveCurrentSessionSnapshot()
        }
    }

    private suspend fun saveCurrentSessionSnapshot() {
        val state = _uiState.value
        if (state.messages.isEmpty()) return

        val title = state.messages.firstOrNull { it.sender == MessageSender.User }?.text?.take(36)
            ?: state.currentFlow?.name
            ?: "Conversation"

        val session = AiSession(
            id = state.activeSessionId,
            title = title,
            flowId = state.currentFlow?.id,
            flowName = state.currentFlow?.name,
            messages = state.messages,
            updatedAt = System.currentTimeMillis(),
        )

        aiSessionRepository.saveSession(session)
    }

    /**
     * The person's explicit Apply. Checks the proposal against the catalog again, refuses it when the Flow changed
     * since it was made, saves, and remembers the replaced Flow for [undoLastApply]. A [flow] that is not a pending
     * proposal (the Flow is already what is saved) only calls [onApplied].
     */
    fun applyProposedFlow(flow: Flow, onApplied: (String) -> Unit) {
        viewModelScope.launch {
            val message = _uiState.value.messages.lastOrNull { it.flowProposal == flow }
            if (message == null) {
                onApplied(flow.id)
                return@launch
            }
            val current = flowRepository.flow(flow.id)
            when (val plan = ProposalApply.plan(flow, message.baseUpdatedAt, current, catalog, System.currentTimeMillis())) {
                is ApplyPlan.Ready -> {
                    flowRepository.save(plan.save)
                    val ack = AiChatMessage(
                        sender = MessageSender.Assistant,
                        text = buildString {
                            append("Applied \"${plan.save.name}\". ")
                            append(if (plan.undoTo != null) "Tap **Undo** to put your previous version back." else "It is a new Flow in your list.")
                            plan.warnings.forEach { append("\n\n").append(it) }
                        },
                    )
                    _uiState.update {
                        it.copy(
                            currentFlow = plan.save,
                            activeProposedFlow = null,
                            messages = it.messages + ack,
                            viewMode = AssistantViewMode.Chat,
                            lastApplied = AppliedRevision(message.id, plan.save.id, plan.undoTo, plan.save),
                        )
                    }
                    persistCurrentSession()
                    onApplied(plan.save.id)
                }
                is ApplyPlan.Conflict -> postNotice(plan.message)
                is ApplyPlan.Invalid -> postNotice("I did not apply it, because:\n" + plan.errors.take(5).joinToString("\n") { "- $it" })
            }
        }
    }

    /** Puts back the Flow that the last Apply replaced. Not offered when that Apply created a new Flow. */
    fun undoLastApply() {
        val applied = _uiState.value.lastApplied ?: return
        val before = applied.before ?: return
        viewModelScope.launch {
            val current = flowRepository.flow(applied.flowId)
            if (current == null || current.updatedAt != applied.after.updatedAt) {
                postNotice("The Flow was changed after you applied the proposal, so I did not undo it. Use the canvas to change it back.")
                return@launch
            }
            val restored = before.copy(updatedAt = System.currentTimeMillis())
            flowRepository.save(restored)
            _uiState.update {
                it.copy(
                    currentFlow = restored,
                    lastApplied = null,
                    messages = it.messages + AiChatMessage(sender = MessageSender.Assistant, text = "Undone. \"${restored.name}\" is back to how it was before."),
                )
            }
            persistCurrentSession()
        }
    }

    private fun postNotice(text: String) {
        _uiState.update { it.copy(messages = it.messages + AiChatMessage(sender = MessageSender.Assistant, text = text)) }
        persistCurrentSession()
    }
}
