package com.kaivoflow.core.browser

/** User-agent strings. The mobile default comes from the WebView itself; these are the overrides. */
object UserAgents {
    const val DESKTOP =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    /**
     * The UA a tab should use. Desktop mode on the tab wins, then the setting. The WebView's own UA has "; wv" in it,
     * which some sites use to refuse sign-in, so that marker is removed from the default too.
     */
    fun forTab(settings: BrowserSettings, tabDesktop: Boolean, webViewDefault: String): String = when {
        tabDesktop -> DESKTOP
        settings.userAgent == UserAgentMode.Desktop -> DESKTOP
        settings.userAgent == UserAgentMode.Custom && settings.customUserAgent.isNotBlank() -> settings.customUserAgent
        else -> cleanWebViewUa(webViewDefault)
    }

    fun cleanWebViewUa(ua: String): String = ua.replace("; wv)", ")").replace(Regex("\\s*Version/\\d+(\\.\\d+)*"), "")
}
