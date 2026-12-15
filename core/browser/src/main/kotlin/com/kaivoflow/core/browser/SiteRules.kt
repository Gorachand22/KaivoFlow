package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/**
 * Settings that override the global ones on one site (and its subdomains). A null field means "use the global
 * setting". Ad blocking and the media mask per site keep living in [BrowserSettings.adBlockWhitelist] and
 * [BrowserSettings.maskExceptions], so older installs keep their choices.
 */
@Serializable
data class SiteRule(
    val host: String,
    val javaScript: Boolean? = null,
    val desktopMode: Boolean? = null,
    val blockImages: Boolean? = null,
    val popups: PopupPolicy? = null,
    val camera: SitePermission? = null,
    val microphone: SitePermission? = null,
    val location: SitePermission? = null,
    val externalApps: SitePermission? = null,
    val textZoom: Int? = null,
    val darkPages: DarkPages? = null,
    val maxParts: Int? = null,
    val autoplay: Boolean? = null,
    /** Shields: how hard trackers & ads are blocked here. */
    val adLevel: AdBlockLevel? = null,
    /** Shields: fingerprinting protection here. */
    val fingerprint: Boolean? = null,
    /** Shields: fingerprint details left real on this site (the rest get noise). */
    val fingerprintAllowed: Set<FingerprintApi>? = null,
    /** Shields: which cookies this site may keep. */
    val cookies: CookiePolicy? = null,
    /** Shields: wipe this site's cookies and storage once its last tab leaves it. */
    val forgetMe: Boolean? = null,
) {
    val isEmpty: Boolean get() = copy(host = "") == SiteRule("")

    /** How many settings this rule overrides, for the list subtitle. */
    val overrideCount: Int
        get() = listOf(javaScript, desktopMode, blockImages, popups, camera, microphone, location, externalApps, textZoom, darkPages, maxParts, autoplay,
            adLevel, fingerprint, fingerprintAllowed, cookies, forgetMe).count { it != null }
}

/** What actually applies on one site once global settings and its rule are combined. */
data class EffectiveSite(
    val host: String?,
    val rule: SiteRule?,
    val javaScript: Boolean,
    val desktopMode: Boolean?,
    val blockImages: Boolean,
    val popups: PopupPolicy,
    val camera: SitePermission,
    val microphone: SitePermission,
    val location: SitePermission,
    val externalApps: SitePermission,
    val textZoom: Int,
    val darkPages: DarkPages,
    val maxParts: Int,
    val autoplay: Boolean,
    val adBlock: Boolean,
    val mediaMask: Boolean,
    /** Shields up: ad blocking and the other protections apply here (off when the site is on the allow list). */
    val shieldsUp: Boolean = adBlock,
    val adLevel: AdBlockLevel = AdBlockLevel.Standard,
    val fingerprint: Boolean = false,
    /** Fingerprint details that get noise here (empty when protection is off). */
    val fingerprintApis: Set<FingerprintApi> = emptySet(),
    val cookies: CookiePolicy = CookiePolicy.BlockThirdParty,
    val forgetMe: Boolean = false,
)

object SiteRules {
    fun normalize(host: String): String = host.trim().lowercase().removePrefix("http://").removePrefix("https://")
        .substringBefore('/').substringBefore(':').removePrefix("www.").trimStart('.')

    /** The most specific rule for [host]: its own, else the closest parent domain's. */
    fun find(rules: List<SiteRule>, host: String?): SiteRule? {
        if (host.isNullOrBlank() || rules.isEmpty()) return null
        val h = normalize(host)
        return rules.filter { val r = normalize(it.host); h == r || h.endsWith(".$r") }.maxByOrNull { it.host.length }
    }

    /** Applies [change] to [host]'s own rule (creating it); rules left empty are removed. */
    fun upsert(rules: List<SiteRule>, host: String, change: (SiteRule) -> SiteRule): List<SiteRule> {
        val h = normalize(host)
        if (h.isEmpty()) return rules
        val existing = rules.firstOrNull { normalize(it.host) == h } ?: SiteRule(h)
        val updated = change(existing).copy(host = h)
        val rest = rules.filterNot { normalize(it.host) == h }
        return if (updated.isEmpty) rest else (rest + updated).sortedBy { it.host }
    }

    fun remove(rules: List<SiteRule>, host: String): List<SiteRule> = rules.filterNot { normalize(it.host) == normalize(host) }

    fun effective(s: BrowserSettings, host: String?): EffectiveSite {
        val r = find(s.siteRules, host)
        return EffectiveSite(
            host = host,
            rule = r,
            javaScript = r?.javaScript ?: s.javaScript,
            desktopMode = r?.desktopMode,
            blockImages = r?.blockImages ?: s.blockImages,
            popups = r?.popups ?: s.blockPopups,
            camera = r?.camera ?: s.cameraPermission,
            microphone = r?.microphone ?: s.microphonePermission,
            location = r?.location ?: s.locationPermission,
            externalApps = r?.externalApps ?: s.allowExternalApps,
            textZoom = (r?.textZoom ?: s.textZoom).coerceIn(50, 300),
            darkPages = r?.darkPages ?: s.darkPages,
            maxParts = (r?.maxParts ?: s.partsPerDownload).coerceIn(1, 32),
            autoplay = r?.autoplay ?: s.autoplayMedia,
            adBlock = s.blockAds && (host == null || !AdBlocker.isListed(host, s.adBlockWhitelist)),
            mediaMask = s.mediaMask && (host == null || !AdBlocker.isListed(host, s.maskExceptions)),
        ).let { e ->
            // Shields down on a site (its allow-list entry) turns every Shields protection off there, like Brave.
            val up = host == null || !AdBlocker.isListed(host, s.adBlockWhitelist)
            val fp = up && (r?.fingerprint ?: s.fingerprintProtection)
            e.copy(
                shieldsUp = up,
                adLevel = r?.adLevel ?: s.adBlockLevel,
                fingerprint = fp,
                fingerprintApis = if (!fp) emptySet() else FingerprintApi.entries.toSet() - (r?.fingerprintAllowed ?: s.fingerprintAllowed),
                cookies = if (!up) (if (s.enableCookies) CookiePolicy.AllowAll else CookiePolicy.BlockAll) else r?.cookies ?: globalCookies(s),
                forgetMe = up && (r?.forgetMe ?: false),
            )
        }
    }

    /** The cookie policy the global switches add up to. */
    fun globalCookies(s: BrowserSettings): CookiePolicy = when {
        !s.enableCookies -> CookiePolicy.BlockAll
        s.blockThirdPartyCookies -> CookiePolicy.BlockThirdParty
        else -> CookiePolicy.AllowAll
    }

    /** Every host with any per-site choice: rules plus the ad-block and media-mask exception lists. */
    fun knownHosts(s: BrowserSettings): List<String> =
        (s.siteRules.map { normalize(it.host) } + s.adBlockWhitelist.map(::normalize) + s.maskExceptions.map(::normalize))
            .filter { it.isNotBlank() }.distinct().sorted()
}
