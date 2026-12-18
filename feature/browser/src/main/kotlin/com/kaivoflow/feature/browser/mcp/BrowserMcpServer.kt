package com.kaivoflow.feature.browser.mcp

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Loopback-only Streamable HTTP transport for group-scoped Browser MCP + OAuth 2.1.
 * Remote exposure is intentionally delegated to the separately managed FRP tunnel.
 */
@Singleton
class BrowserMcpServer @Inject constructor(
    private val access: BrowserMcpAccessStore,
    private val oauthStore: BrowserMcpOAuthStore,
    private val sessions: BrowserMcpSessionRegistry,
) {
    data class Status(val running: Boolean, val port: Int, val enabledGroups: Int, val error: String? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BrowserMcpServer-Lifecycle").apply { isDaemon = true }
    }
    private val connectionSlots = Semaphore(MAX_CONNECTIONS)
    private val activeClients = ConcurrentHashMap.newKeySet<Socket>()
    private val rateWindows = ConcurrentHashMap<String, RateWindow>()
    private val authLimiter = FailureRateLimiter(maxFailures = 20, windowMs = 10 * 60 * 1000L, lockoutMs = 15 * 60 * 1000L)
    private val oauth = BrowserMcpOAuthHandler(oauthStore = oauthStore, verifyMasterToken = access::verify)
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var acceptJob: Job? = null
    private val _status = kotlinx.coroutines.flow.MutableStateFlow(Status(false, PORT, 0))
    val status: kotlinx.coroutines.flow.StateFlow<Status> = _status

    fun start() {
        lifecycleExecutor.execute { startInternal() }
    }

    /** Called from background service IO thread when immediate socket readiness is needed. */
    fun startAndAwait(): Status =
        runCatching { lifecycleExecutor.submit<Status> { startInternal(); _status.value }.get() }
            .getOrElse { Status(false, PORT, access.enabledGroups().size, it.message) }

    fun stop() {
        lifecycleExecutor.execute { stopInternal() }
    }

    fun refresh() = start()

    private fun startInternal() {
        stopInternal()
        val groups = access.enabledGroups()
        if (!access.hasToken) {
            _status.value = Status(false, PORT, groups.size, "Create a Universal BrowserMCP token first.")
            return
        }
        try {
            val server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 16)
            }
            socket = server
            _status.value = Status(true, PORT, groups.size)
            acceptJob = scope.launch {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    if (!connectionSlots.tryAcquire()) {
                        runCatching { client.close() }
                        continue
                    }
                    activeClients += client
                    launch {
                        try { serve(client) }
                        finally { activeClients -= client; connectionSlots.release() }
                    }
                }
            }
        } catch (e: Exception) {
            _status.value = Status(false, PORT, groups.size, e.message ?: "Could not bind local MCP port")
        }
    }

    private fun stopInternal() {
        val old = socket
        socket = null
        runCatching { old?.close() }
        activeClients.toList().forEach { runCatching { it.close() } }
        activeClients.clear()
        rateWindows.clear()
        acceptJob?.cancel()
        acceptJob = null
        _status.value = Status(false, PORT, access.enabledGroups().size)
    }

    private fun serve(client: Socket) {
        client.use { connection ->
            connection.soTimeout = 20_000
            val input = connection.getInputStream()
            val output = connection.getOutputStream()
            fun reply(
                code: Int,
                reason: String,
                body: String = "",
                type: String = "application/json",
                extraHeaders: Map<String, String> = emptyMap(),
            ) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                val headersBuilder = StringBuilder()
                    .append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                    .append("Content-Type: ").append(type).append("\r\n")
                    .append("Content-Length: ").append(bytes.size).append("\r\n")
                    .append("Cache-Control: no-store\r\n")
                    .append("X-Content-Type-Options: nosniff\r\n")
                    .append("Referrer-Policy: no-referrer\r\n")
                    .append("Access-Control-Allow-Origin: *\r\n")
                    .append("Access-Control-Allow-Headers: Authorization, Content-Type, Mcp-Session-Id\r\n")
                    .append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
                extraHeaders.forEach { (k, v) ->
                    headersBuilder.append(k).append(": ").append(v).append("\r\n")
                }
                headersBuilder.append("Connection: close\r\n\r\n")
                output.write(headersBuilder.toString().toByteArray(Charsets.US_ASCII))
                output.write(bytes)
                output.flush()
            }

            val head = readHead(input) ?: return reply(400, "Bad Request")
            val lines = head.split("\r\n")
            val first = lines.firstOrNull()?.split(" ").orEmpty()
            val method = first.getOrNull(0).orEmpty()
            val rawTarget = first.getOrNull(1).orEmpty()
            val path = rawTarget.substringBefore('?')
            val headers = lines.drop(1).mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
            }.toMap()

            if (method == "OPTIONS") return reply(204, "No Content", "", "text/plain")

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyBytes = if (contentLength in 1..MAX_BODY && method == "POST") {
                if (headers.containsKey("transfer-encoding")) return reply(400, "Bad Request", """{"error":"chunked requests are not supported"}""")
                val buf = ByteArray(contentLength)
                var offset = 0
                while (offset < contentLength) {
                    val read = input.read(buf, offset, contentLength - offset)
                    if (read < 0) return reply(400, "Bad Request", """{"error":"incomplete request body"}""")
                    offset += read
                }
                buf
            } else {
                if (contentLength > MAX_BODY) return reply(413, "Payload Too Large", """{"error":"request body limit exceeded"}""")
                ByteArray(0)
            }
            val bodyText = String(bodyBytes, Charsets.UTF_8)

            // Handle OAuth 2.1 discovery, registration, consent, token, and revoke routes first.
            oauth.handle(method, rawTarget, headers, bodyText, connection.inetAddress?.hostAddress ?: "127.0.0.1")?.let { oReply ->
                return reply(oReply.status, oReply.reason, oReply.body, oReply.contentType, oReply.extraHeaders)
            }

            // FRP routes the dedicated public path prefix to this loopback listener; keep the legacy local URL too.
            if (path != "/mcp" && path != "/browser-mcp/mcp") return reply(404, "Not Found", """{"error":"not found"}""")
            val origin = headers["origin"]
            if (origin != null && !isLocalOrigin(origin)) return reply(403, "Forbidden", """{"error":"origin not allowed"}""")

            val bearer = extractToken(headers, rawTarget)
            val callerKey = FailureRateLimiter.clientKey(headers, connection.inetAddress?.hostAddress ?: "127.0.0.1")
            val authorized = access.verify(bearer) || oauthStore.validateAccessToken(bearer) != null
            val waitMs = if (authorized) 0L else authLimiter.retryAfterMs(callerKey)
            if (waitMs > 0L) {
                return reply(
                    429,
                    "Too Many Requests",
                    """{"error":"rate limit exceeded"}""",
                    extraHeaders = mapOf("Retry-After" to ((waitMs + 999L) / 1000L).toString()),
                )
            }
            if (!authorized) {
                if (bearer.isNotEmpty()) authLimiter.recordFailure(callerKey)
                val reqOrigin = BrowserMcpOAuthHandler.getRequestOrigin(headers)
                return reply(
                    401,
                    "Unauthorized",
                    """{"error":"invalid or missing BrowserMCP token"}""",
                    extraHeaders = mapOf(
                        "WWW-Authenticate" to """Bearer resource_metadata="$reqOrigin/browser-mcp/.well-known/oauth-protected-resource"""",
                    ),
                )
            }
            authLimiter.recordSuccess(callerKey)
            if (method != "POST") return reply(405, "Method Not Allowed", """{"error":"POST required"}""")
            if (!allowRequest("universal", GROUP_LIMIT)) return reply(429, "Too Many Requests", """{"error":"request rate limit exceeded"}""")
            if (headers["content-type"]?.substringBefore(';')?.trim()?.lowercase() != "application/json")
                return reply(415, "Unsupported Media Type", """{"error":"application/json required"}""")
            if (bodyBytes.isEmpty()) return reply(411, "Length Required", """{"error":"request body required"}""")

            // Re-check credentials immediately before dispatch.
            if (!access.verify(bearer) && oauthStore.validateAccessToken(bearer) == null) {
                return reply(401, "Unauthorized", """{"error":"BrowserMCP access revoked"}""")
            }
            val protocol = sessions.protocol()
                ?: return reply(503, "Service Unavailable", """{"error":"browser session unavailable"}""")
            val answer = try {
                runBlocking { protocol.handle(bodyText) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Browser MCP request failed", error)
                null
            }
            if (answer == null) reply(202, "Accepted")
            else reply(200, "OK", answer)
        }
    }

    private data class RateWindow(var startedAt: Long, var count: Int)

    private fun allowRequest(key: String, limit: Int): Boolean {
        val now = System.currentTimeMillis()
        val window = rateWindows.compute(key) { _, current ->
            if (current == null || now - current.startedAt >= RATE_WINDOW_MS) RateWindow(now, 1)
            else current.apply { count++ }
        } ?: return false
        if (rateWindows.size > MAX_RATE_KEYS) {
            rateWindows.entries.removeIf { now - it.value.startedAt >= RATE_WINDOW_MS }
        }
        return window.count <= limit
    }

    private fun extractToken(headers: Map<String, String>, rawTarget: String): String {
        val headerToken = headers["authorization"]?.takeIf { it.startsWith("Bearer ", true) }
            ?.substringAfter(' ')?.trim()
        if (!headerToken.isNullOrEmpty()) return headerToken
        val query = rawTarget.substringAfter('?', "")
        if (query.isEmpty()) return ""
        val keys = setOf("access_token", "token", "api_key")
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq)
            if (k in keys) {
                val decoded = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("").trim()
                if (decoded.isNotEmpty()) return decoded
            }
        }
        return ""
    }

    private fun isLocalOrigin(origin: String): Boolean = runCatching {
        val parsed = java.net.URI(origin)
        parsed.scheme in setOf("http", "https") && parsed.host?.lowercase() in setOf("localhost", "127.0.0.1", "[::1]", "::1")
    }.getOrDefault(false)

    private fun readHead(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        var last4 = 0
        while (buffer.size() < MAX_HEAD) {
            val byte = input.read()
            if (byte < 0) return null
            buffer.write(byte)
            last4 = (last4 shl 8) or byte
            if (last4 == 0x0D0A0D0A) return buffer.toString(Charsets.US_ASCII.name()).trimEnd()
        }
        return null
    }

    companion object {
        const val PORT = 5680
        private const val MAX_BODY = 256 * 1024
        private const val MAX_HEAD = 12 * 1024
        private const val MAX_CONNECTIONS = 8
        private const val MAX_RATE_KEYS = 256
        private const val RATE_WINDOW_MS = 60_000L
        private const val GROUP_LIMIT = 120
        private const val INVALID_LIMIT = 30
        private const val TAG = "BrowserMCP"
    }
}
