# Browser: Play Store compliance notes

A checklist for publishing KaivoFlow's browser on Google Play. These are working notes, not legal advice.
Check each point against the current Play policy pages before a release.

## Network services the browser talks to

| Feature | Host | What is sent | When |
|---|---|---|---|
| Filter lists | GitHub raw, easylist.to, Brave list hosts | Normal GET (with ETag / If-Modified-Since) | Update interval, or "Update now" |
| Shields resources (scriptlets, debounce, clean-urls, Request-OTR) | GitHub raw (Brave / uBO resources) | Normal GET | With list updates |
| Password breach check | api.pwnedpasswords.com | First 5 hex characters of the password's SHA-1, with `Add-Padding` | Only when the person taps "Check for leaked passwords" |
| SponsorBlock | sponsor.ajay.app | First 4 hex characters of the video id's SHA-256 | Watching a YouTube video, if the setting is on (default on) |
| Return YouTube Dislike | returnyoutubedislikeapi.com | The YouTube video id | Watching a YouTube video, if the setting is on (default on) |
| Page monitor | The watched page itself | Normal GET with a mobile browser user agent | At the interval the person picked |

Nothing is sent to a KaivoFlow server. The crash log stays on the phone. It is shared only when the person taps "Share report". The "Site not working?" report also leaves only through the share sheet.

**Data safety form:** declare the two YouTube lookups and the breach check as "data shared with third parties: no personal data". Video ids are not linked to the user, and no identifiers are sent. Mention them in the privacy policy.

## Policies to keep in mind

- **Ad blocking and YouTube.** Play's Device and Network Abuse policy forbids apps that interfere with *other apps*. Blocking ads inside our own WebView is allowed, and so is changing how a site's own pages look there. Do not market the browser as "YouTube without ads" or use YouTube's name or logo in the store listing. Keep "Background play" a general media feature. Do not advertise it for YouTube.
- **Downloads from video sites (Bear plugin, media capture).** Downloading copyrighted content from YouTube can lead to removal. The Bear plugin (yt-dlp) is downloaded after install, not bundled. Keep it off the store listing. The sideload build flavour is the one that ships it.
- **SYSTEM_ALERT_WINDOW (floating browser).** Allowed for a user-started floating window. Explain it in the permission prompt. It is never requested at startup.
- **Foreground services.** `dataSync` (downloads), `mediaPlayback` (background play) and `specialUse` (floating window) each need the Play Console foreground-service declaration with a short video.
- **Notifications.** Page monitor and finished downloads post notifications only after POST_NOTIFICATIONS is granted. Without it, the browser skips them silently.
- **Request-OTR, proxy, Private DNS.** These only change the browser's own connections. Nothing is system-wide, so no VpnService declaration is needed.
- **Passwords and 2-step keys.** Stored encrypted on the phone and unlocked with the device lock. CSV export warns that the file is not encrypted.
- **Accessibility.** Interactive icons in the new screens have content descriptions: split divider, page monitor, tab list, A-B repeat. Run Accessibility Scanner on the Shields panel, Settings and the tab switcher before each release.

## Not shipped (needs a server, a native library or special access)

Tor, system-wide (VPN) ad blocking, the native adblock-rust engine, Chromecast, sync and send-tab, a data-saver proxy, and WebAuthn passkeys outside the app's own sites. DoH for every request is also out: WebView uses the system resolver, so Private DNS is the supported route. Prefetch is out too: it needs androidx.webkit 1.13 or later.
