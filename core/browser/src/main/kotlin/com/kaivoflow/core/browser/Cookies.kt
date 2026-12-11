package com.kaivoflow.core.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One cookie as files describe it. [expires] is in seconds since 1970; 0 means "for this session". */
data class CookieEntry(
    val domain: String,
    val name: String,
    val value: String,
    val path: String = "/",
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val expires: Long = 0,
    val includeSubdomains: Boolean = domain.startsWith("."),
)

/**
 * Reads and writes cookie files so a login can move between browsers and devices: the Netscape
 * `cookies.txt` layout (curl, yt-dlp, most "export cookies" extensions) and the JSON arrays that
 * Cookie-Editor / EditThisCookie export.
 */
object CookieFile {

    fun parse(text: String): List<CookieEntry> {
        val t = text.trim().removePrefix("﻿")
        return if (t.startsWith("[") || t.startsWith("{")) parseJson(t) else parseNetscape(t)
    }

    fun parseNetscape(text: String): List<CookieEntry> = text.lines().mapNotNull { raw ->
        var line = raw.trimEnd('\r')
        var httpOnly = false
        if (line.startsWith("#HttpOnly_")) { httpOnly = true; line = line.removePrefix("#HttpOnly_") }
        if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
        val f = line.split('\t')
        if (f.size < 7) return@mapNotNull null
        CookieEntry(
            domain = f[0],
            includeSubdomains = f[1].equals("TRUE", true),
            path = f[2].ifBlank { "/" },
            secure = f[3].equals("TRUE", true),
            expires = f[4].toLongOrNull() ?: 0,
            name = f[5],
            value = f.drop(6).joinToString("\t"),
            httpOnly = httpOnly,
        )
    }

    fun parseJson(text: String): List<CookieEntry> {
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["cookies"] as? JsonArray) ?: return emptyList()
            else -> return emptyList()
        }
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
            fun b(k: String) = o[k]?.jsonPrimitive?.booleanOrNull ?: false
            val domain = s("domain") ?: s("host") ?: return@mapNotNull null
            val name = s("name") ?: return@mapNotNull null
            val expires = (o["expirationDate"] ?: o["expires"] ?: o["expiry"])?.jsonPrimitive?.let { it.doubleOrNull?.toLong() ?: it.contentOrNull?.toLongOrNull() } ?: 0
            CookieEntry(
                domain = domain,
                name = name,
                value = s("value").orEmpty(),
                path = s("path") ?: "/",
                secure = b("secure"),
                httpOnly = b("httpOnly"),
                expires = if (b("session")) 0 else expires,
                includeSubdomains = o["hostOnly"]?.jsonPrimitive?.booleanOrNull?.not() ?: domain.startsWith("."),
            )
        }
    }

    fun toNetscape(cookies: List<CookieEntry>): String = buildString {
        append("# Netscape HTTP Cookie File\n# Exported by Kaivo Browser\n\n")
        cookies.forEach { c ->
            if (c.httpOnly) append("#HttpOnly_")
            append(listOf(c.domain, if (c.includeSubdomains) "TRUE" else "FALSE", c.path, if (c.secure) "TRUE" else "FALSE", c.expires.toString(), c.name, c.value).joinToString("\t"))
            append('\n')
        }
    }

    /** The Set-Cookie header that recreates [c] in a browser cookie store. Expired cookies give null. */
    fun toSetCookie(c: CookieEntry, nowSec: Long): String? {
        if (c.expires in 1 until nowSec) return null
        return buildString {
            append(c.name).append('=').append(c.value)
            if (c.includeSubdomains) append("; Domain=").append(c.domain.trimStart('.'))
            append("; Path=").append(c.path.ifBlank { "/" })
            if (c.expires > 0) append("; Expires=").append(httpDate(c.expires))
            if (c.secure) append("; Secure")
            if (c.httpOnly) append("; HttpOnly")
        }
    }

    /** The address a cookie store needs to file [c] under. */
    fun urlFor(c: CookieEntry): String = (if (c.secure) "https://" else "http://") + c.domain.trimStart('.') + c.path.ifBlank { "/" }

    /**
     * Turns a `Cookie:` header for [host] ("a=1; b=2") into entries. A WebView only reveals names and values,
     * so they are written as site-wide cookies that last a year.
     */
    fun fromHeader(host: String, header: String?, nowSec: Long): List<CookieEntry> =
        header.orEmpty().split(';').mapNotNull { part ->
            val p = part.trim()
            val eq = p.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            CookieEntry(domain = "." + SiteRules.normalize(host), name = p.substring(0, eq), value = p.substring(eq + 1), secure = true, expires = nowSec + 365L * 24 * 3600, includeSubdomains = true)
        }

    /** Hosts the entries belong to, for "Imported cookies for 3 sites". */
    fun hosts(cookies: List<CookieEntry>): List<String> = cookies.map { SiteRules.normalize(it.domain) }.distinct()

    private fun httpDate(sec: Long): String = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochSecond(sec).atOffset(ZoneOffset.UTC))
}
