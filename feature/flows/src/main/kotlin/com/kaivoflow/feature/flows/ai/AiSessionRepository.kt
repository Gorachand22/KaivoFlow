package com.kaivoflow.feature.flows.ai

import android.content.Context
import com.kaivoflow.core.data.AiEvent
import com.kaivoflow.core.data.AiEventLog
import com.kaivoflow.core.data.AtomicFiles
import com.kaivoflow.core.data.JsonCodec
import com.kaivoflow.core.data.SecretValueSource
import com.kaivoflow.core.data.SessionLimits
import com.kaivoflow.core.data.SessionTextCleaner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Represents a saved conversation thread with the AI Assistant.
 * Multi-turn sovereign session & assistant thread persistence.
 */
data class AiSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val flowId: String? = null,
    val flowName: String? = null,
    val messages: List<AiChatMessage> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

interface AiSessionRepository {
    fun observeSessions(): Flow<List<AiSession>>
    suspend fun getSession(id: String): AiSession?
    suspend fun saveSession(session: AiSession)
    suspend fun deleteSession(id: String)
    suspend fun clearAll()

    /** Adds one redacted, size-capped entry to the durable event log of [sessionId] (for replay). No-op where no log is wired. */
    suspend fun appendEvent(sessionId: String, kind: String, payload: String) {}

    /** The stored events of [sessionId] after [afterSeq], oldest first. */
    suspend fun replayEvents(sessionId: String, afterSeq: Int = 0, limit: Int = 500): List<AiEvent> = emptyList()
}

