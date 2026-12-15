package com.kaivoflow.feature.browser.engine

import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.kaivoflow.core.browser.AdBlocker
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.ProxyMode
import com.kaivoflow.core.browser.UrlResolver

/**
 * Sends every page (all tabs: the WebView has one proxy for the whole app) through the chosen HTTP or SOCKS5
 * proxy, or back to a direct connection. Addresses in the bypass list, and local ones, always go direct.
 */
internal fun BrowserEngine.applyProxy(s: BrowserSettings) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
    val key = "${s.proxyMode}|${s.proxyHost}|${s.proxyPort}|${s.proxyBypass}"
    if (key == appliedProxy) return
    appliedProxy = key
    val controller = ProxyController.getInstance()
    val direct = Runnable { }
    if (s.proxyMode == ProxyMode.Off || s.proxyHost.isBlank() || s.proxyPort !in 1..65535) {
        runCatching { controller.clearProxyOverride({ it.run() }, direct) }
        return
    }
    val scheme = if (s.proxyMode == ProxyMode.Socks) "socks5" else "http"
    val builder = ProxyConfig.Builder().addProxyRule("$scheme://${s.proxyHost.trim()}:${s.proxyPort}").addBypassRule("<local>")
    s.proxyBypass.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { builder.addBypassRule(it) }
    runCatching { controller.setProxyOverride(builder.build(), { it.run() }, direct) }
        .onFailure { appliedProxy = null; listener?.onScriptToast("", "Proxy not applied: ${it.message}") }
}

/** True when the WebView on this phone can use a proxy. */
val proxySupported: Boolean get() = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

/**
 * Brave's Request-OTR: before a normal tab opens a site on the list, the person is asked whether to open it in a
 * private tab instead (nothing kept in history, cookies or cache). True when the load was held for that question.
 */
internal fun BrowserEngine.holdForOtr(tabId: String, url: String): Boolean {
    if (!settings.requestOtr || tabsById[tabId]?.incognito == true) return false
    val host = UrlResolver.hostOf(url) ?: return false
    if (AdBlocker.baseDomain(host) in otrAllowed) return false
    if (!adBlock.resources.requestOtr.matches(url)) return false
    main.post { listener?.onRequestOtr(tabId, url) }
    return true
}

/** "Continue in this tab": the site is not asked about again this session. */
fun BrowserEngine.continueWithoutOtr(tabId: String, url: String) {
    UrlResolver.hostOf(url)?.let { otrAllowed += AdBlocker.baseDomain(it) }
    load(tabId, url)
}

/**
 * Reads what this page can learn about the phone (the values a fingerprinting script sees), for the privacy
 * check sheet. With protection on these are the farbled, per-site values.
 */
const val FINGERPRINT_REPORT_JS = """
(function(){
  function hash(s){ var h = 2166136261; for (var i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619); } return (h >>> 0).toString(16); }
  var out = {};
  try { out.userAgent = navigator.userAgent; } catch(e) {}
  try { out.languages = (navigator.languages || []).join(', '); } catch(e) {}
  try { out.cores = String(navigator.hardwareConcurrency); } catch(e) {}
  try { out.memory = navigator.deviceMemory ? navigator.deviceMemory + ' GB' : 'hidden'; } catch(e) {}
  try { out.screen = screen.width + ' × ' + screen.height + ' (window ' + innerWidth + ' × ' + innerHeight + ')'; } catch(e) {}
  try { out.timezone = Intl.DateTimeFormat().resolvedOptions().timeZone; } catch(e) {}
  try { out.plugins = String(navigator.plugins.length); } catch(e) {}
  try { var c = document.createElement('canvas'); c.width = 220; c.height = 40; var x = c.getContext('2d'); x.textBaseline = 'top'; x.font = '16px Arial'; x.fillStyle = '#f60'; x.fillRect(10, 1, 62, 20); x.fillStyle = '#069'; x.fillText('KaivoFlow fingerprint ✓', 2, 15); out.canvas = hash(c.toDataURL()); } catch(e) { out.canvas = 'blocked'; }
  try { var g = document.createElement('canvas').getContext('webgl'); var d = g && g.getExtension('WEBGL_debug_renderer_info'); out.gpu = g ? (d ? g.getParameter(d.UNMASKED_VENDOR_WEBGL) + ' · ' + g.getParameter(d.UNMASKED_RENDERER_WEBGL) : g.getParameter(g.RENDERER)) : 'none'; } catch(e) { out.gpu = 'blocked'; }
  try { out.cookies = navigator.cookieEnabled ? 'enabled' : 'disabled'; out.doNotTrack = String(navigator.doNotTrack); } catch(e) {}
  try { out.webrtc = (window.RTCPeerConnection ? 'available' : 'blocked'); } catch(e) {}
  try { out.fonts = document.fonts && document.fonts.check('12px "Comic Sans MS"') ? 'extra fonts visible' : 'standard fonts only'; } catch(e) {}
  return JSON.stringify(out);
})()
"""
