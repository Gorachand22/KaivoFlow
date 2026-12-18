package com.kaivoflow.feature.browser.engine

import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.kaivoflow.core.browser.AdBlocker
import com.kaivoflow.core.browser.CookiePolicy
import com.kaivoflow.core.browser.SiteRules
import com.kaivoflow.core.browser.UrlResolver

/** A site's Shields code registered in one WebView, and which version of the code it is. */
internal class ShieldHandle(val key: Int, val handler: ScriptHandler)

/**
 * The page code Shields need on [host]: the lists' scriptlets (what strips ads out of YouTube's player data), the
 * procedural cosmetic rules, fingerprint farbling and the "block all cookies" shim. Empty when Shields are down
 * there. Cached until the lists, resources or the site's Shields settings change.
 */
internal fun BrowserEngine.shieldScriptFor(host: String): String {
    val s = settings
    val e = SiteRules.effective(s, host)
    if (!e.shieldsUp) return ""
    val key = "$host|${adBlock.generation}|${adBlock.resources.version}|${s.blockAds}|${s.cosmeticFiltering}|${e.fingerprint}|${e.fingerprintApis}|${e.cookies}|${s.deAmp}"
    synchronized(shieldCache) { shieldCache[key]?.let { return it } }
    val parts = ArrayList<String>(4)
    if (s.blockAds) {
        val blocker = adBlock.current
        adBlock.resources.script(blocker.scriptlets(host)).takeIf { it.isNotEmpty() }?.let(parts::add)
        if (s.cosmeticFiltering) ShieldScripts.procedural(blocker.procedural(host)).takeIf { it.isNotEmpty() }?.let(parts::add)
    }
    if (e.fingerprint) parts += ShieldScripts.farbling(seedFor(host), e.fingerprintApis)
    if (e.cookies == CookiePolicy.BlockAll) parts += ShieldScripts.BLOCK_ALL_COOKIES
    if (s.deAmp) parts += ShieldScripts.DE_AMP
    val code = parts.joinToString("\n")
    synchronized(shieldCache) { shieldCache[key] = code }
    return code
}

/** One seed per site per session: the same noise on every page of a site, different noise on every other site. */
private fun BrowserEngine.seedFor(host: String): Int = sessionSeed xor AdBlocker.baseDomain(host).hashCode() * 31

/**
 * Makes sure [host]'s Shields code runs at document start in [tabId]'s WebView, before any of the site's own
 * scripts. Registered per site (allowed origins `https://host`), so it never runs on other sites and the page's
 * CSP cannot block it. [mainFrame] marks the page itself: its first load may already be on the way, so the code
 * also runs once when the page starts ([runLateShields]).
 */
