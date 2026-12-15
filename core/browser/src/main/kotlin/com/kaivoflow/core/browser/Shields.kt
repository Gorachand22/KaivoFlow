package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/**
 * How hard the trackers & ads filter works (Brave's Shields levels).
 *
 * Standard blocks every third-party ad and tracker, and first-party requests only when a rule names that very
 * site (so a site's own images and APIs keep working). Aggressive also blocks first-party requests that generic
 * rules match, which catches ads a site serves from its own domain, at a small risk of breaking a page.
 */
@Serializable
enum class AdBlockLevel(val label: String, val detail: String) {
    Aggressive("Aggressively block trackers & ads", "Also blocks ads a site serves from its own domain. A few pages may break"),
    Standard("Block trackers & ads", "Blocks third-party ads and trackers, and first-party ones the lists name"),
}

/** What cookies a site may keep (Brave's cookie control). */
@Serializable
enum class CookiePolicy(val label: String) {
    BlockAll("Block all cookies"),
    BlockThirdParty("Block third-party cookies"),
    AllowAll("Allow all cookies"),
}

/**
 * The browser details a fingerprinting script reads, each answered with per-site noise ("farbling") instead of the
 * phone's real value. A site sees the same noisy value for the whole session (so it does not break), and a
 * different one from every other site (so they cannot be joined into one identity).
 */
@Serializable
enum class FingerprintApi(val label: String, val detail: String) {
    DeviceMemory("Device Memory", "Reports a common memory size instead of the real one"),
    Font("Font", "Hides fonts beyond the standard set and adds noise to text measuring"),
    HardwareConcurrency("Hardware Concurrency", "Reports a random CPU core count for each site"),
    Keyboard("Keyboard", "Hides the keyboard layout map"),
    Language("Language", "Shows only your main language, not the whole list"),
    MediaDevices("Media Devices", "Hides camera and microphone details until a site is allowed to use them"),
    Plugins("Plugins", "Shows a made-up plugin list for each site"),
    Screen("Screen", "Reports the window size as the screen size"),
    UserAgent("User Agent", "Removes the phone model and exact version from what sites can read"),
    WebGL("WebGL", "Hides the graphics chip name and adds noise to rendered pixels"),
    WebGPU("WebGPU", "Hides graphics adapter details"),
}

/** One `##+js(name, args…)` rule, ready to be turned into page code. */
data class ScriptletCall(val name: String, val args: List<String>, val trusted: Boolean) {
    /** The name as resources know it (`set` → `set.js`). */
    val resourceName: String get() = if (name.endsWith(".js") || name.endsWith(".fn")) name else "$name.js"
}

/** What to do with one request. */
sealed interface BlockVerdict {
    data object Allow : BlockVerdict
    data object Block : BlockVerdict
    /** Answer with a harmless stand-in (an empty script, a 1×1 image…) named by a list's `redirect=` option. */
    data class Redirect(val resource: String) : BlockVerdict
}

/**
 * Tracking parameters removed from addresses before a page opens (Brave's query filter). Generic ones go
 * everywhere; a few only on the sites that add them.
 */
object QueryFilter {
    val GENERIC: Set<String> = setOf(
        "__hsfp", "__hssc", "__hstc", "__s", "_bhlid", "_branch_match_id", "_branch_referrer", "_gl", "_hsenc", "_openstat",
        "at_recipient_id", "at_recipient_list", "bbeml", "bsft_clkid", "bsft_uid", "dclid", "et_rid", "fb_action_ids", "fb_comment_id",
        "fbclid", "gclid", "guce_referrer", "guce_referrer_sig", "hsCtaTracking", "irclickid", "mc_eid", "ml_subscriber",
        "ml_subscriber_hash", "msclkid", "mtm_cid", "oft_c", "oft_ck", "oft_d", "oft_id", "oft_ids", "oft_k", "oft_lk", "oft_sk",
        "oly_anon_id", "oly_enc_id", "pk_cid", "rb_clickid", "s_cid", "sc_customer", "sc_eh", "sc_uid", "sfmc_activityid", "sfmc_id",
        "sms_click", "sms_source", "sms_uph", "srsltid", "ss_email_id", "syclid", "ttclid", "twclid", "unicorn_click_id", "vero_conv",
        "vero_id", "vgo_ee", "wbraid", "wickedid", "yclid", "ymclid", "ysclid",
    )

    /** Site-specific parameters, by registrable domain. */
    val SITE: Map<String, Set<String>> = mapOf(
        "instagram.com" to setOf("igsh", "igshid", "stkn"),
        "twitter.com" to setOf("ref_src", "ref_url", "s", "t"),
        "x.com" to setOf("ref_src", "ref_url", "s", "t"),
        "youtube.com" to setOf("si"),
        "youtu.be" to setOf("si"),
    )

    /** [url] without tracking parameters, or null when it has none. */
    fun clean(url: String, extra: (host: String) -> Set<String> = { emptySet() }): String? {
        val q = url.indexOf('?')
        if (q < 0) return null
        val hashAt = url.indexOf('#', q)
        val query = if (hashAt >= 0) url.substring(q + 1, hashAt) else url.substring(q + 1)
        if (query.isEmpty()) return null
        val host = UrlResolver.hostOf(url) ?: return null
        val site = SITE[AdBlocker.baseDomain(host)].orEmpty()
        val more = extra(host)
        val parts = query.split('&')
        val kept = parts.filter { p ->
            val name = p.substringBefore('=')
            val decoded = runCatching { java.net.URLDecoder.decode(name, "UTF-8") }.getOrDefault(name)
            decoded !in GENERIC && decoded !in site && decoded !in more
        }
        if (kept.size == parts.size) return null
        val base = url.substring(0, q)
        val hash = if (hashAt >= 0) url.substring(hashAt) else ""
        return base + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + hash
    }
}
