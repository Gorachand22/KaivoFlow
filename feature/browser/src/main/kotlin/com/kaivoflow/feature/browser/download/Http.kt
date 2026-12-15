package com.kaivoflow.feature.browser.download

import com.kaivoflow.feature.browser.engine.SecureDns
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The browser's HTTP client for downloads and file probes: OkHttp with a shared connection pool and redirects
 * followed across http/https (the Java client stops at those, which left many "download" links without a size
 * and never starting). Hosts the network blocks through DNS are reached through encrypted DNS, like in the browser.
 *
 * It speaks HTTP/1.1 only, like the leading Android download managers: over HTTP/2 OkHttp puts every part of a
 * file on ONE shared TCP connection to the server, so "32 connections" were really one and a single congestion
 * window capped the speed. With HTTP/1.1 each part gets its own socket and the parts add up.
 */
internal object Http {
    private const val MAX_IDLE_CONNECTIONS = 96
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .protocols(listOf(Protocol.HTTP_1_1))
            // Room for every part of several downloads to keep its socket between ranges.
            .connectionPool(ConnectionPool(MAX_IDLE_CONNECTIONS, 2, TimeUnit.MINUTES))
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (SecureDns.isBlocked(hostname)) SecureDns.resolve(hostname).ifEmpty { Dns.SYSTEM.lookup(hostname) } else Dns.SYSTEM.lookup(hostname)
            })
            .build()
    }

    @Volatile private var cronet: okhttp3.Interceptor? = null
    @Volatile private var cronetClient: OkHttpClient? = null

    /** Sends downloads through Cronet ([interceptor]) or, with null, the standard client again. */
    fun useCronet(interceptor: okhttp3.Interceptor?) {
        cronet = interceptor
        cronetClient = interceptor?.let { client.newBuilder().addInterceptor(it).build() }
    }

    /** The client downloads use now: Cronet when it is on and ready, else the standard one. */
    private val downloadClient: OkHttpClient get() = cronetClient ?: client

    /** [onCall] receives a way to cancel the request while it still waits for the server's answer. */
    fun get(url: String, userAgent: String?, referer: String?, cookies: String?, range: String?, method: String = "GET", onCall: ((cancel: () -> Unit) -> Unit)? = null, headers: Map<String, String> = emptyMap()): Conn {
        val b = Request.Builder().url(url)
        if (method == "HEAD") b.head()
        // A site's own headers first (Bear passes what yt-dlp learned); ours below win for the few we must control.
        headers.forEach { (k, v) -> if (!k.equals("Accept-Encoding", true) && !k.equals("Range", true)) runCatching { b.header(k, v) } }
        userAgent?.takeIf { it.isNotBlank() }?.let { b.header("User-Agent", it) }
        referer?.takeIf { it.startsWith("http") }?.let { b.header("Referer", it) }
        cookies?.takeIf { it.isNotBlank() }?.let { b.header("Cookie", it) }
        b.header("Accept-Encoding", "identity")
        b.header("Accept", "*/*")
        range?.let { b.header("Range", it) }
        val call = downloadClient.newCall(b.build())
        onCall?.invoke { call.cancel() }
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
