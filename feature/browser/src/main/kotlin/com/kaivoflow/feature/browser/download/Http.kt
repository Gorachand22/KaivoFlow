package com.kaivoflow.feature.browser.download

import com.kaivoflow.feature.browser.engine.SecureDns
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The browser's HTTP client for downloads and file probes: OkHttp with a shared connection pool (connections to
 * a server are reused across parts), HTTP/2, and redirects followed across http/https (the Java client stops at
 * those, which left many "download" links without a size and never starting). Hosts the network blocks through
 * DNS are reached through encrypted DNS, like in the browser.
 */
internal object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(48, 5, TimeUnit.MINUTES))
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (SecureDns.isBlocked(hostname)) SecureDns.resolve(hostname).ifEmpty { Dns.SYSTEM.lookup(hostname) } else Dns.SYSTEM.lookup(hostname)
            })
            .build()
    }

    fun get(url: String, userAgent: String?, referer: String?, cookies: String?, range: String?, method: String = "GET"): Conn {
        val b = Request.Builder().url(url)
        if (method == "HEAD") b.head()
        userAgent?.takeIf { it.isNotBlank() }?.let { b.header("User-Agent", it) }
        referer?.takeIf { it.startsWith("http") }?.let { b.header("Referer", it) }
        cookies?.takeIf { it.isNotBlank() }?.let { b.header("Cookie", it) }
        b.header("Accept-Encoding", "identity")
        b.header("Accept", "*/*")
        range?.let { b.header("Range", it) }
        val call = client.newCall(b.build())
        return Conn(call, call.execute())
    }

    /** One response, read like a connection. [disconnect] cancels it. */
    class Conn(private val call: Call, val response: Response) {
        val responseCode: Int get() = response.code
        val inputStream: InputStream get() = response.body?.byteStream() ?: InputStream.nullInputStream()
        val contentLengthLong: Long get() = response.body?.contentLength() ?: -1
        val contentType: String? get() = response.header("Content-Type")
        val finalUrl: String get() = response.request.url.toString()
        fun getHeaderField(name: String): String? = response.header(name)
        fun disconnect() { runCatching { response.close() }; runCatching { call.cancel() } }
    }
}
