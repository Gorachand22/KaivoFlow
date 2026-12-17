/**
 * Kaivo – X (Twitter) Downloader v3.0
 * 
 * Features:
 *  - One-by-one visible scrolling down the Posts tab
 *  - Download ID posts only (filters out retweets, reposts, other users)
 *  - Highest quality video (max bitrate MP4) & original images (name=orig)
 *  - Direct streaming downloads to specified folder (zero RAM / no ZIP)
 *  - Sequential: Waits until current download finishes before starting the next
 *  - Real-time download progress bar with byte counter & download speed
 *  - Persistent service worker keep-alive (no sleeping/timeout)
 *  - Per-tweet and lightbox 1-click download buttons
 */

(function () {
    "use strict";

    // ─────────────────────────────────────────────────
    // CONSTANTS & TOKENS
    // ─────────────────────────────────────────────────
    var X_GQL_TWEET_HASH = '0hWvDhmW8YQ-S_ib3azIrw'; // TweetResultByRestId
    // X's public web-app token (sent by every x.com page). A token captured from the page replaces it.
    var X_WEB_BEARER = 'AAAAAAAAAAAAAAAAAAAAANRILgAAAAAAnNwIzUejRCOuH5E6I8xnZz4puTs%3D1Zv7ttfk8LF81IUq16cHjhLTvJu4FA33AGWWjCpTnA';
    var X_BEARER_TOKEN = ''; // Token loaded from chrome.storage, or captured from the page

    // Platform check: only run token extraction on X.com / twitter.com
    var IS_X_PLATFORM = false;
    try {
        var currentHost = location.hostname.replace('www.', '');
        IS_X_PLATFORM = /^x\.com$/.test(currentHost) || /^twitter\.com$/.test(currentHost) || /^twitter\.io$/.test(currentHost);
    } catch (e) {
        console.log('[Kaivo X] Platform check failed:', e.message);
    }

    var X_GQL_FEATURES = JSON.stringify({
        creator_subscriptions_tweet_preview_api_enabled: true,
        communities_web_enable_tweet_community_results_fetch: true,
        c9s_tweet_anatomy_moderator_badge_enabled: true,
        articles_preview_enabled: true,
        responsive_web_edit_tweet_api_enabled: true,
        graphql_is_translatable_rweb_tweet_is_translatable_enabled: true,
        view_counts_everywhere_api_enabled: true,
        longform_notetweets_consumption_enabled: true,
        responsive_web_twitter_article_tweet_consumption_enabled: true,
        tweet_awards_web_tipping_enabled: false,
        creator_subscriptions_quote_tweet_preview_enabled: false,
        freedom_of_speech_not_reach_fetch_enabled: true,
        standardized_nudges_misinfo: true,
        tweet_with_visibility_results_prefer_gql_limited_actions_policy_enabled: true,
        rweb_video_timestamps_enabled: true,
        longform_notetweets_rich_text_read_enabled: true,
        longform_notetweets_inline_media_enabled: true,
        responsive_web_graphql_exclude_directive_enabled: true,
        verified_phone_label_enabled: false,
        responsive_web_graphql_skip_user_profile_image_extensions_enabled: false,
        responsive_web_graphql_timeline_navigation_enabled: true,
        responsive_web_enhance_cards_enabled: false
    });


    // ─────────────────────────────────────────────────
    // PAGE ADAPTER: X's current web app has no data-testid markers. This puts the
    // markers the rest of the script looks for back onto the page (tweet, author,
    // photo, video, text, pinned/repost line, profile action row), from roles,
    // links and aria labels, so every feature below keeps working unchanged.
    // ─────────────────────────────────────────────────
    var X_HANDLE_HREF = /^\/[A-Za-z0-9_]{1,15}$/;

    function xTag(el, id) {
        if (el && !el.hasAttribute('data-testid')) el.setAttribute('data-testid', id);
    }

    function xAdaptArticle(article) {
        if (!article.querySelector('a[href*="/status/"]')) return;
        xTag(article, 'tweet');

        // "Pinned" / "NASA reposted" line above the author
        for (var c = 0; c < Math.min(2, article.children.length); c++) {
            var line = article.children[c];
            var lineText = (line.innerText || '').trim();
            if (lineText && lineText.length < 80 && lineText.indexOf('\n') < 0 && /pinned|reposted|retweeted/i.test(lineText)) {
                xTag(line, 'socialContext');
                break;
            }
        }

        var text = article.querySelector('div[lang][dir="auto"], div[lang]');
        if (text) xTag(text, 'tweetText');

        // Author: the first profile link that is not the avatar, the repost line or a mention in the text
        if (!article.querySelector('[data-testid="User-Name"]')) {
            var links = article.querySelectorAll('a[href^="/"]');
            for (var i = 0; i < links.length; i++) {
                var l = links[i];
                if (!X_HANDLE_HREF.test(l.getAttribute('href') || '')) continue;
                if (l.querySelector('img')) continue;
                if (l.closest('[data-testid="socialContext"], [data-testid="tweetText"]')) continue;
                xTag(l.parentElement, 'User-Name');
                break;
            }
        }

        var photos = article.querySelectorAll('img[src*="pbs.twimg.com/media"]');
        for (var p = 0; p < photos.length; p++) {
            xTag(photos[p].closest('a[href*="/photo/"]') || photos[p].parentElement, 'tweetPhoto');
        }
        var videos = article.querySelectorAll('video');
        for (var v = 0; v < videos.length; v++) {
            xTag(videos[v].closest('a[href*="/video/"]') || videos[v].parentElement, 'videoPlayer');
        }
    }

    function xAdaptPage() {
        try {
            var articles = document.querySelectorAll('article');
            for (var i = 0; i < articles.length; i++) xAdaptArticle(articles[i]);

            // Profile header: the Follow / Following / Edit profile button marks the action row
            if (!document.querySelector('[data-testid="userActions"]')) {
                var follow = document.querySelector('main [aria-label^="Follow @"], main [aria-label^="Following @"], main [aria-label^="Unfollow @"]');
                if (!follow) {
                    var buttons = document.querySelectorAll('main button, main a[href="/settings/profile"]');
                    for (var b = 0; b < buttons.length; b++) {
                        if (/^edit profile$/i.test((buttons[b].innerText || '').trim())) { follow = buttons[b]; break; }
                    }
                }
                if (follow) {
                    var slot = follow;
                    while (slot.parentElement && slot.parentElement.children.length < 2 && slot.parentElement.tagName !== 'MAIN') slot = slot.parentElement;
                    xTag(slot, 'userActions');
                }
            }
        } catch (e) { }
    }

    function xGetCsrfToken() {
        try {
            var m = document.cookie.match(/ct0=([^;]+)/);
            return m ? m[1] : '';
        } catch (e) {
            return '';
        }
    }

    function xGetBearerToken() {
            return decodeURIComponent(X_BEARER_TOKEN || X_WEB_BEARER);
        }

    function xBuildHeaders() {
            var token = xGetBearerToken();
            return {
                // Add Bearer token if configured (enables full API access, required for media download)
                // Otherwise, makes request without auth for basic functionality (some media may work)
                'Authorization': token ? 'Bearer ' + token : '',
                'x-csrf-token': xGetCsrfToken(),
                'x-twitter-active-user': 'yes',
                'x-twitter-client-language': 'en',
                'content-type': 'application/json'
            };
        }

    // ─────────────────────────────────────────────────
    // BEARER TOKEN MANAGEMENT
    // ─────────────────────────────────────────────────
    // AUTO TOKEN EXTRACTION FROM X.COM SESSION
    // ─────────────────────────────────────────────────
    function xAutoExtractBearerToken() {
            return new Promise(resolve => {
                try {
                    // Only attempt token extraction on X.com / twitter.com platforms
                    if (!IS_X_PLATFORM) {
                        console.log('[Kaivo X] Not on X platform, skipping auto token extraction');
                        resolve(false);
                        return;
                    }

                    // Method 1: Override fetch to capture Authorization header
                    const originalFetch = window.fetch;
                    window.fetch = async function(url, options = {}) {
                        const headers = (options && options.headers) || {};
                        // Check for Bearer token in request headers (a plain object or a Headers instance)
                        let authHeader = null;
                        try {
                            const raw = typeof headers.get === 'function' ? headers.get('authorization') : (headers['Authorization'] || headers['authorization']);
                            if (raw && String(raw).startsWith('Bearer ')) authHeader = String(raw);
                        } catch (e) { }

                        if (authHeader) {
                                                    const token = authHeader.replace('Bearer ', '').trim();
                                                    if (token && token.length > 5) { // Valid token check
                                                        // Save to storage dynamically (sync so popup can see it)
                                                        chrome.storage.sync.set({ x_bearer_token: token }, () => {
                                                            console.log('[Kaivo X] Auto-extracted and saved Bearer token from fetch');
                                                            X_BEARER_TOKEN = token;
                                                        });
                                                    }
                                                }

                        return originalFetch.apply(this, [url, options]);
                    };
                
                // Method 2: Also check XHR
                const originalXHROpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.addEventListener('load', function() {
                        // Response doesn't have request headers easily accessible
                    });
                    return originalXHROpen.apply(this, arguments);
                };
                
                // Method 3: Try to find token in global variables / Redux store
                // X.com often stores auth in window.__INITIAL_STATE__ or similar
                setTimeout(() => {
                    try {
                        // Check common locations
                        const possibleTokens = [
                            window.__INITIAL_STATE__?.auth?.bearer_token,
                            window.__INITIAL_STATE__?.auth?.token,
                            window.__REDUX_STATE__?.auth?.bearer_token,
                            window?.webComponentsRegistry?.auth?.bearer_token
                        ].filter(Boolean);
                        
                        if (possibleTokens.length > 0) {
                            const token = possibleTokens[0];
                            chrome.storage.sync.set({ x_bearer_token: token }, () => {
                                console.log('[Kaivo X] Auto-extracted Bearer token from app state');
                                X_BEARER_TOKEN = token;
                            });
                        }
                    } catch (e) {
                        console.log('[Kaivo X] App state token extraction failed:', e.message);
                    }
                }, 2000);
                
                // Also trigger a simple API call to capture token
                setTimeout(() => {
                    fetch('https://x.com/i/api/1.1/graphql/viewer_context.json', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                        body: 'category=perftown&log=[]',
                        credentials: 'include'
                    }).catch(() => {});
                }, 500);
                
                resolve(true);
            } catch (e) {
                console.error('[Kaivo X] Auto token extraction setup failed:', e);
                resolve(false);
            }
        });
    }

    // Run auto-extraction on load
    xAutoExtractBearerToken();

    // ─────────────────────────────────────────────────
    function loadBearerToken() {
        return new Promise(resolve => {
            chrome.storage.sync.get(['x_bearer_token'], res => {
                resolve(res.x_bearer_token || '');
            });
        });
    }

    function saveBearerToken(token) {
        return new Promise(resolve => {
            chrome.storage.sync.set({ x_bearer_token: token }, resolve);
        });
    }

    // Initialize token on load
        loadBearerToken().then(token => {
            X_BEARER_TOKEN = token;
        });

        // ─────────────────────────────────────────────────
        // PERSISTENT SERVICE WORKER KEEP-ALIVE & DOWNLOAD PORT
    // ─────────────────────────────────────────────────
    var xDownloadPort = null;
    var xKeepAliveTimer = null;
    var xActiveDownloadSkip = null;

    function xSkipActiveDownload() {
        if (typeof xActiveDownloadSkip === 'function') {
            xActiveDownloadSkip();
            return true;
        }
        return false;
    }

    function xGetPort() {
        if (!xDownloadPort) {
            try {
                xDownloadPort = chrome.runtime.connect({ name: 'x_downloader_channel' });
                xDownloadPort.onDisconnect.addListener(function () {
                    xDownloadPort = null;
                    if (xKeepAliveTimer) {
                        clearInterval(xKeepAliveTimer);
                        xKeepAliveTimer = null;
                    }
                });
                if (xKeepAliveTimer) clearInterval(xKeepAliveTimer);
                xKeepAliveTimer = setInterval(function () {
                    if (xDownloadPort) {
                        try { xDownloadPort.postMessage({ type: 'PING' }); } catch (e) { }
                    }
                }, 10000);
            } catch (e) {
                console.error('[Kaivo X] Port connect error:', e);
            }
        }
        return xDownloadPort;
    }

    /**
     * Download a file sequentially using Chrome Downloads API via background.
     * Streams real-time byte updates & speed.
     * Resolves only when the file has 100% completed downloading.
     * Can be skipped/cancelled in real-time via xSkipActiveDownload().
     */
    async function xDownloadFileDirect(url, filename, folder, onProgress, retryCount) {
        retryCount = retryCount || 0;
        try {
            return await new Promise(function (resolve, reject) {
                var port = xGetPort();
                if (!port) {
                    return reject(new Error('Extension context invalidated or reloaded. Please refresh (F5).'));
                }

                var isFinished = false;
                var timeoutTimer = null;

                var resetTimeout = function () {
                    if (timeoutTimer) clearTimeout(timeoutTimer);
                    timeoutTimer = setTimeout(function () {
                        if (isFinished) return;
                        console.warn('[Kaivo X] Download timeout for:', filename);
                        cleanup();
                        reject(new Error('Download timed out after 60s inactivity'));
                    }, 60000);
                };

                var cleanup = function () {
                    isFinished = true;
                    if (timeoutTimer) {
                        clearTimeout(timeoutTimer);
                        timeoutTimer = null;
                    }
                    if (xActiveDownloadSkip === doSkip) {
                        xActiveDownloadSkip = null;
                    }
                    try { port.onMessage.removeListener(listener); } catch (e) { }
                    try { port.onDisconnect.removeListener(disconnectHandler); } catch (e) { }
                };

                var disconnectHandler = function () {
                    if (isFinished) return;
                    cleanup();
                    reject(new Error('Extension context invalidated or reloaded. Please refresh the page (F5).'));
                };

                var doSkip = function () {
                    if (isFinished) return;
                    cleanup();
                    try {
                        port.postMessage({ action: 'CANCEL_DOWNLOAD', filename: filename });
                    } catch (e) { }
                    var err = new Error('SKIPPED_BY_USER');
                    err.isSkipped = true;
                    reject(err);
                };

                xActiveDownloadSkip = doSkip;

                var listener = function (msg) {
                    if (!msg || isFinished) return;
                    if (msg.type === 'PROGRESS' && msg.filename === filename) {
                        resetTimeout();
                        if (onProgress) onProgress(msg);
                    } else if (msg.type === 'COMPLETE' && msg.filename === filename) {
                        cleanup();
                        resolve(msg);
                    } else if (msg.type === 'CANCELED' && (msg.filename === filename || !msg.filename)) {
                        cleanup();
                        var err = new Error('SKIPPED_BY_USER');
                        err.isSkipped = true;
                        reject(err);
                    } else if (msg.type === 'ERROR' && msg.filename === filename) {
                        cleanup();
                        reject(new Error(msg.error || 'Download failed'));
                    }
                };

                resetTimeout();
                try { port.onDisconnect.addListener(disconnectHandler); } catch (e) { }
                port.onMessage.addListener(listener);
                try {
                    port.postMessage({
                        action: 'DOWNLOAD_FILE',
                        url: url,
                        filename: filename,
                        folder: folder || ''
                    });
                } catch (err) {
                    cleanup();
                    reject(err);
                }
            });
        } catch (err) {
            if (err && (err.isSkipped || err.message === 'SKIPPED_BY_USER' || (err.message && err.message.includes('refresh')))) {
                throw err;
            }
            if (retryCount < 2) {
                console.warn('[Kaivo X] Download failed for ' + filename + ', auto-retrying (' + (retryCount + 1) + '/2)...', err.message);
                xDownloadPort = null;
                await new Promise(function (r) { setTimeout(r, 1200 * (retryCount + 1)); });
                return xDownloadFileDirect(url, filename, folder, onProgress, retryCount + 1);
            }
            throw err;
        }
    }

    function xCancelActiveDownload() {
        if (xDownloadPort) {
            try { xDownloadPort.postMessage({ action: 'CANCEL_DOWNLOAD' }); } catch (e) { }
        }
    }

    // ─────────────────────────────────────────────────
    // MEDIA URL RESOLUTION & BEST QUALITY
    // ─────────────────────────────────────────────────
    var xTweetCache = {};

    function xUpgradeImageUrl(url) {
        if (!url || !url.includes('pbs.twimg.com')) return url;
        try {
            var u = new URL(url);
            u.searchParams.set('name', 'orig');
            if (!u.searchParams.has('format')) {
                var ext = u.pathname.split('.').pop().toLowerCase();
                u.searchParams.set('format', (ext === 'png' || ext === 'gif') ? ext : 'jpg');
            }
            return u.toString();
        } catch (e) {
            return url.indexOf('?') === -1
                ? url + '?format=jpg&name=orig'
                : url.replace(/([?&])name=[^&]*/i, '$1name=orig');
        }
    }

    /**
     * Pick highest-bitrate MP4 from variants
     */
    function xGetBestVideoUrl(variants) {
        if (!variants || !variants.length) return null;
        var mp4s = variants.filter(function (v) {
            return v.content_type === 'video/mp4' && v.url;
        });
        if (!mp4s.length) {
            var fallback = variants.find(function (v) { return v.url; });
            return fallback ? fallback.url : null;
        }
        mp4s.sort(function (a, b) {
            return (b.bitrate || 0) - (a.bitrate || 0);
        });
        return mp4s[0].url;
    }

    async function xFetchTweetMedia(tweetId, retryCount) {
        retryCount = retryCount || 0;
        if (xTweetCache[tweetId]) return xTweetCache[tweetId];

        var variables = JSON.stringify({ tweetId: tweetId, withCommunity: false, includePromotedContent: false, withVoice: false });
        var url = 'https://x.com/i/api/graphql/' + X_GQL_TWEET_HASH +
            '/TweetResultByRestId?variables=' + encodeURIComponent(variables) +
            '&features=' + encodeURIComponent(X_GQL_FEATURES);

        try {
            var r = await fetch(url, { headers: xBuildHeaders(), credentials: 'include' });

            // Handle Twitter rate limiting (HTTP 429) with auto-cooldown
            if (r.status === 429 && retryCount < 4) {
                console.warn('[Kaivo X] Twitter 429 rate limit hit. Backing off before retry #' + (retryCount + 1));
                if (xHudElements && xHudElements.status) {
                    xHudElements.status.textContent = 'Rate limit reached, cooling down…';
                    for (var c = 30; c > 0; c--) {
                        if (xShouldStop) break;
                        xHudElements.substatus.textContent = 'Resuming in ' + c + 's… (Do not close tab)';
                        await new Promise(function (res) { setTimeout(res, 1000); });
                    }
                } else {
                    await new Promise(function (res) { setTimeout(res, 25000); });
                }
                return await xFetchTweetMedia(tweetId, retryCount + 1);
            }

            if (!r.ok) throw new Error('X API HTTP ' + r.status);
            var json = await r.json();

            var result = json && json.data && json.data.tweetResult && json.data.tweetResult.result;
            if (!result) throw new Error('No tweet result');

            // Unwrap TweetWithVisibilityResults (sensitive/age-restricted/NSFW/visibility-limited tweets)
            if (result.__typename === 'TweetWithVisibilityResults' && result.tweet) {
                result = result.tweet;
            } else if (result.tweet) {
                result = result.tweet;
            }

            var legacy = result.legacy;
            var username = (result.core && result.core.user_results &&
                result.core.user_results.result && result.core.user_results.result.legacy &&
                result.core.user_results.result.legacy.screen_name) || 'unknown';

            // Author's own direct media
            var media = (legacy && legacy.extended_entities && legacy.extended_entities.media) || [];

            // Fallback 1: check standard entities if extended_entities missing
            if (!media.length && legacy && legacy.entities && legacy.entities.media) {
                media = legacy.entities.media;
            }

            // Retweet media (if this post is a retweet/repost of another user)
            var retweetMedia = [];
            var isRetweet = !!(legacy && (legacy.retweeted_status_result || (legacy.full_text && legacy.full_text.startsWith('RT @'))));
            if (legacy && legacy.retweeted_status_result && legacy.retweeted_status_result.result) {
                var rtResult = legacy.retweeted_status_result.result;
                if (rtResult.tweet) rtResult = rtResult.tweet;
                var rtLegacy = rtResult.legacy;
                if (rtLegacy && rtLegacy.extended_entities && rtLegacy.extended_entities.media) {
                    retweetMedia = rtLegacy.extended_entities.media;
                }
            }

            // Quoted status media (if this post quotes another user's tweet)
            var quotedMedia = [];
            var isQuote = !!(legacy && (legacy.is_quote_status || legacy.quoted_status_id_str || result.quoted_status_result));
            if (result.quoted_status_result && result.quoted_status_result.result) {
                var qResult = result.quoted_status_result.result;
                if (qResult.tweet) qResult = qResult.tweet;
                var qLegacy = qResult.legacy;
                if (qLegacy && qLegacy.extended_entities && qLegacy.extended_entities.media) {
                    quotedMedia = qLegacy.extended_entities.media;
                }
            }

            var tweetCaption = '';
            if (result.note_tweet && result.note_tweet.note_tweet_results && result.note_tweet.note_tweet_results.result && result.note_tweet.note_tweet_results.result.text) {
                tweetCaption = result.note_tweet.note_tweet_results.result.text;
            } else if (legacy && legacy.full_text) {
                tweetCaption = legacy.full_text;
            }

            var out = {
                username: username,
                media: media,                // Author's own direct media
                quotedMedia: quotedMedia,    // Media from quoted tweet
                retweetMedia: retweetMedia,  // Media from retweeted tweet
                isRetweet: isRetweet,
                isQuote: isQuote,
                tweetId: tweetId,
                caption: tweetCaption
            };

            // Prune cache to keep memory low during huge 3000+ post runs
            var cacheKeys = Object.keys(xTweetCache);
            if (cacheKeys.length > 300) {
                delete xTweetCache[cacheKeys[0]];
            }
            xTweetCache[tweetId] = out;
            return out;
                } catch (err) {
                    if (retryCount < 1) {
                        // Transient network glitch retry
                        await new Promise(function (res) { setTimeout(res, 1500); });
                        return await xFetchTweetMedia(tweetId, retryCount + 1);
                    }
                    throw err;
                }
            }

            // ─────────────────────────────────────────────────
            // DOM HELPERS & RETWEET DETECTION
            // ─────────────────────────────────────────────────
            function xSanitizeCaption(text, maxLength) {
                if (!text || typeof text !== 'string') return '';
                maxLength = maxLength || 60;

                var clean = text
                    .replace(/https?:\/\/\S+/gi, '')             // Remove URLs
                    .replace(/#+(?=[a-zA-Z0-9_\u0080-\uffff])/g, '') // Keep hashtag words, drop only the # sign
                    .replace(/@[a-zA-Z0-9_\u0080-\uffff]+/g, '') // Remove mentions
                    .replace(/[\\\/:\*\?"<>\|]/g, ' ')           // Strip invalid Windows characters
                    .replace(/[\r\n\t]+/g, ' ')                  // Flatten newlines
                    .replace(/…/g, '')                           // Remove ellipsis
                    .replace(/\s+/g, ' ')                        // Collapse spaces
                    .trim();

                if (clean.length > maxLength) {
                    var truncated = clean.substring(0, maxLength);
                    var lastSpace = truncated.lastIndexOf(' ');
                    if (lastSpace > maxLength * 0.6) {
                        clean = truncated.substring(0, lastSpace).trim();
                    } else {
                        clean = truncated.trim();
                    }
                }

                clean = clean.replace(/[\s\.\-_]+$/g, '').trim();
                return clean;
            }

            function xGetProfileUsername() {
                var path = location.pathname.replace(/^\//, '');
                var firstPart = path.split('/')[0] || '';
                var reserved = /^(home|notifications|messages|explore|search|settings|i|compose|intent)$/i;
                if (!firstPart || reserved.test(firstPart)) return '';
                return firstPart;
            }

            function xIsProfilePage() {
                return !!xGetProfileUsername();
            }

            function xExtractTweetId(article) {
                try {
                    var links = article.querySelectorAll('a[href*="/status/"]');
                    for (var i = 0; i < links.length; i++) {
                        var m = links[i].href.match(/\/status\/(\d+)/);
                        if (m && m[1]) return m[1];
                    }
                    // On a /status/ page the main tweet has no link to itself: take the id from the address.
                    var lm = location.pathname.match(/\/status\/(\d+)/);
                    if (lm && lm[1]) return lm[1];
                } catch (e) { }
                return null;
            }

            function xExtractAuthorHandle(article) {
                try {
                    var userHeader = article.querySelector('[data-testid="User-Name"]');
                    if (!userHeader) return null;
                    var links = userHeader.querySelectorAll('a[href^="/"]');
                    for (var i = 0; i < links.length; i++) {
                        var href = links[i].getAttribute('href') || '';
                        var m = href.match(/^\/([A-Za-z0-9_]+)$/);
                        if (m && m[1]) return m[1].toLowerCase();
                    }
                } catch (e) { }
                return null;
            }

    function xGetQuoteContainer(article) {
        try {
            var quoteBoxes = article.querySelectorAll('div[role="link"]');
            for (var i = 0; i < quoteBoxes.length; i++) {
                if (quoteBoxes[i].querySelector('[data-testid="User-Name"]')) {
                    return quoteBoxes[i];
                }
            }
        } catch (e) {}
        return null;
    }

    /**
     * Checks if a tweet is a quote post and whether the media only belongs to the quoted tweet
     */
    function xCheckQuotePost(article) {
        var qBox = xGetQuoteContainer(article);
        if (!qBox) return { hasQuote: false, isQuoteOnlyMedia: false, quoteAuthor: '' };

        var allVideos = Array.from(article.querySelectorAll('video, [data-testid="videoPlayer"], [data-testid="videoComponent"]'));
        var ownVideos = allVideos.filter(function (v) { return !qBox.contains(v); });

        var allPhotos = Array.from(article.querySelectorAll('[data-testid="tweetPhoto"] img, img[src*="pbs.twimg.com/media"]'));
        var ownPhotos = allPhotos.filter(function (p) { return !qBox.contains(p); });

        var quoteAuthor = '';
        var quoteUserEl = qBox.querySelector('[data-testid="User-Name"]');
        if (quoteUserEl) {
            quoteAuthor = quoteUserEl.innerText.replace(/\n+/g, ' ').trim();
        }

        var isQuoteOnlyMedia = (allVideos.length > 0 || allPhotos.length > 0) && (ownVideos.length === 0 && ownPhotos.length === 0);

        return {
            hasQuote: true,
            quoteAuthor: quoteAuthor,
            isQuoteOnlyMedia: isQuoteOnlyMedia,
            ownVideosCount: ownVideos.length,
            ownPhotosCount: ownPhotos.length
        };
    }

    /**
     * Checks if tweet article is authored by the profile owner (NOT a retweet or repost).
     */
    function xIsAuthorPost(article, targetUsername) {
        if (!targetUsername) return false;
        var target = targetUsername.toLowerCase();

        // 1. Social context check (e.g. "Pinned", "reposted", "Retweeted")
        var socialContext = article.querySelector('[data-testid="socialContext"]');
        if (socialContext) {
            var svgPath = (socialContext.querySelector('path') && socialContext.querySelector('path').getAttribute('d')) || '';
            var isRetweetSvg = svgPath.includes('M4.5 3.88') || svgPath.includes('16.5 6H11') || svgPath.includes('M4.5');
            var text = (socialContext.innerText || '').toLowerCase();
            var isRetweetText = text.includes('repost') || text.includes('retweet');
            var isPinned = text.includes('pin') || svgPath.includes('7 4.5');

            if (isRetweetSvg || isRetweetText || (!isPinned && text.length > 0)) {
                return false;
            }
        }

        // 2. Author handle check
        var author = xExtractAuthorHandle(article);
        if (author && author !== target) {
            return false;
        }

        // 3. Status URL check
        var statusLink = article.querySelector('a[href*="/status/"]');
        if (statusLink) {
            var m = statusLink.href.match(/\/([A-Za-z0-9_]+)\/status\/\d+/);
            if (m && m[1] && m[1].toLowerCase() !== target) {
                return false;
            }
        }

        return true;
    }

    function xHasMediaElements(article) {
        var qBox = xGetQuoteContainer(article);
        var allVideos = Array.from(article.querySelectorAll('video, [data-testid="videoComponent"], [data-testid="videoPlayer"]'));
        var ownVideos = allVideos.filter(function (v) { return !qBox || !qBox.contains(v); });

        var allPhotos = Array.from(article.querySelectorAll('[data-testid="tweetPhoto"] img, img[src*="pbs.twimg.com/media"]'));
        var ownPhotos = allPhotos.filter(function (p) { return !qBox || !qBox.contains(p); });

        return { hasVideo: ownVideos.length > 0, hasImage: ownPhotos.length > 0 };
    }

                function xFormatBytes(bytes) {
                    if (!bytes || bytes <= 0) return '0 B';
                    var k = 1024;
                    var sizes = ['B', 'KB', 'MB', 'GB'];
                    var i = Math.floor(Math.log(bytes) / Math.log(k));
                    return parseFloat((bytes / Math.pow(k, i)).toFixed(1)) + ' ' + sizes[i];
                }

                function xFormatSpeed(bytesPerSec) {
                    if (!bytesPerSec || bytesPerSec <= 0) return '0 B/s';
                    return xFormatBytes(bytesPerSec) + '/s';
                }

                // ─────────────────────────────────────────────────
                // FLOATING HUD: REAL-TIME PROGRESS & STATUS
                // ─────────────────────────────────────────────────
                var xHud = null;
                var xHudElements = {};

                function xCreateHud(username, targetFolder, onPauseToggle, onStop) {
                    if (xHud) xHud.remove();

                    var hud = document.createElement('div');
                    hud.id = 'ss_x_hud';
                    hud.style.cssText = [
                        'position: fixed',
                        'top: 18px',
                        'right: 18px',
                        'z-index: 2147483647',
                        'width: 380px',
                        'background: rgba(18, 16, 28, 0.94)',
                        'backdrop-filter: blur(16px)',
                        '-webkit-backdrop-filter: blur(16px)',
                        'border: 1px solid rgba(255, 255, 255, 0.16)',
                        'box-shadow: 0 16px 40px rgba(9, 8, 14, 0.6), 0 0 20px rgba(157, 123, 255, 0.2)',
                        'border-radius: 16px',
                        'padding: 16px',
                        'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif',
                        'color: #F8F6FC',
                        'box-sizing: border-box',
                        'line-height: 1.4',
                        'transition: all 0.25s ease'
                    ].join(';');

                    hud.innerHTML = `
            <div style="display:flex;align-items:center;justify-content:space-between;margin-bottom:12px;">
                <div style="display:flex;align-items:center;gap:8px;">
                    <div style="width:28px;height:28px;border-radius:50%;background:#9D7BFF;display:flex;align-items:center;justify-content:center;box-shadow:0 0 10px rgba(157,123,255,0.5);">
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                        </svg>
                    </div>
                    <div>
                        <div style="font-weight:700;font-size:14px;letter-spacing:0.2px;">Kaivo • X</div>
                        <div style="font-size:11px;color:#B4AEC8;">@${username} • <span id="ss_x_folder">${targetFolder}</span></div>
                    </div>
                </div>
                <div id="ss_x_badge" style="font-size:11px;font-weight:700;padding:3px 8px;border-radius:999px;background:rgba(157,123,255,0.2);color:#9D7BFF;border:1px solid rgba(157,123,255,0.4);">
                    RUNNING
                </div>
            </div>

            <div style="background:rgba(255,255,255,0.04);border-radius:10px;padding:10px 12px;margin-bottom:12px;border:1px solid rgba(255,255,255,0.06);">
                <div id="ss_x_status" style="font-size:13px;font-weight:600;color:#F8F6FC;margin-bottom:4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">
                    Initializing scrolling…
                </div>
                <div id="ss_x_substatus" style="font-size:11px;color:#B4AEC8;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">
                    Searching for posts…
                </div>
            </div>

            <!-- Real-time Download Progress Bar with Skip Cross -->
            <div id="ss_x_prog_wrap" style="display:none;margin-bottom:12px;background:rgba(9,8,14,0.3);padding:10px;border-radius:10px;border:1px solid rgba(157,123,255,0.25);">
                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px;font-size:11px;">
                    <span id="ss_x_file_lbl" style="color:#756E8C;max-width:180px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">file.mp4</span>
                    <div style="display:flex;align-items:center;gap:8px;">
                        <span id="ss_x_speed_lbl" style="color:#3EE0A5;font-weight:600;">0 MB/s</span>
                        <button id="ss_x_btn_skip_item" type="button" title="Skip this item and download next" style="display:inline-flex;align-items:center;justify-content:center;width:20px;height:20px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                            <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                                <line x1="18" y1="6" x2="6" y2="18"></line>
                                <line x1="6" y1="6" x2="18" y2="18"></line>
                            </svg>
                        </button>
                    </div>
                </div>
                <div style="width:100%;height:7px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_x_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg,#9D7BFF,#3EE0A5);border-radius:999px;transition:width 0.15s ease;"></div>
                </div>
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_x_bytes_lbl">0 MB / 0 MB</span>
                    <span id="ss_x_pct_lbl" style="font-weight:700;color:#9D7BFF;">0%</span>
                </div>
            </div>

            <!-- Overall Stats Counter -->
            <div style="display:grid;grid-template-columns:1fr 1fr 1fr;gap:6px;margin-bottom:12px;text-align:center;">
                <div style="background:rgba(255,255,255,0.04);padding:8px 4px;border-radius:8px;">
                    <div id="ss_x_stat_scanned" style="font-size:15px;font-weight:800;color:#F8F6FC;">0</div>
                    <div style="font-size:10px;color:#756E8C;text-transform:uppercase;font-weight:600;">Scanned</div>
                </div>
                <div style="background:rgba(62,224,165,0.08);border:1px solid rgba(62,224,165,0.2);padding:8px 4px;border-radius:8px;">
                    <div id="ss_x_stat_downloaded" style="font-size:15px;font-weight:800;color:#3EE0A5;">0</div>
                    <div style="font-size:10px;color:#3EE0A5;text-transform:uppercase;font-weight:600;">Downloaded</div>
                </div>
                <div style="background:rgba(255,255,255,0.04);padding:8px 4px;border-radius:8px;">
                    <div id="ss_x_stat_skipped" style="font-size:15px;font-weight:800;color:#FFBE55;">0</div>
                    <div style="font-size:10px;color:#756E8C;text-transform:uppercase;font-weight:600;">Skipped</div>
                </div>
            </div>

            <!-- Controls -->
            <div style="display:flex;gap:8px;">
                <button id="ss_x_btn_pause" style="flex:1;height:34px;border-radius:999px;background:rgba(255,255,255,0.1);color:#fff;border:1px solid rgba(255,255,255,0.15);font-size:12px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                    Pause
                </button>
                <button id="ss_x_btn_stop" style="flex:1;height:34px;border-radius:999px;background:rgba(255,107,139,0.18);color:#FF8FA8;border:1px solid rgba(255,107,139,0.3);font-size:12px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                    Stop
                </button>
            </div>
        `;

                    document.body.appendChild(hud);

                    xHud = hud;
                    xHudElements = {
                        status: hud.querySelector('#ss_x_status'),
                        substatus: hud.querySelector('#ss_x_substatus'),
                        badge: hud.querySelector('#ss_x_badge'),
                        progWrap: hud.querySelector('#ss_x_prog_wrap'),
                        progFill: hud.querySelector('#ss_x_prog_fill'),
                        fileLbl: hud.querySelector('#ss_x_file_lbl'),
                        speedLbl: hud.querySelector('#ss_x_speed_lbl'),
                        bytesLbl: hud.querySelector('#ss_x_bytes_lbl'),
                        pctLbl: hud.querySelector('#ss_x_pct_lbl'),
                        scanned: hud.querySelector('#ss_x_stat_scanned'),
                        downloaded: hud.querySelector('#ss_x_stat_downloaded'),
                        skipped: hud.querySelector('#ss_x_stat_skipped'),
                        btnPause: hud.querySelector('#ss_x_btn_pause'),
                        btnStop: hud.querySelector('#ss_x_btn_stop'),
                        btnSkipItem: hud.querySelector('#ss_x_btn_skip_item')
                    };

                    if (xHudElements.btnSkipItem) {
                        xHudElements.btnSkipItem.onmouseenter = function () {
                            xHudElements.btnSkipItem.style.background = '#FF6B8B';
                            xHudElements.btnSkipItem.style.color = '#ffffff';
                            xHudElements.btnSkipItem.style.transform = 'scale(1.15)';
                            xHudElements.btnSkipItem.style.boxShadow = '0 0 10px rgba(255,107,139,0.6)';
                        };
                        xHudElements.btnSkipItem.onmouseleave = function () {
                            xHudElements.btnSkipItem.style.background = 'rgba(255,107,139,0.2)';
                            xHudElements.btnSkipItem.style.color = '#FF6B8B';
                            xHudElements.btnSkipItem.style.transform = 'scale(1)';
                            xHudElements.btnSkipItem.style.boxShadow = 'none';
                        };
                        xHudElements.btnSkipItem.onclick = function (e) {
                            e.preventDefault();
                            e.stopPropagation();
                            xSkipActiveDownload();
                        };
                    }

                    xHudElements.btnPause.onclick = onPauseToggle;
                    xHudElements.btnStop.onclick = onStop;

                    return xHudElements;
                }

                function xUpdateHudProgress(bytesReceived, totalBytes, speed, percent, filename) {
                    if (!xHudElements.progWrap) return;
                    xHudElements.progWrap.style.display = 'block';
                    xHudElements.progFill.style.width = Math.min(100, Math.max(0, percent)) + '%';
                    xHudElements.pctLbl.textContent = Math.round(percent) + '%';
                    xHudElements.bytesLbl.textContent = xFormatBytes(bytesReceived) + ' / ' + xFormatBytes(totalBytes);
                    xHudElements.speedLbl.textContent = xFormatSpeed(speed);
                    if (filename) xHudElements.fileLbl.textContent = filename.split('/').pop();
                }

                function xHideHudProgress() {
                    if (xHudElements.progWrap) {
                        xHudElements.progWrap.style.display = 'none';
                    }
                }

                // ─────────────────────────────────────────────────
                // SINGLE DOWNLOAD TOAST WITH PROGRESS & CANCEL CROSS
                // ─────────────────────────────────────────────────
                var xSingleToast = null;
                var xSingleToastElements = null;

                function xShowSingleDownloadToast(filename) {
                    if (xHud && xIsRunning) return null;

                    if (!xSingleToast) {
                        var toast = document.createElement('div');
                        toast.id = 'ss_x_single_toast';
                        toast.style.cssText = [
                            'position: fixed',
                            'bottom: 24px',
                            'right: 24px',
                            'z-index: 2147483647',
                            'width: 340px',
                            'background: rgba(18, 16, 28, 0.95)',
                            'backdrop-filter: blur(16px)',
                            '-webkit-backdrop-filter: blur(16px)',
                            'border: 1px solid rgba(255, 255, 255, 0.18)',
                            'box-shadow: 0 16px 40px rgba(9, 8, 14, 0.7), 0 0 20px rgba(157, 123, 255, 0.25)',
                            'border-radius: 14px',
                            'padding: 14px 16px',
                            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif',
                            'color: #F8F6FC',
                            'box-sizing: border-box',
                            'transition: opacity 0.25s ease, transform 0.25s ease'
                        ].join(';');

                        toast.innerHTML = `
                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:8px;">
                    <div style="display:flex;align-items:center;gap:8px;max-width:260px;overflow:hidden;">
                        <div style="width:22px;height:22px;border-radius:50%;background:#9D7BFF;display:flex;align-items:center;justify-content:center;flex-shrink:0;">
                            <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                            </svg>
                        </div>
                        <span id="ss_x_toast_file" style="font-size:12px;font-weight:600;color:#F8F6FC;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${filename}</span>
                    </div>
                    <button id="ss_x_toast_cross" type="button" title="Cancel download" style="display:inline-flex;align-items:center;justify-content:center;width:20px;height:20px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                        <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                            <line x1="18" y1="6" x2="6" y2="18"></line>
                            <line x1="6" y1="6" x2="18" y2="18"></line>
                        </svg>
                    </button>
                </div>
                <div style="width:100%;height:6px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_x_toast_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg,#9D7BFF,#3EE0A5);border-radius:999px;transition:width 0.15s ease;"></div>
                </div>
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_x_toast_bytes">0 MB / 0 MB</span>
                    <div style="display:flex;gap:8px;">
                        <span id="ss_x_toast_speed" style="color:#3EE0A5;font-weight:600;">0 MB/s</span>
                        <span id="ss_x_toast_pct" style="font-weight:700;color:#9D7BFF;">0%</span>
                    </div>
                </div>
            `;

                        document.body.appendChild(toast);
                        xSingleToast = toast;

                        var crossBtn = toast.querySelector('#ss_x_toast_cross');
                        crossBtn.onmouseenter = function () {
                            crossBtn.style.background = '#FF6B8B';
                            crossBtn.style.color = '#fff';
                            crossBtn.style.transform = 'scale(1.15)';
                        };
                        crossBtn.onmouseleave = function () {
                            crossBtn.style.background = 'rgba(255,107,139,0.2)';
                            crossBtn.style.color = '#FF6B8B';
                            crossBtn.style.transform = 'scale(1)';
                        };
                        crossBtn.onclick = function (e) {
                            e.preventDefault();
                            e.stopPropagation();
                            xSkipActiveDownload();
                        };

                        xSingleToastElements = {
                            file: toast.querySelector('#ss_x_toast_file'),
                            fill: toast.querySelector('#ss_x_toast_prog_fill'),
                            bytes: toast.querySelector('#ss_x_toast_bytes'),
                            speed: toast.querySelector('#ss_x_toast_speed'),
                            pct: toast.querySelector('#ss_x_toast_pct'),
                            cross: crossBtn
                        };
                    } else {
                        xSingleToast.style.display = 'block';
                        xSingleToast.style.opacity = '1';
                        xSingleToast.style.transform = 'translateY(0)';
                        xSingleToastElements.file.textContent = filename;
                        xSingleToastElements.fill.style.width = '0%';
                        xSingleToastElements.fill.style.background = 'linear-gradient(90deg,#9D7BFF,#3EE0A5)';
                        xSingleToastElements.pct.textContent = '0%';
                        xSingleToastElements.bytes.textContent = '0 MB / 0 MB';
                        xSingleToastElements.speed.textContent = '0 MB/s';
                        xSingleToastElements.cross.style.display = 'inline-flex';
                    }

                    return xSingleToastElements;
                }

                function xUpdateSingleToast(bytesReceived, totalBytes, speed, percent) {
                    if (!xSingleToastElements) return;
                    xSingleToastElements.fill.style.width = Math.min(100, Math.max(0, percent)) + '%';
                    xSingleToastElements.pct.textContent = Math.round(percent) + '%';
                    xSingleToastElements.bytes.textContent = xFormatBytes(bytesReceived) + ' / ' + xFormatBytes(totalBytes);
                    xSingleToastElements.speed.textContent = xFormatSpeed(speed);
                }

                function xCloseSingleToast(message, isSuccess) {
                    if (!xSingleToast) return;
                    if (message && xSingleToastElements) {
                        xSingleToastElements.file.textContent = message;
                        xSingleToastElements.cross.style.display = 'none';
                        if (isSuccess) {
                            xSingleToastElements.fill.style.width = '100%';
                            xSingleToastElements.fill.style.background = '#3EE0A5';
                        }
                    }
                    setTimeout(function () {
                        if (xSingleToast) {
                            xSingleToast.style.opacity = '0';
                            xSingleToast.style.transform = 'translateY(10px)';
                            setTimeout(function () {
                                if (xSingleToast) {
                                    xSingleToast.remove();
                                    xSingleToast = null;
                                    xSingleToastElements = null;
                                }
                            }, 300);
                        }
                    }, isSuccess ? 1800 : 800);
                }

                // ─────────────────────────────────────────────────
                // CONFIGURATION MODAL (Folder + Media Type Checkbox)
                // ─────────────────────────────────────────────────
                function xShowConfigModal(username, onStart) {
                    var existing = document.getElementById('ss_x_config_modal');
                    if (existing) existing.remove();

                    var overlay = document.createElement('div');
                    overlay.id = 'ss_x_config_modal';
                    overlay.style.cssText = [
                        'position: fixed',
                        'inset: 0',
                        'background: rgba(9, 8, 14, 0.72)',
                        'backdrop-filter: blur(8px)',
                        '-webkit-backdrop-filter: blur(8px)',
                        'z-index: 2147483646',
                        'display: flex',
                        'align-items: center',
                        'justify-content: center',
                        'padding: 16px',
                        'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif'
                    ].join(';');

                    var defaultFolder = 'x_' + username;

                    overlay.innerHTML = `
            <div style="width:440px;max-width:100%;background:#000000;border:1px solid rgba(255,255,255,0.18);border-radius:20px;padding:24px;box-shadow:0 24px 60px rgba(9,8,14,0.8);color:#F8F6FC;box-sizing:border-box;">
                <div style="display:flex;align-items:center;gap:12px;margin-bottom:18px;">
                    <div style="width:40px;height:40px;border-radius:50%;background:#9D7BFF;display:flex;align-items:center;justify-content:center;box-shadow:0 0 14px rgba(157,123,255,0.5);">
                        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                        </svg>
                    </div>
                    <div>
                        <div style="font-size:18px;font-weight:800;">Download All Posts</div>
                        <div style="font-size:13px;color:#B4AEC8;">@${username} • One by one, multi-part engine</div>
                    </div>
                </div>

                <!-- Folder Location Input -->
                <div style="margin-bottom:18px;">
                    <label style="display:block;font-size:13px;font-weight:700;color:#F8F6FC;margin-bottom:6px;">
                        Folder Location / Subfolder
                    </label>
                    <input id="ss_x_input_folder" type="text" value="${defaultFolder}" placeholder="e.g. x_${username}" 
                        style="width:100%;height:40px;background:rgba(255,255,255,0.06);border:1px solid rgba(255,255,255,0.2);border-radius:10px;padding:0 12px;font-size:14px;color:#fff;outline:none;box-sizing:border-box;transition:border-color 0.2s;" />
                    <div style="font-size:11px;color:#756E8C;margin-top:6px;line-height:1.4;">
                        Files download one by one, each over many connections, into your <b style="color:#F8F6FC">Downloads/[folder]</b> through KaivoFlow's engine.<br>
                        No memory buffering (no ZIP).
                    </div>
                </div>

                <!-- Media Filter Checkbox / Selection -->
                <div style="margin-bottom:20px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.08);border-radius:12px;padding:12px 14px;">
                    <div style="font-size:13px;font-weight:700;color:#F8F6FC;margin-bottom:10px;">
                        What media would you like to download?
                    </div>
                    
                    <div style="display:flex;flex-direction:column;gap:10px;">
                        <label style="display:flex;align-items:center;gap:10px;cursor:pointer;user-select:none;font-size:13px;">
                            <input type="radio" name="ss_x_media_type" value="video" checked style="accent-color:#9D7BFF;width:17px;height:17px;" />
                            <span><b style="color:#fff">Only Videos</b> <span style="color:#B4AEC8;">(Highest bitrate MP4 available)</span></span>
                        </label>
                        <label style="display:flex;align-items:center;gap:10px;cursor:pointer;user-select:none;font-size:13px;">
                            <input type="radio" name="ss_x_media_type" value="both" style="accent-color:#9D7BFF;width:17px;height:17px;" />
                            <span><b style="color:#fff">Both Videos & Images</b> <span style="color:#B4AEC8;">(Original HD resolution)</span></span>
                        </label>
                        <label style="display:flex;align-items:center;gap:10px;cursor:pointer;user-select:none;font-size:13px;">
                            <input type="radio" name="ss_x_media_type" value="image" style="accent-color:#9D7BFF;width:17px;height:17px;" />
                            <span><b style="color:#fff">Only Images</b></span>
                        </label>
                    </div>
                </div>

                <!-- Option: Use Post Caption as Filename -->
                <div style="margin-bottom:20px;">
                    <label style="display:flex;align-items:flex-start;gap:10px;cursor:pointer;user-select:none;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.1);border-radius:12px;padding:12px 14px;">
                        <input type="checkbox" id="ss_x_opt_caption_name" ${localStorage.getItem('ss_use_caption_name') === '1' ? 'checked' : ''} style="accent-color:#9D7BFF;width:18px;height:18px;margin-top:2px;cursor:pointer;" />
                        <div>
                            <div style="font-size:13px;font-weight:700;color:#fff;">Name files using post caption</div>
                            <div style="font-size:11px;color:#B4AEC8;margin-top:2px;line-height:1.4;">
                                Uses caption text e.g. <b style="color:#9D7BFF;">Mirnalini Ravi.jpg</b> or <b style="color:#9D7BFF;">Mirnalini Ravi_1.jpg</b> with auto-numbering <b style="color:#9D7BFF;">(2)</b> for duplicate captions.
                            </div>
                        </div>
                    </label>
                </div>

                <!-- Action Buttons -->
                <div style="display:flex;gap:10px;">
                    <button id="ss_x_btn_cancel" style="flex:1;height:42px;border-radius:999px;background:rgba(255,255,255,0.1);color:#fff;border:none;font-size:14px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                        Cancel
                    </button>
                    <button id="ss_x_btn_start" style="flex:1;height:42px;border-radius:999px;background:#9D7BFF;color:#fff;border:none;font-size:14px;font-weight:700;cursor:pointer;box-shadow:0 0 16px rgba(157,123,255,0.5);transition:background 0.2s;">
                        Start Downloading
                    </button>
                </div>
            </div>
        `;

                    document.body.appendChild(overlay);

                    var folderInput = overlay.querySelector('#ss_x_input_folder');
                    folderInput.focus();
                    folderInput.select();

                    overlay.querySelector('#ss_x_btn_cancel').onclick = function () {
                        overlay.remove();
                    };

                    overlay.querySelector('#ss_x_btn_start').onclick = function () {
                        var folder = (folderInput.value || defaultFolder).trim();
                        var selectedType = overlay.querySelector('input[name="ss_x_media_type"]:checked').value;
                        var captionChecked = !!overlay.querySelector('#ss_x_opt_caption_name').checked;

                        try {
                            localStorage.setItem('ss_use_caption_name', captionChecked ? '1' : '0');
                        } catch (e) { }

                        overlay.remove();
                        onStart({
                            folder: folder,
                            mediaType: selectedType, // 'video', 'both', or 'image'
                            useCaptionName: captionChecked
                        });
                    };
                }

                // ─────────────────────────────────────────────────
                // SEQUENTIAL DOWNLOADING RUNNER WITH VISIBLE SCROLLING
                // ─────────────────────────────────────────────────
                var xIsRunning = false;
                var xIsPaused = false;
                var xShouldStop = false;

                async function xRunSequentialDownload(username, options) {
                    if (xIsRunning) return;
                    xIsRunning = true;
                    xIsPaused = false;
                    xShouldStop = false;

                    var folder = options.folder || ('x_' + username);
                    var mediaTypeChoice = options.mediaType || 'video'; // 'video', 'both', 'image'
                    var useCaptionName = !!options.useCaptionName;
                    var captionCounts = {};

                    var processedTweetIds = new Set();
                    var stats = { scanned: 0, downloaded: 0, skipped: 0 };
                    // Files go to KaivoFlow's download engine one after another; the engine splits each over many connections.
                    var xPool = Kaivo.pool();
                    var xProg = Kaivo.progressGroup(xUpdateHudProgress);

                    var hud = xCreateHud(
                        username,
                        folder,
                        function onPauseToggle() {
                            xIsPaused = !xIsPaused; try { var pausePort = xGetPort(); if (pausePort) pausePort.postMessage({ action: xIsPaused ? 'PAUSE_DOWNLOAD' : 'RESUME_DOWNLOAD' }); } catch (e) { }
                            if (hud.btnPause) {
                                hud.btnPause.textContent = xIsPaused ? 'Resume' : 'Pause';
                                hud.btnPause.style.background = xIsPaused ? '#9D7BFF' : 'rgba(255,255,255,0.1)';
                            }
                            if (hud.badge) {
                                hud.badge.textContent = xIsPaused ? 'PAUSED' : 'RUNNING';
                                hud.badge.style.color = xIsPaused ? '#FFBE55' : '#9D7BFF';
                            }
                        },
                        function onStop() {
                            xShouldStop = true;
                            xCancelActiveDownload();
                            if (hud.status) hud.status.textContent = 'Stopping…';
                        }
                    );

                    function updateStatsDisplay() {
                        if (hud.scanned) hud.scanned.textContent = stats.scanned;
                        if (hud.downloaded) hud.downloaded.textContent = stats.downloaded;
                        if (hud.skipped) hud.skipped.textContent = stats.skipped;
                    }

                    var emptyScrollAttempts = 0;
                    var MAX_EMPTY_SCROLLS = 10;

                    try {
                        while (!xShouldStop) {
                            // Pause handler
                            while (xIsPaused && !xShouldStop) {
                                await new Promise(function (r) { setTimeout(r, 400); });
                            }
                            if (xShouldStop) break;

                            // 1. Scan current DOM for articles
                            xAdaptPage();
                            var articles = Array.from(document.querySelectorAll('article[data-testid="tweet"]'));
                            var nextArticle = null;
                            var nextTweetId = null;

                            for (var i = 0; i < articles.length; i++) {
                                var art = articles[i];
                                var tid = xExtractTweetId(art);
                                if (tid && !processedTweetIds.has(tid)) {
                                    nextArticle = art;
                                    nextTweetId = tid;
                                    break;
                                }
                            }

                            // If no unprocessed article found in visible DOM, scroll down to load more
                            if (!nextArticle) {
                                emptyScrollAttempts++;
                                hud.status.textContent = 'Loading more posts from timeline…';
                                hud.substatus.textContent = 'Scanning timeline (Attempt ' + emptyScrollAttempts + '/' + MAX_EMPTY_SCROLLS + ')';

                                // Auto-click Twitter "Retry" / "Show more" button if displayed
                                var allButtons = document.querySelectorAll('button, div[role="button"]');
                                for (var bi = 0; bi < allButtons.length; bi++) {
                                    var bText = (allButtons[bi].innerText || '').trim().toLowerCase();
                                    if (bText === 'retry' || bText === 'try again' || bText === 'show more') {
                                        try { allButtons[bi].click(); } catch (e) { }
                                        break;
                                    }
                                }

                                // Adaptive scroll jump to trigger Twitter's virtual scroll observer
                                if (emptyScrollAttempts >= 3) {
                                    window.scrollBy({ top: -200, behavior: 'smooth' });
                                    await new Promise(function (r) { setTimeout(r, 350); });
                                    window.scrollBy({ top: 950, behavior: 'smooth' });
                                } else {
                                    window.scrollBy({ top: 700, behavior: 'smooth' });
                                }

                                // Progressive delay (gives Twitter time to fetch from network on long profiles)
                                var delay = emptyScrollAttempts < 4 ? 1400 : (emptyScrollAttempts < 7 ? 2200 : 3200);
                                await new Promise(function (r) { setTimeout(r, delay); });

                                // Check if reached document bottom and no new content appeared after full attempts
                                var atBottom = (window.innerHeight + window.scrollY) >= (document.body.scrollHeight - 60);
                                if (atBottom && emptyScrollAttempts >= MAX_EMPTY_SCROLLS) {
                                    hud.status.textContent = 'Reached end of Posts timeline.';
                                    hud.substatus.textContent = 'Finished!';
                                    break;
                                }
                                continue;
                            }

                            // Reset empty scroll counter since we found a post
                            emptyScrollAttempts = 0;
                            stats.scanned++;
                            processedTweetIds.add(nextTweetId);
                            updateStatsDisplay();

                            // 2. Visible scroll to post with prominent highlight
                            nextArticle.scrollIntoView({ behavior: 'smooth', block: 'center' });

                            var oldOutline = nextArticle.style.outline;
                            var oldOutlineOffset = nextArticle.style.outlineOffset;
                            var oldBoxShadow = nextArticle.style.boxShadow;
                            var oldBorderRadius = nextArticle.style.borderRadius;
                            var oldPosition = nextArticle.style.position;

                            nextArticle.style.position = 'relative';
                            nextArticle.style.outline = '3px solid #9D7BFF';
                            nextArticle.style.outlineOffset = '4px';
                            nextArticle.style.borderRadius = '16px';
                            nextArticle.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.2), 0 0 30px rgba(157, 123, 255, 0.65)';
                            nextArticle.style.transition = 'all 0.3s ease';

                            var xTargetBadge = document.createElement('div');
                            xTargetBadge.className = 'ss_x_active_target_badge';
                            xTargetBadge.style.cssText = [
                                'position: absolute',
                                'top: 12px',
                                'right: 16px',
                                'z-index: 100',
                                'background: linear-gradient(135deg, #9D7BFF, #0284c7)',
                                'color: #ffffff',
                                'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif',
                                'font-size: 11px',
                                'font-weight: 800',
                                'letter-spacing: 0.5px',
                                'padding: 5px 12px',
                                'border-radius: 999px',
                                'box-shadow: 0 4px 14px rgba(9,8,14,0.5), 0 0 10px rgba(157,123,255,0.4)',
                                'display: flex',
                                'align-items: center',
                                'gap: 6px',
                                'pointer-events: none',
                                'transition: all 0.2s ease'
                            ].join(';');
                            xTargetBadge.innerHTML = '<span style="display:inline-block;width:7px;height:7px;border-radius:50%;background:#fff;box-shadow:0 0 6px #fff;"></span> TARGETING POST #' + stats.scanned;
                            nextArticle.appendChild(xTargetBadge);

                            hud.status.textContent = 'Inspecting post #' + stats.scanned;
                            hud.substatus.textContent = 'Tweet ID: ' + nextTweetId;

                            // Wait 400ms so user clearly sees the post in view
                            await new Promise(function (r) { setTimeout(r, 450); });

                            // 3. Filter: Retweet & Author verification
                            var isOwnPost = xIsAuthorPost(nextArticle, username);
                            if (!isOwnPost) {
                                stats.skipped++;
                                updateStatsDisplay();
                                hud.status.textContent = 'Skipped: Retweet / Repost';
                                hud.substatus.textContent = 'Not authored by @' + username;
                                if (xTargetBadge) xTargetBadge.remove();
                                nextArticle.style.outline = '2px solid #FFBE55';

                                await new Promise(function (r) { setTimeout(r, 400); });

                                nextArticle.style.outline = oldOutline;
                                nextArticle.style.outlineOffset = oldOutlineOffset;
                                nextArticle.style.boxShadow = oldBoxShadow;
                                nextArticle.style.borderRadius = oldBorderRadius;
                                nextArticle.style.position = oldPosition;
                                continue;
                            }

                            // 3b. Filter: Quote post where media belongs only to quoted user (not profile owner)
                            var quoteInfo = xCheckQuotePost(nextArticle);
                            if (quoteInfo.isQuoteOnlyMedia) {
                                stats.skipped++;
                                updateStatsDisplay();
                                hud.status.textContent = 'Skipped: Quoted Media';
                                hud.substatus.textContent = 'Media belongs to ' + (quoteInfo.quoteAuthor || 'quoted user');
                                if (xTargetBadge) xTargetBadge.remove();
                                nextArticle.style.outline = '2px solid #FFBE55';

                                await new Promise(function (r) { setTimeout(r, 400); });

                                nextArticle.style.outline = oldOutline;
                                nextArticle.style.outlineOffset = oldOutlineOffset;
                                nextArticle.style.boxShadow = oldBoxShadow;
                                nextArticle.style.borderRadius = oldBorderRadius;
                                nextArticle.style.position = oldPosition;
                                continue;
                            }

                            // 4. Fetch media data for this tweet
                            hud.status.textContent = 'Fetching media information…';
                            var tweetData = null;
                            try {
                                tweetData = await xFetchTweetMedia(nextTweetId);
                            } catch (err) {
                                console.warn('[Kaivo X] GQL error for tweet', nextTweetId, err);
                            }

                            // Check if GraphQL confirms this is a retweet or quoted post with no user media
                            if (tweetData && tweetData.isRetweet) {
                                stats.skipped++;
                                updateStatsDisplay();
                                hud.status.textContent = 'Skipped: Retweet / Repost';
                                hud.substatus.textContent = 'Not authored by @' + username;
                                if (xTargetBadge) xTargetBadge.remove();
                                nextArticle.style.outline = '2px solid #FFBE55';

                                await new Promise(function (r) { setTimeout(r, 400); });

                                nextArticle.style.outline = oldOutline;
                                nextArticle.style.outlineOffset = oldOutlineOffset;
                                nextArticle.style.boxShadow = oldBoxShadow;
                                nextArticle.style.borderRadius = oldBorderRadius;
                                nextArticle.style.position = oldPosition;
                                continue;
                            }

                            // Strictly author's own media (does not take quoted tweet media)
                            var mediaList = (tweetData && tweetData.media) || [];

                            // DOM fallback: if GraphQL returned no media, inspect the visible article in DOM
                            // DOM fallback: if GraphQL returned no media, inspect visible article in DOM (excluding quoted card)
                            if (!mediaList.length && nextArticle) {
                                var domImgs = nextArticle.querySelectorAll('[data-testid="tweetPhoto"] img, img[src*="pbs.twimg.com/media"]');
                                var qBox = xGetQuoteContainer(nextArticle);
                                var domImgs = Array.from(nextArticle.querySelectorAll('[data-testid="tweetPhoto"] img, img[src*="pbs.twimg.com/media"]'))
                                    .filter(function (img) {
                                        return !qBox || !qBox.contains(img);
                                    });
                                if (domImgs.length > 0) {
                                    domImgs.forEach(function (img) {
                                        var src = img.src || img.getAttribute('src');
                                        if (src && src.includes('pbs.twimg.com')) {
                                            mediaList.push({
                                                type: 'photo',
                                                media_url_https: src
                                            });
                                        }
                                    });
                                }
                            }
                            var toDownload = [];

                            if (mediaList.length > 0) {
                                mediaList.forEach(function (m) {
                                    if ((m.type === 'video' || m.type === 'animated_gif') && (mediaTypeChoice === 'video' || mediaTypeChoice === 'both')) {
                                        var bestVid = xGetBestVideoUrl(m.video_info && m.video_info.variants);
                                        if (bestVid) {
                                            toDownload.push({
                                                url: bestVid,
                                                type: 'video',
                                                ext: 'mp4'
                                            });
                                        }
                                    } else if (m.type === 'photo' && (mediaTypeChoice === 'image' || mediaTypeChoice === 'both')) {
                                        var origImg = xUpgradeImageUrl(m.media_url_https || m.media_url);
                                        if (origImg) {
                                            toDownload.push({
                                                url: origImg,
                                                type: 'image',
                                                ext: 'jpg'
                                            });
                                        }
                                    }
                                });
                            }

                            // Resolve tweet caption for naming if option enabled
                            var rawCaption = (tweetData && tweetData.caption) || '';
                            if (!rawCaption && nextArticle) {
                                var domText = nextArticle.querySelector('[data-testid="tweetText"]');
                                if (domText) rawCaption = domText.innerText || domText.textContent || '';
                            }

                            var postBaseName = '';
                            if (useCaptionName) {
                                var cleanCap = xSanitizeCaption(rawCaption);
                                if (cleanCap) {
                                    var capKey = cleanCap.toLowerCase();
                                    var occ = (captionCounts[capKey] || 0) + 1;
                                    captionCounts[capKey] = occ;
                                    postBaseName = occ > 1 ? (cleanCap + ' (' + occ + ')') : cleanCap;
                                }
                            }

                            // Set filenames with caption and subpost suffix _1, _2...
                            toDownload.forEach(function (item, idx) {
                                var order = idx + 1;
                                if (postBaseName) {
                                    item.filename = (toDownload.length > 1)
                                        ? (postBaseName + '_' + order + '.' + item.ext)
                                        : (postBaseName + '.' + item.ext);
                                } else {
                                    item.filename = 'x_' + username + '_' + nextTweetId + '_' + String(order).padStart(3, '0') + '_' + item.type + '.' + item.ext;
                                }
                            });

                            if (!toDownload.length) {
                                stats.skipped++;
                                updateStatsDisplay();
                                hud.status.textContent = 'No matching media in post';
                                hud.substatus.textContent = 'Skipping to next…';

                                await new Promise(function (r) { setTimeout(r, 300); });

                                nextArticle.style.outline = oldOutline;
                                nextArticle.style.boxShadow = oldBoxShadow;
                                nextArticle.style.borderRadius = oldBorderRadius;
                                continue;
                            }

                            // 5. Hand each media item to the download engine, one after another
                            for (var d = 0; d < toDownload.length; d++) {
                                if (xShouldStop) break;
                                var item = toDownload[d];

                                if (xTargetBadge) {
                                    xTargetBadge.innerHTML = '<span style="display:inline-block;width:7px;height:7px;border-radius:50%;background:#3EE0A5;box-shadow:0 0 6px #3EE0A5;"></span> ITEM ' + (d + 1) + '/' + toDownload.length + ' [' + item.type.toUpperCase() + ']';
                                }

                                await xPool.add(function (item, label) {
                                    return async function () {
                                        // Named only when it really starts, so the card matches the progress bar.
                                        hud.status.textContent = label;
                                        hud.substatus.textContent = item.filename;
                                        try {
                                            await xDownloadFileDirect(item.url, item.filename, folder, function onProgress(p) {
                                                xProg.set(item.filename, p);
                                            });
                                            stats.downloaded++;
                                            updateStatsDisplay();
                                        } catch (dlErr) {
                                            stats.skipped++;
                                            updateStatsDisplay();
                                            if (!(dlErr && (dlErr.isSkipped || dlErr.message === 'SKIPPED_BY_USER'))) {
                                                console.error('[Kaivo X] Download error:', dlErr);
                                            }
                                        } finally {
                                            xProg.done(item.filename);
                                            if (!xProg.count) xHideHudProgress();
                                        }
                                    };
                                }(item, 'Downloading ' + item.type + ' (' + (d + 1) + '/' + toDownload.length + ')'));
                            }

                            // Restore article outline with glowing completion
                            if (xTargetBadge) {
                                xTargetBadge.style.background = 'linear-gradient(135deg, #3EE0A5, #059669)';
                                xTargetBadge.innerHTML = 'Post #' + stats.scanned + ' · ' + toDownload.length + ' file' + (toDownload.length === 1 ? '' : 's') + ' downloading';
                            }
                            nextArticle.style.outline = '3px solid #3EE0A5';
                            nextArticle.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.2), 0 0 28px rgba(62, 224, 165, 0.7)';
                            await new Promise(function (r) { setTimeout(r, 450); });

                            if (xTargetBadge) xTargetBadge.remove();

                            nextArticle.style.outline = oldOutline;
                            nextArticle.style.outlineOffset = oldOutlineOffset;
                            nextArticle.style.boxShadow = oldBoxShadow;
                            nextArticle.style.borderRadius = oldBorderRadius;
                            nextArticle.style.position = oldPosition;

                            // Short delay between posts for smooth user observation
                            await new Promise(function (r) { setTimeout(r, 400); });
                        }
                        // Scanning is done; wait for the files still downloading.
                        if (xPool.active || xPool.waiting) {
                            hud.status.textContent = 'Finishing downloads…';
                            hud.substatus.textContent = (xPool.active + xPool.waiting) + ' file(s) left';
                        }
                        await xPool.drain();
                    } finally {
                        xIsRunning = false;
                        if (hud.badge) {
                            hud.badge.textContent = xShouldStop ? 'STOPPED' : 'FINISHED';
                            hud.badge.style.color = xShouldStop ? '#FF6B8B' : '#3EE0A5';
                        }
                        if (hud.status) {
                            hud.status.textContent = xShouldStop ? 'Download stopped.' : 'All posts completed';
                        }
                        if (hud.substatus) {
                            hud.substatus.textContent = 'Downloaded: ' + stats.downloaded + ' • Folder: ' + folder;
                        }
                        if (hud.btnPause) hud.btnPause.style.display = 'none';
                        if (hud.btnStop) {
                            hud.btnStop.textContent = 'Close';
                            hud.btnStop.style.background = '#9D7BFF';
                            hud.btnStop.style.color = '#fff';
                            hud.btnStop.style.border = 'none';
                            hud.btnStop.onclick = function () {
                                if (xHud) xHud.remove();
                                xHud = null;
                            };
                        }
                    }
                }

                // ─────────────────────────────────────────────────
                // PROFILE HEADER BUTTON INJECTION
                // ─────────────────────────────────────────────────
                function xInjectProfileButton() {
                    if (!xIsProfilePage()) return;
                    var username = xGetProfileUsername();
                    if (!username) return;

                    var userActionsBtn = document.querySelector('[data-testid="userActions"]');
                    if (!userActionsBtn) return;
                    var actionsRow = userActionsBtn.parentElement;
                    if (!actionsRow) return;

                    var existingBtn = document.querySelector('.ss_x_profile_dl_btn');
                    if (existingBtn && existingBtn.getAttribute('data-user') === username) return;
                    if (existingBtn) existingBtn.remove();
                    // On a narrow screen the row has no room: the button gets its own full-width line below it.
                    var ownLine = actionsRow.offsetWidth > 0 && actionsRow.offsetWidth < 520;

                    var btn = document.createElement('button');
                    btn.className = 'ss_x_profile_dl_btn';
                    btn.setAttribute('data-user', username);
                    btn.title = 'Download All Posts from @' + username;
                    btn.style.cssText = [
                        'display: inline-flex',
                        'align-items: center',
                        'justify-content: center',
                        'gap: 6px',
                        'padding: 0 16px',
                        'height: 36px',
                        'border-radius: 9999px',
                        'background: #9D7BFF',
                        'color: #ffffff',
                        'font-size: 14px',
                        'font-weight: 700',
                        'border: none',
                        'cursor: pointer',
                        'box-shadow: 0 2px 8px rgba(157, 123, 255, 0.4)',
                        'transition: background 0.15s, transform 0.1s',
                        'margin-right: 8px',
                        'white-space: nowrap',
                        'outline: none'
                    ].join(';');

                    btn.innerHTML = `
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
            <span>Download All</span>
        `;

                    btn.onmouseenter = function () {
                        btn.style.background = '#1a8cd8';
                        btn.style.transform = 'scale(1.02)';
                    };
                    btn.onmouseleave = function () {
                        btn.style.background = '#9D7BFF';
                        btn.style.transform = 'scale(1)';
                    };

                    btn.onclick = function (e) {
                        e.preventDefault();
                        e.stopPropagation();
                        if (xIsRunning) {
                            if (xHud) xHud.scrollIntoView({ behavior: 'smooth' });
                            return;
                        }
                        xShowConfigModal(username, function (cfg) {
                            xRunSequentialDownload(username, cfg);
                        });
                    };

                    if (ownLine) {
                        btn.style.width = 'calc(100% - 32px)';
                        btn.style.margin = '12px 16px 4px';
                        btn.style.height = '40px';
                        btn.style.display = 'flex';
                        // Climb to the first full-width block (not a side-by-side row), so the line never squeezes X's own buttons.
                        var line = actionsRow;
                        var vw = window.innerWidth || document.documentElement.clientWidth;
                        while (line.parentElement && line.parentElement !== document.body) {
                            var parent = line.parentElement;
                            var cs = getComputedStyle(parent);
                            var sideBySide = /flex/.test(cs.display) && !/column/.test(cs.flexDirection);
                            if (parent.offsetWidth >= vw * 0.9 && !sideBySide) break;
                            line = parent;
                        }
                        line.parentElement.insertBefore(btn, line.nextSibling);
                    } else {
                        actionsRow.insertBefore(btn, userActionsBtn);
                    }
                }

                // ─────────────────────────────────────────────────
                // SINGLE TWEET DOWNLOAD BUTTON INJECTION
                // ─────────────────────────────────────────────────
                function xInjectTweetButton(article) {
                    if (article.getAttribute('data-ss-tweet-dl')) return;

                    var tweetId = xExtractTweetId(article);
                    if (!tweetId) return;

                    var mediaHost = article.querySelector('[data-testid="tweetPhoto"], [data-testid="videoPlayer"], [data-testid="videoComponent"]');
                    if (!mediaHost) return;

                    var host = mediaHost;
                    try {
                        var p = host.parentElement;
                        if (p && p.offsetWidth >= host.offsetWidth * 0.85) host = p;
                    } catch (e) { }

                    if (window.getComputedStyle(host).position === 'static') {
                        host.style.position = 'relative';
                    }

                    var btn = document.createElement('div');
                    btn.className = 'ss_x_single_dl_btn';
                    btn.title = 'Download Media (Highest Quality)';
                    btn.style.cssText = [
                        'position: absolute',
                        'top: 10px',
                        'right: 10px',
                        'z-index: 9999',
                        'width: 32px',
                        'height: 32px',
                        'border-radius: 50%',
                        'background: rgba(18, 16, 28, 0.78)',
                        'backdrop-filter: blur(8px)',
                        'border: 1px solid rgba(255, 255, 255, 0.2)',
                        'cursor: pointer',
                        'display: flex',
                        'align-items: center',
                        'justify-content: center',
                        'color: #ffffff',
                        'box-shadow: 0 4px 12px rgba(9, 8, 14, 0.4)',
                        'transition: transform 0.15s, background 0.15s'
                    ].join(';');

                    btn.innerHTML = `
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
        `;

                    btn.onmouseenter = function () {
                        btn.style.background = '#9D7BFF';
                        btn.style.transform = 'scale(1.1)';
                    };
                    btn.onmouseleave = function () {
                        btn.style.background = 'rgba(18, 16, 28, 0.78)';
                        btn.style.transform = 'scale(1)';
                    };

                    btn.onclick = async function (e) {
                        e.preventDefault();
                        e.stopPropagation();

                        btn.style.pointerEvents = 'none';
                        btn.innerHTML = `
                <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5">
                    <circle cx="12" cy="12" r="9" stroke-opacity="0.25"/>
                    <path d="M12 3a9 9 0 0 1 9 9">
                        <animateTransform attributeName="transform" type="rotate" from="0 12 12" to="360 12 12" dur="0.8s" repeatCount="indefinite"/>
                    </path>
                </svg>
            `;

                        try {
                            var data = await xFetchTweetMedia(tweetId);
                            var username = data.username || 'user';
                            var media = data.media || [];
                            var media = (data.media && data.media.length) ? data.media : (data.quotedMedia && data.quotedMedia.length ? data.quotedMedia : (data.retweetMedia || []));

                            if (!media || !media.length) {
                                throw new Error('No media found in tweet');
                            }

                            // Extract tweet caption/text for clean file naming
                            var rawCaption = data.caption || '';
                            if (!rawCaption && article) {
                                var domText = article.querySelector('[data-testid="tweetText"]');
                                if (domText) rawCaption = domText.innerText || domText.textContent || '';
                            }
                            var cleanCap = xSanitizeCaption(rawCaption, 80);

                            for (var idx = 0; idx < media.length; idx++) {
                                var m = media[idx];
                                var order = idx + 1;
                                if (m.type === 'video' || m.type === 'animated_gif') {
                                    var bestVid = xGetBestVideoUrl(m.video_info && m.video_info.variants);
                                    if (bestVid) {
                                        var filename = cleanCap
                                            ? (media.length > 1 ? (cleanCap + '_' + order + '.mp4') : (cleanCap + '.mp4'))
                                            : ('x_' + username + '_' + tweetId + '_' + String(order).padStart(3, '0') + '_video.mp4');

                                        xShowSingleDownloadToast(filename);
                                        await xDownloadFileDirect(bestVid, filename, '', function onProgress(p) {
                                            xUpdateSingleToast(p.bytesReceived, p.totalBytes, p.speed, p.percent);
                                        });
                                        xCloseSingleToast('Saved: ' + filename, true);
                                    }
                                } else if (m.type === 'photo') {
                                    var origImg = xUpgradeImageUrl(m.media_url_https || m.media_url);
                                    if (origImg) {
                                        var imgName = cleanCap
                                            ? (media.length > 1 ? (cleanCap + '_' + order + '.jpg') : (cleanCap + '.jpg'))
                                            : ('x_' + username + '_' + tweetId + '_' + String(order).padStart(3, '0') + '_image.jpg');

                                        xShowSingleDownloadToast(imgName);
                                        await xDownloadFileDirect(origImg, imgName, '', function onProgress(p) {
                                            xUpdateSingleToast(p.bytesReceived, p.totalBytes, p.speed, p.percent);
                                        });
                                        xCloseSingleToast('Saved: ' + imgName, true);
                                    }
                                }
                            }

                    btn.style.background = '#3EE0A5';
                    btn.innerHTML = `
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M5 13l4 4L19 7"/>
                        </svg>
                    `;
                } catch (err) {
                    if (err && (err.isSkipped || err.message === 'SKIPPED_BY_USER')) {
                        xCloseSingleToast('Download cancelled', false);
                    } else {
                        console.error('[Kaivo X] Single tweet error:', err);
                        xCloseSingleToast('Download failed', false);
                        btn.style.background = '#FF6B8B';
                    }
                } finally {
                    setTimeout(function () {
                        btn.style.pointerEvents = 'auto';
                        btn.style.background = 'rgba(18, 16, 28, 0.78)';
                        btn.innerHTML = `
                            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                            </svg>
                        `;
                    }, 2000);
                }
            };

            host.appendChild(btn);
            article.setAttribute('data-ss-tweet-dl', '1');
        }

    // ─────────────────────────────────────────────────
    // LIGHTBOX MODAL DOWNLOAD BUTTON
    // ─────────────────────────────────────────────────
    function xInjectLightboxButton() {
        var m = location.href.match(/\/status\/(\d+)\/(?:photo|video)\//);
        if (!m) {
            var existing = document.getElementById('ss_x_lightbox_btn');
            if (existing) existing.remove();
            return;
        }

        var tweetId = m[1];
        var closeBtn = document.querySelector('[aria-label="Close"]');
        if (!closeBtn) return;

        var existingBtn = document.getElementById('ss_x_lightbox_btn');
        if (existingBtn) {
            existingBtn.setAttribute('data-tweet-id', tweetId);
            return;
        }

        var btn = document.createElement('div');
        btn.id = 'ss_x_lightbox_btn';
        btn.setAttribute('data-tweet-id', tweetId);
        btn.title = 'Download Media (Highest Quality)';
        btn.style.cssText = [
            'position: fixed',
            'top: 14px',
            'left: 64px',
            'z-index: 2147483640',
            'width: 36px',
            'height: 36px',
            'border-radius: 50%',
            'background: rgba(18, 16, 28, 0.8)',
            'backdrop-filter: blur(8px)',
            'border: 1px solid rgba(255, 255, 255, 0.2)',
            'cursor: pointer',
            'display: flex',
            'align-items: center',
            'justify-content: center',
            'color: #ffffff',
            'box-shadow: 0 4px 12px rgba(9, 8, 14, 0.4)',
            'transition: transform 0.15s, background 0.15s'
        ].join(';');

        btn.innerHTML = `
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
        `;

        btn.onclick = async function (e) {
            e.preventDefault();
            e.stopPropagation();
            var tid = btn.getAttribute('data-tweet-id');
            if (!tid) return;

            btn.style.background = '#9D7BFF';
            try {
                var data = await xFetchTweetMedia(tid);
                var username = data.username || 'user';
                var media = (data.media && data.media.length) ? data.media : (data.quotedMedia && data.quotedMedia.length ? data.quotedMedia : (data.retweetMedia || []));

                if (!media || !media.length) {
                    throw new Error('No media found in tweet');
                }

                for (var idx = 0; idx < media.length; idx++) {
                    var item = media[idx];
                    var order = idx + 1;
                    if (item.type === 'video' || item.type === 'animated_gif') {
                        var bestVid = xGetBestVideoUrl(item.video_info && item.video_info.variants);
                        if (bestVid) {
                            var filename = 'x_' + username + '_' + tid + '_' + String(order).padStart(3, '0') + '_video.mp4';
                            xShowSingleDownloadToast(filename);
                            await xDownloadFileDirect(bestVid, filename, '', function onProgress(p) {
                                xUpdateSingleToast(p.bytesReceived, p.totalBytes, p.speed, p.percent);
                            });
                            xCloseSingleToast('Saved: ' + filename, true);
                        }
                    } else if (item.type === 'photo') {
                        var origImg = xUpgradeImageUrl(item.media_url_https || item.media_url);
                        if (origImg) {
                            var imgName = 'x_' + username + '_' + tid + '_' + String(order).padStart(3, '0') + '_image.jpg';
                            xShowSingleDownloadToast(imgName);
                            await xDownloadFileDirect(origImg, imgName, '', function onProgress(p) {
                                xUpdateSingleToast(p.bytesReceived, p.totalBytes, p.speed, p.percent);
                            });
                            xCloseSingleToast('Saved: ' + imgName, true);
                        }
                    }
                }
                btn.style.background = '#3EE0A5';
            } catch (err) {
                if (err && (err.isSkipped || err.message === 'SKIPPED_BY_USER')) {
                    xCloseSingleToast('Download cancelled', false);
                } else {
                    btn.style.background = '#FF6B8B';
                    xCloseSingleToast('Download failed', false);
                }
            } finally {
                setTimeout(function () {
                    btn.style.background = 'rgba(18, 16, 28, 0.8)';
                }, 2000);
            }
        };

        document.body.appendChild(btn);
    }

    // ─────────────────────────────────────────────────
    // PROFILE MEDIA GRID CARD BUTTON INJECTION (Instagram-style)
    // ─────────────────────────────────────────────────
    function xInjectGridCardButtons() {
        var gridAnchors = document.querySelectorAll('a[href*="/status/"][href*="/photo/"], a[href*="/status/"][href*="/video/"]');
        if (!gridAnchors || !gridAnchors.length) return;

        gridAnchors.forEach(function (anchor) {
            // Ignore in-feed tweet articles (they have their own per-tweet button)
            if (anchor.closest('article')) return;
            if (anchor.querySelector('.ss_x_grid_dl_btn')) return;

            var hrefVal = anchor.getAttribute('href') || anchor.href || '';
            var m = hrefVal.match(/\/([^\/]+)\/status\/(\d+)\/(photo|video)\/(\d+)/);
            if (!m) return;

            var username = m[1];
            var tweetId = m[2];
            var mediaType = m[3];
            var mediaOrder = parseInt(m[4], 10) || 1;

            if (window.getComputedStyle(anchor).position === 'static') {
                anchor.style.position = 'relative';
            }

            var btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'ss_x_grid_dl_btn';
            btn.title = 'Download Media (Highest Quality)';
            btn.style.cssText = [
                'position: absolute',
                'top: 8px',
                'left: 8px',
                'z-index: 10',
                'width: 32px',
                'height: 32px',
                'border-radius: 50%',
                'background: rgba(18, 16, 28, 0.85)',
                'backdrop-filter: blur(8px)',
                '-webkit-backdrop-filter: blur(8px)',
                'border: 1px solid rgba(255, 255, 255, 0.25)',
                'color: #ffffff',
                'display: flex',
                'align-items: center',
                'justify-content: center',
                'cursor: pointer',
                'padding: 0',
                'box-shadow: 0 4px 12px rgba(9, 8, 14, 0.5)',
                'transition: transform 0.15s ease, background 0.15s ease',
                'outline: none'
            ].join(';');

            btn.innerHTML = `
                <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                    <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                </svg>
            `;

            btn.onmouseenter = function () {
                btn.style.transform = 'scale(1.12)';
                btn.style.background = '#9D7BFF';
            };
            btn.onmouseleave = function () {
                btn.style.transform = 'scale(1)';
                btn.style.background = 'rgba(18, 16, 28, 0.85)';
            };

            btn.addEventListener('mousedown', function (e) {
                e.stopPropagation();
            }, true);
            btn.addEventListener('pointerdown', function (e) {
                e.stopPropagation();
            }, true);

            btn.addEventListener('click', async function (e) {
                e.preventDefault();
                e.stopPropagation();
                e.stopImmediatePropagation();

                btn.style.pointerEvents = 'none';
                btn.innerHTML = `
                    <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5">
                        <circle cx="12" cy="12" r="9" stroke-opacity="0.25"/>
                        <path d="M12 3a9 9 0 0 1 9 9">
                            <animateTransform attributeName="transform" type="rotate" from="0 12 12" to="360 12 12" dur="0.8s" repeatCount="indefinite"/>
                        </path>
                    </svg>
                `;

                try {
                    var tweetData = null;
                    try {
                        tweetData = await xFetchTweetMedia(tweetId);
                    } catch (gqlErr) {
                        console.warn('[Kaivo X] Grid GQL fetch warning:', gqlErr);
                    }

                    var mediaList = (tweetData && (tweetData.media && tweetData.media.length ? tweetData.media : (tweetData.quotedMedia && tweetData.quotedMedia.length ? tweetData.quotedMedia : (tweetData.retweetMedia || [])))) || [];
                    var targetMedia = null;
                    if (mediaList.length > 0) {
                        targetMedia = mediaList[mediaOrder - 1] || mediaList[0];
                    }

                    var downloadUrl = null;
                    var ext = 'jpg';
                    var isVideo = false;

                    if (targetMedia) {
                        if (targetMedia.type === 'video' || targetMedia.type === 'animated_gif') {
                            downloadUrl = xGetBestVideoUrl(targetMedia.video_info && targetMedia.video_info.variants);
                            ext = 'mp4';
                            isVideo = true;
                        } else {
                            downloadUrl = xUpgradeImageUrl(targetMedia.media_url_https || targetMedia.media_url);
                            ext = (downloadUrl && downloadUrl.includes('format=png')) ? 'png' : 'jpg';
                        }
                    }

                    // Reliable fallback directly from card DOM image
                    if (!downloadUrl) {
                        var cardImg = anchor.querySelector('img');
                        if (cardImg && cardImg.src) {
                            downloadUrl = xUpgradeImageUrl(cardImg.src);
                            ext = (downloadUrl && downloadUrl.includes('format=png')) ? 'png' : 'jpg';
                        }
                    }

                    if (!downloadUrl) {
                        throw new Error('Could not find media download URL');
                    }

                    var useCaptionName = localStorage.getItem('ss_use_caption_name') === '1';
                    var rawCaption = (tweetData && tweetData.caption) || '';
                    var cleanCap = useCaptionName ? xSanitizeCaption(rawCaption) : '';

                    var filename = cleanCap
                        ? (cleanCap + (mediaOrder > 1 ? ('_' + mediaOrder) : '') + '.' + ext)
                        : ('x_' + username + '_' + tweetId + '_' + String(mediaOrder).padStart(3, '0') + '_' + (isVideo ? 'video' : 'image') + '.' + ext);

                    xShowSingleDownloadToast(filename);
                    await xDownloadFileDirect(downloadUrl, filename, '', function onProgress(p) {
                        xUpdateSingleToast(p.bytesReceived, p.totalBytes, p.speed, p.percent);
                    });
                    xCloseSingleToast('Saved: ' + filename, true);

                    btn.style.background = '#3EE0A5';
                    btn.innerHTML = `
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M5 13l4 4L19 7"/>
                        </svg>
                    `;
                } catch (err) {
                    if (err && (err.isSkipped || err.message === 'SKIPPED_BY_USER')) {
                        xCloseSingleToast('Download cancelled', false);
                    } else {
                        console.error('[Kaivo X] Grid download error:', err);
                        xCloseSingleToast('Download failed', false);
                        btn.style.background = '#FF6B8B';
                    }
                } finally {
                    setTimeout(function () {
                        btn.style.pointerEvents = 'auto';
                        btn.style.background = 'rgba(18, 16, 28, 0.85)';
                        btn.innerHTML = `
                            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                            </svg>
                        `;
                    }, 2000);
                }
            }, true);

            anchor.appendChild(btn);
        });
    }

    // ─────────────────────────────────────────────────
    // SCANNER & MUTATION OBSERVER
    // ─────────────────────────────────────────────────
    function xScanPage() {
        try {
            xAdaptPage();
            xInjectProfileButton();
            xInjectLightboxButton();
            xInjectGridCardButtons();

            var articles = document.querySelectorAll('article[data-testid="tweet"]');
            for (var i = 0; i < articles.length; i++) {
                xInjectTweetButton(articles[i]);
            }
        } catch (e) {
            console.error('[Kaivo X] scan error:', e);
        }
    }

    var scanTimer = null;
    var observer = new MutationObserver(function () {
        if (scanTimer) clearTimeout(scanTimer);
        scanTimer = setTimeout(xScanPage, 350);
    });

    observer.observe(document.body, { childList: true, subtree: true });

    // Initial scans
    xScanPage();
    setTimeout(xScanPage, 1000);
    setTimeout(xScanPage, 2500);

    
    // ─────────────────────────────────────────────────
    // AUTO TOKEN EXTRACTION FROM PAGE STATE
    // ─────────────────────────────────────────────────
    function xExtractTokenFromPageState() {
        // The Bearer token is often in window.__INITIAL_STATE__ or similar
        // Search common locations
        const searchLocations = [
            () => window.__INITIAL_STATE__?.auth?.bearer_token,
            () => window.__INITIAL_STATE__?.auth?.token,
            () => window.__INITIAL_STATE__?.user?.bearer_token,
            () => window.__REDUX_STATE__?.auth?.bearer_token,
            () => window.__REDUX_STATE__?.auth?.token,
            () => window.webComponentsRegistry?.auth?.bearer_token,
            () => window._sharedData?.auth?.bearer_token
        ];
        
        for (const getter of searchLocations) {
            try {
                const token = getter();
                if (token && typeof token === 'string' && token.length > 50 && token.startsWith('AAAAAAAA')) {
                    console.log('[Kaivo X] Found Bearer token in page state');
                    return token;
                }
            } catch (e) {}
        }
        return null;
    }
    
    // Try to extract and save token on load
    setTimeout(() => {
        const token = xExtractTokenFromPageState();
        if (token) {
            chrome.storage.sync.set({ x_bearer_token: token }, () => {
                console.log('[Kaivo X] Auto-saved Bearer token from page state');
                X_BEARER_TOKEN = token;
            });
        } else {
            console.log('[Kaivo X] No Bearer token found in page state, will try fetch hook');
        }
    }, 3000);
    
    console.log('[Kaivo X] Auto token extraction armed');
    // ─────────────────────────────────────────────────
    // MAIN WORLD FETCH HOOK (via background scripting)
    // ─────────────────────────────────────────────────
    // Listen for token from main world (injected by background)
    window.addEventListener('message', function(event) {
        if (event.data && event.data.type === 'OMNISAVER_TOKEN_CAPTURED' && event.data.token) {
            console.log('[Kaivo X] Captured Bearer token from main world');
            chrome.runtime.sendMessage({
                type: 'SAVE_BEARER_TOKEN',
                token: event.data.token
            }, function(response) {
                if (response && response.success) {
                    console.log('[Kaivo X] Token saved:', response.message);
                    X_BEARER_TOKEN = event.data.token;
                }
            });
        }
    });

    // Request background to inject fetch hook into main world
    chrome.runtime.sendMessage({ type: 'INJECT_FETCH_HOOK' }, function(response) {
        if (response && response.success) {
            console.log('[Kaivo X] Main world fetch hook injected');
        } else {
            console.warn('[Kaivo X] Failed to inject fetch hook:', response?.error);
        }
    });


    console.log('[Kaivo X] v3.0 Downloader active.');
    // ─────────────────────────────────────────────────
    // EXTERNAL TOKEN INJECTION (via postMessage from console)
    // ─────────────────────────────────────────────────
    window.addEventListener('message', function(event) {
        if (event.data && event.data.type === 'OMNISAVER_SAVE_TOKEN' && event.data.token) {
            console.log('[Kaivo X] Received token via postMessage, saving to storage');
            chrome.runtime.sendMessage({
                type: 'SAVE_BEARER_TOKEN',
                token: event.data.token
            }, function(response) {
                if (response && response.success) {
                    console.log('[Kaivo X] Token saved successfully:', response.message);
                    X_BEARER_TOKEN = event.data.token;
                } else {
                    console.error('[Kaivo X] Failed to save token:', response);
                }
            });
        }
    });

})();
