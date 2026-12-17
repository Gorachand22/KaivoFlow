/**
 * Kaivo – Unified Instagram Downloader Engine
 * 
 * Features:
 *  1. Modern v3 Profile "Download All":
 *     - Row-by-row grid scanning with adaptive auto-scroll
 *     - Full carousel / sidecar support (sequentially extracts all media per post)
 *     - Zero ZIP / Zero RAM memory accumulation: Direct streaming sequential downloads via Chrome Downloads API
 *     - Real-time download progress HUD with live byte counter, percentage, and speed
 *     - Pause, resume, and prominent red Cross (✕) skip button to skip media
 *     - Clean modal with range filtering (All, Count, Date range)
 *  2. Modern v3 Grid Card Buttons:
 *     - 32x32 sleek 1-click download button on every post/reel card in the profile/explore grid
 *  3. Modern v3 1-Click Single Post Downloader:
 *     - Compact floating toast for 1-click single post downloads with cancel cross
 *     - Saves directly to default Downloads folder WITHOUT creating subfolders
 *  4. Story & Highlight Downloader:
 *     - Story viewer download button injection (addbutndow)
 *     - React Fiber MAIN world video sniffer integration via SSvideoURL
 *     - Reels / Highlights media API resolution
 *     - Direct visible video / image fallback
 *  5. Standalone Video & Reel Overlays:
 *     - Overlay buttons for individual feed videos, standalone Reels, and explore media
 *  6. Single Image Overlays:
 *     - Standalone image download buttons for articles & dialogs
 */

