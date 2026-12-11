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
) {
    val isEmpty: Boolean get() = copy(host = "") == SiteRule("")

    /** How many settings this rule overrides, for the list subtitle. */
    val overrideCount: Int
        get() = listOf(javaScript, desktopMode, blockImages, popups, camera, microphone, location, externalApps, textZoom, darkPages, maxParts, autoplay).count { it != null }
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
        )
    }

    /** Every host with any per-site choice: rules plus the ad-block and media-mask exception lists. */
    fun knownHosts(s: BrowserSettings): List<String> =
        (s.siteRules.map { normalize(it.host) } + s.adBlockWhitelist.map(::normalize) + s.maskExceptions.map(::normalize))
            .filter { it.isNotBlank() }.distinct().sorted()
}
