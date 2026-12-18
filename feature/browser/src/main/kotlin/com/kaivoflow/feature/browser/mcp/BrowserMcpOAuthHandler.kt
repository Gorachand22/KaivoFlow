package com.kaivoflow.feature.browser.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * OAuth 2.1 authorization server for KaivoFlow BrowserMCP (ChatGPT, Claude, etc.),
 * modeled after AI MCP Bridge's OAuth 2.1 + PKCE S256 + Dynamic Client Registration flow.
 *
 * All public routes live under `/browser-mcp/` so the existing Windows `/mcp` bridge
 * on the same FRP domain is never shadowed or disturbed.
 */
class BrowserMcpOAuthHandler(
    private val oauthStore: BrowserMcpOAuthStore,
    private val verifyMasterToken: (String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class HttpReply(
        val status: Int,
        val reason: String,
        val contentType: String = "application/json",
        val body: String = "",
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private data class AuthCodeEntry(
        val clientId: String,
        val redirectUri: String,
        val codeChallenge: String,
        val scope: String,
        val expiresAt: Long,
    )

    private val random = SecureRandom()
    private val authCodes = ConcurrentHashMap<String, AuthCodeEntry>()
    private val consentLimiter = FailureRateLimiter(maxFailures = 8, windowMs = 10 * 60 * 1000L, lockoutMs = 15 * 60 * 1000L, clock = clock)
    private val registerLimiter = FailureRateLimiter(maxFailures = 30, windowMs = 60 * 60 * 1000L, lockoutMs = 60 * 60 * 1000L, clock = clock)
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Handles OAuth discovery, registration, consent, token exchange, and revocation.
     * Returns null if [path] is not an OAuth route.
     */
    fun handle(
        method: String,
        rawPath: String,
        headers: Map<String, String>,
        body: String,
        remoteAddress: String = "127.0.0.1",
    ): HttpReply? {
        val uri = runCatching { URI("http://localhost$rawPath") }.getOrNull() ?: return null
        val pathname = uri.path ?: return null
        val origin = getRequestOrigin(headers)
        val prefix = if (pathname.startsWith("/browser-mcp/")) "/browser-mcp" else ""
        val subPath = if (prefix.isNotEmpty()) pathname.removePrefix(prefix) else pathname

        if (subPath == "/.well-known/oauth-protected-resource" ||
            subPath == "/.well-known/oauth-protected-resource/mcp" ||
            subPath == "/.well-known/oauth-protected-resource/browser-mcp/mcp"
        ) {
            if (method != "GET") return methodNotAllowed()
            val resource = "$origin/browser-mcp/mcp"
            val authServer = "$origin/browser-mcp"
            val payload = buildJsonObject {
                put("resource", resource)
                put("authorization_servers", buildJsonArray { add(JsonPrimitive(authServer)) })
                put("bearer_methods_supported", buildJsonArray { add(JsonPrimitive("header")) })
                put("scopes_supported", buildJsonArray { add(JsonPrimitive(SUPPORTED_SCOPE)) })
            }
            return jsonReply(200, "OK", payload)
        }

        if (subPath == "/.well-known/oauth-authorization-server" ||
            subPath == "/.well-known/oauth-authorization-server/mcp" ||
            subPath == "/.well-known/oauth-authorization-server/browser-mcp" ||
            subPath == "/.well-known/oauth-authorization-server/browser-mcp/mcp" ||
            subPath == "/.well-known/openid-configuration" ||
            subPath == "/.well-known/openid-configuration/mcp"
        ) {
            if (method != "GET") return methodNotAllowed()
            val base = "$origin/browser-mcp"
            val payload = buildJsonObject {
                put("issuer", base)
                put("authorization_endpoint", "$base/oauth/authorize")
                put("token_endpoint", "$base/oauth/token")
                put("registration_endpoint", "$base/oauth/register")
                put("revocation_endpoint", "$base/oauth/revoke")
                put("response_types_supported", buildJsonArray { add(JsonPrimitive("code")) })
                put("grant_types_supported", buildJsonArray { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) })
                put("code_challenge_methods_supported", buildJsonArray { add(JsonPrimitive("S256")) })
                put("token_endpoint_auth_methods_supported", buildJsonArray {
                    add(JsonPrimitive("none"))
                    add(JsonPrimitive("client_secret_post"))
                    add(JsonPrimitive("client_secret_basic"))
                })
                put("scopes_supported", buildJsonArray { add(JsonPrimitive(SUPPORTED_SCOPE)) })
            }
            return jsonReply(200, "OK", payload)
        }

        return when (subPath) {
            "/oauth/register" -> if (method != "POST") methodNotAllowed() else handleRegister(headers, body, remoteAddress)
            "/oauth/authorize" -> when (method) {
                "GET" -> handleAuthorizeGet(uri.rawQuery.orEmpty(), prefix)
                "POST" -> handleAuthorizePost(headers, body, prefix, remoteAddress)
                else -> methodNotAllowed()
            }
            "/oauth/token" -> if (method != "POST") methodNotAllowed() else handleToken(headers, body)
            "/oauth/revoke" -> if (method != "POST") methodNotAllowed() else handleRevoke(headers, body)
            else -> null
        }
    }

    private fun handleRegister(headers: Map<String, String>, body: String, remoteAddress: String): HttpReply {
        val key = FailureRateLimiter.clientKey(headers, remoteAddress)
        if (registerLimiter.retryAfterMs(key) > 0L) {
            return jsonReply(429, "Too Many Requests", errorJson("slow_down", "Too many registrations."))
        }
        registerLimiter.recordFailure(key)

        val parsed = runCatching {
            if (body.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(body).jsonObject
        }.getOrNull() ?: return jsonReply(400, "Bad Request", errorJson("invalid_client_metadata", "Malformed JSON body"))

        val rawUris = (parsed["redirect_uris"] as? JsonArray)?.mapNotNull {
            runCatching { it.jsonPrimitive.content }.getOrNull()
        }.orEmpty()
        val redirectUris = rawUris.filter(::isValidRedirectUri).take(10)
        if (redirectUris.isEmpty()) {
            return jsonReply(
                400,
                "Bad Request",
                errorJson("invalid_redirect_uri", "At least one https (or loopback http) redirect_uri is required."),
            )
        }

        val rawMethod = runCatching { parsed["token_endpoint_auth_method"]?.jsonPrimitive?.content }.getOrNull()
        val authMethod = BrowserMcpOAuthStore.ClientAuthMethod.fromWire(rawMethod)
        val clientName = runCatching { parsed["client_name"]?.jsonPrimitive?.content }.getOrNull()
        val (client, clientSecret) = runCatching {
            oauthStore.registerClient(clientName, redirectUris, authMethod)
        }.getOrElse {
            return jsonReply(429, "Too Many Requests", errorJson("invalid_client_metadata", it.message ?: "Registration limit reached"))
        }

        val payload = buildJsonObject {
            put("client_id", client.clientId)
            if (clientSecret != null) put("client_secret", clientSecret)
            put("client_id_issued_at", client.createdAt / 1000L)
            put("client_secret_expires_at", 0)
            put("redirect_uris", buildJsonArray { client.redirectUris.forEach { add(JsonPrimitive(it)) } })
            if (client.clientName != null) put("client_name", client.clientName)
            put("token_endpoint_auth_method", client.authMethod.wireName)
            put("grant_types", buildJsonArray { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) })
            put("response_types", buildJsonArray { add(JsonPrimitive("code")) })
            put("scope", SUPPORTED_SCOPE)
        }
        return jsonReply(201, "Created", payload)
    }

    private fun validateAuthorizeParams(params: Map<String, String>): Result<BrowserMcpOAuthStore.OAuthClient> {
        val client = oauthStore.getClient(params["client_id"].orEmpty())
            ?: return Result.failure(IllegalArgumentException("Unknown client_id. Remove and re-add the connector in your AI app."))
        val redirectUri = params["redirect_uri"].orEmpty()
        if (redirectUri !in client.redirectUris) {
            return Result.failure(IllegalArgumentException("redirect_uri does not match the URIs registered for this client."))
        }
        if (params["code_challenge"].isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("PKCE code_challenge is required."))
        }
        val method = params["code_challenge_method"].orEmpty().ifBlank { "S256" }
        if (method != "S256") {
            return Result.failure(IllegalArgumentException("Only the S256 code_challenge_method is supported."))
        }
        return Result.success(client)
    }

    private fun handleAuthorizeGet(rawQuery: String, prefix: String): HttpReply {
        val params = parseForm(rawQuery)
        if (params["response_type"] != "code") {
            return htmlReply(400, "Bad Request", renderErrorPage("Unsupported response_type. Expected 'code'."))
        }
        val client = validateAuthorizeParams(params).getOrElse {
            return htmlReply(400, "Bad Request", renderErrorPage(it.message ?: "Invalid authorization request."))
        }
        return htmlReply(200, "OK", renderAuthorizePage(client, params, actionPrefix = prefix, error = null))
    }

    private fun handleAuthorizePost(
        headers: Map<String, String>,
        body: String,
        prefix: String,
        remoteAddress: String,
    ): HttpReply {
        val params = parseForm(body)
        val client = validateAuthorizeParams(params).getOrElse {
            return htmlReply(400, "Bad Request", renderErrorPage(it.message ?: "Invalid form submission."))
        }
        val redirectUri = params["redirect_uri"].orEmpty()
        val state = params["state"].orEmpty()

        if ((params["action"] ?: "authorize") == "deny") {
            return redirectReply(withParams(redirectUri, mapOf("error" to "access_denied", "state" to state)))
        }

        val key = FailureRateLimiter.clientKey(headers, remoteAddress)
        val tokenOk = verifyMasterToken(params["token"].orEmpty().trim())
        val wait = if (tokenOk) 0L else consentLimiter.retryAfterMs(key)
        if (wait > 0L) {
            val mins = ((wait + 59_999L) / 60_000L).coerceAtLeast(1L)
            return htmlReply(
                429,
                "Too Many Requests",
                renderAuthorizePage(client, params, actionPrefix = prefix, error = "Too many failed attempts. Try again in $mins minute(s)."),
            )
        }
        if (!tokenOk) {
            consentLimiter.recordFailure(key)
            return htmlReply(
                403,
                "Forbidden",
                renderAuthorizePage(client, params, actionPrefix = prefix, error = "Invalid BrowserMCP universal token. Copy it from KaivoFlow Plugins and try again."),
            )
        }
        consentLimiter.recordSuccess(key)

        pruneCodes()
        val code = "bmcp_code_${randomBase64Url(24)}"
        authCodes[code] = AuthCodeEntry(
            clientId = client.clientId,
            redirectUri = redirectUri,
            codeChallenge = params["code_challenge"].orEmpty(),
            scope = SUPPORTED_SCOPE,
            expiresAt = clock() + AUTH_CODE_TTL_MS,
        )
        return redirectReply(withParams(redirectUri, mapOf("code" to code, "state" to state)))
    }

    private fun handleToken(headers: Map<String, String>, body: String): HttpReply {
        val params = parseFormOrJson(headers, body)
            ?: return jsonReply(400, "Bad Request", errorJson("invalid_request", "Malformed token request"))
        val (clientId, clientSecret) = extractClientCredentials(headers, params)
        return when (params["grant_type"]) {
            "authorization_code" -> {
                val code = params["code"].orEmpty()
                val entry = authCodes.remove(code)
                if (entry == null || entry.expiresAt < clock()) {
                    return jsonReply(400, "Bad Request", errorJson("invalid_grant", "Invalid or expired authorization code"))
                }
                val reqRedirect = params["redirect_uri"].takeUnless { it.isNullOrEmpty() } ?: entry.redirectUri
                if (reqRedirect != entry.redirectUri) {
                    return jsonReply(400, "Bad Request", errorJson("invalid_grant", "redirect_uri mismatch"))
                }
                if (clientId != null && clientId != entry.clientId) {
                    return jsonReply(400, "Bad Request", errorJson("invalid_grant", "client_id mismatch"))
                }
                val client = oauthStore.getClient(entry.clientId)
                if (client == null || !oauthStore.verifyClientSecret(client, clientSecret)) {
                    return jsonReply(401, "Unauthorized", errorJson("invalid_client", "Client authentication failed"))
                }
                if (!verifyPkceS256(params["code_verifier"].orEmpty(), entry.codeChallenge)) {
                    return jsonReply(400, "Bad Request", errorJson("invalid_grant", "PKCE verification failed"))
                }
                val issued = oauthStore.issueTokens(client.clientId, entry.scope)
                tokenReply(issued)
            }
            "refresh_token" -> {
                val refreshToken = params["refresh_token"].orEmpty()
                if (clientId != null) {
                    val client = oauthStore.getClient(clientId)
                    if (client == null || !oauthStore.verifyClientSecret(client, clientSecret)) {
                        return jsonReply(401, "Unauthorized", errorJson("invalid_client", "Client authentication failed"))
                    }
                }
                val issued = oauthStore.refresh(refreshToken, clientId)
                    ?: return jsonReply(400, "Bad Request", errorJson("invalid_grant", "Invalid or expired refresh token"))
                tokenReply(issued)
            }
            else -> jsonReply(400, "Bad Request", errorJson("unsupported_grant_type", "Unsupported grant_type"))
        }
    }

    private fun handleRevoke(headers: Map<String, String>, body: String): HttpReply {
        val params = parseFormOrJson(headers, body) ?: emptyMap()
        val token = params["token"].orEmpty()
        oauthStore.validateAccessToken(token)?.let { principal ->
            oauthStore.revokeClient(principal.clientId)
        }
        return HttpReply(200, "OK", contentType = "text/plain", body = "")
    }

    private fun tokenReply(issued: BrowserMcpOAuthStore.IssuedTokens): HttpReply = jsonReply(
        200,
        "OK",
        buildJsonObject {
            put("access_token", issued.accessToken)
            put("token_type", "Bearer")
            put("expires_in", issued.expiresInSeconds)
            put("refresh_token", issued.refreshToken)
            put("scope", issued.scope)
        },
    )

    private fun pruneCodes() {
        val now = clock()
        authCodes.entries.removeIf { it.value.expiresAt < now }
        while (authCodes.size >= MAX_PENDING_CODES) {
            val oldest = authCodes.keys.firstOrNull() ?: break
            authCodes.remove(oldest)
        }
    }

    private fun parseFormOrJson(headers: Map<String, String>, body: String): Map<String, String>? {
        val contentType = headers["content-type"]?.lowercase().orEmpty()
        if (!contentType.contains("application/json")) return parseForm(body)
        return runCatching {
            val obj = if (body.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(body).jsonObject
            buildMap {
                obj.forEach { (k, v) ->
                    val content = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (content != null) put(k, content)
                }
            }
        }.getOrNull()
    }

    private fun randomBase64Url(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        private const val AUTH_CODE_TTL_MS = 5 * 60 * 1000L
        private const val MAX_PENDING_CODES = 500
        const val SUPPORTED_SCOPE = "mcp:tools"

        fun getRequestOrigin(headers: Map<String, String>): String {
            val rawHost = (headers["x-forwarded-host"] ?: headers["host"] ?: "127.0.0.1:${BrowserMcpServer.PORT}")
                .split(',').firstOrNull()?.trim().orEmpty()
            val host = rawHost.replace(Regex("[^A-Za-z0-9.\\-:\\[\\]]"), "").ifEmpty { "127.0.0.1" }
            var proto = headers["x-forwarded-proto"]?.split(',')?.firstOrNull()?.trim()?.lowercase()
            if (headers["forwarded"]?.lowercase()?.contains("proto=https") == true) proto = "https"
            if (headers["x-forwarded-port"] == "443" || headers["x-forwarded-ssl"]?.equals("on", true) == true) proto = "https"
            val hostOnly = host.replace(Regex(":\\d+$"), "").lowercase()
            val isLocal = hostOnly in setOf("127.0.0.1", "localhost", "::1", "[::1]")
            if (!isLocal && (proto == null || proto == "http")) proto = "https"
            return "${proto ?: "http"}://$host"
        }

        fun verifyPkceS256(verifier: String, challenge: String): Boolean {
            if (verifier.length !in 43..128) return false
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            val computed = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
            return MessageDigest.isEqual(computed.toByteArray(Charsets.US_ASCII), challenge.toByteArray(Charsets.US_ASCII))
        }

        private fun isValidRedirectUri(raw: String): Boolean = runCatching {
            val uri = URI(raw)
            if (uri.fragment != null) return false
            when (uri.scheme?.lowercase()) {
                "https" -> !uri.host.isNullOrBlank()
                "http" -> uri.host?.lowercase() in setOf("localhost", "127.0.0.1", "[::1]")
                else -> false
            }
        }.getOrDefault(false)

        private fun extractClientCredentials(
            headers: Map<String, String>,
            params: Map<String, String>,
        ): Pair<String?, String?> {
            val auth = headers["authorization"]
            if (auth != null && auth.startsWith("Basic ", ignoreCase = true)) {
                runCatching {
                    val decoded = String(Base64.getDecoder().decode(auth.substring(6).trim()), Charsets.UTF_8)
                    val colon = decoded.indexOf(':')
                    if (colon >= 0) {
                        return URLDecoder.decode(decoded.substring(0, colon), "UTF-8") to
                            URLDecoder.decode(decoded.substring(colon + 1), "UTF-8")
                    }
                }
            }
            return params["client_id"]?.takeIf { it.isNotEmpty() } to params["client_secret"]?.takeIf { it.isNotEmpty() }
        }

        private fun parseForm(raw: String): Map<String, String> {
            if (raw.isBlank()) return emptyMap()
            return buildMap {
                raw.split('&').forEach { pair ->
                    if (pair.isEmpty()) return@forEach
                    val eq = pair.indexOf('=')
                    val key = if (eq >= 0) pair.substring(0, eq) else pair
                    val value = if (eq >= 0) pair.substring(eq + 1) else ""
                    runCatching {
                        put(URLDecoder.decode(key, "UTF-8"), URLDecoder.decode(value, "UTF-8"))
                    }
                }
            }
        }

        private fun withParams(base: String, params: Map<String, String>): String {
            val sep = if ('?' in base) '&' else '?'
            val query = params.entries
                .filter { it.value.isNotEmpty() }
                .joinToString("&") { (k, v) ->
                    "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
                }
            return if (query.isEmpty()) base else "$base$sep$query"
        }

        private fun safeHost(uri: String): String = runCatching { URI(uri).host ?: "unknown" }.getOrDefault("unknown")

        private fun escapeHtml(text: String): String = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

        private fun errorJson(error: String, description: String): JsonObject = buildJsonObject {
            put("error", error)
            put("error_description", description)
        }

        private fun jsonReply(status: Int, reason: String, obj: JsonObject) =
            HttpReply(status, reason, "application/json", obj.toString())

        private fun htmlReply(status: Int, reason: String, html: String) = HttpReply(
            status = status,
            reason = reason,
            contentType = "text/html; charset=utf-8",
            body = html,
            extraHeaders = mapOf(
                "X-Frame-Options" to "DENY",
                "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https: http://localhost:* http://127.0.0.1:*; frame-ancestors 'none'",
            ),
        )

        private fun redirectReply(location: String) =
            HttpReply(302, "Found", "text/plain", "", mapOf("Location" to location))

        private fun methodNotAllowed() =
            HttpReply(405, "Method Not Allowed", "text/plain", "Method Not Allowed")

        private fun renderErrorPage(message: String): String = """
            <!DOCTYPE html>
            <html lang="en">
            <head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>KaivoFlow BrowserMCP OAuth Error</title></head>
            <body style="font-family:system-ui,sans-serif;background:#0e0f14;color:#eee;display:flex;justify-content:center;align-items:center;min-height:100vh;margin:0;padding:16px">
              <div style="max-width:440px;padding:24px;background:#161922;border:1px solid #2c313d;border-radius:16px">
                <h2 style="margin-top:0;color:#d4af37">KaivoFlow BrowserMCP Error</h2>
                <p style="color:#f87171;line-height:1.5">${escapeHtml(message)}</p>
              </div>
            </body>
            </html>
        """.trimIndent()

        private fun renderAuthorizePage(
            client: BrowserMcpOAuthStore.OAuthClient,
            params: Map<String, String>,
            actionPrefix: String,
            error: String?,
        ): String {
            val clientName = escapeHtml(client.clientName ?: "MCP Client")
            val redirectUri = params["redirect_uri"].orEmpty()
            val redirectHost = escapeHtml(safeHost(redirectUri))
            val actionPath = "$actionPrefix/oauth/authorize"
            val errorBlock = if (error != null) """<div class="error">${escapeHtml(error)}</div>""" else ""
            return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width,initial-scale=1">
                  <title>Authorize KaivoFlow BrowserMCP</title>
                  <style>
                    body { font-family: system-ui, -apple-system, sans-serif; background: #0e0f14; color: #eceef4; display: flex; justify-content: center; align-items: center; min-height: 100vh; margin: 0; padding: 16px; }
                    .card { width: 100%; max-width: 440px; background: #161922; border: 1px solid #2b303c; border-radius: 18px; padding: 24px; box-sizing: border-box; box-shadow: 0 20px 50px rgba(0,0,0,0.45); }
                    .badge { display: inline-block; font-size: 11px; font-weight: 700; letter-spacing: .06em; text-transform: uppercase; color: #d4af37; background: rgba(212,175,55,.12); border: 1px solid rgba(212,175,55,.35); padding: 4px 10px; border-radius: 999px; margin-bottom: 12px; }
                    h1 { font-size: 20px; margin: 0 0 8px; }
                    p { font-size: 14px; color: #9ca3af; line-height: 1.5; margin: 0 0 16px; }
                    .host { font-family: ui-monospace, monospace; color: #d4af37; }
                    .warn { font-size: 12px; color: #b4bac6; background: #1e2330; border-radius: 10px; padding: 10px 12px; margin-bottom: 16px; }
                    .error { background: #3b1d24; border: 1px solid #7f1d1d; color: #fca5a5; padding: 10px 12px; border-radius: 10px; font-size: 13px; margin-bottom: 16px; }
                    label { display: block; font-size: 13px; font-weight: 600; margin-bottom: 6px; }
                    input[type="password"] { width: 100%; box-sizing: border-box; padding: 11px 12px; border-radius: 10px; border: 1px solid #374151; background: #0e0f14; color: #f9fafb; font-size: 14px; margin-bottom: 16px; }
                    .actions { display: flex; gap: 10px; }
                    button { flex: 1; padding: 11px 14px; border-radius: 10px; border: none; font-size: 14px; font-weight: 600; cursor: pointer; }
                    .primary { background: #d4af37; color: #111318; }
                    .secondary { background: #262b36; color: #d1d5db; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <div class="badge">KaivoFlow BrowserMCP</div>
                    <h1>Authorize Remote Access</h1>
                    <p><strong>$clientName</strong> wants access to your enabled KaivoFlow browser tab groups.</p>
                    <div class="warn">After approval you will be redirected to <span class="host">$redirectHost</span>. Only continue if you initiated this connection.</div>
                    $errorBlock
                    <form method="POST" action="${escapeHtml(actionPath)}">
                      <input type="hidden" name="client_id" value="${escapeHtml(client.clientId)}">
                      <input type="hidden" name="redirect_uri" value="${escapeHtml(redirectUri)}">
                      <input type="hidden" name="state" value="${escapeHtml(params["state"].orEmpty())}">
                      <input type="hidden" name="code_challenge" value="${escapeHtml(params["code_challenge"].orEmpty())}">
                      <input type="hidden" name="code_challenge_method" value="S256">
                      <label for="token">Universal BrowserMCP Token (from Plugins)</label>
                      <input id="token" name="token" type="password" placeholder="Paste 64-char universal token" autocomplete="off" required autofocus>
                      <div class="actions">
                        <button type="submit" name="action" value="deny" class="secondary" formnovalidate>Deny</button>
                        <button type="submit" name="action" value="authorize" class="primary">Authorize</button>
                      </div>
                    </form>
                  </div>
                </body>
                </html>
            """.trimIndent()
        }
    }
}