(function () {
    "use strict";

    // Only run in top window
    if (window !== window.top) return;

    // Guard against duplicate initialization if script is re-executed by background
    if (window.__ssInstagramContentScriptLoaded) {
        // If already loaded and re-executed while watching stories, trigger story download immediately
        if (location.pathname.includes('/stories/')) {
            if (typeof window.__ssDownloadStoryNow === 'function') {
                window.__ssDownloadStoryNow();
            }
        }
        return;
    }
    window.__ssInstagramContentScriptLoaded = true;

    // =========================================================================
    // SECTION 1: CORE UTILITIES & PLATFORM HELPERS
    // =========================================================================

    function violetIsWindowsClient() {
        try {
            var uaPlatform = navigator.userAgentData && navigator.userAgentData.platform;
            return /win/i.test([uaPlatform, navigator.platform, navigator.userAgent].join(" "));
        } catch (e) {
            return false;
        }
    }

    function violetIgNamePart(value, fallback) {
        return String(value || fallback || "unknown")
            .normalize("NFD").replace(/[\u0300-\u036f]/g, "")
            .replace(/[^\w.-]+/g, "_")
            .replace(/^_+|_+$/g, "")
            .replace(/_{2,}/g, "_") || String(fallback || "unknown");
    }

    function violetBestImageUrl(candidates) {
        if (!candidates || !candidates.length) return "";
        return candidates.slice().sort(function (a, b) {
            return ((b.width || 0) * (b.height || 0)) - ((a.width || 0) * (a.height || 0));
        })[0].url || "";
    }

    function violetCurrentStoryId() {
        var match = location.pathname.match(/\/stories\/[^\/?#]+\/([^\/?#]+)/);
        return match && match[1] ? match[1] : "";
    }

    function violetCurrentStoryUsername() {
        var match = location.pathname.match(/\/stories\/([^\/?#]+)/);
        return match && match[1] ? decodeURIComponent(match[1]) : "";
    }

    function violetCurrentHighlightId() {
        var match = location.pathname.match(/\/stories\/highlights\/([^\/?#]+)/);
        return match && match[1] ? decodeURIComponent(match[1]) : "";
    }

    function violetStoryFilename(username, order, type) {
        return ["ig", violetIgNamePart(username, "unknown_channel"), "story", String(order || 1).padStart(3, "0"), type || "media"].join("_");
    }

    function buildIgFileBase(username, postCode, order, type) {
        return ["ig", violetIgNamePart(username, "unknown_channel"), violetIgNamePart(postCode, "post"), String(order || 1).padStart(3, "0"), type || "media"].join("_");
    }

    function violetNormalizeIgMediaUrl(url) {
        return String(url || "")
            .replace(/\\u0026/g, "&")
            .replace(/&amp;/g, "&")
            .replace(/\\\//g, "/")
            .trim();
    }

    function violetNormalizeIgVideoDownloadUrl(url) {
        url = violetNormalizeIgMediaUrl(url);
        if (!url) return "";
        try {
            var parsed = new URL(url);
            ["bytestart", "byteend", "range"].forEach(function (key) {
                parsed.searchParams.delete(key);
            });
            return parsed.toString();
        } catch (e) {
            return url
                .replace(/([?&])(?:bytestart|byteend|range)=[^&]+/gi, "$1")
                .replace(/[?&]+$/, "");
        }
    }

    function normalizeIgVideoUrl(url) {
        return violetNormalizeIgVideoDownloadUrl(url);
    }

    function violetIsBadIgVideoPart(url) {
        url = violetNormalizeIgMediaUrl(url);
        try {
            var parsed = new URL(url);
            var path = decodeURIComponent(parsed.pathname || "");
            var tag = parsed.searchParams.get("tag") || "";
            return /dashinit|init\.mp4|(?:^|[_\/.-])audio(?:[_\/.-]|$)|audio_dashinit|_audio_/i.test(path + " " + tag);
        } catch (e) {
            return /dashinit|init\.mp4|(?:^|[_\/.-])audio(?:[_\/.-]|$)|audio_dashinit|_audio_/i.test(url);
        }
    }

    function violetIsDirectIgVideoUrl(url) {
        url = violetNormalizeIgVideoDownloadUrl(url);
        return !!url && !/^blob:/i.test(url) && !violetIsBadIgVideoPart(url) && (/\.(?:mp4|m4v)(?:[?#]|$)/i.test(url) || /video\.[^\/]+fbcdn\.net/i.test(url));
    }

    function isIgDirectVideoUrl(url) {
        return violetIsDirectIgVideoUrl(url);
    }

    function isIgProfileGridPage() {
        return /instagram\.com\/(?!p\/|reel\/|reels\/|tv\/|stories\/|explore\/)[^\/]+\/?$/.test(location.href);
    }

    function violetVisibleRect(el) {
        if (!el || el.offsetParent === null) return null;
        var rect = el.getBoundingClientRect();
        if (rect.width < 80 || rect.height < 80) return null;
        if (rect.bottom <= 0 || rect.top >= innerHeight || rect.right <= 0 || rect.left >= innerWidth) return null;
        return rect;
    }

    function violetVisibleArea(el) {
        var rect = violetVisibleRect(el);
        if (!rect) return 0;
        return rect.width * rect.height;
    }

    function violetBestVisibleImageUrl() {
        var best = null;
        var bestArea = 0;
        var images = document.querySelectorAll("img");
        for (var i = 0; i < images.length; i++) {
            var image = images[i];
            var area = violetVisibleArea(image);
            if (area < bestArea || area < 30000) continue;
            var src = image.currentSrc || image.src || "";
            var srcset = image.srcset || "";
            if (!/cdninstagram\.com|fbcdn\.net/i.test(src + " " + srcset)) continue;
            best = image;
            bestArea = area;
        }
        if (!best) return "";
        if (best.srcset) {
            var parts = best.srcset.split(",").map(function (part) { return part.trim(); }).filter(Boolean);
            if (parts.length) return violetNormalizeIgMediaUrl(parts[parts.length - 1].split(/\s+/)[0]);
        }
        return violetNormalizeIgMediaUrl(best.currentSrc || best.src || "");
    }

    function violetBestVisibleVideoUrl() {
        var videos = document.querySelectorAll("video");
        var bestVideo = null;
        var bestArea = 0;
        for (var i = 0; i < videos.length; i++) {
            var area = violetVisibleArea(videos[i]);
            if (area > bestArea) {
                bestVideo = videos[i];
                bestArea = area;
            }
        }
        if (bestVideo) {
            var candidates = [bestVideo.currentSrc, bestVideo.src, bestVideo.getAttribute("src")];
            var sources = bestVideo.querySelectorAll ? bestVideo.querySelectorAll("source[src]") : [];
            for (var s = 0; s < sources.length; s++) candidates.push(sources[s].src || sources[s].getAttribute("src"));
            for (var c = 0; c < candidates.length; c++) {
                var candidate = violetNormalizeIgVideoDownloadUrl(candidates[c]);
                if (violetIsDirectIgVideoUrl(candidate)) return candidate;
            }
        }
        try {
            var entries = performance.getEntriesByType("resource") || [];
            for (var p = entries.length - 1; p >= 0; p--) {
                var url = violetNormalizeIgVideoDownloadUrl(entries[p] && entries[p].name);
                if (violetIsDirectIgVideoUrl(url)) return url;
            }
        } catch (e) {}
        return "";
    }

    // =========================================================================
    // SECTION 2: MODERN V3 ENGINE (PROFILE DOWNLOAD ALL & GRID CARDS)
    // =========================================================================

// Only run in top window
    if (window !== window.top) return;

    // ─────────────────────────────────────────────────
    // PERSISTENT SERVICE WORKER KEEP-ALIVE & DOWNLOAD PORT
    // ─────────────────────────────────────────────────
    var igDownloadPort = null;
    var igKeepAliveTimer = null;
    var igActiveDownloadSkip = null;

    function igSkipActiveDownload() {
        if (typeof igActiveDownloadSkip === 'function') {
            igActiveDownloadSkip();
            return true;
        }
        return false;
    }

    function igGetPort() {
        if (!igDownloadPort) {
            try {
                igDownloadPort = chrome.runtime.connect({ name: 'ig_downloader_channel' });
                igDownloadPort.onDisconnect.addListener(function () {
                    igDownloadPort = null;
                    if (igKeepAliveTimer) {
                        clearInterval(igKeepAliveTimer);
                        igKeepAliveTimer = null;
                    }
                });
                if (igKeepAliveTimer) clearInterval(igKeepAliveTimer);
                igKeepAliveTimer = setInterval(function () {
                    if (igDownloadPort) {
                        try { igDownloadPort.postMessage({ type: 'PING' }); } catch (e) {}
                    }
                }, 10000);
            } catch (e) {
                console.error('[Kaivo IG] Port connect error:', e);
            }
        }
        return igDownloadPort;
    }

    /**
     * Download a file sequentially using Chrome Downloads API via background.
     * Streams real-time byte updates & speed.
     * Resolves only when the file has 100% completed downloading.
     * Can be skipped/cancelled in real-time via igSkipActiveDownload().
     * If folder is empty (''), saves directly into default Downloads folder (no subfolder).
     */
    async function igDownloadFileDirect(url, filename, folder, onProgress, retryCount) {
        retryCount = retryCount || 0;
        try {
            return await new Promise(function (resolve, reject) {
                var port = igGetPort();
                if (!port) {
                    return reject(new Error('Extension context invalidated or reloaded. Please refresh (F5).'));
                }

                var settled = false;
                var isSkipTriggered = false;
                var timeoutTimer = null;

                var resetTimeout = function () {
                    if (timeoutTimer) clearTimeout(timeoutTimer);
                    timeoutTimer = setTimeout(function () {
                        if (settled) return;
                        console.warn('[Kaivo IG] Download timeout for:', filename);
                        cleanup();
                        reject(new Error('Download timed out after 60s inactivity'));
                    }, 60000);
                };

                function cleanup() {
                    settled = true;
                    if (timeoutTimer) {
                        clearTimeout(timeoutTimer);
                        timeoutTimer = null;
                    }
                    if (igActiveDownloadSkip === skipThis) igActiveDownloadSkip = null;
                    try { port.onMessage.removeListener(messageHandler); } catch (e) {}
                    try { port.onDisconnect.removeListener(disconnectHandler); } catch (e) {}
                }

                var disconnectHandler = function () {
                    if (settled) return;
                    cleanup();
                    reject(new Error('Extension context invalidated or reloaded. Please refresh the page (F5).'));
                };

                var skipThis = function () {
                    if (settled) return;
                    isSkipTriggered = true;
                    try {
                        port.postMessage({
                            action: 'CANCEL_DOWNLOAD',
                            filename: filename
                        });
                    } catch (e) {}
                    cleanup();
                    resolve({ skipped: true, filename: filename });
                };
                igActiveDownloadSkip = skipThis;

                function messageHandler(msg) {
                    if (!msg || settled) return;
                    // Several files share this channel: only messages about this file (or about all) count.
                    if (msg.filename && msg.filename !== filename) return;

                    if (msg.type === 'PROGRESS') {
                        resetTimeout();
                        if (typeof onProgress === 'function') {
                            onProgress({
                                bytesReceived: msg.bytesReceived || 0,
                                totalBytes: msg.totalBytes || 0,
                                speed: msg.speed || 0,
                                percent: msg.percent || 0,
                                filename: filename
                            });
                        }
                    } else if (msg.type === 'COMPLETE') {
                        cleanup();
                        resolve({ success: true, filename: filename, totalBytes: msg.totalBytes });
                    } else if (msg.type === 'CANCELED') {
                        cleanup();
                        resolve({ skipped: true, filename: filename });
                    } else if (msg.type === 'ERROR') {
                        cleanup();
                        if (isSkipTriggered) {
                            resolve({ skipped: true, filename: filename });
                        } else {
                            reject(new Error(msg.error || 'Download failed'));
                        }
                    }
                }

                resetTimeout();
                try { port.onDisconnect.addListener(disconnectHandler); } catch (e) {}
                port.onMessage.addListener(messageHandler);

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
                console.warn('[Kaivo IG] Download failed for ' + filename + ', auto-retrying (' + (retryCount + 1) + '/2)...', err.message);
                igDownloadPort = null;
                await new Promise(function (r) { setTimeout(r, 1200 * (retryCount + 1)); });
                return igDownloadFileDirect(url, filename, folder, onProgress, retryCount + 1);
            }
            throw err;
        }
    }

    // ─────────────────────────────────────────────────
    // MATHEMATICAL SHORTCODE <-> PK CONVERTER
    // ─────────────────────────────────────────────────
    function igShortcodeToPk(code) {
        if (!code || typeof code !== 'string') return null;
        var alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
        var pk = BigInt(0);
        for (var i = 0; i < code.length; i++) {
            var char = code[i];
            var val = BigInt(alphabet.indexOf(char));
            if (val === BigInt(-1)) return null;
            pk = pk * BigInt(64) + val;
        }
        return pk.toString();
    }

    function igPkToShortcode(pkStr) {
        if (!pkStr) return '';
        try {
            var alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
            var pk = BigInt(pkStr);
            var code = '';
            while (pk > BigInt(0)) {
                var rem = pk % BigInt(64);
                code = alphabet[Number(rem)] + code;
                pk = pk / BigInt(64);
            }
            return code;
        } catch (e) {
            return '';
        }
    }

    function igParseShortcodeFromHref(href) {
        if (!href) return '';
        var m = href.match(/\/(?:p|reel|reels|tv)\/([A-Za-z0-9_-]+)/i);
        if (!m || !m[1]) return '';
        var sc = m[1];
        if (['audio', 'videos', 'reels', 'reel', 'p', 'explore', 'saved', 'tagged', 'direct', 'stories'].includes(sc.toLowerCase())) {
            return '';
        }
        return sc;
    }

    function igGetCsrfToken() {
        try {
            var m = document.cookie.match(/csrftoken=([^;]+)/);
            if (m) return m[1];
            var html = document.documentElement.outerHTML;
            var tm = html.match(/"csrf_token":"([^"]+)"/) || html.match(/csrf_token":".*?(?=")/g);
            if (tm && tm[1]) return tm[1];
        } catch (e) {}
        return '';
    }

    function igGetDtsgToken() {
        try {
            var html = document.documentElement.outerHTML;
            var m = html.match(/"dtsg":\{"token":"([^"]+)"/);
            if (m && m[1]) return m[1];
            m = html.match(/"DTSGInitialData",\[\],\{"token":"([^"]+)"/);
            if (m && m[1]) return m[1];
            m = html.match(/name="fb_dtsg" value="([^"]+)"/);
            if (m && m[1]) return m[1];
        } catch (e) {}
        return '';
    }

    function igGetProfileUsername() {
        var m = location.pathname.match(/^\/@?([^\/]+)/);
        if (m && m[1] && !['p', 'reel', 'reels', 'tv', 'stories', 'explore', 'direct', 'accounts'].includes(m[1].toLowerCase())) {
            return m[1];
        }
        var cleanTitle = document.title.replace(/^\(\d+\)\s*/, '').trim();
        var titleMatch = cleanTitle.match(/@?([^•]+)/);
        if (titleMatch && titleMatch[1]) {
            var cand = titleMatch[1].trim().split(' ')[0].replace('@', '');
            if (cand && !['Instagram', 'Page', 'All', 'Post', 'Posts'].includes(cand)) return cand;
        }
        return 'instagram_user';
    }

    // ─────────────────────────────────────────────────
    // MEDIA EXTRACTION (GRAPHQL & MEDIA INFO API)
    // ─────────────────────────────────────────────────
    function igSelectBestImage(candidates) {
        if (!candidates || !candidates.length) return null;
        return candidates.slice().sort(function (a, b) {
            return ((b.width || 0) * (b.height || 0)) - ((a.width || 0) * (a.height || 0));
        })[0].url;
    }

    function igSanitizeCaption(text, maxLength) {
        if (!text || typeof text !== 'string') return '';
        maxLength = maxLength || 60;

        var clean = text
            .replace(/https?:\/\/\S+/gi, '')             // Remove URLs
            .replace(/#+(?=[a-zA-Z0-9_\u0080-\uffff])/g, '') // Keep hashtag words, drop only the # sign
            .replace(/@[a-zA-Z0-9_\u0080-\uffff]+/g, '') // Remove mentions
            .replace(/[\\\/:\*\?"<>\|]/g, ' ')           // Strip invalid filesystem characters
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

    function igExtractCaption(node, postAnchor) {
        if (node) {
            if (node.caption && typeof node.caption === 'object' && node.caption.text) {
                return node.caption.text;
            }
            if (node.caption && typeof node.caption === 'string') {
                return node.caption;
            }
            if (node.edge_media_to_caption && node.edge_media_to_caption.edges &&
                node.edge_media_to_caption.edges[0] && node.edge_media_to_caption.edges[0].node &&
                node.edge_media_to_caption.edges[0].node.text) {
                return node.edge_media_to_caption.edges[0].node.text;
            }
        }
        if (postAnchor) {
            var img = postAnchor.querySelector('img');
            if (img && img.getAttribute('alt')) {
                return img.getAttribute('alt');
            }
        }
        return '';
    }

    function igExtractMediaItemsFromNode(node) {
        var list = [];
        if (!node) return list;

        // Check if carousel (multiple items inside this post)
        if (node.carousel_media && Array.isArray(node.carousel_media) && node.carousel_media.length > 0) {
            node.carousel_media.forEach(function (cm, idx) {
                var isVid = cm.media_type === 2 || (cm.video_versions && cm.video_versions.length > 0);
                var url = null;
                if (isVid && cm.video_versions && cm.video_versions[0]) {
                    url = cm.video_versions[0].url;
                } else if (cm.image_versions2 && cm.image_versions2.candidates) {
                    url = igSelectBestImage(cm.image_versions2.candidates);
                }
                if (url) {
                    list.push({
                        order: idx + 1,
                        type: isVid ? 'video' : 'image',
                        ext: isVid ? 'mp4' : 'jpg',
                        url: url
                    });
                }
            });
        } else if (node.edge_sidecar_to_children && node.edge_sidecar_to_children.edges && node.edge_sidecar_to_children.edges.length > 0) {
            node.edge_sidecar_to_children.edges.forEach(function (edge, idx) {
                var child = edge.node || {};
                var isVid = child.is_video || !!child.video_url;
                var url = isVid ? (child.video_url || (child.video_versions && child.video_versions[0] && child.video_versions[0].url))
                                : (child.display_url || (child.image_versions2 && igSelectBestImage(child.image_versions2.candidates)));
                if (url) {
                    list.push({
                        order: idx + 1,
                        type: isVid ? 'video' : 'image',
                        ext: isVid ? 'mp4' : 'jpg',
                        url: url
                    });
                }
            });
        } else {
            // Single image or video post
            var isVid = node.media_type === 2 || node.is_video || (node.video_versions && node.video_versions.length > 0) || !!node.video_url;
            var url = null;
            if (isVid) {
                if (node.video_versions && node.video_versions[0]) url = node.video_versions[0].url;
                else if (node.video_url) url = node.video_url;
                if (!url) {
                    if (node.image_versions2 && node.image_versions2.candidates) url = igSelectBestImage(node.image_versions2.candidates);
                    else if (node.display_url) url = node.display_url;
                    else if (node.display_uri) url = node.display_uri;
                    if (url) isVid = false;
                }
            } else {
                if (node.image_versions2 && node.image_versions2.candidates) url = igSelectBestImage(node.image_versions2.candidates);
                else if (node.display_url) url = node.display_url;
                else if (node.display_uri) url = node.display_uri;
            }
            if (url) {
                list.push({
                    order: 1,
                    type: isVid ? 'video' : 'image',
                    ext: isVid ? 'mp4' : 'jpg',
                    url: url
                });
            }
        }

        return list;
    }

    /**
     * DOM extraction fallback when API is rate-limited or fails on slow connections
     */
    function igExtractMediaFromDom(postAnchor) {
        var list = [];
        if (!postAnchor) return list;

        // 1. Check if a direct video element exists
        var video = postAnchor.querySelector('video');
        if (video && (video.src || video.currentSrc)) {
            list.push({
                order: 1,
                type: 'video',
                ext: 'mp4',
                url: video.currentSrc || video.src
            });
            return list;
        }

        // 2. Check for image and pick highest resolution from srcset
        var img = postAnchor.querySelector('img');
        if (img) {
            var bestUrl = '';
            var srcset = img.getAttribute('srcset') || img.srcset;
            if (srcset) {
                var parts = srcset.split(',').map(function (s) { return s.trim(); });
                var bestWidth = 0;
                parts.forEach(function (part) {
                    var tokens = part.split(/\s+/);
                    var url = tokens[0];
                    var width = tokens[1] ? parseInt(tokens[1], 10) : 0;
                    if (width >= bestWidth) {
                        bestWidth = width;
                        bestUrl = url;
                    }
                });
            }
            if (!bestUrl) {
                bestUrl = img.src || img.getAttribute('src');
            }

            if (bestUrl && !bestUrl.startsWith('data:')) {
                list.push({
                    order: 1,
                    type: 'image',
                    ext: 'jpg',
                    url: bestUrl
                });
            }
        }

        return list;
    }

    /**
     * Fetch media details for a single shortcode via api/v1/media/{pk}/info/ with retries
     */
    async function igFetchSinglePostMedia(shortcode, retryCount) {
        retryCount = retryCount || 0;
        var pk = igShortcodeToPk(shortcode);
        if (!pk) return [];
        try {
            var csrfToken = igGetCsrfToken();
            var res = await fetch('https://www.instagram.com/api/v1/media/' + pk + '/info/', {
                headers: {
                    'x-ig-app-id': '936619743392459',
                    'x-asbd-id': '129477',
                    'x-instagram-ajax': '1016349901',
                    'x-requested-with': 'XMLHttpRequest',
                    'x-csrftoken': csrfToken
                },
                credentials: 'include'
            });

            if (res.status === 429 && retryCount < 2) {
                console.warn('[Kaivo IG] Media info rate limited for ' + shortcode + ', cooling down 3s...');
                await new Promise(function (r) { setTimeout(r, 3000); });
                return await igFetchSinglePostMedia(shortcode, retryCount + 1);
            }

            if (!res.ok) throw new Error('HTTP ' + res.status);
            var text = await res.text();
            if (!text || text.trim().startsWith('<')) {
                throw new Error('API returned HTML instead of JSON');
            }
            var json = JSON.parse(text);
            if (json.items && json.items[0]) {
                return igExtractMediaItemsFromNode(json.items[0]);
            }
        } catch (e) {
            if (retryCount < 1) {
                // Retry once after 1.5s delay for slow internet or temporary network glitch
                await new Promise(function (r) { setTimeout(r, 1500); });
                return await igFetchSinglePostMedia(shortcode, retryCount + 1);
            }
            console.warn('[Kaivo IG] Media info API fetch failed for ' + shortcode + ':', e.message || e);
        }
        return [];
    }

    /**
     * Fetch a batch of timeline posts via PolarisProfilePostsQuery GraphQL with retries and HTML validation
     */
    async function igFetchTimelineGraphQL(username, cursor, retryCount) {
        retryCount = retryCount || 0;
        var dtsg = igGetDtsgToken();
        var csrfToken = igGetCsrfToken();
        var variablesObj = {
            data: { count: 12 },
            username: username,
            __relay_internal__pv__PolarisIsLoggedInrelayprovider: true,
            __relay_internal__pv__PolarisShareSheetV3relayprovider: false
        };
        if (cursor) {
            variablesObj.after = cursor;
            variablesObj.first = 12;
        }

        var body = new URLSearchParams({
            fb_dtsg: dtsg,
            variables: JSON.stringify(variablesObj),
            doc_id: '9750506811647048',
            fb_api_caller_class: 'RelayModern',
            fb_api_req_friendly_name: 'PolarisProfilePostsQuery',
            server_timestamps: 'true'
        }).toString();

        try {
            var res = await fetch('https://www.instagram.com/graphql/query', {
                method: 'POST',
                headers: {
                    'x-fb-friendly-name': 'PolarisProfilePostsQuery',
                    'x-instagram-ajax': '1016349901',
                    'x-asbd-id': '129477',
                    'x-ig-app-id': '936619743392459',
                    'x-requested-with': 'XMLHttpRequest',
                    'x-csrftoken': csrfToken,
                    'content-type': 'application/x-www-form-urlencoded'
                },
                credentials: 'include',
                body: body
            });

            if (res.status === 429 && retryCount < 2) {
                console.warn('[Kaivo IG] GraphQL rate limited, waiting 3s...');
                await new Promise(function (r) { setTimeout(r, 3000); });
                return await igFetchTimelineGraphQL(username, cursor, retryCount + 1);
            }

            if (!res.ok) throw new Error('GraphQL HTTP ' + res.status);
            var text = await res.text();
            if (!text || text.trim().startsWith('<')) {
                throw new Error('GraphQL returned HTML instead of JSON');
            }
            var json = JSON.parse(text);
            var conn = json && json.data && json.data.xdt_api__v1__feed__user_timeline_graphql_connection;
            if (!conn) {
                if (json && json.data && json.data.user && json.data.user.edge_owner_to_timeline_media) {
                    conn = json.data.user.edge_owner_to_timeline_media;
                }
            }
            if (!conn) return { edges: [], pageInfo: { has_next_page: false } };

            return {
                edges: conn.edges || [],
                pageInfo: conn.page_info || { has_next_page: false }
            };
        } catch (err) {
            if (retryCount < 1) {
                // Retry once after 2s delay for slow connection
                await new Promise(function (r) { setTimeout(r, 2000); });
                return await igFetchTimelineGraphQL(username, cursor, retryCount + 1);
            }
            throw err;
        }
    }

    // ─────────────────────────────────────────────────
    // UI HELPERS (FORMATTERS)
    // ─────────────────────────────────────────────────
    function igFormatBytes(bytes) {
        if (!bytes || bytes <= 0) return '0 MB';
        var mb = bytes / (1024 * 1024);
        if (mb < 0.1) return Math.round(bytes / 1024) + ' KB';
        return mb.toFixed(1) + ' MB';
    }

    function igFormatSpeed(bytesPerSec) {
        if (!bytesPerSec || bytesPerSec <= 0) return '0 MB/s';
        var mb = bytesPerSec / (1024 * 1024);
        if (mb < 0.1) return (bytesPerSec / 1024).toFixed(0) + ' KB/s';
        return mb.toFixed(1) + ' MB/s';
    }

    // ─────────────────────────────────────────────────
    // FLOATING DOWNLOAD HUD FOR "DOWNLOAD ALL"
    // ─────────────────────────────────────────────────
    var igHud = null;
    var igHudElements = null;
    var igIsPaused = false;
    var igIsStopped = false;
    var igIsRunning = false;

    function igCreateHud(username, onPauseToggle, onStop) {
        if (igHud) igHud.remove();

        var hud = document.createElement('div');
        hud.id = 'ss_ig_floating_hud';
        hud.style.cssText = [
            'position: fixed',
            'bottom: 24px',
            'right: 24px',
            'z-index: 2147483647',
            'width: 360px',
            'background: rgba(18, 16, 28, 0.95)',
            'backdrop-filter: blur(16px)',
            '-webkit-backdrop-filter: blur(16px)',
            'border: 1px solid rgba(255, 255, 255, 0.15)',
            'box-shadow: 0 20px 50px rgba(9, 8, 14, 0.8), 0 0 25px rgba(157, 123, 255, 0.25)',
            'border-radius: 16px',
            'padding: 16px',
            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif',
            'color: #f5f5f5',
            'box-sizing: border-box',
            'transition: transform 0.2s ease, opacity 0.2s ease'
        ].join(';');

        hud.innerHTML = `
            <!-- Header -->
            <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;">
                <div style="display:flex;align-items:center;gap:10px;">
                    <div style="width:28px;height:28px;border-radius:8px;background:linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%);display:flex;align-items:center;justify-content:center;box-shadow:0 0 10px rgba(157,123,255,0.5);">
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                            <rect x="2" y="2" width="20" height="20" rx="5" ry="5"></rect>
                            <path d="M16 11.37A4 4 0 1 1 12.63 8 4 4 0 0 1 16 11.37z"></path>
                            <line x1="17.5" y1="6.5" x2="17.51" y2="6.5"></line>
                        </svg>
                    </div>
                    <div>
                        <div id="ss_ig_status" style="font-size:13px;font-weight:800;letter-spacing:0.3px;color:#fff;">Kaivo • Instagram</div>
                        <div id="ss_ig_substatus" style="font-size:11px;color:#B4AEC8;">@${username} • One by one, multi-part engine</div>
                    </div>
                </div>
                <div id="ss_ig_badge" style="font-size:10px;font-weight:700;padding:3px 8px;border-radius:999px;background:rgba(157,123,255,0.2);color:#9D7BFF;border:1px solid rgba(157,123,255,0.3);text-transform:uppercase;letter-spacing:0.5px;">
                    SCANNING
                </div>
            </div>

            <!-- Stats Bar -->
            <div style="display:grid;grid-template-columns:1fr 1fr 1fr;gap:6px;background:rgba(255,255,255,0.05);border-radius:10px;padding:8px 10px;margin-bottom:12px;">
                <div style="text-align:center;">
                    <div style="font-size:9px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Scanned</div>
                    <div id="ss_ig_stat_scanned" style="font-size:14px;font-weight:700;color:#fff;">0</div>
                </div>
                <div style="text-align:center;border-left:1px solid rgba(255,255,255,0.08);border-right:1px solid rgba(255,255,255,0.08);">
                    <div style="font-size:9px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Downloaded</div>
                    <div id="ss_ig_stat_downloaded" style="font-size:14px;font-weight:700;color:#3EE0A5;">0</div>
                </div>
                <div style="text-align:center;">
                    <div style="font-size:9px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Skipped</div>
                    <div id="ss_ig_stat_skipped" style="font-size:14px;font-weight:700;color:#FF8FA8;">0</div>
                </div>
            </div>

            <!-- Active Download Card with Cross Skip Button -->
            <div id="ss_ig_prog_wrap" style="display:none;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.08);border-radius:10px;padding:10px;margin-bottom:12px;">
                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px;">
                    <div id="ss_ig_item_label" style="font-size:11px;font-weight:700;color:#9D7BFF;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:260px;">
                        Post #1 • Item 1/1
                    </div>
                    <!-- Red Cross Skip Button -->
                    <button id="ss_ig_btn_skip_item" type="button" title="Skip this file and download next" style="display:inline-flex;align-items:center;justify-content:center;width:22px;height:22px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                        <svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                            <line x1="18" y1="6" x2="6" y2="18"></line>
                            <line x1="6" y1="6" x2="18" y2="18"></line>
                        </svg>
                    </button>
                </div>
                <div id="ss_ig_file_lbl" style="font-size:11px;color:#F8F6FC;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-bottom:6px;font-family:monospace;">
                    ig_post.mp4
                </div>
                <!-- Progress Track -->
                <div style="width:100%;height:6px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_ig_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg, #F3C677, #E3B07E, #C99A9F, #9D7BFF);border-radius:999px;transition:width 0.15s ease;"></div>
                </div>
                <!-- Numbers -->
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_ig_bytes_lbl">0 MB / 0 MB</span>
                    <div style="display:flex;gap:8px;">
                        <span id="ss_ig_speed_lbl" style="color:#3EE0A5;font-weight:600;">0 MB/s</span>
                        <span id="ss_ig_pct_lbl" style="font-weight:700;color:#fff;">0%</span>
                    </div>
                </div>
            </div>

            <!-- Controls -->
            <div style="display:flex;gap:8px;">
                <button id="ss_ig_btn_pause" style="flex:1;height:34px;border-radius:999px;background:rgba(255,255,255,0.1);color:#fff;border:1px solid rgba(255,255,255,0.15);font-size:12px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                    Pause
                </button>
                <button id="ss_ig_btn_stop" style="flex:1;height:34px;border-radius:999px;background:rgba(255,107,139,0.18);color:#FF8FA8;border:1px solid rgba(255,107,139,0.3);font-size:12px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                    Stop
                </button>
            </div>
        `;

        document.body.appendChild(hud);

        igHud = hud;
        igHudElements = {
            status: hud.querySelector('#ss_ig_status'),
            substatus: hud.querySelector('#ss_ig_substatus'),
            badge: hud.querySelector('#ss_ig_badge'),
            scanned: hud.querySelector('#ss_ig_stat_scanned'),
            downloaded: hud.querySelector('#ss_ig_stat_downloaded'),
            skipped: hud.querySelector('#ss_ig_stat_skipped'),
            progWrap: hud.querySelector('#ss_ig_prog_wrap'),
            itemLabel: hud.querySelector('#ss_ig_item_label'),
            fileLbl: hud.querySelector('#ss_ig_file_lbl'),
            progFill: hud.querySelector('#ss_ig_prog_fill'),
            bytesLbl: hud.querySelector('#ss_ig_bytes_lbl'),
            speedLbl: hud.querySelector('#ss_ig_speed_lbl'),
            pctLbl: hud.querySelector('#ss_ig_pct_lbl'),
            btnPause: hud.querySelector('#ss_ig_btn_pause'),
            btnStop: hud.querySelector('#ss_ig_btn_stop'),
            btnSkipItem: hud.querySelector('#ss_ig_btn_skip_item')
        };

        if (igHudElements.btnSkipItem) {
            igHudElements.btnSkipItem.onmouseenter = function () {
                igHudElements.btnSkipItem.style.background = '#FF6B8B';
                igHudElements.btnSkipItem.style.color = '#ffffff';
                igHudElements.btnSkipItem.style.transform = 'scale(1.15)';
                igHudElements.btnSkipItem.style.boxShadow = '0 0 10px rgba(255,107,139,0.6)';
            };
            igHudElements.btnSkipItem.onmouseleave = function () {
                igHudElements.btnSkipItem.style.background = 'rgba(255,107,139,0.2)';
                igHudElements.btnSkipItem.style.color = '#FF6B8B';
                igHudElements.btnSkipItem.style.transform = 'scale(1)';
                igHudElements.btnSkipItem.style.boxShadow = 'none';
            };
            igHudElements.btnSkipItem.onclick = function (e) {
                e.preventDefault();
                e.stopPropagation();
                igSkipActiveDownload();
            };
        }

        igHudElements.btnPause.onclick = onPauseToggle;
        igHudElements.btnStop.onclick = onStop;

        return igHudElements;
    }

    function igUpdateHudProgress(bytesReceived, totalBytes, speed, percent, filename, itemLabel) {
        if (!igHudElements || !igHudElements.progWrap) return;
        igHudElements.progWrap.style.display = 'block';
        igHudElements.progFill.style.width = Math.min(100, Math.max(0, percent)) + '%';
        igHudElements.pctLbl.textContent = Math.round(percent) + '%';
        igHudElements.bytesLbl.textContent = igFormatBytes(bytesReceived) + ' / ' + igFormatBytes(totalBytes);
        igHudElements.speedLbl.textContent = igFormatSpeed(speed);
        if (filename) igHudElements.fileLbl.textContent = filename.split('/').pop();
        if (itemLabel) igHudElements.itemLabel.textContent = itemLabel;
    }

    function igHideHudProgress() {
        if (igHudElements && igHudElements.progWrap) {
            igHudElements.progWrap.style.display = 'none';
        }
    }

    // ─────────────────────────────────────────────────
    // SINGLE DOWNLOAD TOAST WITH PROGRESS & CANCEL CROSS
    // (Downloads directly to Downloads/ with NO subfolder)
    // ─────────────────────────────────────────────────
    var igSingleToast = null;
    var igSingleToastElements = null;

    function igShowSingleDownloadToast(filename) {
        if (igHud && igIsRunning) return null;

        if (!igSingleToast) {
            var toast = document.createElement('div');
            toast.id = 'ss_ig_single_toast';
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
                        <div style="width:22px;height:22px;border-radius:6px;background:linear-gradient(45deg,#F3C677,#C99A9F,#9D7BFF);display:flex;align-items:center;justify-content:center;flex-shrink:0;">
                            <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                            </svg>
                        </div>
                        <span id="ss_ig_toast_file" style="font-size:12px;font-weight:600;color:#F8F6FC;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${filename}</span>
                    </div>
                    <button id="ss_ig_toast_cross" type="button" title="Cancel download" style="display:inline-flex;align-items:center;justify-content:center;width:20px;height:20px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                        <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                            <line x1="18" y1="6" x2="6" y2="18"></line>
                            <line x1="6" y1="6" x2="18" y2="18"></line>
                        </svg>
                    </button>
                </div>
                <div style="width:100%;height:6px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_ig_toast_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg,#F3C677,#C99A9F,#9D7BFF);border-radius:999px;transition:width 0.15s ease;"></div>
                </div>
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_ig_toast_bytes">0 MB / 0 MB</span>
                    <div style="display:flex;gap:8px;">
                        <span id="ss_ig_toast_speed" style="color:#3EE0A5;font-weight:600;">0 MB/s</span>
                        <span id="ss_ig_toast_pct" style="font-weight:700;color:#9D7BFF;">0%</span>
                    </div>
                </div>
            `;

            document.body.appendChild(toast);
            igSingleToast = toast;

            var crossBtn = toast.querySelector('#ss_ig_toast_cross');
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
                igSkipActiveDownload();
            };

            igSingleToastElements = {
                file: toast.querySelector('#ss_ig_toast_file'),
                fill: toast.querySelector('#ss_ig_toast_prog_fill'),
                bytes: toast.querySelector('#ss_ig_toast_bytes'),
                speed: toast.querySelector('#ss_ig_toast_speed'),
                pct: toast.querySelector('#ss_ig_toast_pct'),
                cross: crossBtn
            };
        } else {
            igSingleToast.style.display = 'block';
            igSingleToast.style.opacity = '1';
            igSingleToast.style.transform = 'translateY(0)';
            igSingleToastElements.file.textContent = filename;
            igSingleToastElements.fill.style.width = '0%';
            igSingleToastElements.fill.style.background = 'linear-gradient(90deg,#F3C677,#C99A9F,#9D7BFF)';
            igSingleToastElements.pct.textContent = '0%';
            igSingleToastElements.bytes.textContent = '0 MB / 0 MB';
            igSingleToastElements.speed.textContent = '0 MB/s';
            igSingleToastElements.cross.style.display = 'inline-flex';
        }

        return igSingleToastElements;
    }

    function igUpdateSingleToast(bytesReceived, totalBytes, speed, percent) {
        if (!igSingleToastElements) return;
        igSingleToastElements.fill.style.width = Math.min(100, Math.max(0, percent)) + '%';
        igSingleToastElements.pct.textContent = Math.round(percent) + '%';
        igSingleToastElements.bytes.textContent = igFormatBytes(bytesReceived) + ' / ' + igFormatBytes(totalBytes);
        igSingleToastElements.speed.textContent = igFormatSpeed(speed);
    }

    function igCloseSingleToast(message, isSuccess) {
        if (!igSingleToast) return;
        if (message && igSingleToastElements) {
            igSingleToastElements.file.textContent = message;
            igSingleToastElements.cross.style.display = 'none';
            if (isSuccess) {
                igSingleToastElements.fill.style.width = '100%';
                igSingleToastElements.fill.style.background = '#3EE0A5';
            }
        }
        setTimeout(function () {
            if (igSingleToast) {
                igSingleToast.style.opacity = '0';
                igSingleToast.style.transform = 'translateY(10px)';
                setTimeout(function () {
                    if (igSingleToast) {
                        igSingleToast.remove();
                        igSingleToast = null;
                        igSingleToastElements = null;
                    }
                }, 300);
            }
        }, isSuccess ? 1800 : 800);
    }

    // ─────────────────────────────────────────────────
    // CONFIGURATION MODAL (Folder + Media Type Filter)
    // ─────────────────────────────────────────────────
    function igShowConfigModal(username, onStart) {
        var existing = document.getElementById('ss_ig_config_modal');
        if (existing) existing.remove();

        var overlay = document.createElement('div');
        overlay.id = 'ss_ig_config_modal';
        overlay.style.cssText = [
            'position: fixed',
            'inset: 0',
            'background: rgba(9, 8, 14, 0.75)',
            'backdrop-filter: blur(8px)',
            '-webkit-backdrop-filter: blur(8px)',
            'z-index: 2147483646',
            'display: flex',
            'align-items: center',
            'justify-content: center',
            'padding: 16px',
            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif'
        ].join(';');

        var defaultFolder = 'ig_' + username;

        overlay.innerHTML = `
            <div style="width:440px;max-width:100%;background:#121212;border:1px solid rgba(255,255,255,0.18);border-radius:20px;padding:24px;box-shadow:0 24px 60px rgba(9,8,14,0.85);color:#f5f5f5;box-sizing:border-box;">
                <div style="display:flex;align-items:center;gap:12px;margin-bottom:18px;">
                    <div style="width:42px;height:42px;border-radius:10px;background:linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%);display:flex;align-items:center;justify-content:center;box-shadow:0 0 16px rgba(157,123,255,0.5);">
                        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.3" stroke-linecap="round" stroke-linejoin="round">
                            <rect x="2" y="2" width="20" height="20" rx="5" ry="5"></rect>
                            <path d="M16 11.37A4 4 0 1 1 12.63 8 4 4 0 0 1 16 11.37z"></path>
                            <line x1="17.5" y1="6.5" x2="17.51" y2="6.5"></line>
                        </svg>
                    </div>
                    <div>
                        <div style="font-size:18px;font-weight:800;letter-spacing:0.3px;">Instagram Media Downloader</div>
                        <div style="font-size:13px;color:#B4AEC8;">@${username} • One by one, multi-part engine (No ZIP)</div>
                    </div>
                </div>

                <!-- Folder Name -->
                <div style="margin-bottom:16px;">
                    <label style="display:block;font-size:12px;font-weight:700;color:#F8F6FC;margin-bottom:6px;text-transform:uppercase;letter-spacing:0.5px;">
                        Save Folder Name
                    </label>
                    <input id="ss_ig_folder_input" type="text" value="${defaultFolder}" style="width:100%;height:40px;background:rgba(255,255,255,0.06);border:1px solid rgba(255,255,255,0.18);border-radius:10px;padding:0 12px;color:#fff;font-size:14px;box-sizing:border-box;outline:none;" />
                    <div style="font-size:11px;color:#B4AEC8;margin-top:4px;">Files will be saved in: Downloads / <span id="ss_ig_folder_preview" style="color:#9D7BFF;">${defaultFolder}</span></div>
                </div>

                <!-- Media Filter -->
                <div style="margin-bottom:16px;">
                    <label style="display:block;font-size:12px;font-weight:700;color:#F8F6FC;margin-bottom:8px;text-transform:uppercase;letter-spacing:0.5px;">
                        Media Type Filter
                    </label>
                    <div style="display:grid;grid-template-columns:1fr 1fr 1fr;gap:8px;">
                        <label style="display:flex;align-items:center;gap:6px;padding:8px 10px;background:rgba(255,255,255,0.05);border:1px solid rgba(255,255,255,0.12);border-radius:10px;cursor:pointer;font-size:12px;font-weight:600;">
                            <input type="radio" name="ss_ig_filter" value="both" checked style="accent-color:#9D7BFF;" />
                            <span>All Media</span>
                        </label>
                        <label style="display:flex;align-items:center;gap:6px;padding:8px 10px;background:rgba(255,255,255,0.05);border:1px solid rgba(255,255,255,0.12);border-radius:10px;cursor:pointer;font-size:12px;font-weight:600;">
                            <input type="radio" name="ss_ig_filter" value="videos" style="accent-color:#9D7BFF;" />
                            <span>Videos Only</span>
                        </label>
                        <label style="display:flex;align-items:center;gap:6px;padding:8px 10px;background:rgba(255,255,255,0.05);border:1px solid rgba(255,255,255,0.12);border-radius:10px;cursor:pointer;font-size:12px;font-weight:600;">
                            <input type="radio" name="ss_ig_filter" value="images" style="accent-color:#9D7BFF;" />
                            <span>Photos Only</span>
                        </label>
                    </div>
                </div>

                <!-- Posts Limit Range -->
                <div style="margin-bottom:20px;">
                    <label style="display:block;font-size:12px;font-weight:700;color:#F8F6FC;margin-bottom:6px;text-transform:uppercase;letter-spacing:0.5px;">
                        Post Download Limit
                    </label>
                    <div style="display:flex;gap:10px;align-items:center;">
                        <input id="ss_ig_limit_input" type="number" min="1" max="10000" placeholder="All posts (no limit)" style="flex:1;height:40px;background:rgba(255,255,255,0.06);border:1px solid rgba(255,255,255,0.18);border-radius:10px;padding:0 12px;color:#fff;font-size:14px;box-sizing:border-box;outline:none;" />
                    </div>
                    <div style="font-size:11px;color:#B4AEC8;margin-top:4px;">Leave empty to download all posts until the end of the profile.</div>
                </div>

                <!-- Option: Use Post Caption as Filename -->
                <div style="margin-bottom:18px;">
                    <label style="display:flex;align-items:flex-start;gap:10px;cursor:pointer;user-select:none;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.1);border-radius:12px;padding:12px 14px;">
                        <input type="checkbox" id="ss_ig_opt_caption_name" ${localStorage.getItem('ss_use_caption_name') === '1' ? 'checked' : ''} style="accent-color:#9D7BFF;width:18px;height:18px;margin-top:2px;cursor:pointer;" />
                        <div>
                            <div style="font-size:13px;font-weight:700;color:#fff;">Name files using post caption</div>
                            <div style="font-size:11px;color:#B4AEC8;margin-top:2px;line-height:1.4;">
                                Uses caption text e.g. <b style="color:#9D7BFF;">Caption_1.jpg</b> with auto-numbering <b style="color:#9D7BFF;">(2)</b> for duplicate captions.
                            </div>
                        </div>
                    </label>
                </div>

                <!-- Action Buttons -->
                <div style="display:flex;gap:10px;">
                    <button id="ss_ig_modal_cancel" style="flex:1;height:42px;border-radius:999px;background:rgba(255,255,255,0.08);color:#fff;border:1px solid rgba(255,255,255,0.15);font-size:14px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                        Cancel
                    </button>
                    <button id="ss_ig_modal_start" style="flex:1.6;height:42px;border-radius:999px;background:linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%);color:#fff;border:none;font-size:14px;font-weight:700;cursor:pointer;box-shadow:0 4px 16px rgba(157,123,255,0.4);transition:transform 0.15s ease;">
                        Start Download
                    </button>
                </div>
            </div>
        `;

        document.body.appendChild(overlay);

        var folderInput = overlay.querySelector('#ss_ig_folder_input');
        var folderPreview = overlay.querySelector('#ss_ig_folder_preview');
        var limitInput = overlay.querySelector('#ss_ig_limit_input');
        var startBtn = overlay.querySelector('#ss_ig_modal_start');
        var cancelBtn = overlay.querySelector('#ss_ig_modal_cancel');

        folderInput.oninput = function () {
            folderPreview.textContent = folderInput.value.trim() || 'Downloads';
        };

        cancelBtn.onclick = function () {
            overlay.remove();
        };

        startBtn.onclick = function () {
            var folder = folderInput.value.trim() || defaultFolder;
            var filterChecked = overlay.querySelector('input[name="ss_ig_filter"]:checked');
            var filter = filterChecked ? filterChecked.value : 'both';
            var maxPosts = parseInt(limitInput.value, 10) || Infinity;
            var captionChecked = !!overlay.querySelector('#ss_ig_opt_caption_name').checked;

            try {
                localStorage.setItem('ss_use_caption_name', captionChecked ? '1' : '0');
            } catch (e) {}

            overlay.remove();

            if (typeof onStart === 'function') {
                onStart({
                    folder: folder,
                    filter: filter,
                    maxPosts: maxPosts,
                    useCaptionName: captionChecked
                });
            }
        };
    }

    // ─────────────────────────────────────────────────
    // PROFILE "DOWNLOAD ALL" MAIN SEQUENTIAL ENGINE
    // (Handles 3 or 4 posts in a row & carousels inside)
    // ─────────────────────────────────────────────────
    async function igFindAndScrollToPost(shortcode) {
        var selector = `a[href*="/p/${shortcode}"], a[href*="/reel/${shortcode}"]`;
        var anchor = document.querySelector(selector);
        var attempts = 0;

        // If not yet rendered in virtual DOM, progressively scroll down to trigger render
        while (!anchor && attempts < 10) {
            window.scrollBy({ top: 380, behavior: 'smooth' });
            await new Promise(r => setTimeout(r, 260));
            anchor = document.querySelector(selector);
            attempts++;
        }

        if (anchor) {
            // Smoothly scroll and center the exact container post in the row
            anchor.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'center' });
            await new Promise(r => setTimeout(r, 380));
        }

        return anchor;
    }

    async function igRunProfileSequentialDownloader(config) {
        if (igIsRunning) return;
        igIsRunning = true;
        igIsPaused = false;
        igIsStopped = false;

        var username = igGetProfileUsername();
        var folder = config.folder || ('ig_' + username);
        var filter = config.filter || 'both';
        var maxPosts = config.maxPosts || Infinity;
        var useCaptionName = !!config.useCaptionName;
        var captionCounts = {};

        var hud = igCreateHud(
            username,
            function () { // Pause Toggle
                igIsPaused = !igIsPaused; try { var pausePort = igGetPort(); if (pausePort) pausePort.postMessage({ action: igIsPaused ? 'PAUSE_DOWNLOAD' : 'RESUME_DOWNLOAD' }); } catch (e) { }
                if (hud.btnPause) {
                    hud.btnPause.textContent = igIsPaused ? 'Resume' : 'Pause';
                    hud.btnPause.style.background = igIsPaused ? 'rgba(62,224,165,0.2)' : 'rgba(255,255,255,0.1)';
                    hud.btnPause.style.color = igIsPaused ? '#3EE0A5' : '#fff';
                }
                if (hud.badge) {
                    hud.badge.textContent = igIsPaused ? 'PAUSED' : 'DOWNLOADING';
                    hud.badge.style.background = igIsPaused ? 'rgba(234,179,8,0.2)' : 'rgba(157,123,255,0.2)';
                    hud.badge.style.color = igIsPaused ? '#FFBE55' : '#9D7BFF';
                }
            },
            function () { // Stop
                igIsStopped = true;
                igSkipActiveDownload();
                if (hud.badge) {
                    hud.badge.textContent = 'STOPPING';
                    hud.badge.style.background = 'rgba(255,107,139,0.2)';
                    hud.badge.style.color = '#FF8FA8';
                }
            }
        );

        var countScanned = 0;
        var countDownloaded = 0;
        // Files go to KaivoFlow's download engine one after another; the engine splits each over many connections.
        var igPool = Kaivo.pool();
        var igLastLabel = '';
        var igProg = Kaivo.progressGroup(function (b, t, sp, pct, label) { igUpdateHudProgress(b, t, sp, pct, label, igLastLabel); });
        var countSkipped = 0;

        function updateCounts() {
            if (!hud) return;
            hud.scanned.textContent = countScanned;
            hud.downloaded.textContent = countDownloaded;
            hud.skipped.textContent = countSkipped;
        }

        var processedShortcodes = new Set();
        var cursor = null;
        var isGraphQLEnabled = true;
        var emptyScrollAttempts = 0;
        var MAX_EMPTY_SCROLLS = 6;

        try {
            while (!igIsStopped && countScanned < maxPosts) {
                while (igIsPaused && !igIsStopped) {
                    await new Promise(function (r) { setTimeout(r, 300); });
                }
                if (igIsStopped) break;

                hud.badge.textContent = 'SCANNING';
                hud.badge.style.background = 'rgba(157,123,255,0.2)';
                hud.badge.style.color = '#9D7BFF';

                var batchPosts = [];

                // 1) Primary method: GraphQL timeline connection if enabled
                if (isGraphQLEnabled) {
                    try {
                        var gqlResult = await igFetchTimelineGraphQL(username, cursor);
                        if (gqlResult && gqlResult.edges && gqlResult.edges.length > 0) {
                            gqlResult.edges.forEach(function (edge) {
                                var node = edge.node || {};
                                var code = node.code || node.shortcode;
                                if (code && !processedShortcodes.has(code)) {
                                    batchPosts.push({
                                        shortcode: code,
                                        node: node
                                    });
                                }
                            });
                            cursor = gqlResult.pageInfo.end_cursor;
                            if (!gqlResult.pageInfo.has_next_page) {
                                isGraphQLEnabled = false;
                            }
                        } else {
                            isGraphQLEnabled = false;
                        }
                    } catch (gqlErr) {
                        console.warn('[Kaivo IG] GraphQL fetch failed, switching to continuous DOM grid scan:', gqlErr.message || gqlErr);
                        isGraphQLEnabled = false;
                    }
                }

                // 2) Secondary fallback / continuation: DOM grid scanning
                if (!batchPosts.length) {
                    var anchors = Array.from(document.querySelectorAll('a[href*="/p/"], a[href*="/reel/"]'));
                    anchors.forEach(function (a) {
                        var code = igParseShortcodeFromHref(a.href);
                        if (code && !processedShortcodes.has(code)) {
                            batchPosts.push({
                                shortcode: code,
                                node: null
                            });
                        }
                    });

                    // If still no unprocessed posts found in current DOM view, scroll down to load more
                    if (!batchPosts.length) {
                        emptyScrollAttempts++;
                        if (hud.status) hud.status.textContent = 'Loading more posts from Instagram feed…';
                        if (hud.substatus) hud.substatus.textContent = 'Scanning timeline (Attempt ' + emptyScrollAttempts + '/' + MAX_EMPTY_SCROLLS + ')';

                        // Progressive adaptive scroll jump
                        if (emptyScrollAttempts >= 3) {
                            window.scrollBy({ top: -150, behavior: 'smooth' });
                            await new Promise(function (r) { setTimeout(r, 300); });
                            window.scrollBy({ top: 850, behavior: 'smooth' });
                        } else {
                            window.scrollBy({ top: 650, behavior: 'smooth' });
                        }

                        // Progressive delay to accommodate slow internet connections
                        var scrollDelay = emptyScrollAttempts < 3 ? 1600 : (emptyScrollAttempts < 5 ? 2400 : 3200);
                        await new Promise(function (r) { setTimeout(r, scrollDelay); });

                        var atBottom = (window.innerHeight + window.scrollY) >= (document.body.scrollHeight - 80);
                        if (atBottom && emptyScrollAttempts >= MAX_EMPTY_SCROLLS) {
                            if (hud.status) hud.status.textContent = 'Reached end of Instagram feed.';
                            if (hud.substatus) hud.substatus.textContent = 'All available posts scanned!';
                            break;
                        }
                        continue;
                    }
                }

                // Reset empty scroll counter since we found new posts
                emptyScrollAttempts = 0;

                // Process each post in this row/batch sequentially
                for (var i = 0; i < batchPosts.length; i++) {
                    if (igIsStopped || countScanned >= maxPosts) break;
                    while (igIsPaused && !igIsStopped) {
                        await new Promise(function (r) { setTimeout(r, 300); });
                    }
                    if (igIsStopped) break;

                    var item = batchPosts[i];
                    var shortcode = item.shortcode;
                    processedShortcodes.add(shortcode);
                    countScanned++;
                    updateCounts();

                    var postAnchor = null;
                    var targetBadge = null;
                    var oldOutline = '', oldOutlineOffset = '', oldBoxShadow = '', oldBorderRadius = '';
                    var oldTransform = '', oldZIndex = '', oldTransition = '', oldPosition = '', oldDisplay = '';

                    try {
                        hud.badge.textContent = 'DOWNLOADING';
                        hud.badge.style.background = 'rgba(62,224,165,0.2)';
                        hud.badge.style.color = '#3EE0A5';

                        // 1. Find post container in DOM with progressive smooth scrolling if virtualized
                        postAnchor = await igFindAndScrollToPost(shortcode);

                    if (postAnchor) {
                        oldOutline = postAnchor.style.outline;
                        oldOutlineOffset = postAnchor.style.outlineOffset;
                        oldBoxShadow = postAnchor.style.boxShadow;
                        oldBorderRadius = postAnchor.style.borderRadius;
                        oldTransform = postAnchor.style.transform;
                        oldZIndex = postAnchor.style.zIndex;
                        oldTransition = postAnchor.style.transition;
                        oldPosition = postAnchor.style.position;
                        oldDisplay = postAnchor.style.display;

                        // Add animated spotlight styling to exact targeted container
                        postAnchor.style.position = 'relative';
                        postAnchor.style.display = 'block';
                        postAnchor.style.transition = 'all 0.35s cubic-bezier(0.34, 1.56, 0.64, 1)';
                        postAnchor.style.outline = '4px solid #9D7BFF';
                        postAnchor.style.outlineOffset = '3px';
                        postAnchor.style.borderRadius = '14px';
                        postAnchor.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.4), 0 0 35px rgba(157, 123, 255, 0.95), 0 12px 30px rgba(9,8,14,0.7)';
                        postAnchor.style.transform = 'scale(1.035)';
                        postAnchor.style.zIndex = '50';

                        // Create targeting badge pinned directly on post card
                        targetBadge = document.createElement('div');
                        targetBadge.className = 'ss_ig_active_target_badge';
                        targetBadge.style.cssText = [
                            'position: absolute',
                            'top: 10px',
                            'left: 10px',
                            'z-index: 100',
                            'background: linear-gradient(135deg, #F3C677, #C99A9F, #9D7BFF)',
                            'color: #ffffff',
                            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif',
                            'font-size: 11px',
                            'font-weight: 800',
                            'letter-spacing: 0.5px',
                            'padding: 6px 12px',
                            'border-radius: 999px',
                            'box-shadow: 0 4px 16px rgba(9,8,14,0.6), 0 0 12px rgba(157,123,255,0.5)',
                            'display: flex',
                            'align-items: center',
                            'gap: 7px',
                            'pointer-events: none',
                            'transition: all 0.25s ease'
                        ].join(';');
                        targetBadge.innerHTML = '<span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#fff;box-shadow:0 0 8px #fff;"></span> TARGETING POST #' + countScanned;
                        postAnchor.appendChild(targetBadge);

                        await new Promise(function (r) { setTimeout(r, 450); });
                    }

                    // Extract all multiple items (carousels) inside this post
                    var mediaItems = [];
                    if (item.node) {
                        mediaItems = igExtractMediaItemsFromNode(item.node);
                    }
                    if (!mediaItems.length) {
                        mediaItems = await igFetchSinglePostMedia(shortcode);
                    }
                    // DOM extraction fallback if API failed or internet is slow
                    if (!mediaItems.length && postAnchor) {
                        mediaItems = igExtractMediaFromDom(postAnchor);
                    }

                    // Check if post has any media at all
                    if (!mediaItems.length) {
                        console.warn('[Kaivo IG] No media items found for post ' + shortcode);
                        countSkipped++;
                        updateCounts();
                        if (hud.status) hud.status.textContent = 'Skipped: No media found';
                        if (hud.substatus) hud.substatus.textContent = 'Post #' + countScanned + ' (' + shortcode + ')';

                        if (targetBadge) {
                            targetBadge.style.background = 'rgba(234, 179, 8, 0.9)';
                            targetBadge.innerHTML = 'SKIPPED: NO MEDIA';
                        }
                        if (postAnchor) {
                            postAnchor.style.outline = '3px solid #FFBE55';
                            await new Promise(function (r) { setTimeout(r, 400); });
                            postAnchor.style.outline = oldOutline;
                            postAnchor.style.outlineOffset = oldOutlineOffset;
                            postAnchor.style.boxShadow = oldBoxShadow;
                            postAnchor.style.borderRadius = oldBorderRadius;
                            postAnchor.style.transform = oldTransform;
                            postAnchor.style.zIndex = oldZIndex;
                            postAnchor.style.transition = oldTransition;
                            postAnchor.style.position = oldPosition;
                            postAnchor.style.display = oldDisplay;
                        }
                        if (targetBadge) targetBadge.remove();
                        continue;
                    }

                    // Apply filter check ('videos', 'images', 'both')
                    var toDownload = [];
                    mediaItems.forEach(function (m) {
                        if (m.type === 'video' && (filter === 'videos' || filter === 'both' || filter === 'all')) {
                            toDownload.push(m);
                        } else if (m.type === 'image' && (filter === 'images' || filter === 'both' || filter === 'all')) {
                            toDownload.push(m);
                        }
                    });

                    // If all items were filtered out
                    if (!toDownload.length) {
                        countSkipped++;
                        updateCounts();
                        if (hud.status) hud.status.textContent = 'Skipped: Filtered out (' + filter + ')';
                        if (hud.substatus) hud.substatus.textContent = 'Post #' + countScanned + ' (' + shortcode + ')';

                        if (targetBadge) {
                            targetBadge.style.background = 'rgba(234, 179, 8, 0.9)';
                            targetBadge.innerHTML = 'SKIPPED: NO MATCHING ' + filter.toUpperCase();
                        }
                        if (postAnchor) {
                            postAnchor.style.outline = '3px solid #FFBE55';
                            await new Promise(function (r) { setTimeout(r, 400); });
                            postAnchor.style.outline = oldOutline;
                            postAnchor.style.outlineOffset = oldOutlineOffset;
                            postAnchor.style.boxShadow = oldBoxShadow;
                            postAnchor.style.borderRadius = oldBorderRadius;
                            postAnchor.style.transform = oldTransform;
                            postAnchor.style.zIndex = oldZIndex;
                            postAnchor.style.transition = oldTransition;
                            postAnchor.style.position = oldPosition;
                            postAnchor.style.display = oldDisplay;
                        }
                        if (targetBadge) targetBadge.remove();
                        continue;
                    }

                    var postOrder = String(countScanned).padStart(3, '0');
                    var totalInner = toDownload.length;

                    // Resolve caption for post if enabled
                    var rawCaption = igExtractCaption(item.node, postAnchor);
                    var postBaseName = '';
                    if (useCaptionName) {
                        var cleanCap = igSanitizeCaption(rawCaption);
                        if (cleanCap) {
                            var capKey = cleanCap.toLowerCase();
                            var occ = (captionCounts[capKey] || 0) + 1;
                            captionCounts[capKey] = occ;
                            postBaseName = occ > 1 ? (cleanCap + ' (' + occ + ')') : cleanCap;
                        }
                    }

                    // Hand each matching media item to the download engine, one after another
                    for (var mIdx = 0; mIdx < toDownload.length; mIdx++) {
                        if (igIsStopped) break;
                        while (igIsPaused && !igIsStopped) {
                            await new Promise(function (r) { setTimeout(r, 300); });
                        }
                        if (igIsStopped) break;

                        var media = toDownload[mIdx];
                        var filename = '';
                        if (postBaseName) {
                            filename = (totalInner > 1)
                                ? (postBaseName + ' (' + (mIdx + 1) + ').' + media.ext)
                                : (postBaseName + '.' + media.ext);
                        } else {
                            var innerOrder = totalInner > 1 ? ('_(' + String(media.order || mIdx + 1).padStart(2, '0') + ')') : '';
                            filename = 'ig_' + username + '_' + postOrder + '_' + shortcode + innerOrder + '.' + media.ext;
                        }

                        var itemLabel = 'Post #' + countScanned + ' (' + shortcode + ') • Item ' + (mIdx + 1) + '/' + totalInner + ' [' + (media.type === 'video' ? 'Video' : 'Photo') + ']';

                        // Update badge live on the targeted card
                        if (targetBadge) {
                            targetBadge.innerHTML = '<span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#3EE0A5;box-shadow:0 0 8px #3EE0A5;"></span> ITEM ' + (mIdx + 1) + '/' + totalInner + ' [' + media.type.toUpperCase() + ']';
                        }

                        await igPool.add(function (url, filename, label) {
                            return async function () {
                                // Named only when it really starts, so the card matches the progress bar.
                                igLastLabel = label;
                                try {
                                    var dlResult = await igDownloadFileDirect(url, filename, folder, function (prog) { igProg.set(filename, prog); });
                                    if (dlResult && dlResult.skipped) countSkipped++; else countDownloaded++;
                                } catch (dlErr) {
                                    console.error('[Kaivo IG] Download failed for ' + filename + ':', dlErr);
                                    countSkipped++;
                                } finally {
                                    igProg.done(filename);
                                    if (!igProg.count) igHideHudProgress();
                                    updateCounts();
                                }
                            };
                        }(media.url, filename, itemLabel));
                    }

                    // Restore post container with glowing green completion & badge
                    if (postAnchor) {
                        if (targetBadge) {
                            targetBadge.style.background = 'linear-gradient(135deg, #3EE0A5, #059669)';
                            targetBadge.innerHTML = 'Post #' + countScanned + ' · ' + totalInner + ' file' + (totalInner === 1 ? '' : 's') + ' downloading';
                        }
                        postAnchor.style.outline = '4px solid #3EE0A5';
                        postAnchor.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.4), 0 0 35px rgba(62, 224, 165, 0.95), 0 12px 30px rgba(9,8,14,0.7)';
                        await new Promise(function (r) { setTimeout(r, 450); });

                        if (targetBadge) targetBadge.remove();

                        postAnchor.style.outline = oldOutline;
                        postAnchor.style.outlineOffset = oldOutlineOffset;
                        postAnchor.style.boxShadow = oldBoxShadow;
                        postAnchor.style.borderRadius = oldBorderRadius;
                        postAnchor.style.transform = oldTransform;
                        postAnchor.style.zIndex = oldZIndex;
                        postAnchor.style.transition = oldTransition;
                        postAnchor.style.position = oldPosition;
                        postAnchor.style.display = oldDisplay;

                        await new Promise(function (r) { setTimeout(r, 250); });
                    }
                } catch (postErr) {
                    console.error('[Kaivo IG] Error processing post ' + shortcode + ':', postErr);
                    countSkipped++;
                    updateCounts();
                    if (targetBadge) {
                        try { targetBadge.remove(); } catch (e) {}
                    }
                    if (postAnchor) {
                        try {
                            postAnchor.style.outline = oldOutline;
                            postAnchor.style.outlineOffset = oldOutlineOffset;
                            postAnchor.style.boxShadow = oldBoxShadow;
                            postAnchor.style.borderRadius = oldBorderRadius;
                            postAnchor.style.transform = oldTransform;
                            postAnchor.style.zIndex = oldZIndex;
                            postAnchor.style.transition = oldTransition;
                            postAnchor.style.position = oldPosition;
                            postAnchor.style.display = oldDisplay;
                        } catch (e) {}
                    }
                }
            }
        }
        // Scanning is done; wait for the files still downloading.
        if (hud && (igPool.active || igPool.waiting)) hud.substatus.textContent = 'Finishing downloads… ' + (igPool.active + igPool.waiting) + ' file(s) left';
        await igPool.drain();
    } catch (runErr) {
            console.error('[Kaivo IG] Profile download loop error:', runErr);
        } finally {
            igIsRunning = false;
            igHideHudProgress();

            if (hud) {
                hud.badge.textContent = igIsStopped ? 'STOPPED' : 'COMPLETED';
                hud.badge.style.background = igIsStopped ? 'rgba(255,107,139,0.2)' : 'rgba(62,224,165,0.2)';
                hud.badge.style.color = igIsStopped ? '#FF8FA8' : '#3EE0A5';
                hud.substatus.textContent = `Finished: ${countDownloaded} downloaded, ${countSkipped} skipped.`;
                if (hud.btnPause) hud.btnPause.style.display = 'none';
                if (hud.btnStop) {
                    hud.btnStop.textContent = 'Close';
                    hud.btnStop.style.background = 'rgba(255,255,255,0.1)';
                    hud.btnStop.style.color = '#fff';
                    hud.btnStop.onclick = function () {
                        if (igHud) {
                            igHud.remove();
                            igHud = null;
                            igHudElements = null;
                        }
                    };
                }
            }
        }
    }

    // ─────────────────────────────────────────────────
    // SINGLE POST 1-CLICK DOWNLOAD HANDLER
    // (Downloads directly to Downloads/ with NO subfolder)
    // ─────────────────────────────────────────────────
    async function igHandleSinglePostDownload(shortcode, triggerBtn) {
        if (!shortcode) return;

        var authorUsername = (triggerBtn && getIgChannelNear(triggerBtn)) || igGetProfileUsername();
        if (authorUsername) authorUsername = authorUsername.replace(/^\(\d+\)\s*/, '').trim();
        if (!authorUsername || ['Instagram', 'Page', 'All', 'Post', 'Posts'].includes(authorUsername)) authorUsername = 'instagram';

        var initialName = `ig_${authorUsername}_${shortcode}.mp4`;
        igShowSingleDownloadToast(initialName);

        try {
            var mediaItems = await igFetchSinglePostMedia(shortcode);
            var anchor = document.querySelector(`a[href*="/p/${shortcode}"], a[href*="/reel/${shortcode}"]`);
            if (!mediaItems || !mediaItems.length) {
                if (anchor) {
                    var domMedia = igExtractMediaFromDom(anchor);
                    if (domMedia && domMedia.length) {
                        mediaItems = domMedia;
                    }
                }
            }

            // Fallback for video when API rate limits or doesn't return media
            if (!mediaItems || !mediaItems.length) {
                var nearVideo = triggerBtn ? (getVisibleIgVideoNearButton(triggerBtn) || triggerBtn.__violetVideoElement) : document.querySelector('video');
                var directVideoUrl = nearVideo ? getDirectIgVideoUrlFromElement(nearVideo) : '';
                if (!directVideoUrl && triggerBtn) {
                    directVideoUrl = getDirectIgVideoUrlNearButton(triggerBtn);
                }
                if (directVideoUrl) {
                    mediaItems = [{
                        order: 1,
                        type: 'video',
                        ext: 'mp4',
                        url: directVideoUrl
                    }];
                }
            }

            // Fallback for image when API rate limits
            if (!mediaItems || !mediaItems.length) {
                var nearImg = (triggerBtn && triggerBtn.parentElement && triggerBtn.parentElement.querySelector('img')) ||
                              (anchor && anchor.querySelector('img')) ||
                              (triggerBtn && triggerBtn.closest('article, div[role="dialog"]') && triggerBtn.closest('article, div[role="dialog"]').querySelector('img'));
                if (nearImg) {
                    var bestImgUrl = nearImg.currentSrc || nearImg.src;
                    if (nearImg.srcset) {
                        var parts = nearImg.srcset.split(',').map(function (s) { return s.trim(); });
                        if (parts.length) bestImgUrl = parts[parts.length - 1].split(/\s+/)[0];
                    }
                    if (bestImgUrl && !bestImgUrl.startsWith('data:')) {
                        mediaItems = [{
                            order: 1,
                            type: 'image',
                            ext: 'jpg',
                            url: bestImgUrl
                        }];
                    }
                }
            }

            if (!mediaItems || !mediaItems.length) {
                igCloseSingleToast('No media found for post', false);
                return;
            }

            var totalItems = mediaItems.length;

            // Extract post caption for clean file naming
            var rawCaption = anchor ? igExtractCaption(null, anchor) : '';
            if (!rawCaption && triggerBtn) {
                var container = triggerBtn.closest('article, div[role="dialog"]');
                if (container) rawCaption = igExtractCaption(null, container);
            }
            var cleanCap = igSanitizeCaption(rawCaption, 80);

            for (var idx = 0; idx < mediaItems.length; idx++) {
                var media = mediaItems[idx];
                var filename = '';
                if (cleanCap) {
                    filename = (totalItems > 1)
                        ? (cleanCap + ' (' + (idx + 1) + ').' + media.ext)
                        : (cleanCap + '.' + media.ext);
                } else {
                    var innerOrder = (totalItems > 1) ? `_(${idx + 1})` : '';
                    filename = `ig_${authorUsername}_${shortcode}${innerOrder}.${media.ext}`;
                }

                igShowSingleDownloadToast(filename);

                // Pass folder: '' to download directly into Downloads/ with NO subfolder!
                var dlResult = await igDownloadFileDirect(
                    media.url,
                    filename,
                    '',
                    function (prog) {
                        igUpdateSingleToast(prog.bytesReceived, prog.totalBytes, prog.speed, prog.percent);
                    }
                );

                if (dlResult && dlResult.skipped) {
                    igCloseSingleToast('Download canceled', false);
                    return;
                }
            }

            igCloseSingleToast(totalItems > 1 ? `All ${totalItems} items downloaded!` : 'Download complete!', true);
        } catch (err) {
            console.error('[Kaivo IG] Single download failed:', err);
            igCloseSingleToast('Download failed: ' + (err.message || 'Error'), false);
        }
    }

    // ─────────────────────────────────────────────────
    // BUTTON INJECTION & INTERCEPTION
    // ─────────────────────────────────────────────────
    function igInjectProfileButton() {
        var isProfile = /instagram\.com\/(?!p\/|reel\/|stories\/|explore\/)[^\/]+\/?$/.test(location.href);
        if (!isProfile) return;

        var header = document.querySelector('header section') ||
                     document.querySelector('header') ||
                     document.querySelector('section main header');
        if (!header) return;

        var existingBtn = document.querySelector('.violet_toolkit_profile_download_btn');
        if (existingBtn) {
            // Take over existing button
            if (!existingBtn.__igV3Bound) {
                existingBtn.__igV3Bound = true;
                existingBtn.addEventListener('click', function (e) {
                    e.preventDefault();
                    e.stopImmediatePropagation();
                    var username = igGetProfileUsername();
                    igShowConfigModal(username, igRunProfileSequentialDownloader);
                }, true);
            }
            return;
        }

        // Create sleek modern profile button
        var btn = document.createElement('div');
        btn.className = 'violet_toolkit_profile_download_btn ss_ig_profile_btn';
        btn.style.cssText = [
            'cursor: pointer',
            'display: inline-flex',
            'align-items: center',
            'gap: 8px',
            'padding: 8px 18px',
            'background: linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%)',
            'color: #ffffff',
            'border-radius: 8px',
            'margin-top: 12px',
            'font-weight: 700',
            'font-size: 14px',
            'box-shadow: 0 4px 14px rgba(157,123,255,0.35)',
            'transition: transform 0.15s ease, box-shadow 0.15s ease',
            'user-select: none'
        ].join(';');

        btn.innerHTML = `
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
            <span>Download All</span>
        `;

        btn.onmouseenter = function () {
            btn.style.transform = 'translateY(-1px)';
            btn.style.boxShadow = '0 6px 18px rgba(157,123,255,0.5)';
        };
        btn.onmouseleave = function () {
            btn.style.transform = 'translateY(0)';
            btn.style.boxShadow = '0 4px 14px rgba(157,123,255,0.35)';
        };

        btn.__igV3Bound = true;
        btn.addEventListener('click', function (e) {
            e.preventDefault();
            e.stopImmediatePropagation();
            var username = igGetProfileUsername();
            igShowConfigModal(username, igRunProfileSequentialDownloader);
        }, true);

        header.appendChild(btn);
    }

    // =========================================================================
    // SECTION 3: STORIES & HIGHLIGHTS DOWNLOADING ENGINE
    // =========================================================================

    function violetSendStoryDownload(mediaUrl, username, order, mediaType) {
        mediaUrl = violetNormalizeIgMediaUrl(mediaUrl);
        if (!mediaUrl || /^blob:/i.test(mediaUrl)) return false;
        username = username || violetCurrentStoryUsername() || "instagram_story";
        mediaType = mediaType || (violetIsDirectIgVideoUrl(mediaUrl) ? "video" : "image");
        if (mediaType === "video") mediaUrl = violetNormalizeIgVideoDownloadUrl(mediaUrl);
        chrome.runtime.sendMessage({
            downloadv1: mediaUrl,
            idx: username,
            url: location.href,
            platform: "ig",
            channel: username,
            postId: "story",
            order: order || 1,
            mediaType: mediaType,
            filename: violetStoryFilename(username, order || 1, mediaType)
        }, function () {});
        return true;
    }

    function violetTryVisibleStoryDownload() {
        var username = violetCurrentStoryUsername();
        if (username === "highlights") username = "highlight";
        var videoUrl = violetBestVisibleVideoUrl();
        if (videoUrl && violetSendStoryDownload(videoUrl, username, 1, "video")) return true;
        var imageUrl = violetBestVisibleImageUrl();
        if (imageUrl && violetSendStoryDownload(imageUrl, username, 1, "image")) return true;
        return false;
    }

    function violetPickStoryMediaItem(items) {
        if (!items || !items.length) return null;
        var storyId = violetCurrentStoryId();
        if (storyId) {
            for (var i = 0; i < items.length; i++) {
                var id = String(items[i].id || items[i].pk || "");
                if (id === storyId || id.indexOf(storyId + "_") === 0) return items[i];
            }
        }
        var visibleImage = violetBestVisibleImageUrl();
        if (visibleImage) {
            var visibleName = visibleImage.split("?")[0].split("/").pop();
            for (var m = 0; m < items.length; m++) {
                var candidates = (items[m].image_versions2 && items[m].image_versions2.candidates) || [];
                for (var c = 0; c < candidates.length; c++) {
                    var candidateName = String(candidates[c].url || "").split("?")[0].split("/").pop();
                    if (candidateName && candidateName === visibleName) return items[m];
                }
            }
        }
        return items[0];
    }

    function violetDownloadStoryItem(item, username, order) {
        if (!item) return false;
        var mediaUrl = "";
        var mediaType = "image";
        if (item.video_versions && item.video_versions.length > 0) {
            mediaUrl = item.video_versions[0].url;
            mediaType = "video";
        } else if (item.image_versions2 && item.image_versions2.candidates) {
            mediaUrl = violetBestImageUrl(item.image_versions2.candidates);
        }
        return violetSendStoryDownload(mediaUrl, username, order || 1, mediaType);
    }

    function violetDownloadWindowsHighlight(highlightId, csrfToken) {
        if (!highlightId) return false;
        var params = new URLSearchParams({ reel_ids: "highlight:" + highlightId });
        fetch("https://i.instagram.com/api/v1/feed/reels_media/?" + params.toString(), {
            method: "GET",
            headers: {
                "x-instagram-ajax": "1016349901",
                "x-asbd-id": "129477",
                "x-ig-app-id": "936619743392459",
                "x-requested-with": "XMLHttpRequest",
                "x-csrftoken": csrfToken || igGetCsrfToken()
            },
            credentials: "include"
        })
            .then(function (response) { return response.json(); })
            .then(function (json) {
                var reel = json && json.reels && (json.reels["highlight:" + highlightId] || json.reels[highlightId]);
                if (!reel && json && json.reels_media && json.reels_media[0]) reel = json.reels_media[0];
                var items = reel && reel.items ? reel.items : [];
                if (!items.length) throw new Error("No highlight items found");
                var item = violetPickStoryMediaItem(items);
                var order = Math.max(1, items.indexOf(item) + 1);
                var username = (reel.user && reel.user.username) || "highlight_" + highlightId;
                if (!violetDownloadStoryItem(item, username, order)) throw new Error("No highlight media url");
            })
            .catch(function (error) {
                console.error("[Kaivo] Windows highlight download failed:", error);
                if (!violetTryVisibleStoryDownload()) chrome.runtime.sendMessage(null, {noStories: true});
            });
        return true;
    }

    function violetDownloadWindowsStory() {
        var username = violetCurrentStoryUsername();
        if (!username) return false;

        var csrfToken = igGetCsrfToken();
        var highlightId = violetCurrentHighlightId();
        if (highlightId && violetDownloadWindowsHighlight(highlightId, csrfToken)) return true;
        if (violetTryVisibleStoryDownload()) return true;
        if (username === "highlights") return false;

        fetch("https://i.instagram.com/api/v1/users/web_profile_info/?username=" + encodeURIComponent(username), {
            method: "GET",
            headers: {
                "x-instagram-ajax": "1016349901",
                "x-asbd-id": "129477",
                "x-ig-app-id": "936619743392459",
                "x-requested-with": "XMLHttpRequest",
                "x-csrftoken": csrfToken
            },
            credentials: "include"
        })
            .then(function (response) { return response.json(); })
            .then(function (profileJson) {
                var userId = profileJson && profileJson.data && profileJson.data.user && profileJson.data.user.id;
                if (!userId) throw new Error("Cannot find Instagram user id");

                return fetch("https://i.instagram.com/api/v1/feed/user/" + userId + "/story/", {
                    method: "GET",
                    headers: {
                        "x-instagram-ajax": "1016349901",
                        "x-asbd-id": "129477",
                        "x-ig-app-id": "936619743392459",
                        "x-requested-with": "XMLHttpRequest",
                        "x-csrftoken": csrfToken
                    },
                    credentials: "include"
                });
            })
            .then(function (response) { return response.json(); })
            .then(function (storyJson) {
                var items = storyJson && storyJson.reel && storyJson.reel.items ? storyJson.reel.items : [];
                if (!items.length) throw new Error("No stories found");

                var item = violetPickStoryMediaItem(items);
                var order = Math.max(1, items.indexOf(item) + 1);

                if (!violetDownloadStoryItem(item, username, order)) throw new Error("No story media url");
            })
            .catch(function (error) {
                console.error("[Kaivo] Windows story download failed:", error);
                if (!violetTryVisibleStoryDownload()) chrome.runtime.sendMessage(null, {noStories: true});
            });
        return true;
    }

    function violetSavePhotoStory(img, username) {
        if (!img) return;
        var srcset = img.srcset || img.currentSrc || img.src || "";
        var storyUrl = srcset.split(",")[0].split(" ")[0];
        username = username || violetCurrentStoryUsername() || "instagram_story";
        if (!storyUrl) {
            chrome.runtime.sendMessage(null, { noStories: true });
        } else {
            chrome.runtime.sendMessage({
                downloadv1: storyUrl,
                idx: username,
                url: location.href,
                platform: "ig",
                channel: username,
                postId: "story",
                mediaType: "image",
                filename: violetStoryFilename(username, 1, "image")
            }, function (response) {
                console.log('dow:');
            });
        }
    }

    function violetExecuteStoryDownload() {
        if (!location.pathname.includes("stories")) return false;
        if (violetIsWindowsClient() && violetDownloadWindowsStory()) return true;

        var pauseBtn = document.querySelector("svg[aria-label='Pause']") || document.querySelector("svg[width='16']") || (top.location.toString().indexOf("stories") != -1);
        if (pauseBtn) {
            var haveImgStory = false;
            var foundImg = null;
            var allImgs = document.querySelectorAll("img");
            for (var i = 0; i < allImgs.length; i++) {
                var img = allImgs[i];
                if (img.nextSibling && getComputedStyle(img.nextSibling).overflow === "hidden") {
                    foundImg = img;
                    haveImgStory = true;
                    break;
                }
            }

            var videos = document.querySelectorAll("video");
            var video = null;
            for (var j = 0; j < videos.length; j++) {
                if (videos[j].offsetHeight !== 0) video = videos[j];
            }
            var haveVideoStory = video != null;
            if (haveImgStory || haveVideoStory) {
                var links = document.querySelectorAll("a");
                var username = (links[1] && links[1].innerText) || violetCurrentStoryUsername() || "instagram_story";
                if (haveVideoStory) {
                    var videoURL = document.head.getAttribute("SSvideoURL");
                    if (videoURL == "null" || !videoURL) {
                        videoURL = video && video.children[0] ? video.children[0].src : (video ? (video.currentSrc || video.src) : null);
                    }
                    if ((videoURL == null || videoURL == "null") && haveImgStory) {
                        violetSavePhotoStory(foundImg, username);
                    } else if (videoURL && videoURL !== "null") {
                        chrome.runtime.sendMessage({
                            downloadv1: videoURL,
                            idx: username,
                            url: location.href,
                            platform: "ig",
                            channel: username,
                            postId: "story",
                            mediaType: "video",
                            filename: violetStoryFilename(username, 1, "video")
                        }, function (response) {
                            console.log('dow:');
                        });
                    }
                    document.head.removeAttribute("SSvideoURL");
                    return true;
                } else {
                    violetSavePhotoStory(foundImg, username);
                    return true;
                }
            }
        } else {
            chrome.runtime.sendMessage(null, { noStories: true });
        }
        return false;
    }

    // Add download button inside active Instagram Story container
    function addbutndow() {
        if (location.pathname.indexOf('/stories/') === -1) return;
        var section = Array.from(document.querySelectorAll('section')).find(function (t) { return !t.closest('[hidden]'); });
        if (!section) return;

        var storyContainer = Array.from(section.querySelectorAll('div')).find(function (tx) {
            var n = tx.clientHeight || tx.offsetHeight;
            if (n > 0 && n < 6) {
                return tx.parentElement;
            }
        });

        if (!storyContainer || !storyContainer.children) return;
        var storyCount = storyContainer.children.length;
        if (storyCount === 0) return;

        var currentStoryIndex = 0;
        var allDivs = storyContainer.children;
        for (var i = 0; i < allDivs.length; i++) {
            var currentDiv = allDivs[i];
            if (currentDiv.tagName === 'DIV') {
                var nestedDivs = currentDiv.getElementsByTagName('div');
                if (nestedDivs.length > 0) {
                    currentStoryIndex = i;
                    break;
                }
            }
        }

        var container = allDivs[currentStoryIndex].parentElement.parentElement;
        if (!container.getAttribute("toolin")) {
            var downloadBtn = document.createElement('div');
            downloadBtn.onclick = clickbuttondow1;
            downloadBtn.className = "violet_toolkit_dl_btn";
            downloadBtn.innerHTML = '<span class="violet_toolkit_dl_pregress_loader"></span><span class="violet_toolkit_icon"></span>';
            container.appendChild(downloadBtn);
            container.setAttribute("toolin", "1");
        } else {
            Array.from(container.querySelectorAll('.violet_dowall')).forEach(function (btn) {
                btn.remove();
            });
        }
    }

    function clickbuttondow1(e) {
        if (e) { try { e.preventDefault(); e.stopPropagation(); } catch (_) { } }
        try {
            chrome.runtime.sendMessage({ runStoryDownload: true });
        } catch (err) {
            violetExecuteStoryDownload();
        }
    }

    // =========================================================================
    // SECTION 4: STANDALONE VIDEO, REELS & SINGLE IMAGE OVERLAYS
    // =========================================================================

    function parseIgCarouselIndexValue(val) {
        if (val === null || val === undefined) return null;
        var str = String(val);
        var m = str.match(/img_index=(\d+)/i) || str.match(/(?:slide|photo|image|ảnh)\s*(\d+)/i) || str.match(/\b(\d+)\s*\/\s*\d+\b/);
        if (m && m[1]) {
            var num = parseInt(m[1], 10);
            if (!isNaN(num)) return Math.max(0, num - 1);
        }
        return null;
    }

    function getVisibleIgVideoNearButton(btn) {
        try {
            if (btn && btn.__violetVideoElement) return btn.__violetVideoElement;
            var root = (btn && btn.closest && (btn.closest('article') || btn.closest('div[role="dialog"]') || btn.closest('div[style*="--x-height"]'))) || document;
            var vids = root.querySelectorAll('video');
            for (var i = 0; i < vids.length; i++) {
                if (vids[i].offsetParent !== null && vids[i].offsetHeight > 100) return vids[i];
            }
        } catch (e) {}
        return null;
    }

    function findShortcodeInFiber(el) {
        if (!el) return '';
        try {
            var keys = Object.keys(el).filter(function (k) { return k.startsWith('__reactFiber$') || k.startsWith('__reactProps$'); });
            for (var ki = 0; ki < keys.length; ki++) {
                var cur = el[keys[ki]];
                for (var i = 0; i < 35 && cur; i++) {
                    if (cur.memoizedProps) {
                        var mp = cur.memoizedProps;
                        if (mp.media) {
                            if (mp.media.code && !['audio', 'videos', 'reels', 'p', 'reel'].includes(mp.media.code.toLowerCase())) {
                                return mp.media.code;
                            }
                            if (mp.media.pk) return igPkToShortcode(mp.media.pk);
                        }
                        if (mp.code && !['audio', 'videos', 'reels', 'p', 'reel'].includes(mp.code.toLowerCase())) {
                            return mp.code;
                        }
                        if (mp.pk) return igPkToShortcode(mp.pk);
                    }
                    cur = cur.return;
                }
            }
        } catch (e) {}
        return '';
    }

    function getShortcodeNear(btn) {
        if (!btn) return igParseShortcodeFromHref(location.href);
        try {
            if (btn.getAttribute) {
                var stored = btn.getAttribute('data-ig-shortcode');
                if (stored && !['audio', 'videos', 'reels', 'p', 'reel'].includes(stored.toLowerCase())) return stored;
            }
            // 1. Closest anchor
            var anchor = btn.closest ? btn.closest('a[href*="/p/"], a[href*="/reel/"], a[href*="/reels/"], a[href*="/tv/"]') : null;
            if (anchor) {
                var sc = igParseShortcodeFromHref(anchor.href);
                if (sc) return sc;
            }
            // 2. Dialog or Article container
            var container = btn.closest ? (btn.closest('div[role="dialog"]') || btn.closest('article')) : null;
            if (container) {
                var urlSc = igParseShortcodeFromHref(location.href);
                if (urlSc) return urlSc;
                var links = container.querySelectorAll('a[href*="/p/"], a[href*="/reel/"], a[href*="/reels/"]');
                for (var i = 0; i < links.length; i++) {
                    var parsed = igParseShortcodeFromHref(links[i].href);
                    if (parsed) return parsed;
                }
            }
            // 3. Reels container / fiber
            if (location.pathname.includes('/reel') || location.pathname.includes('/reels')) {
                var fiberContainer = btn.closest ? (btn.closest('div[style*="--x-height"]') || btn.closest('div[data-virtualized]') || btn.parentElement) : btn;
                var fiberSc = findShortcodeInFiber(fiberContainer);
                if (fiberSc) return fiberSc;
                var reelUrlSc = igParseShortcodeFromHref(location.href);
                if (reelUrlSc) return reelUrlSc;
            }
        } catch (e) {}
        return igParseShortcodeFromHref(location.href);
    }

    function getIgChannelNear(btn) {
        try {
            var root = (btn && btn.closest && (btn.closest('article') || btn.closest('div[role="dialog"]'))) || document;
            var profileLink = root.querySelector('header a[href^="/"], a.notranslate, h2 a, a[role="link"]');
            if (profileLink) {
                var m = profileLink.getAttribute('href').match(/^\/([a-zA-Z0-9._]+)\/?$/);
                if (m && m[1] && !['p', 'reel', 'explore', 'stories'].includes(m[1].toLowerCase())) return m[1];
            }
        } catch (e) {}
        return igGetProfileUsername();
    }

    function getDirectIgVideoUrlFromElement(video) {
        try {
            var candidates = [video.currentSrc, video.src, video.getAttribute('src')];
            var sources = video.querySelectorAll ? video.querySelectorAll('source[src]') : [];
            for (var s = 0; s < sources.length; s++) candidates.push(sources[s].src || sources[s].getAttribute('src'));
            for (var i = 0; i < candidates.length; i++) {
                var url = normalizeIgVideoUrl(candidates[i]);
                if (isIgDirectVideoUrl(url)) return url;
            }
        } catch (e) {}
        return "";
    }

    function harvestIgVideoUrlsFromPerformance() {
        var urls = [];
        try {
            (performance.getEntriesByType('resource') || []).forEach(function (entry) {
                var url = normalizeIgVideoUrl(entry && entry.name);
                if (isIgDirectVideoUrl(url) && urls.indexOf(url) === -1) urls.push(url);
            });
        } catch (e) {}
        return urls;
    }

    function getDirectIgVideoUrlNearButton(btn) {
        try {
            var activeVideo = getVisibleIgVideoNearButton(btn);
            var direct = activeVideo ? getDirectIgVideoUrlFromElement(activeVideo) : "";
            if (direct) return direct;
            var resourceUrls = harvestIgVideoUrlsFromPerformance();
            if (resourceUrls.length && (location.pathname.indexOf('/reel/') !== -1 || location.pathname.indexOf('/reels/') !== -1)) {
                return resourceUrls[resourceUrls.length - 1];
            }
        } catch (e) {}
        return "";
    }

    function downloadIgVideoSmart(btn) {
        try {
            var code = getShortcodeNear(btn);
            if (!code) return;
            var directFallbackUrl = getDirectIgVideoUrlNearButton(btn);
            var pk = igShortcodeToPk(code);
            if (!pk) {
                if (directFallbackUrl) {
                    var ch = getIgChannelNear(btn);
                    chrome.runtime.sendMessage({
                        downloadv1: directFallbackUrl,
                        idx: 'instagram',
                        url: location.href,
                        platform: "ig",
                        channel: ch,
                        shortcode: code,
                        order: 1,
                        mediaType: "video",
                        filename: buildIgFileBase(ch, code, 1, "video")
                    }, function () {});
                }
                return;
            }

            var csrf = igGetCsrfToken();
            fetch('https://www.instagram.com/api/v1/media/' + pk + '/info/', {
                method: 'GET',
                headers: { "x-ig-app-id": "936619743392459", "x-csrftoken": csrf, "x-requested-with": "XMLHttpRequest" },
                credentials: 'include'
            }).then(function (r) { return r.json(); }).then(function (json) {
                var item = json.items && json.items[0];
                if (!item) return;
                var medias = (item.carousel_media && item.carousel_media.length) ? item.carousel_media : [item];
                var vids = medias.filter(function (m) { return m.video_versions && m.video_versions.length; });
                var chosen = vids.length ? vids[0] : medias[0];
                var url = (chosen.video_versions && chosen.video_versions[0]) ? chosen.video_versions[0].url : "";
                if (url) {
                    var username = (item.user && item.user.username) || getIgChannelNear(btn);
                    chrome.runtime.sendMessage({
                        downloadv1: url,
                        idx: 'instagram',
                        url: location.href,
                        platform: "ig",
                        channel: username,
                        shortcode: code,
                        order: 1,
                        mediaType: "video",
                        filename: buildIgFileBase(username, code, 1, "video")
                    }, function () {});
                } else if (directFallbackUrl) {
                    var fallbackUsername = (item.user && item.user.username) || getIgChannelNear(btn);
                    chrome.runtime.sendMessage({
                        downloadv1: directFallbackUrl,
                        idx: 'instagram',
                        url: location.href,
                        platform: "ig",
                        channel: fallbackUsername,
                        shortcode: code,
                        order: 1,
                        mediaType: "video",
                        filename: buildIgFileBase(fallbackUsername, code, 1, "video")
                    }, function () {});
                }
            }).catch(function (e) {
                console.error('[Kaivo IG] downloadIgVideoSmart failed:', e);
                if (directFallbackUrl) {
                    var fallbackUsername = getIgChannelNear(btn);
                    chrome.runtime.sendMessage({
                        downloadv1: directFallbackUrl,
                        idx: 'instagram',
                        url: location.href,
                        platform: "ig",
                        channel: fallbackUsername,
                        shortcode: code,
                        order: 1,
                        mediaType: "video",
                        filename: buildIgFileBase(fallbackUsername, code, 1, "video")
                    }, function () {});
                }
            });
        } catch (ex) {
            console.error('[Kaivo IG] downloadIgVideoSmart exception:', ex);
        }
    }

    function createVioletDownloadButton(shortcode) {
        var btn = document.createElement('div');
        btn.className = 'violet_toolkit_dl_btn';
        if (shortcode && !['audio', 'videos', 'reels', 'p', 'reel'].includes(shortcode.toLowerCase())) {
            btn.setAttribute('data-ig-shortcode', shortcode);
        }
        btn.innerHTML = '<span class="violet_toolkit_dl_pregress_loader"></span><span class="violet_toolkit_icon"></span>';
        
        btn.onclick = function (e) {
            handleVioletButtonClick(btn, e);
        };
        btn.addEventListener('mousedown', function (e) {
            e.stopPropagation();
        }, true);
        btn.addEventListener('pointerdown', function (e) {
            e.stopPropagation();
        }, true);
        return btn;
    }

    function handleVioletButtonClick(btn, e) {
        if (e) {
            try { e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation(); } catch (_) {}
        }
        var shortcode = btn.getAttribute('data-ig-shortcode') || getShortcodeNear(btn);
        if (!shortcode || ['audio', 'videos', 'reels', 'p', 'reel'].includes(shortcode.toLowerCase())) {
            shortcode = getShortcodeNear(btn);
        }
        if (shortcode && !['audio', 'videos', 'reels', 'p', 'reel'].includes(shortcode.toLowerCase())) {
            btn.setAttribute('data-ig-shortcode', shortcode);
            return igHandleSinglePostDownload(shortcode, btn);
        }
        downloadIgVideoSmart(btn);
    }

    function addVideoDownloadButton() {
        try {
            if (location.pathname.indexOf('/stories/') !== -1) return;
            var vids = document.querySelectorAll('video');
            for (var i = 0; i < vids.length; i++) {
                var v = vids[i];
                if (v.offsetParent === null || v.offsetHeight < 120) continue;

                var article = v.closest('article');
                var player = null;
                if (article) {
                    player = article.querySelector('div[aria-label="Video player"]');
                }
                if (!player) {
                    player = v.closest('div[aria-label="Video player"]');
                }
                if (!player) {
                    var p = v.parentElement;
                    while (p && p !== document.body && !player) {
                        player = p.querySelector('div[aria-label="Video player"]');
                        p = p.parentElement;
                    }
                }

                var wrap = player || v.parentElement || v;
                if (wrap.querySelector('.violet_toolkit_dl_btn')) continue;

                var shortcode = getShortcodeNear(v) || (article ? getShortcodeNear(article) : null);
                var btn = createVioletDownloadButton(shortcode);
                btn.__violetVideoElement = v;
                if (getComputedStyle(wrap).position === 'static') wrap.style.position = 'relative';

                if (article && player) {
                    btn.style.setProperty('top', '54px', 'important');
                    btn.style.setProperty('left', '14px', 'important');
                } else {
                    btn.style.setProperty('top', '14px', 'important');
                    btn.style.setProperty('left', '14px', 'important');
                }
                btn.style.setProperty('z-index', '9999', 'important');
                btn.style.setProperty('display', 'flex', 'important');

                wrap.appendChild(btn);
            }
        } catch (e) {}
    }

    function ensureIgSingleImageDownloadButton(img) {
        try {
            if (!img || img.tagName !== 'IMG') return false;
            if (location.pathname.indexOf('/stories/') !== -1) return false;
            if (img.offsetParent === null || img.offsetWidth < 120 || img.offsetHeight < 120) return false;
            
            // Skip headers, navigation, stories tray, comment avatars
            if (img.closest('header, nav, [role="navigation"], ul[role="list"]')) return false;

            var wrap = img.parentElement;
            if (!wrap) return false;
            if (wrap.querySelector('.violet_toolkit_dl_btn')) return false;

            // Also check anchor parent if in a grid card
            var anchor = img.closest('a[href*="/p/"], a[href*="/reel/"]');
            if (anchor && anchor.querySelector('.violet_toolkit_dl_btn')) return false;

            var shortcode = getShortcodeNear(wrap || img);
            if (!shortcode) return false;

            var btn = createVioletDownloadButton(shortcode);
            if (getComputedStyle(wrap).position === 'static') wrap.style.position = 'relative';
            btn.style.setProperty('top', '10px', 'important');
            btn.style.setProperty('left', '10px', 'important');
            btn.style.setProperty('z-index', '9999', 'important');
            btn.style.setProperty('display', 'flex', 'important');
            wrap.appendChild(btn);
            return true;
        } catch (e) {
            return false;
        }
    }

    function addSingleImageDownloadButtons() {
        try {
            if (location.pathname.indexOf('/stories/') !== -1) return;
            var imgs = document.querySelectorAll('article img, div[role="dialog"] img, main a[href*="/p/"] img, main a[href*="/reel/"] img');
            for (var i = 0; i < imgs.length; i++) {
                ensureIgSingleImageDownloadButton(imgs[i]);
            }
        } catch (e) {}
    }

    function removeUnwantedButtons() {
        var unwanted = document.querySelectorAll('.ss_ig_card_dl_btn');
        for (var i = 0; i < unwanted.length; i++) {
            unwanted[i].remove();
        }
    }

    // =========================================================================
    // SECTION 5: GLOBAL EXPORTS, SCANNER & OBSERVER
    // =========================================================================

    window.igStartV3ProfileDownload = function () {
        var username = igGetProfileUsername();
        igShowConfigModal(username, igRunProfileSequentialDownloader);
    };

    window.igStartV3SingleDownload = function (shortcode) {
        if (!shortcode) shortcode = igParseShortcodeFromHref(location.href);
        if (shortcode) igHandleSinglePostDownload(shortcode, null);
    };

    window.__ssDownloadStoryNow = violetExecuteStoryDownload;

    // Periodic observer & scanner for all Instagram elements
    function igScanDom() {
        removeUnwantedButtons();
        igInjectProfileButton();
        addbutndow();
        addVideoDownloadButton();
        addSingleImageDownloadButtons();
    }

    var observer = new MutationObserver(function () {
        igScanDom();
    });

    observer.observe(document.documentElement, {
        childList: true,
        subtree: true
    });

    // Initial scan and fallback interval
    igScanDom();
    setInterval(igScanDom, 2000);

    // Runtime message listener for background action clicks
    chrome.runtime.onMessage.addListener(function (msg, sender, sendResponse) {
        if (!msg) return;
        if (msg.clickaction) {
            if (location.pathname.includes('/stories/')) {
                violetExecuteStoryDownload();
            } else if (isIgProfileGridPage()) {
                window.igStartV3ProfileDownload();
            } else {
                var sc = igParseShortcodeFromHref(location.href);
                if (sc) window.igStartV3SingleDownload(sc);
            }
        }
        if (msg.runStoryDownloadDirect) {
            violetExecuteStoryDownload();
        }
    });

    // If script is executed while watching Stories (e.g. from background on runStoryDownload), execute story download
    if (location.pathname.includes('/stories/')) {
        violetExecuteStoryDownload();
    }

    console.log('[Kaivo] Unified Instagram Downloader Engine initialized.');
})();
