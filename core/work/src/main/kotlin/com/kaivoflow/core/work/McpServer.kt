package com.kaivoflow.core.work

import android.content.Context
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.engine.ExecutionMode
import com.kaivoflow.core.engine.mcp.McpHost
import com.kaivoflow.core.engine.mcp.McpProtocol
import com.kaivoflow.core.engine.mcp.McpRunResult
import com.kaivoflow.core.engine.mcp.McpWorkflow
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.RunTrigger
import com.kaivoflow.core.model.StepRunStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/** The person's MCP choices: on or off, phone-only or the local network, the access token, and which workflows are visible. */
@Singleton
class McpSettingsStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("kaivo_mcp", Context.MODE_PRIVATE)

    data class Settings(val enabled: Boolean, val lanAccess: Boolean, val token: String, val exposed: Set<String>)

    private val _state = MutableStateFlow(read())
    val state: StateFlow<Settings> = _state.asStateFlow()

    private fun read() = Settings(
        enabled = prefs.getBoolean("enabled", false),
        lanAccess = prefs.getBoolean("lan", false),
        token = prefs.getString("token", null) ?: newToken().also { prefs.edit().putString("token", it).apply() },
        exposed = prefs.getStringSet("exposed", emptySet()).orEmpty().toSet(),
    )

    fun setEnabled(on: Boolean) = save { putBoolean("enabled", on) }
    fun setLanAccess(on: Boolean) = save { putBoolean("lan", on) }
    fun regenerateToken() = save { putString("token", newToken()) }
    fun setExposed(flowId: String, on: Boolean) {
        val next = if (on) _state.value.exposed + flowId else _state.value.exposed - flowId
        save { putStringSet("exposed", next) }
    }

    private fun save(edit: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(edit).apply()
        _state.value = read()
    }

    private fun newToken(): String = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
}

/**
 * KaivoFlow's instance-level MCP server: lets MCP clients (Claude, Cursor, Lovable and other AI tools) find and run the
 * workflows the person made available, like n8n's instance MCP server, but on the phone.
 *
 * Safety, in order: off until the person turns it on; only workflows switched on one by one are visible; every request needs
 * the bearer token; phone-only (loopback) unless the person allows the local network; a browser page cannot reach it (requests
 * with a foreign Origin are refused, which stops DNS-rebinding); bodies are capped; a run has a time limit.
 */
