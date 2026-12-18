package com.kaivoflow.feature.browser.mcp

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persistent OAuth 2.1 state for KaivoFlow BrowserMCP.
 * Secrets are never stored in clear text — only SHA-256 hex digests are persisted.
 * Each client receives independently revocable access & refresh tokens; rotating the universal
 * master token revokes every client and token immediately.
 */
@Singleton
class BrowserMcpOAuthStore(
    private val backing: Backing,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Backing {
        fun read(): String?
        fun write(value: String)
    }

    @Inject
    constructor(@ApplicationContext context: Context) : this(EncryptedBacking(context))

    private class EncryptedBacking(context: Context) : Backing {
        private val prefs = EncryptedSharedPreferences.create(
            context,
            "browser_mcp_oauth_secure",
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )

        override fun read(): String? = prefs.getString(KEY_STATE, null)
        override fun write(value: String) {
            prefs.edit().putString(KEY_STATE, value).apply()
        }
    }

    @Serializable
    enum class ClientAuthMethod(val wireName: String) {
        NONE("none"),
        CLIENT_SECRET_POST("client_secret_post"),
        CLIENT_SECRET_BASIC("client_secret_basic");

        companion object {
            fun fromWire(raw: String?): ClientAuthMethod = when (raw) {
                "none" -> NONE
                "client_secret_basic" -> CLIENT_SECRET_BASIC
                else -> CLIENT_SECRET_POST
            }
        }
    }

    @Serializable
    data class OAuthClient(
        val clientId: String,
        val clientName: String? = null,
        val redirectUris: List<String>,
        val authMethod: ClientAuthMethod,
        val secretHash: String? = null,
        val createdAt: Long,
    )

    @Serializable
    private data class TokenRecord(
        val clientId: String,
        val scope: String,
        val expiresAt: Long,
    )

    @Serializable
    private data class PersistedState(
        val version: Int = 1,
        val clients: List<OAuthClient> = emptyList(),
        val accessTokens: Map<String, TokenRecord> = emptyMap(),
        val refreshTokens: Map<String, TokenRecord> = emptyMap(),
    )

    data class IssuedTokens(
        val accessToken: String,
        val refreshToken: String,
        val expiresInSeconds: Long,
        val scope: String,
    )

    data class OAuthClientSummary(
        val clientId: String,
        val clientName: String?,
        val redirectHosts: List<String>,
        val createdAt: Long,
        val activeTokens: Int,
    )

    data class AccessPrincipal(
        val clientId: String,
        val scope: String,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val random = SecureRandom()
    private val clients = LinkedHashMap<String, OAuthClient>()
    private val accessTokens = LinkedHashMap<String, TokenRecord>()
    private val refreshTokens = LinkedHashMap<String, TokenRecord>()
    private var loaded = false

    private val _clientSummaries = MutableStateFlow<List<OAuthClientSummary>>(emptyList())
    val clientSummaries: StateFlow<List<OAuthClientSummary>> = _clientSummaries.asStateFlow()

    init {
        load()
        refreshSummariesLocked()
    }

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        val raw = backing.read()
        if (!raw.isNullOrBlank()) {
            runCatching { json.decodeFromString<PersistedState>(raw) }.getOrNull()?.let { state ->
                state.clients.forEach { if (it.clientId.isNotBlank()) clients[it.clientId] = it }
                accessTokens.putAll(state.accessTokens)
                refreshTokens.putAll(state.refreshTokens)
            }
        }
        pruneLocked()
    }

    @Synchronized
    private fun persistLocked() {
        val snapshot = PersistedState(
            version = 1,
            clients = clients.values.toList(),
            accessTokens = accessTokens.toMap(),
            refreshTokens = refreshTokens.toMap(),
        )
        backing.write(json.encodeToString(snapshot))
        refreshSummariesLocked()
    }

    @Synchronized
    private fun pruneLocked(): Boolean {
        val now = clock()
        var changed = false
        val accessIt = accessTokens.entries.iterator()
        while (accessIt.hasNext()) {
            if (accessIt.next().value.expiresAt < now) {
                accessIt.remove()
                changed = true
            }
        }
        val refreshIt = refreshTokens.entries.iterator()
        while (refreshIt.hasNext()) {
            if (refreshIt.next().value.expiresAt < now) {
                refreshIt.remove()
                changed = true
            }
        }
        return changed
    }

    @Synchronized
    fun registerClient(
        clientName: String?,
        redirectUris: List<String>,
        authMethod: ClientAuthMethod,
    ): Pair<OAuthClient, String?> {
        load()
        if (clients.size >= MAX_CLIENTS) {
            val live = (accessTokens.values.asSequence() + refreshTokens.values.asSequence())
                .map { it.clientId }
                .toSet()
            val oldest = clients.values
                .filter { it.clientId !in live }
                .minByOrNull { it.createdAt }
                ?: throw IllegalStateException("Too many registered OAuth clients.")
            clients.remove(oldest.clientId)
        }
        val clientSecret = if (authMethod == ClientAuthMethod.NONE) null else "bmcp_secret_${randomBase64Url(24)}"
        val client = OAuthClient(
            clientId = "bmcp_client_${UUID.randomUUID()}",
            clientName = clientName?.trim()?.take(120)?.takeIf { it.isNotEmpty() },
            redirectUris = redirectUris,
            authMethod = authMethod,
            secretHash = clientSecret?.let(::hashSecret),
            createdAt = clock(),
        )
        clients[client.clientId] = client
        persistLocked()
        return client to clientSecret
    }

    @Synchronized
    fun getClient(clientId: String): OAuthClient? {
        load()
        return clients[clientId]
    }

    fun verifyClientSecret(client: OAuthClient, providedSecret: String?): Boolean {
        if (client.authMethod == ClientAuthMethod.NONE || client.secretHash == null) return true
        if (providedSecret.isNullOrEmpty()) return false
        return safeEqualHex(hashSecret(providedSecret), client.secretHash)
    }

    @Synchronized
    fun issueTokens(clientId: String, scope: String): IssuedTokens {
        load()
        pruneLocked()
        val accessToken = "bmcp_at_${randomBase64Url(32)}"
        val refreshToken = "bmcp_rt_${randomBase64Url(32)}"
        val now = clock()
        accessTokens[hashSecret(accessToken)] = TokenRecord(clientId, scope, now + ACCESS_TOKEN_TTL_MS)
        refreshTokens[hashSecret(refreshToken)] = TokenRecord(clientId, scope, now + REFRESH_TOKEN_TTL_MS)
        persistLocked()
        return IssuedTokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresInSeconds = ACCESS_TOKEN_TTL_MS / 1000L,
            scope = scope,
        )
    }

    /** Single-use refresh-token rotation: consumes the old refresh token and issues a fresh pair. */
    @Synchronized
    fun refresh(refreshToken: String, clientId: String?): IssuedTokens? {
        load()
        val key = hashSecret(refreshToken)
        val record = refreshTokens[key] ?: return null
        if (record.expiresAt < clock()) {
            refreshTokens.remove(key)
            persistLocked()
            return null
        }
        if (clientId != null && record.clientId != clientId) return null
        if (record.clientId !in clients) return null
        refreshTokens.remove(key)
        return issueTokens(record.clientId, record.scope)
    }

    @Synchronized
    fun validateAccessToken(token: String): AccessPrincipal? {
        if (!token.startsWith("bmcp_at_")) return null
        load()
        val record = accessTokens[hashSecret(token)] ?: return null
        if (record.expiresAt < clock()) return null
        if (record.clientId !in clients) return null
        return AccessPrincipal(record.clientId, record.scope)
    }

    @Synchronized
    fun revokeClient(clientId: String) {
        load()
        clients.remove(clientId)
        accessTokens.entries.removeIf { it.value.clientId == clientId }
        refreshTokens.entries.removeIf { it.value.clientId == clientId }
        persistLocked()
    }

    @Synchronized
    fun revokeAll() {
        load()
        clients.clear()
        accessTokens.clear()
        refreshTokens.clear()
        persistLocked()
    }

    @Synchronized
    fun listClients(): List<OAuthClientSummary> {
        load()
        if (pruneLocked()) persistLocked()
        return computeSummariesLocked()
    }

    private fun refreshSummariesLocked() {
        _clientSummaries.value = computeSummariesLocked()
    }

    private fun computeSummariesLocked(): List<OAuthClientSummary> {
        val now = clock()
        val counts = HashMap<String, Int>()
        accessTokens.values.forEach { rec ->
            if (rec.expiresAt >= now) counts[rec.clientId] = (counts[rec.clientId] ?: 0) + 1
        }
        return clients.values
            .map { client ->
                OAuthClientSummary(
                    clientId = client.clientId,
                    clientName = client.clientName,
                    redirectHosts = client.redirectUris.map(::safeHost).distinct(),
                    createdAt = client.createdAt,
                    activeTokens = counts[client.clientId] ?: 0,
                )
            }
            .sortedByDescending { it.createdAt }
    }

    private fun randomBase64Url(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        const val ACCESS_TOKEN_TTL_MS = 24 * 60 * 60 * 1000L
        const val REFRESH_TOKEN_TTL_MS = 30 * 24 * 60 * 60 * 1000L
        private const val MAX_CLIENTS = 200
        private const val KEY_STATE = "oauth_state_json"

        fun hashSecret(secret: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun safeEqualHex(a: String, b: String): Boolean {
            if (a.length != b.length || a.isEmpty()) return false
            return MessageDigest.isEqual(
                a.toByteArray(Charsets.US_ASCII),
                b.toByteArray(Charsets.US_ASCII),
            )
        }

        private fun safeHost(uri: String): String = runCatching {
            URI(uri).host ?: uri
        }.getOrDefault(uri)
    }
}