internal fun BrowserEngine.ensureShields(tabId: String, host: String?, mainFrame: Boolean) {
    // Authentication pages (including their cross-origin CAPTCHA frames) must retain native browser signals.
    // Network filtering is already paused by BrowserEngine.isSignInPage; do not inject scriptlets, cosmetic rules,
    // fingerprint farbling or cookie shims into the page or its verification frames.
    if (isSignInPage(pageUrls[tabId])) {
        return
    }
    if (host.isNullOrBlank() || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    val view = views[tabId] ?: return
    val code = runCatching { shieldScriptFor(host) }.getOrDefault("")
    val key = code.hashCode()
    val map = shieldScripts.getOrPut(tabId) { LinkedHashMap(16, 0.75f, true) }
    val old = map[host]
    if (old != null && old.key == key) return
    old?.let { runCatching { it.handler.remove() } }
    map.remove(host)
    if (code.isEmpty()) return
    val handler = runCatching { WebViewCompat.addDocumentStartJavaScript(view, code, setOf("https://$host", "http://$host")) }.getOrNull() ?: return
    map[host] = ShieldHandle(key, handler)
    if (mainFrame) shieldLate[tabId] = host
    // Keep the most recent sites only: each registration is sent to every new document of the WebView.
    while (map.size > MAX_SHIELD_SITES) {
        val eldest = map.entries.iterator().next()
        runCatching { eldest.value.handler.remove() }
        map.remove(eldest.key)
    }
}

/**
 * Runs once when a page starts: the site's code is run directly when it was registered too late for this
 * document (each part guards itself, so a page that already has it is untouched), or on WebViews without
 * document-start scripts.
 */
internal fun BrowserEngine.runLateShields(tabId: String, view: WebView, host: String?) {
    if (isSignInPage(pageUrls[tabId])) {
        return
    }
    if (host.isNullOrBlank()) return
    val supported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    if (supported) {
        ensureShields(tabId, host, mainFrame = true)
        if (shieldLate.remove(tabId) != host) return
    }
    val code = runCatching { shieldScriptFor(host) }.getOrDefault("")
    if (code.isNotEmpty()) view.evaluateJavascript(code, null)
}

/** Drops a tab's registrations (its WebView is going away, or every site's code must be rebuilt). */
internal fun BrowserEngine.clearShields(tabId: String) {
    shieldScripts.remove(tabId)?.values?.forEach { runCatching { it.handler.remove() } }
    shieldLate.remove(tabId)
}

/** Settings changed: registrations are rebuilt lazily, on each tab's next page. */
internal fun BrowserEngine.invalidateShields() {
    synchronized(shieldCache) { shieldCache.clear() }
    shieldScripts.keys.toList().forEach { clearShields(it) }
}

/** Removes the cookies [url]'s site has (used by "Block all cookies" and "Forget me"). */
internal fun BrowserEngine.purgeCookies(incognito: Boolean, url: String) {
    val cm = cookieManagerFor(incognito)
    val raw = runCatching { cm.getCookie(url) }.getOrNull() ?: return
    val host = UrlResolver.hostOf(url) ?: return
    val base = AdBlocker.baseDomain(host)
    raw.split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.forEach { name ->
        listOf("", "; Domain=$host", "; Domain=.$base").forEach { d -> runCatching { cm.setCookie(url, "$name=; Max-Age=0; Path=/$d") } }
    }
    runCatching { cm.flush() }
}

/**
 * The tab left [oldHost] (it moved to another site, or closed). With "Forget me when I close this site" on and no
 * other tab on that site, its cookies and storage are wiped.
 */
internal fun BrowserEngine.leftSite(tabId: String, oldHost: String?, newHost: String?, incognito: Boolean) {
    if (oldHost.isNullOrBlank() || incognito) return
    val base = AdBlocker.baseDomain(oldHost)
    if (newHost != null && AdBlocker.baseDomain(newHost) == base) return
    if (!SiteRules.effective(settings, oldHost).forgetMe) return
    if (siteOfTab.any { (id, h) -> id != tabId && h.isNotBlank() && AdBlocker.baseDomain(h) == base }) return
    val hosts = (seenHosts.remove(base).orEmpty() + base + "www.$base").toSet()
    hosts.forEach { h ->
        listOf("https", "http").forEach { scheme ->
            purgeCookies(false, "$scheme://$h/")
            runCatching { WebStorage.getInstance().deleteOrigin("$scheme://$h") }
        }
    }
    listener?.onScriptToast(tabId, "Forgot $base: its cookies and site data are gone")
}

/** Cookies for the site a tab is on: third-party ones only when the site allows all; none at all with "Block all". */
internal fun BrowserEngine.applyCookiePolicy(view: WebView, incognito: Boolean, host: String?) {
    val s = settings
    val accept = if (incognito) s.enableCookies && (s.incognitoCookies || usesPrivateProfile()) else s.enableCookies
    val policy = SiteRules.effective(s, host).cookies
    runCatching { cookieManagerFor(incognito).setAcceptThirdPartyCookies(view, accept && policy == CookiePolicy.AllowAll) }
}

private const val MAX_SHIELD_SITES = 24

private val GOOGLE_AMP = Regex("""^https?://(?:www\.)?google\.[a-z.]+/amp/(s/)?([^?#]+.*)$""", RegexOption.IGNORE_CASE)

/**
 * Where a main-frame navigation to [url] should really go, Brave-style: past tracker bounce links (debouncing),
 * off Google's AMP copies (De-AMP), onto https when the site has it, and without tracking parameters. Null keeps
 * [url]. [redirect] marks a server redirect: one that sends an upgraded site back to http means it has no https.
 */
internal fun BrowserEngine.shieldRewrite(tabId: String, url: String, redirect: Boolean): String? {
    val s = settings
    if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
    val res = adBlock.resources
    var u = url
    runCatching {
        if (s.debounceLinks && SiteRules.effective(s, UrlResolver.hostOf(u)).shieldsUp) res.debouncer.target(u, s.deAmp)?.let { u = it }
        if (s.deAmp) GOOGLE_AMP.find(u)?.let { m -> u = (if (m.groupValues[1].isNotEmpty()) "https://" else "http://") + m.groupValues[2] }
        val host = UrlResolver.hostOf(u)?.lowercase()
        if (!SiteRules.effective(s, host).shieldsUp) return u.takeIf { it != url }
        if (s.httpsUpgrade && host != null) {
            val pending = httpsUpgrades[tabId]
            if (redirect && pending != null && pending.first == host && u.startsWith("http://", true)) {
                // https://site → http://site: the site has no https. Remember it for this session.
                httpFailed += host
                httpsUpgrades.remove(tabId)
            } else {
                res.httpsUpgrade.upgrade(u, httpFailed)?.let { up -> httpsUpgrades[tabId] = host to u; u = up }
            }
        }
        if (s.stripTrackingParams) {
            val extra = res.cleanUrls.params(u)
            com.kaivoflow.core.browser.QueryFilter.clean(u) { h -> adBlock.current.removeParams(h) + extra }?.let { u = it }
        }
    }
    return u.takeIf { it != url }
}

/**
 * An upgraded page failed over https (certificate or connection error): open the http address it was typed as,
 * and stop upgrading that site for this session. True when it took over.
 */
internal fun BrowserEngine.httpsFallback(tabId: String, view: WebView, failedUrl: String?): Boolean {
    val pending = httpsUpgrades[tabId] ?: return false
    val host = failedUrl?.let { UrlResolver.hostOf(it)?.lowercase() } ?: return false
    if (host != pending.first || !failedUrl.startsWith("https://", true)) return false
    httpsUpgrades.remove(tabId)
    httpFailed += host
    view.loadUrl(pending.second)
    listener?.onScriptToast(tabId, "$host has no secure version — opened over http")
    return true
}

/** The page loaded: its https upgrade (if any) worked. */
internal fun BrowserEngine.httpsSettled(tabId: String, url: String) {
    val pending = httpsUpgrades[tabId] ?: return
    if (UrlResolver.hostOf(url)?.lowercase() == pending.first && url.startsWith("https://", true)) httpsUpgrades.remove(tabId)
}
