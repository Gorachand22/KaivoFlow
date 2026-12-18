package com.kaivoflow.feature.browser.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64

class BrowserMcpOAuthTest {
    private class MemoryBacking : BrowserMcpOAuthStore.Backing {
        private var data: String? = null
        override fun read(): String? = data
        override fun write(value: String) { data = value }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val masterToken = "a".repeat(64)

    private fun pkceChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    @Test
    fun `full oauth 2_1 pkce flow, refresh rotation, and revocation work under browser-mcp namespace`() {
        var now = 1_000_000L
        val store = BrowserMcpOAuthStore(MemoryBacking()) { now }
        val handler = BrowserMcpOAuthHandler(store, verifyMasterToken = { it == masterToken }) { now }

        val proxyHeaders = mapOf(
            "host" to "127.0.0.1:5680",
            "x-forwarded-host" to "mcp.example.test",
            "x-forwarded-proto" to "https",
        )

        // 1. Discovery metadata stays scoped under /browser-mcp
        val protectedRes = handler.handle("GET", "/browser-mcp/.well-known/oauth-protected-resource", proxyHeaders, "")
        assertNotNull(protectedRes)
        assertEquals(200, protectedRes!!.status)
        val prJson = json.parseToJsonElement(protectedRes.body).jsonObject
        assertEquals("https://mcp.example.test/browser-mcp/mcp", prJson["resource"]?.jsonPrimitive?.content)

        val authMeta = handler.handle("GET", "/browser-mcp/.well-known/oauth-authorization-server", proxyHeaders, "")!!
        assertEquals(200, authMeta.status)
        val metaJson = json.parseToJsonElement(authMeta.body).jsonObject
        assertEquals("https://mcp.example.test/browser-mcp/oauth/authorize", metaJson["authorization_endpoint"]?.jsonPrimitive?.content)

        // 2. Dynamic client registration
        val regReply = handler.handle(
            "POST",
            "/browser-mcp/oauth/register",
            proxyHeaders,
            """{"client_name":"ChatGPT","redirect_uris":["https://chatgpt.com/connector_platform_oauth_redirect"],"token_endpoint_auth_method":"client_secret_post"}""",
        )!!
        assertEquals(201, regReply.status)
        val regJson = json.parseToJsonElement(regReply.body).jsonObject
        val clientId = regJson["client_id"]!!.jsonPrimitive.content
        val clientSecret = regJson["client_secret"]!!.jsonPrimitive.content
        assertTrue(clientId.startsWith("bmcp_client_"))
        assertTrue(clientSecret.startsWith("bmcp_secret_"))

        // 3. Consent GET renders HTML with /browser-mcp/oauth/authorize form action
        val verifier = "verifier_abcdefghijklmnopqrstuvwxyz_0123456789_ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val challenge = pkceChallenge(verifier)
        val redirectUri = "https://chatgpt.com/connector_platform_oauth_redirect"
        val authGet = handler.handle(
            "GET",
            "/browser-mcp/oauth/authorize?response_type=code&client_id=$clientId&redirect_uri=$redirectUri&state=xyz&code_challenge=$challenge&code_challenge_method=S256",
            proxyHeaders,
            "",
        )!!
        assertEquals(200, authGet.status)
        assertTrue(authGet.body.contains("""action="/browser-mcp/oauth/authorize""""))

        // 4. Consent POST with wrong token fails (403)
        val badPost = handler.handle(
            "POST",
            "/browser-mcp/oauth/authorize",
            proxyHeaders,
            "client_id=$clientId&redirect_uri=$redirectUri&state=xyz&code_challenge=$challenge&code_challenge_method=S256&action=authorize&token=wrong",
        )!!
        assertEquals(403, badPost.status)

        // 5. Consent POST with valid master token redirects with code
        val okPost = handler.handle(
            "POST",
            "/browser-mcp/oauth/authorize",
            proxyHeaders,
            "client_id=$clientId&redirect_uri=$redirectUri&state=xyz&code_challenge=$challenge&code_challenge_method=S256&action=authorize&token=$masterToken",
        )!!
        assertEquals(302, okPost.status)
        val location = URI(okPost.extraHeaders["Location"]!!)
        val code = location.rawQuery.split('&').first { it.startsWith("code=") }.substringAfter("code=")
            .let { URLDecoder.decode(it, "UTF-8") }

        // 6. Token exchange with valid PKCE verifier
        val tokenReply = handler.handle(
            "POST",
            "/browser-mcp/oauth/token",
            proxyHeaders,
            "grant_type=authorization_code&code=$code&client_id=$clientId&client_secret=$clientSecret&redirect_uri=$redirectUri&code_verifier=$verifier",
        )!!
        assertEquals(200, tokenReply.status)
        val tokJson = json.parseToJsonElement(tokenReply.body).jsonObject
        val access1 = tokJson["access_token"]!!.jsonPrimitive.content
        val refresh1 = tokJson["refresh_token"]!!.jsonPrimitive.content
        assertNotNull(store.validateAccessToken(access1))
        assertEquals(1, store.listClients().size)

        // 7. Refresh token rotation invalidates old refresh token
        val refreshReply = handler.handle(
            "POST",
            "/browser-mcp/oauth/token",
            proxyHeaders,
            "grant_type=refresh_token&refresh_token=$refresh1&client_id=$clientId&client_secret=$clientSecret",
        )!!
        assertEquals(200, refreshReply.status)
        val refreshJson = json.parseToJsonElement(refreshReply.body).jsonObject
        val access2 = refreshJson["access_token"]!!.jsonPrimitive.content
        assertNotNull(store.validateAccessToken(access2))

        val replayRefresh = handler.handle(
            "POST",
            "/browser-mcp/oauth/token",
            proxyHeaders,
            "grant_type=refresh_token&refresh_token=$refresh1&client_id=$clientId&client_secret=$clientSecret",
        )!!
        assertEquals(400, replayRefresh.status)

        // 8. Revoke client invalidates access tokens
        store.revokeClient(clientId)
        assertNull(store.validateAccessToken(access2))
        assertEquals(0, store.listClients().size)
    }

    @Test
    fun `rate limiter locks out after max failures and extracts right-most non-loopback xff`() {
        var now = 10_000L
        val limiter = FailureRateLimiter(maxFailures = 3, windowMs = 60_000L, lockoutMs = 120_000L) { now }
        val key = FailureRateLimiter.clientKey(
            mapOf("x-forwarded-for" to "1.1.1.1, 203.0.113.9, 127.0.0.1"),
            remoteAddress = "127.0.0.1",
        )
        assertEquals("203.0.113.9", key)

        repeat(3) { limiter.recordFailure(key) }
        assertTrue(limiter.retryAfterMs(key) > 0L)
        now += 120_001L
        assertEquals(0L, limiter.retryAfterMs(key))
    }
}
