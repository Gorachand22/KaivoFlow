package com.kaivoflow.feature.browser.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.kaivoflow.core.browser.LoginVault
import com.kaivoflow.core.browser.PasswordCsv
import com.kaivoflow.core.browser.SavedLogin
import com.kaivoflow.core.browser.SiteRules
import com.kaivoflow.core.browser.UrlResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The browser's password vault. Logins are kept in one file encrypted with AES-256-GCM; the key lives in the
 * Android Keystore (hardware-backed where the phone has it) and never leaves it, so the file is useless if
 * copied off the phone. Nothing here is ever exposed to web pages: filling happens only when the person taps.
 */
@Singleton
class PasswordStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "browser/vault.bin")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serializer = ListSerializer(SavedLogin.serializer())

    private val _logins = MutableStateFlow(read())
    val logins: StateFlow<List<SavedLogin>> = _logins.asStateFlow()

    fun forHost(host: String?): List<SavedLogin> = LoginVault.forHost(_logins.value, host)

    fun save(host: String, username: String, password: String) = change {
        LoginVault.save(it, host, username, password, System.currentTimeMillis()) { UUID.randomUUID().toString() }
    }

    /** Adds a login with its two-step key (when one was typed). */
    fun add(host: String, username: String, password: String, totp: String) {
        save(host, username, password)
        if (totp.isNotBlank()) {
            val h = SiteRules.normalize(host)
            change { list -> list.map { if (it.host == h && it.username == username) it.copy(totp = totp.trim()) else it } }
        }
    }

    /**
     * Looks each password up in Have I Been Pwned's breach list. Only the first five characters of each SHA-1 hash
     * are sent (k-anonymity); the comparison happens here. Returns login id → number of breaches (0 = not found).
     * Blocking: call on an IO thread.
     */
    fun checkLeaks(logins: List<SavedLogin>): Map<String, Int> {
        val byPrefix = logins.filter { it.password.isNotEmpty() }.groupBy { com.kaivoflow.core.browser.PasswordBreach.prefix(it.password) }
        val out = HashMap<String, Int>()
        for ((prefix, group) in byPrefix) {
            val body = runCatching {
                val req = okhttp3.Request.Builder().url(com.kaivoflow.core.browser.PasswordBreach.RANGE_URL + prefix).header("Add-Padding", "true").build()
                com.kaivoflow.feature.browser.download.Http.client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
            }.getOrNull() ?: continue
            group.forEach { out[it.id] = com.kaivoflow.core.browser.PasswordBreach.count(it.password, body) }
        }
        return out
    }

    fun update(login: SavedLogin) = change { list -> list.map { if (it.id == login.id) login.copy(host = SiteRules.normalize(login.host), updatedAt = System.currentTimeMillis()) else it } }
    fun delete(id: String) = change { list -> list.filterNot { it.id == id } }
    fun markUsed(id: String) = change { LoginVault.markUsed(it, id, System.currentTimeMillis()) }
    fun deleteAll() = change { emptyList() }

    /** Adds every row of a Chrome-style CSV. Returns how many were imported. */
    fun importCsv(text: String): Int {
        val rows = PasswordCsv.parse(text)
        var count = 0
        change { list ->
            rows.fold(list) { acc, r ->
                val host = UrlResolver.hostOf(r.url) ?: SiteRules.normalize(r.url)
                if (host.isBlank()) acc else {
                    count++
                    val saved = LoginVault.save(acc, host, r.username, r.password, System.currentTimeMillis()) { UUID.randomUUID().toString() }
                    if (r.totp.isEmpty()) saved else saved.map { if (it.host == host && it.username == r.username) it.copy(totp = r.totp) else it }
                }
            }
        }
        return count
    }

    fun exportCsv(): String = PasswordCsv.format(_logins.value)

    private fun change(transform: (List<SavedLogin>) -> List<SavedLogin>) {
        _logins.update(transform)
        val snapshot = _logins.value
        scope.launch { write(snapshot) }
    }

    // region Encryption

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    @Synchronized
    private fun write(list: List<SavedLogin>) {
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val data = cipher.doFinal(BrowserJson.encodeToString(serializer, list).toByteArray())
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.outputStream().use { out -> out.write(cipher.iv.size); out.write(cipher.iv); out.write(data) }
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    private fun read(): List<SavedLogin> = runCatching {
        if (!file.exists()) return emptyList()
        val bytes = file.readBytes()
        val ivLen = bytes[0].toInt()
        val iv = bytes.copyOfRange(1, 1 + ivLen)
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        BrowserJson.decodeFromString(serializer, String(cipher.doFinal(bytes, 1 + ivLen, bytes.size - 1 - ivLen)))
    }.getOrDefault(emptyList())

    // endregion

    private companion object {
        const val ALIAS = "kaivo_browser_vault"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
