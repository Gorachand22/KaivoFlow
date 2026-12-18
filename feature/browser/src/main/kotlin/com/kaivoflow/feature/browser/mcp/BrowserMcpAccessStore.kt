package com.kaivoflow.feature.browser.mcp

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

enum class BrowserMcpPermissionMode(val label: String, val summary: String) {
    ASK("Standard", "Full tool access for enabled tab groups"),
    STRICT("Strict", "Blocks page script evaluation & cookie inspection"),
    READ_ONLY("Read-only", "Blocks navigation, clicks, typing & tab changes"),
}

/**
 * One device-wide BrowserMCP credential plus explicit per-group exposure switches.
 * Only a SHA-256 digest is persisted; the raw 256-bit token is returned once at creation/rotation.
 * Rotating or revoking the universal token immediately revokes all connected OAuth clients.
 */
@Singleton
class BrowserMcpAccessStore @Inject constructor(
    @ApplicationContext context: Context,
    private val oauthStore: BrowserMcpOAuthStore,
) {

    private val prefs = context.getSharedPreferences("browser_mcp_access", Context.MODE_PRIVATE)
    private val random = SecureRandom()
    private val _permissionMode = MutableStateFlow(readPermissionMode())
    val permissionMode: StateFlow<BrowserMcpPermissionMode> = _permissionMode.asStateFlow()

    init { migrateLegacyGroups() }

    /** Keep previously enabled groups enabled, but deliberately revoke all old per-group tokens. */
    @Synchronized
    private fun migrateLegacyGroups() {
        val legacyGroups = prefs.all.keys
            .filter { it.startsWith(LEGACY_GROUP_PREFIX) }
            .map { it.removePrefix(LEGACY_GROUP_PREFIX) }
            .filter { it.isNotBlank() }
            .toSet()
        if (legacyGroups.isNotEmpty()) {
            val enabled = (prefs.getStringSet(KEY_ENABLED_GROUPS, emptySet()) ?: emptySet()).toMutableSet()
            enabled += legacyGroups
            prefs.edit().putStringSet(KEY_ENABLED_GROUPS, enabled).also { editor ->
                legacyGroups.forEach { editor.remove(LEGACY_GROUP_PREFIX + it) }
            }.apply()
        }
    }

    val hasToken: Boolean get() = prefs.getString(KEY_TOKEN_HASH, null) != null

    /** Creates the first universal credential. Call only after explicit user action. */
    @Synchronized
    fun createToken(): String {
        check(!hasToken) { "BrowserMCP token already exists. Rotate it instead." }
        return newToken().also { prefs.edit().putString(KEY_TOKEN_HASH, digest(it)).apply() }
    }

    /** Rotation revokes the previous universal credential and all OAuth clients immediately. */
    @Synchronized
    fun rotateToken(): String =
        newToken().also {
            prefs.edit().putString(KEY_TOKEN_HASH, digest(it)).apply()
            oauthStore.revokeAll()
        }

    @Synchronized
    fun revokeToken() {
        prefs.edit().remove(KEY_TOKEN_HASH).apply()
        oauthStore.revokeAll()
    }

    @Synchronized
    fun verify(token: String): Boolean {
        if (token.length != TOKEN_LENGTH || token.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return false
        val stored = prefs.getString(KEY_TOKEN_HASH, null) ?: return false
        return MessageDigest.isEqual(
            stored.toByteArray(Charsets.US_ASCII),
            digest(token).toByteArray(Charsets.US_ASCII),
        )
    }

    @Synchronized
    fun setGroupEnabled(groupId: String, enabled: Boolean) {
        require(groupId.isNotBlank() && groupId.length <= 128)
        val groups = (prefs.getStringSet(KEY_ENABLED_GROUPS, emptySet()) ?: emptySet()).toMutableSet()
        if (enabled) groups += groupId else groups -= groupId
        prefs.edit().putStringSet(KEY_ENABLED_GROUPS, groups).apply()
    }

    fun isGroupEnabled(groupId: String): Boolean =
        groupId in (prefs.getStringSet(KEY_ENABLED_GROUPS, emptySet()) ?: emptySet())

    fun enabledGroups(): Set<String> =
        (prefs.getStringSet(KEY_ENABLED_GROUPS, emptySet()) ?: emptySet()).toSet()

    @Synchronized
    fun setPermissionMode(mode: BrowserMcpPermissionMode) {
        prefs.edit().putString(KEY_PERMISSION_MODE, mode.name).apply()
        _permissionMode.value = mode
    }

    fun currentPermissionMode(): BrowserMcpPermissionMode = _permissionMode.value

    private fun readPermissionMode(): BrowserMcpPermissionMode {
        val raw = prefs.getString(KEY_PERMISSION_MODE, null)
        return BrowserMcpPermissionMode.entries.firstOrNull { it.name == raw } ?: BrowserMcpPermissionMode.ASK
    }

    private fun newToken(): String = ByteArray(TOKEN_BYTES)
        .also(random::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private fun digest(value: String): String = "sha256:" +
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val KEY_TOKEN_HASH = "universal_token_sha256"
        private const val KEY_ENABLED_GROUPS = "enabled_groups"
        private const val KEY_PERMISSION_MODE = "permission_mode"
        private const val LEGACY_GROUP_PREFIX = "group."
        private const val TOKEN_BYTES = 32
        private const val TOKEN_LENGTH = TOKEN_BYTES * 2
    }
}