@Singleton
class McpServer @Inject constructor(
    private val settings: McpSettingsStore,
    private val flows: FlowRepository,
    private val engine: FlowEngine,
) {
    data class Status(val running: Boolean, val port: Int, val lan: Boolean, val error: String?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val _status = MutableStateFlow(Status(false, PORT, false, null))
    val status: StateFlow<Status> = _status.asStateFlow()

    private val host = object : McpHost {
        override suspend fun workflows(): List<McpWorkflow> {
            val exposed = settings.state.value.exposed
            return exposed.mapNotNull { id -> flows.flow(id) }.map { f ->
                McpWorkflow(
                    id = f.id,
                    name = f.name,
                    description = "Starts with \"" + (f.steps.firstOrNull { it.isTrigger }?.name ?: "a manual run") + "\", ${f.steps.size} steps: " +
                        f.steps.filter { !it.isTrigger }.take(6).joinToString(" -> ") { it.name },
                    trigger = f.steps.firstOrNull { it.isTrigger }?.type ?: "manual",
                    steps = f.steps.map { "${it.name} (${it.type})" },
                )
            }
        }

        override suspend fun execute(workflowId: String, inputs: Map<String, Any?>): McpRunResult {
            if (workflowId !in settings.state.value.exposed) return McpRunResult("Refused", null, emptyList(), "not available", null)
            val flow = flows.flow(workflowId) ?: return McpRunResult("NotFound", null, emptyList(), "workflow not found", null)
            val trigger = RunTrigger(kind = "mcp", items = persistentListOf(FlowData(json = inputs)))
            val record = withTimeoutOrNull(RUN_TIMEOUT_MS) { engine.run(flow, trigger, ExecutionMode.Production) }
                ?: return McpRunResult("Timeout", null, emptyList(), "the workflow did not finish within ${RUN_TIMEOUT_MS / 1000}s", null)
            val last = record.stepRuns.lastOrNull { it.status == StepRunStatus.Succeeded && it.output.isNotEmpty() }
            return McpRunResult(record.status.name, record.id, last?.output?.take(20)?.map { it.json }.orEmpty(), record.error, record.durationMs)
        }
    }
    private val protocol = McpProtocol(host)

    /** Starts, restarts or stops the server to match the saved settings. */
    @Synchronized
    fun apply() {
        stop()
        val s = settings.state.value
        if (!s.enabled) { _status.value = Status(false, PORT, s.lanAccess, null); return }
        try {
            val bindTo = if (s.lanAccess) InetAddress.getByName("0.0.0.0") else InetAddress.getLoopbackAddress()
            val server = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(bindTo, PORT)) }
            socket = server
            _status.value = Status(true, PORT, s.lanAccess, null)
            acceptJob = scope.launch {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    launch { serve(client) }
                }
            }
        } catch (e: Exception) {
            _status.value = Status(false, PORT, s.lanAccess, e.message ?: "could not start")
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel(); acceptJob = null
        runCatching { socket?.close() }; socket = null
        _status.value = _status.value.copy(running = false)
    }

    private fun serve(client: Socket) {
        client.use { c ->
            c.soTimeout = 15_000
            val input = c.getInputStream()
            val out = c.getOutputStream()
            fun reply(code: Int, reason: String, body: String = "", type: String = "application/json") {
                val bytes = body.toByteArray(Charsets.UTF_8)
                out.write(("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                out.write(bytes); out.flush()
            }
            val head = readHead(input) ?: return reply(400, "Bad Request")
            val lines = head.split("\r\n")
            val (method, path) = lines.first().split(" ").let { it.getOrNull(0).orEmpty() to it.getOrNull(1).orEmpty() }
            val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
            if (path.substringBefore('?') != "/mcp") return reply(404, "Not Found", """{"error":"not found"}""")
            // A web page in a browser must never drive this server (DNS rebinding): only local origins are accepted.
            headers["origin"]?.let { o -> if (!o.startsWith("http://localhost") && !o.startsWith("http://127.0.0.1")) return reply(403, "Forbidden", """{"error":"origin not allowed"}""") }
            val token = headers["authorization"]?.removePrefix("Bearer ")?.trim().orEmpty()
            if (!sameSecret(token, settings.state.value.token)) return reply(401, "Unauthorized", """{"error":"missing or wrong bearer token"}""")
            if (method == "GET") return reply(405, "Method Not Allowed", """{"error":"use POST"}""")
            if (method != "POST") return reply(405, "Method Not Allowed")
            val length = headers["content-length"]?.toIntOrNull() ?: return reply(411, "Length Required")
            if (length > MAX_BODY) return reply(413, "Payload Too Large")
            val body = ByteArray(length).also { buf -> var read = 0; while (read < length) { val n = input.read(buf, read, length - read); if (n < 0) break; read += n } }
            val answer = try {
                runBlocking { protocol.handle(String(body, Charsets.UTF_8)) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (answer == null) reply(202, "Accepted") else reply(200, "OK", answer)
        }
    }

    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (buf.size() < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return buf.toString(Charsets.US_ASCII.name()).trimEnd()
        }
        return null
    }

    private fun sameSecret(a: String, b: String): Boolean = a.isNotEmpty() && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        const val PORT = 5679
        private const val MAX_BODY = 256 * 1024
        private const val MAX_HEAD = 16 * 1024
        private const val RUN_TIMEOUT_MS = 120_000L
    }
}
