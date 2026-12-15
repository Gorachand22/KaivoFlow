package com.kaivoflow.core.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Two-step sign-in codes (TOTP, RFC 6238) as authenticator apps make them. A login keeps either an
 * `otpauth://totp/...` link (from a QR code) or a bare base32 secret.
 */
object Totp {
    data class Spec(val secret: ByteArray, val digits: Int = 6, val period: Int = 30, val algorithm: String = "HmacSHA1", val issuer: String = "", val account: String = "")

    /** Reads an otpauth link or a base32 secret; null when it is neither. */
    fun parse(text: String): Spec? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("otpauth://", ignoreCase = true)) {
            if (!t.substring(10).startsWith("totp", ignoreCase = true)) return null
            val label = URLDecoder.decode(t.substringAfter("totp/", "").substringBefore('?'), "UTF-8")
            val q = t.substringAfter('?', "").split('&').associate { p -> p.substringBefore('=').lowercase() to URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") }
            val secret = base32(q["secret"] ?: return null) ?: return null
            val algo = when (q["algorithm"]?.uppercase()) { "SHA256" -> "HmacSHA256"; "SHA512" -> "HmacSHA512"; else -> "HmacSHA1" }
            return Spec(
                secret, q["digits"]?.toIntOrNull()?.coerceIn(6, 8) ?: 6, q["period"]?.toIntOrNull()?.takeIf { it in 10..300 } ?: 30, algo,
                q["issuer"] ?: label.substringBefore(':', ""), label.substringAfter(':'),
            )
        }
        return base32(t)?.takeIf { it.size >= 10 }?.let { Spec(it) }
    }

    /** The code for [spec] at [timeMs]. */
    fun code(spec: Spec, timeMs: Long): String {
        val counter = timeMs / 1000 / spec.period
        val msg = ByteArray(8) { i -> (counter ushr (8 * (7 - i))).toByte() }
        val mac = Mac.getInstance(spec.algorithm).apply { init(SecretKeySpec(spec.secret, spec.algorithm)) }
        val h = mac.doFinal(msg)
        val o = h.last().toInt() and 0x0f
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        var mod = 1; repeat(spec.digits) { mod *= 10 }
        return (bin % mod).toString().padStart(spec.digits, '0')
    }

    /** Seconds until the code changes. */
    fun secondsLeft(spec: Spec, timeMs: Long): Int = spec.period - ((timeMs / 1000) % spec.period).toInt()

    /** RFC 4648 base32 (spaces, dashes and padding ignored, any case). */
    fun base32(s: String): ByteArray? {
        val clean = s.uppercase().filter { it != ' ' && it != '-' && it != '=' }
        if (clean.isEmpty()) return null
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0; var bits = 0
        for (c in clean) {
            val v = alphabet.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v; bits += 5
            if (bits >= 8) { out.write((buffer shr (bits - 8)) and 0xff); bits -= 8 }
        }
        return out.toByteArray()
    }
}

/**
 * Checks a password against Have I Been Pwned's breach corpus without sending it: only the first five characters
 * of its SHA-1 hash leave the phone (k-anonymity), and the match happens here.
 */
object PasswordBreach {
    const val RANGE_URL = "https://api.pwnedpasswords.com/range/"

    fun sha1(password: String): String = MessageDigest.getInstance("SHA-1").digest(password.toByteArray()).joinToString("") { "%02X".format(it) }

    /** The five characters sent to the service. */
    fun prefix(password: String): String = sha1(password).take(5)

    /** How many breaches the range response lists for [password] (0 when none). */
    fun count(password: String, rangeResponse: String): Int {
        val suffix = sha1(password).drop(5)
        return rangeResponse.lineSequence().firstOrNull { it.startsWith(suffix, ignoreCase = true) }?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
    }
}

/** Brave's Request-OTR list: sites someone may need to visit without leaving a trace (e.g. abuse support). */
class RequestOtr(private val rules: List<Pair<List<MatchPattern>, List<MatchPattern>>>) {
    val size: Int get() = rules.size
    fun matches(url: String): Boolean = rules.any { (inc, exc) -> inc.any { it.matches(url) } && exc.none { it.matches(url) } }

    companion object {
        val EMPTY = RequestOtr(emptyList())
        fun parse(json: String): RequestOtr = runCatching {
            RequestOtr(Json.parseToJsonElement(json).jsonArray.map { el ->
                val o = el.jsonObject
                fun list(k: String) = o[k]?.jsonArray?.mapNotNull { MatchPattern.parse(it.jsonPrimitive.content) }.orEmpty()
                list("include") to list("exclude")
            }.filter { it.first.isNotEmpty() })
        }.getOrDefault(EMPTY)
    }
}