@Singleton
class FileAiSessionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: SecretValueSource,
    private val eventLog: AiEventLog,
) : AiSessionRepository {

    private val limits = SessionLimits()

    private val io: CoroutineDispatcher = Dispatchers.IO
    private val mutex = Mutex()

    private val sessionsDir: File
        get() = context.filesDir.resolve("ai_sessions").apply { mkdirs() }

    private val _sessionsFlow = MutableStateFlow<List<AiSession>>(emptyList())

    init {
        loadFromDisk()
    }

    override fun observeSessions(): Flow<List<AiSession>> = _sessionsFlow.asStateFlow()

    override suspend fun getSession(id: String): AiSession? = withContext(io) {
        mutex.withLock {
            _sessionsFlow.value.firstOrNull { it.id == id } ?: loadSessionFile(id)
        }
    }

    override suspend fun saveSession(session: AiSession): Unit = withContext(io) {
        mutex.withLock {
            val cleaner = SessionTextCleaner(runCatching { secrets.values() }.getOrDefault(emptyList()), limits)
            var updated = sanitize(session.copy(updatedAt = System.currentTimeMillis()), cleaner)
            // Keep the file under the byte cap by dropping the oldest messages; the newest turns matter most.
            var text = serializeSession(updated)
            while (text.toByteArray(Charsets.UTF_8).size > limits.maxFileBytes && updated.messages.size > 2) {
                updated = updated.copy(messages = updated.messages.drop(maxOf(1, updated.messages.size / 10)))
                text = serializeSession(updated)
            }
            // Atomic: temp file, fsync, rename. A kill mid-save leaves the previous version of the file intact.
            AtomicFiles.write(sessionsDir.resolve("${updated.id}.json"), text)

            val current = _sessionsFlow.value.toMutableList()
            val index = current.indexOfFirst { it.id == updated.id }
            if (index >= 0) current[index] = updated else current.add(0, updated)
            current.sortByDescending { it.updatedAt }
            while (current.size > limits.maxSessions) {
                val oldest = current.removeAt(current.lastIndex)
                sessionsDir.resolve("${oldest.id}.json").delete()
            }
            _sessionsFlow.value = current
        }
    }

    private fun sanitize(s: AiSession, c: SessionTextCleaner): AiSession = s.copy(
        title = c.title(s.title),
        messages = c.window(s.messages).map { m ->
            m.copy(
                text = c.message(m.text),
                toolCalls = c.toolCalls(m.toolCalls).map { t -> t.copy(description = c.message(t.description)) },
            )
        },
    )

    override suspend fun appendEvent(sessionId: String, kind: String, payload: String) {
        runCatching { eventLog.append(sessionId, kind, payload) }
    }

    override suspend fun replayEvents(sessionId: String, afterSeq: Int, limit: Int): List<AiEvent> =
        runCatching { eventLog.replay(sessionId, afterSeq, limit) }.getOrDefault(emptyList())

    override suspend fun deleteSession(id: String): Unit = withContext(io) {
        mutex.withLock {
            sessionsDir.resolve("$id.json").delete()
            sessionsDir.resolve("$id.json.tmp").delete()
            _sessionsFlow.value = _sessionsFlow.value.filterNot { it.id == id }
        }
        runCatching { eventLog.deleteSession(id) }
    }

    override suspend fun clearAll(): Unit = withContext(io) {
        mutex.withLock {
            sessionsDir.listFiles()?.forEach { it.delete() }
            _sessionsFlow.value = emptyList()
        }
    }

    private fun loadFromDisk() {
        val files = sessionsDir.listFiles { _, name -> name.endsWith(".json") && !name.endsWith(".tmp") } ?: emptyArray()
        val list = files.mapNotNull { file ->
            runCatching { deserializeSession(file.readText()) }.getOrNull()
        }.sortedByDescending { it.updatedAt }
        _sessionsFlow.value = list
    }

    private fun loadSessionFile(id: String): AiSession? {
        val file = sessionsDir.resolve("$id.json")
        if (!file.exists()) return null
        return runCatching { deserializeSession(file.readText()) }.getOrNull()
    }

    private fun serializeSession(session: AiSession): String {
        val root = JSONObject()
        root.put("id", session.id)
        root.put("title", session.title)
        root.put("flowId", session.flowId ?: JSONObject.NULL)
        root.put("flowName", session.flowName ?: JSONObject.NULL)
        root.put("createdAt", session.createdAt)
        root.put("updatedAt", session.updatedAt)

        val msgsArray = JSONArray()
        session.messages.forEach { msg ->
            val mObj = JSONObject()
            mObj.put("id", msg.id)
            mObj.put("sender", msg.sender.name)
            mObj.put("text", msg.text)
            mObj.put("timestamp", msg.timestamp)
            if (msg.status != TurnStatus.Completed) mObj.put("status", msg.status.name)

            if (msg.toolCalls.isNotEmpty()) {
                val toolsArr = JSONArray()
                msg.toolCalls.forEach { tc ->
                    val tObj = JSONObject()
                    tObj.put("toolName", tc.toolName)
                    tObj.put("description", tc.description)
                    tObj.put("isSuccess", tc.isSuccess)
                    toolsArr.put(tObj)
                }
                mObj.put("toolCalls", toolsArr)
            }

            if (msg.flowProposal != null) {
                mObj.put("flowProposal", JsonCodec.encodeFlow(msg.flowProposal))
            }

            if (msg.thought != null) {
                val thoughtObj = JSONObject()
                thoughtObj.put("durationSec", msg.thought.durationSec)
                thoughtObj.put("reasoningText", msg.thought.reasoningText ?: JSONObject.NULL)
                val stepsArr = JSONArray()
                msg.thought.steps.forEach { s ->
                    val sObj = JSONObject()
                    sObj.put("id", s.id)
                    sObj.put("label", s.label)
                    sObj.put("inputJson", s.inputJson ?: JSONObject.NULL)
                    sObj.put("resultJson", s.resultJson ?: JSONObject.NULL)
                    sObj.put("isSuccess", s.isSuccess)
                    sObj.put("durationMs", s.durationMs ?: JSONObject.NULL)
                    sObj.put("subAgentId", s.subAgentId ?: JSONObject.NULL)
                    sObj.put("subAgentRole", s.subAgentRole ?: JSONObject.NULL)
                    sObj.put("subAgentStatus", s.subAgentStatus ?: JSONObject.NULL)
                    sObj.put("subTaskName", s.subTaskName ?: JSONObject.NULL)
                    if (s.subLog.isNotEmpty()) {
                        val logArr = JSONArray()
                        s.subLog.forEach { entry ->
                            logArr.put(
                                JSONObject()
                                    .put("id", entry.id)
                                    .put("kind", entry.kind.name)
                                    .put("label", entry.label)
                                    .put("ok", entry.ok)
                                    .put("durationMs", entry.durationMs ?: JSONObject.NULL)
                                    .put("detail", entry.detail ?: JSONObject.NULL),
                            )
                        }
                        sObj.put("subLog", logArr)
                    }
                    stepsArr.put(sObj)
                }
                thoughtObj.put("steps", stepsArr)
                mObj.put("thought", thoughtObj)
            }

            if (msg.questions != null) {
                val qArr = JSONArray()
                msg.questions.forEach { q ->
                    val qObj = JSONObject()
                    qObj.put("id", q.id)
                    qObj.put("question", q.question)
                    qObj.put("type", q.type)
                    val optArr = JSONArray()
                    q.options.forEach { optArr.put(it) }
                    qObj.put("options", optArr)
                    qArr.put(qObj)
                }
                mObj.put("questions", qArr)
                if (msg.questionsIntro != null) {
                    mObj.put("questionsIntro", msg.questionsIntro)
                }
            }

            msgsArray.put(mObj)
        }
        root.put("messages", msgsArray)

        return root.toString(2)
    }

    private fun deserializeSession(raw: String): AiSession {
        // The session is the FIRST complete JSON object in the file. Files written by old builds can carry leftover bytes after
        // it; reading from the "}{" seam picked up a single chat message instead and showed it as an empty "Conversation".
        val root = JSONTokener(raw).nextValue() as? JSONObject ?: error("not a session object")
        require(root.has("id") && root.has("messages")) { "not a session object" }
        val id = root.optString("id", UUID.randomUUID().toString())
        val title = root.optString("title", "Conversation")
        val flowId = if (root.has("flowId") && !root.isNull("flowId")) root.getString("flowId") else null
        val flowName = if (root.has("flowName") && !root.isNull("flowName")) root.getString("flowName") else null
        val createdAt = root.optLong("createdAt", System.currentTimeMillis())
        val updatedAt = root.optLong("updatedAt", System.currentTimeMillis())

        val msgs = mutableListOf<AiChatMessage>()
        val msgsArray = root.optJSONArray("messages")
        if (msgsArray != null) {
            for (i in 0 until msgsArray.length()) {
                val mObj = msgsArray.optJSONObject(i) ?: continue
                val senderName = mObj.optString("sender", "Assistant")
                val sender = if (senderName == "User") MessageSender.User else MessageSender.Assistant
                val text = mObj.optString("text", "")
                val timestamp = mObj.optLong("timestamp", System.currentTimeMillis())
                val mId = mObj.optString("id", UUID.randomUUID().toString())

                val tools = mutableListOf<ToolExecution>()
                val toolsArr = mObj.optJSONArray("toolCalls")
                if (toolsArr != null) {
                    for (j in 0 until toolsArr.length()) {
                        val tObj = toolsArr.optJSONObject(j) ?: continue
                        tools.add(
                            ToolExecution(
                                toolName = tObj.optString("toolName", "tool"),
                                description = tObj.optString("description", ""),
                                isSuccess = tObj.optBoolean("isSuccess", true),
                            )
                        )
                    }
                }

                val flowProposal = if (mObj.has("flowProposal") && !mObj.isNull("flowProposal")) {
                    runCatching { JsonCodec.decodeFlow(mObj.getString("flowProposal")) }.getOrNull()
                } else null

                val thought = if (mObj.has("thought") && !mObj.isNull("thought")) {
                    runCatching {
                        val tObj = mObj.getJSONObject("thought")
                        val stepsList = mutableListOf<AiActivityStep>()
                        val sArr = tObj.optJSONArray("steps")
                        if (sArr != null) {
                            for (k in 0 until sArr.length()) {
                                val stepJson = sArr.optJSONObject(k) ?: continue
                                stepsList.add(
                                    AiActivityStep(
                                        id = stepJson.optString("id", UUID.randomUUID().toString()),
                                        label = stepJson.optString("label", ""),
                                        inputJson = if (stepJson.has("inputJson") && !stepJson.isNull("inputJson")) stepJson.getString("inputJson") else null,
                                        resultJson = if (stepJson.has("resultJson") && !stepJson.isNull("resultJson")) stepJson.getString("resultJson") else null,
                                        isSuccess = stepJson.optBoolean("isSuccess", true),
                                        durationMs = if (stepJson.has("durationMs") && !stepJson.isNull("durationMs")) stepJson.getLong("durationMs") else null,
                                        subAgentId = if (stepJson.has("subAgentId") && !stepJson.isNull("subAgentId")) stepJson.getString("subAgentId") else null,
                                        subAgentRole = if (stepJson.has("subAgentRole") && !stepJson.isNull("subAgentRole")) stepJson.getString("subAgentRole") else null,
                                        subAgentStatus = if (stepJson.has("subAgentStatus") && !stepJson.isNull("subAgentStatus")) stepJson.getString("subAgentStatus") else null,
                                        subTaskName = if (stepJson.has("subTaskName") && !stepJson.isNull("subTaskName")) stepJson.getString("subTaskName") else null,
                                        subLog = stepJson.optJSONArray("subLog")?.let { arr ->
                                            (0 until arr.length()).mapNotNull { i ->
                                                val e = arr.optJSONObject(i) ?: return@mapNotNull null
                                                SubAgentLogEntry(
                                                    id = e.optString("id", UUID.randomUUID().toString()),
                                                    kind = runCatching { SubAgentLogEntry.Kind.valueOf(e.optString("kind")) }.getOrDefault(SubAgentLogEntry.Kind.Tool),
                                                    label = e.optString("label", ""),
                                                    ok = e.optBoolean("ok", true),
                                                    durationMs = if (e.has("durationMs") && !e.isNull("durationMs")) e.getLong("durationMs") else null,
                                                    detail = if (e.has("detail") && !e.isNull("detail")) e.getString("detail") else null,
                                                )
                                            }
                                        }.orEmpty(),
                                    )
                                )
                            }
                        }
                        AiThoughtTrace(
                            durationSec = tObj.optInt("durationSec", 0),
                            reasoningText = if (tObj.has("reasoningText") && !tObj.isNull("reasoningText")) tObj.getString("reasoningText") else null,
                            steps = stepsList,
                            isActive = false,
                            currentActivity = null,
                        )
                    }.getOrNull()
                } else null

                val questions = if (mObj.has("questions") && !mObj.isNull("questions")) {
                    runCatching {
                        val qArr = mObj.getJSONArray("questions")
                        val qList = mutableListOf<com.kaivoflow.core.ai.flowedit.PlannerQuestion>()
                        for (k in 0 until qArr.length()) {
                            val qObj = qArr.optJSONObject(k) ?: continue
                            val optArr = qObj.optJSONArray("options")
                            val opts = mutableListOf<String>()
                            if (optArr != null) {
                                for (o in 0 until optArr.length()) {
                                    opts.add(optArr.optString(o, ""))
                                }
                            }
                            qList.add(
                                com.kaivoflow.core.ai.flowedit.PlannerQuestion(
                                    id = qObj.optString("id", java.util.UUID.randomUUID().toString()),
                                    question = qObj.optString("question", ""),
                                    type = qObj.optString("type", "single"),
                                    options = opts,
                                )
                            )
                        }
                        qList
                    }.getOrNull()
                } else null
                val questionsIntro = if (mObj.has("questionsIntro") && !mObj.isNull("questionsIntro")) mObj.getString("questionsIntro") else null

                msgs.add(
                    AiChatMessage(
                        id = mId,
                        sender = sender,
                        text = text,
                        flowProposal = flowProposal,
                        toolCalls = tools,
                        thought = thought,
                        questions = questions,
                        questionsIntro = questionsIntro,
                        timestamp = timestamp,
                        status = runCatching { TurnStatus.valueOf(mObj.optString("status", TurnStatus.Completed.name)) }.getOrDefault(TurnStatus.Completed),
                    )
                )
            }
        }

        return AiSession(
            id = id,
            title = title,
            flowId = flowId,
            flowName = flowName,
            messages = msgs,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }
}
