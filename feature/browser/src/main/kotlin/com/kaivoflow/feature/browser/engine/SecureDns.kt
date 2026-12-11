package com.kaivoflow.feature.browser.engine

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Gets around ISP blocks that work by lying in DNS (an ISP answers a blocked site with its own "block page"
 * address, so the page times out). When a site looks blocked, its address is looked up over encrypted DNS
 * (DNS-over-HTTPS to Cloudflare / Google, reached by IP so the ISP's DNS is never asked) and the page's GET
 * requests are fetched directly from that address, with the site's cookies. Everything else is untouched.
 */
internal object SecureDns {
    /** Hosts found blocked; their requests go through [fetch]. */
    private val blocked: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Hosts already checked (blocked or not), so each is checked once. */
    private val checked = ConcurrentHashMap<String, Boolean>()
    private val cache = ConcurrentHashMap<String, Pair<List<InetAddress>, Long>>()

    private val dohClient by lazy { OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).build() }

    private val client by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns { override fun lookup(hostname: String): List<InetAddress> = resolve(hostname).ifEmpty { Dns.SYSTEM.lookup(hostname) } })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true)
            .build()
    }

    fun isBlocked(host: String?): Boolean = host != null && host in blocked
    fun blockedHosts(): Set<String> = blocked.toSet()

    /** Addresses for [host] from encrypted DNS (cached for the answer's lifetime, at least a minute). */
    fun resolve(host: String): List<InetAddress> {
        cache[host]?.let { (ips, until) -> if (System.currentTimeMillis() < until) return ips }
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$host&type=A",
            "https://8.8.8.8/resolve?name=$host&type=A",
        )
        for (url in endpoints) {
            val result = runCatching {
                dohClient.newCall(Request.Builder().url(url).header("Accept", "application/dns-json").build()).execute().use { r ->
                    val json = JSONObject(r.body?.string().orEmpty())
                    val answers = json.optJSONArray("Answer") ?: return@use emptyList<Pair<InetAddress, Int>>()
                    (0 until answers.length()).mapNotNull { i ->
                        val a = answers.optJSONObject(i) ?: return@mapNotNull null
                        if (a.optInt("type") != 1) null else runCatching { InetAddress.getByName(a.optString("data")) to a.optInt("TTL", 300) }.getOrNull()
                    }
                }
            }.getOrNull()
            if (!result.isNullOrEmpty()) {
                val ttl = result.minOf { it.second }.coerceIn(60, 3600)
                val ips = result.map { it.first }
                cache[host] = ips to (System.currentTimeMillis() + ttl * 1000L)
                return ips
            }
        }
        return emptyList()
    }

    /**
     * True when the phone's DNS gives an address encrypted DNS does not (or none at all) — the mark of a DNS block.
     * Checked once per host; blocking hosts are remembered.
     */
    fun check(host: String): Boolean {
        checked[host]?.let { return it }
        val system = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        val looksLikeBlockPage = system.any { ip -> ip.isLoopbackAddress || ip.isAnyLocalAddress || ip.isSiteLocalAddress || KNOWN_BLOCK_PAGES.any { ip.hostAddress?.startsWith(it) == true } }
        val result = if (system.isNotEmpty() && !looksLikeBlockPage) false else {
            val secure = resolve(host)
            secure.isNotEmpty() && (system.isEmpty() || secure.none { it in system })
        }
        checked[host] = result
        if (result) blocked += host
        return result
    }

    /** After a request to [host] failed: decide again with a full comparison, since a timeout already happened. */
    fun recheckAfterFailure(host: String): Boolean {
        if (host in blocked) return true
        val system = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        val secure = resolve(host)
        val result = secure.isNotEmpty() && (system.isEmpty() || secure.none { it in system })
        checked[host] = result
        if (result) blocked += host
        return result
    }

    /** Fetches a GET request through encrypted DNS, carrying the WebView's cookies both ways. */
    fun fetch(request: WebResourceRequest, cookies: CookieManager, userAgent: String?): WebResourceResponse? = runCatching {
        val url = request.url.toString()
        val b = Request.Builder().url(url)
        request.requestHeaders?.forEach { (k, v) -> if (!k.equals("Cookie", true) && !k.equals("Accept-Encoding", true)) b.header(k, v) }
        userAgent?.let { b.header("User-Agent", it) }
        cookies.getCookie(url)?.takeIf { it.isNotBlank() }?.let { b.header("Cookie", it) }
        val r = client.newCall(b.build()).execute()
        r.headers("Set-Cookie").forEach { cookies.setCookie(url, it) }
        val type = r.header("Content-Type").orEmpty()
        val mime = type.substringBefore(';').trim().ifBlank { "application/octet-stream" }
        val charset = Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)?.trim('"', ' ') ?: "utf-8"
        val headers = r.headers.names().filterNot { it.equals("Set-Cookie", true) || it.equals("Content-Encoding", true) || it.equals("Content-Length", true) }
            .associateWith { r.header(it).orEmpty() }
        val code = r.code.takeIf { it in 200..599 && it !in 300..399 } ?: 200
        WebResourceResponse(mime, charset, code, r.message.ifBlank { "OK" }, headers, r.body?.byteStream())
    }.getOrNull()

    /** Reloads frames from [host] (also inside shadow DOM), after it was found blocked. */
    fun reloadFramesJs(host: String): String = """
        (function(h){
          var n = 0;
          function walk(root){
            root.querySelectorAll('iframe').forEach(function(f){ if ((f.src || '').indexOf(h) >= 0) { var s = f.src; f.src = 'about:blank'; setTimeout(function(){ f.src = s; }, 50); n++; } });
            root.querySelectorAll('*').forEach(function(e){ if (e.shadowRoot) walk(e.shadowRoot); });
          }
          walk(document);
          return n;
        })(${JSONObject.quote(host)});
    """.trimIndent()

    /** Block-page addresses Indian ISPs answer with (Jio, Airtel, ACT…); anything local counts too. */
    private val KNOWN_BLOCK_PAGES = listOf("49.44.", "49.45.")
}
