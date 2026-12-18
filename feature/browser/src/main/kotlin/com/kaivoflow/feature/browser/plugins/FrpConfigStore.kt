package com.kaivoflow.feature.browser.plugins

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.IDN
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import java.io.File

/** User-friendly FRP settings. The authentication token is encrypted at rest by Android Keystore. */
data class FrpConfig(
    val serverAddress: String = "",
    val serverPort: String = "7000",
    val authToken: String = "",
    val domain: String = "",
    val routePath: String = "/browser-mcp",
) {
    val configured: Boolean get() = serverAddress.isNotBlank() && authToken.isNotBlank() && domain.isNotBlank()
    val endpoint: String get() = "https://${domain.trim()}${routePath.trimEnd('/')}/mcp"
}

@Singleton
class FrpConfigStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "browser_frp_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    @Synchronized
    fun read(): FrpConfig = FrpConfig(
        serverAddress = prefs.getString(KEY_SERVER, "").orEmpty(),
        serverPort = prefs.getInt(KEY_PORT, 7000).toString(),
        authToken = prefs.getString(KEY_TOKEN, "").orEmpty(),
        domain = prefs.getString(KEY_DOMAIN, "").orEmpty(),
        routePath = prefs.getString(KEY_PATH, "/browser-mcp").orEmpty(),
    )

    /** Validates [config] without persisting it yet. */
    fun validate(config: FrpConfig): FrpConfig {
        val host = config.serverAddress.trim()
        require(host.length <= 253 && HOST.matches(host)) { "Enter a valid FRP server address." }
        val port = config.serverPort.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("Server port must be between 1 and 65535.")
        val token = config.authToken.trim()
        require(token.length in 16..512 && token.none { it.isWhitespace() || it == '"' || it == '\\' }) {
            "Enter a valid authentication token."
        }
        val domain = runCatching { IDN.toASCII(config.domain.trim().trimEnd('.')).lowercase(Locale.ROOT) }
            .getOrElse { throw IllegalArgumentException("Enter a valid public domain.") }
        require(domain.length <= 253 && DOMAIN.matches(domain)) {
            "Enter a valid public domain."
        }
        val path = config.routePath.trim().let { if (it.startsWith('/')) it else "/$it" }.trimEnd('/')
        require(path.length in 2..80 && path.split('/').drop(1).all { it.isNotBlank() && it.matches(Regex("[A-Za-z0-9_-]+")) }) {
            "Use a simple route such as /browser-mcp."
        }
        return config.copy(serverAddress = host, serverPort = port.toString(), authToken = token, domain = domain, routePath = path)
    }

    @Synchronized
    fun save(config: FrpConfig): FrpConfig {
        val safe = validate(config)
        prefs.edit()
            .putString(KEY_SERVER, safe.serverAddress)
            .putInt(KEY_PORT, safe.serverPort.toInt())
            .putString(KEY_TOKEN, safe.authToken)
            .putString(KEY_DOMAIN, safe.domain)
            .putString(KEY_PATH, safe.routePath)
            .apply()
        return safe
    }

    /** Writes the minimal, path-scoped FRPC config into app-private storage; never logs its contents. */
    @Synchronized
    fun writeToml(config: FrpConfig, destination: File, persist: Boolean = true) {
        val safe = if (persist) save(config) else validate(config)
        destination.parentFile?.mkdirs()
        val escapedToken = safe.authToken.replace("\\", "\\\\").replace("\"", "\\\"")
        val content = """
            serverAddr = "${safe.serverAddress}"
            serverPort = ${safe.serverPort}
            auth.method = "token"
            auth.token = "$escapedToken"

            [[proxies]]
            name = "kaivoflow-browser-mcp"
            type = "http"
            localIP = "127.0.0.1"
            localPort = 5680
            customDomains = ["${safe.domain}"]
            locations = ["${safe.routePath}"]
        """.trimIndent() + "\n"
        destination.writeText(content, Charsets.UTF_8)
        destination.setReadable(false, false)
        destination.setReadable(true, true)
        destination.setWritable(false, false)
        destination.setWritable(true, true)
    }

    @Synchronized
    fun clear() { prefs.edit().clear().apply() }

    companion object {
        private const val KEY_SERVER = "server"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "token"
        private const val KEY_DOMAIN = "domain"
        private const val KEY_PATH = "path"
        private val HOST = Regex("(?i)^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?|\\[[0-9a-f:]+])$")
        private val DOMAIN = Regex("(?i)^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
    }
}
