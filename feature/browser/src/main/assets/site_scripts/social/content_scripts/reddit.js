/**
 * Kaivo – Reddit Downloader v3.0
 * 
 * Features:
 *  - One-by-one visible scrolling down the Subreddit / User profile feed
 *  - Prominent orange glow post highlighting with targeting badge
 *  - Highest quality video (CMAF MP4 with audio) & original images (i.redd.it uncompressed)
 *  - Multi-image gallery carousel downloading (all images in high-res)
 *  - Direct streaming downloads to specified folder (zero RAM / no ZIP bloat)
 *  - Sequential: Waits until current download finishes before starting the next
 *  - Real-time download progress bar with byte counter & download speed (MB/s)
 *  - Floating interactive HUD with Scanned / Downloaded / Skipped counters
 *  - Pause, Resume, Stop, and Item-level Skip controls
 *  - Single post 1-click download button with floating progress toast
 *  - Config modal with Folder location, Media type selection, and Caption naming option
 *  - Persistent service worker keep-alive channel (no sleeping/timeout)
 */

(function () {
    "use strict";

    // ─────────────────────────────────────────────────
    // PERSISTENT SERVICE WORKER KEEP-ALIVE & DOWNLOAD PORT
    // ─────────────────────────────────────────────────
    var rDownloadPort = null;
    var rKeepAliveTimer = null;
    var rActiveDownloadSkip = null;

    function rSkipActiveDownload() {
        if (typeof rActiveDownloadSkip === 'function') {
            rActiveDownloadSkip();
            return true;
        }
        return false;
    }

    function rGetPort() {
        if (!rDownloadPort) {
            try {
                rDownloadPort = chrome.runtime.connect({ name: 'reddit_downloader_channel' });
                rDownloadPort.onDisconnect.addListener(function () {
                    rDownloadPort = null;
                    if (rKeepAliveTimer) {
                        clearInterval(rKeepAliveTimer);
                        rKeepAliveTimer = null;
                    }
                });
                if (rKeepAliveTimer) clearInterval(rKeepAliveTimer);
                rKeepAliveTimer = setInterval(function () {
                    if (rDownloadPort) {
                        try { rDownloadPort.postMessage({ type: 'PING' }); } catch (e) {}
                    }
                }, 10000);
            } catch (e) {
                console.error('[Kaivo Reddit] Port connect error:', e);
            }
        }
        return rDownloadPort;
    }

    /**
     * Download a file sequentially using Chrome Downloads API via background.
     * Streams real-time byte updates & speed.
     * Resolves only when the file has 100% completed downloading.
     * Can be skipped/cancelled in real-time via rSkipActiveDownload().
     */
    async function rDownloadFileDirect(url, filename, folder, onProgress, retryCount) {
        retryCount = retryCount || 0;
        try {
            return await new Promise(function (resolve, reject) {
                var port = rGetPort();
                if (!port) {
                    return reject(new Error('Extension context invalidated or reloaded. Please refresh (F5).'));
                }

                var isFinished = false;
                var timeoutTimer = null;

                var resetTimeout = function () {
                    if (timeoutTimer) clearTimeout(timeoutTimer);
                    timeoutTimer = setTimeout(function () {
                        if (isFinished) return;
                        console.warn('[Kaivo Reddit] Download timeout for:', filename);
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
                    if (rActiveDownloadSkip === doSkip) {
                        rActiveDownloadSkip = null;
                    }
                    try { port.onMessage.removeListener(listener); } catch (e) {}
                    try { port.onDisconnect.removeListener(disconnectHandler); } catch (e) {}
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
                    } catch (e) {}
                    var err = new Error('SKIPPED_BY_USER');
                    err.isSkipped = true;
                    reject(err);
                };

                rActiveDownloadSkip = doSkip;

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
                try { port.onDisconnect.addListener(disconnectHandler); } catch (e) {}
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
            var isNotFound = err && err.message && (
                err.message.includes('SERVER_BAD_CONTENT') ||
                err.message.includes('404') ||
                err.message.toLowerCase().includes('not available') ||
                err.message.includes('SERVER_FAILED')
            );
            if (!isNotFound && retryCount < 2) {
                console.warn('[Kaivo Reddit] Download failed for ' + filename + ', auto-retrying (' + (retryCount + 1) + '/2)...', err.message);
                rDownloadPort = null;
                await new Promise(function (r) { setTimeout(r, 1200 * (retryCount + 1)); });
                return rDownloadFileDirect(url, filename, folder, onProgress, retryCount + 1);
            }
            throw err;
        }
    }

    function rCancelActiveDownload() {
        if (rDownloadPort) {
            try { rDownloadPort.postMessage({ action: 'CANCEL_DOWNLOAD' }); } catch (e) {}
        }
    }

    /**
     * Get alternate URL for Reddit CDN items (e.g. swap .jpg <-> .jpeg)
     */
    function rGetAlternateUrl(url) {
        if (!url || typeof url !== 'string') return null;
        if (url.includes('i.redd.it/')) {
            if (url.endsWith('.jpg')) return url.slice(0, -4) + '.jpeg';
            if (url.endsWith('.jpeg')) return url.slice(0, -5) + '.jpg';
        }
        return null;
    }

    // ─────────────────────────────────────────────────
    // MEDIA EXTRACTION & BEST QUALITY
    // ─────────────────────────────────────────────────
    var rPostCache = {};

    function rSanitizePart(val) {
        return String(val || 'media').replace(/[^\w.-]+/g, '_');
    }

    function rSanitizeCaption(text, maxLength) {
        if (!text) return '';
        maxLength = maxLength || 80;
        var clean = text
            .replace(/https?:\/\/\S+/gi, '')
            .replace(/#+(?=[\w\u0080-\uffff])/g, '') // keep hashtag words, drop only the # sign
            .replace(/@[\w_]+/gi, '')
            .replace(/[<>:"/\\|?*#~&+=;`^{}[\]]/g, '')
            .replace(/\s+/g, ' ')
            .trim();
        if (clean.length > maxLength) {
            clean = clean.slice(0, maxLength).trim();
        }
        return clean;
    }

    /**
     * DOM fallback to extract all media items directly from shreddit-post or gallery-carousel
     */
    function rExtractDomMedia(postElement) {
        if (!postElement) return [];
        var media = [];
        var seenUrls = new Set();
        var seenMediaIds = new Set();

        // 1. Check gallery-carousel or carousel slides
        var gc = postElement.querySelector('gallery-carousel') || postElement;
        var imgs = Array.from(gc.querySelectorAll('img'));
        imgs.forEach(function (img) {
            var src = img.currentSrc || img.src || img.getAttribute('src');
            if (!src) return;
            if (src.includes('avatar') || src.includes('icon') || src.includes('redditstatic.com')) return;

            var direct = src;
            var mediaId = '';
            var ext = 'jpg';

            // Upgrade preview.redd.it or i.redd.it to uncompressed i.redd.it URL
            var match = src.match(/(?:preview|i)\.redd\.it\/(?:.*?-v0-)?([a-z0-9]+)\.(jpg|jpeg|png|gif|webp)/i);
            if (match) {
                mediaId = match[1];
                ext = match[2].toLowerCase();
                direct = 'https://i.redd.it/' + mediaId + '.' + ext;
            } else {
                var extMatch = src.match(/\.(jpg|jpeg|png|gif|webp)/i);
                if (extMatch) ext = extMatch[1].toLowerCase();
            }

            if (mediaId && seenMediaIds.has(mediaId)) return;
            if (mediaId) seenMediaIds.add(mediaId);

            if (direct && !seenUrls.has(direct) && (direct.includes('i.redd.it') || direct.includes('preview.redd.it'))) {
                seenUrls.add(direct);
                media.push({
                    type: (ext === 'gif') ? 'video' : 'image',
                    url: direct,
                    fallbackUrl: src,
                    ext: ext,
                    order: media.length + 1
                });
            }
        });

        // 2. Check videos / players
        var vids = Array.from(postElement.querySelectorAll('shreddit-player, video'));
        vids.forEach(function (v) {
            var vSrc = v.getAttribute('src') || v.src || (v.querySelector('source') && v.querySelector('source').src);
            if (vSrc && !seenUrls.has(vSrc)) {
                seenUrls.add(vSrc);
                media.push({
                    type: 'video',
                    url: vSrc.replace(/&amp;/g, '&'),
                    ext: 'mp4',
                    order: media.length + 1
                });
            }
        });

        return media;
    }

    /**
     * Fetch full Reddit post media data from JSON API with credentials: 'include' and multi-layer fallbacks
     */
    async function rFetchPostMedia(permalink, retryCount, postElement) {
        retryCount = retryCount || 0;
        if (!permalink) {
            return postElement ? {
                username: postElement.getAttribute('author') || 'reddit_user',
                postId: postElement.id || 'post',
                title: postElement.getAttribute('post-title') || '',
                media: rExtractDomMedia(postElement)
            } : null;
        }

        if (rPostCache[permalink]) return rPostCache[permalink];

        var cleanPath = permalink.split('?')[0].replace(/\/+$/, '');
        var jsonUrl = 'https://www.reddit.com' + cleanPath + '.json?raw_json=1';

        try {
            var r = await fetch(jsonUrl, {
                headers: { 'Accept': 'application/json' },
                credentials: 'include'
            });

            if (r.status === 429 && retryCount < 3) {
                console.warn('[Kaivo Reddit] Reddit 429 rate limit. Cooling down...');
                await new Promise(function (res) { setTimeout(res, 3000); });
                return await rFetchPostMedia(permalink, retryCount + 1, postElement);
            }

            if (!r.ok) throw new Error('Reddit API HTTP ' + r.status);
            var json = await r.json();

            var postData = null;
            if (Array.isArray(json) && json[0] && json[0].data && json[0].data.children && json[0].data.children[0]) {
                postData = json[0].data.children[0].data;
            } else if (json && json.data && json.data.children && json.data.children[0]) {
                postData = json.data.children[0].data;
            }

            if (!postData) throw new Error('Invalid post data structure');

            var targetData = (postData.crosspost_parent_list && postData.crosspost_parent_list[0]) || postData;

            var username = postData.author || targetData.author || 'reddit_user';
            var postId = postData.id || postData.name || 'post';
            var title = postData.title || targetData.title || '';
            var media = [];

            // 1. Reddit Video (CMAF MP4)
            var redditVideo = (targetData.secure_media && targetData.secure_media.reddit_video) ||
                              (targetData.media && targetData.media.reddit_video) ||
                              (postData.secure_media && postData.secure_media.reddit_video) ||
                              (postData.media && postData.media.reddit_video) ||
                              (targetData.preview && targetData.preview.reddit_video_preview) ||
                              (postData.preview && postData.preview.reddit_video_preview);

            if ((targetData.is_video || postData.is_video || (targetData.preview && targetData.preview.reddit_video_preview)) && redditVideo) {
                var vidUrl = redditVideo.fallback_url;
                if (vidUrl) {
                    media.push({
                        type: 'video',
                        url: vidUrl.replace(/&amp;/g, '&'),
                        ext: 'mp4',
                        hasAudio: redditVideo.has_audio !== false,
                        height: redditVideo.height || 720,
                        order: 1
                    });
                }
            }
            // 2. Reddit Image Gallery (Multiple photos/gifs) with gallery_data
            else if (targetData.media_metadata && targetData.gallery_data && targetData.gallery_data.items && targetData.gallery_data.items.length > 0) {
                var items = targetData.gallery_data.items;
                items.forEach(function (it, idx) {
                    var m = targetData.media_metadata[it.media_id];
                    if (!m) return;

                    var srcUrl = (m.s && (m.s.u || m.s.gif || m.s.mp4)) ? (m.s.u || m.s.gif || m.s.mp4).replace(/&amp;/g, '&') : '';
                    var ext = '';

                    // 1. Inspect source preview URL to get exact original extension (.jpeg, .jpg, .png, .gif, .webp)
                    if (srcUrl) {
                        var extFromUrl = srcUrl.match(/\/([a-z0-9_-]+)\.(jpe?g|png|gif|webp|mp4)(?:\?|$)/i);
                        if (extFromUrl) {
                            ext = extFromUrl[2].toLowerCase();
                        }
                    }

                    // 2. Fall back to MIME type if not extracted from URL
                    if (!ext && m.m) {
                        var mimeSub = m.m.split('/')[1];
                        if (mimeSub) {
                            mimeSub = mimeSub.toLowerCase();
                            if (mimeSub === 'png' || mimeSub === 'gif' || mimeSub === 'webp' || mimeSub === 'jpeg' || mimeSub === 'jpg') {
                                ext = mimeSub;
                            }
                        }
                    }
                    if (!ext) ext = 'jpg';

                    // Direct uncompressed source on Reddit CDN
                    var directUrl = 'https://i.redd.it/' + it.media_id + '.' + ext;
                    var fallbackUrl = srcUrl || directUrl;

                    var isAnim = (m.e === 'AnimatedImage' || ext === 'gif');
                    media.push({
                        type: isAnim ? 'video' : 'image',
                        url: directUrl,
                        fallbackUrl: fallbackUrl,
                        ext: isAnim ? 'gif' : ext,
                        order: idx + 1
                    });
                });
            }
            // 2b. Gallery fallback: media_metadata without gallery_data
            else if (targetData.media_metadata && Object.keys(targetData.media_metadata).length > 0) {
                var metaKeys = Object.keys(targetData.media_metadata);
                metaKeys.forEach(function (mId, idx) {
                    var m = targetData.media_metadata[mId];
                    if (!m) return;

                    var srcUrl = (m.s && (m.s.u || m.s.gif || m.s.mp4)) ? (m.s.u || m.s.gif || m.s.mp4).replace(/&amp;/g, '&') : '';
                    var ext = '';

                    if (srcUrl) {
                        var extFromUrl = srcUrl.match(/\/([a-z0-9_-]+)\.(jpe?g|png|gif|webp|mp4)(?:\?|$)/i);
                        if (extFromUrl) {
                            ext = extFromUrl[2].toLowerCase();
                        }
                    }

                    if (!ext && m.m) {
                        var mimeSub = m.m.split('/')[1];
                        if (mimeSub) {
                            mimeSub = mimeSub.toLowerCase();
                            if (mimeSub === 'png' || mimeSub === 'gif' || mimeSub === 'webp' || mimeSub === 'jpeg' || mimeSub === 'jpg') {
                                ext = mimeSub;
                            }
                        }
                    }
                    if (!ext) ext = 'jpg';

                    var directUrl = 'https://i.redd.it/' + mId + '.' + ext;
                    var fallbackUrl = srcUrl || directUrl;
                    var isAnim = (m.e === 'AnimatedImage' || ext === 'gif');
                    media.push({
                        type: isAnim ? 'video' : 'image',
                        url: directUrl,
                        fallbackUrl: fallbackUrl,
                        ext: isAnim ? 'gif' : ext,
                        order: idx + 1
                    });
                });
            }
            // 3. Single Image or GIF / preview
            else if (targetData.url || postData.url) {
                var rawUrl = (targetData.url || postData.url).replace(/&amp;/g, '&');
                var lower = rawUrl.toLowerCase();

                if (lower.includes('i.redd.it') || lower.includes('preview.redd.it') || lower.endsWith('.jpg') || lower.endsWith('.jpeg') || lower.endsWith('.png') || lower.endsWith('.gif') || lower.endsWith('.mp4') || lower.endsWith('.webp')) {
                    var extMatch = rawUrl.match(/\.(jpg|jpeg|png|gif|mp4|webp)/i);
                    var ext = extMatch ? extMatch[1].toLowerCase() : 'jpg';

                    var isVid = ext === 'mp4' || ext === 'gif';
                    media.push({
                        type: isVid ? 'video' : 'image',
                        url: rawUrl,
                        ext: ext,
                        order: 1
                    });
                }
            }

            // 3b. External link with Reddit preview image
            if (!media.length && targetData.preview && targetData.preview.images && targetData.preview.images[0] && targetData.preview.images[0].source) {
                var pImg = targetData.preview.images[0].source;
                var pUrl = (pImg.url || '').replace(/&amp;/g, '&');
                if (pUrl) {
                    var pExtMatch = pUrl.match(/\.(jpe?g|png|gif|webp|mp4)(?:\?|$)/i);
                    var pExt = pExtMatch ? pExtMatch[1].toLowerCase() : 'jpg';
                    media.push({
                        type: (pExt === 'gif' || pExt === 'mp4') ? 'video' : 'image',
                        url: pUrl,
                        ext: pExt,
                        order: 1
                    });
                }
            }

            // 4. DOM extraction fallback if API gave 0 items
            if (!media.length && postElement) {
                media = rExtractDomMedia(postElement);
            }

            var result = {
                username: username,
                postId: postId,
                title: title,
                media: media,
                upvotes: postData.ups || postData.score || 0,
                comments: postData.num_comments || 0,
                createdAt: postData.created_utc || null
            };

            rPostCache[permalink] = result;
            return result;
        } catch (e) {
            console.warn('[Kaivo Reddit] Fetch post media error for', permalink, e);
            if (postElement) {
                var domMedia = rExtractDomMedia(postElement);
                if (domMedia && domMedia.length > 0) {
                    return {
                        username: postElement.getAttribute('author') || 'reddit_user',
                        postId: postElement.id || 'post',
                        title: postElement.getAttribute('post-title') || '',
                        media: domMedia
                    };
                }
            }
            return null;
        }
    }

    // ─────────────────────────────────────────────────
    // URL & PAGE DETECTION
    // ─────────────────────────────────────────────────
    function rGetTargetInfo() {
        var path = location.pathname;
        var rMatch = path.match(/\/r\/([^\/]+)/i);
        if (rMatch && rMatch[1]) {
            return { type: 'subreddit', name: rMatch[1], prefix: 'r/' + rMatch[1] };
        }
        var uMatch = path.match(/\/(?:user|u)\/([^\/]+)/i);
        if (uMatch && uMatch[1]) {
            return { type: 'user', name: uMatch[1], prefix: 'u/' + uMatch[1] };
        }
        return null;
    }

    function rIsTargetPage() {
        return !!rGetTargetInfo();
    }

    // ─────────────────────────────────────────────────
    // FORMATTING HELPERS
    // ─────────────────────────────────────────────────
    function rFormatBytes(bytes) {
        if (!bytes || bytes <= 0) return '0 MB';
        var mb = bytes / (1024 * 1024);
        if (mb >= 100) return Math.round(mb) + ' MB';
        if (mb >= 1) return mb.toFixed(1) + ' MB';
        var kb = bytes / 1024;
        return Math.round(kb) + ' KB';
    }

    function rFormatSpeed(bytesPerSec) {
        if (!bytesPerSec || bytesPerSec <= 0) return '0 MB/s';
        var mb = bytesPerSec / (1024 * 1024);
        if (mb >= 1) return mb.toFixed(1) + ' MB/s';
        var kb = bytesPerSec / 1024;
        return Math.round(kb) + ' KB/s';
    }

    // ─────────────────────────────────────────────────
    // FLOATING DOWNLOAD HUD (Real-time Progress)
    // ─────────────────────────────────────────────────
    var rHud = null;
    var rHudElements = null;

    function rCreateHud(targetName, targetFolder, onPauseToggle, onStop) {
        if (rHud) rHud.remove();

        var hud = document.createElement('div');
        hud.id = 'ss_r_download_hud';
        hud.style.cssText = [
            'position: fixed',
            'bottom: 24px',
            'right: 24px',
            'z-index: 2147483647',
            'width: 330px',
            'background: rgba(18, 16, 28, 0.96)',
            'backdrop-filter: blur(16px)',
            '-webkit-backdrop-filter: blur(16px)',
            'border: 1px solid rgba(157, 123, 255, 0.35)',
            'box-shadow: 0 16px 40px rgba(9, 8, 14, 0.7), 0 0 24px rgba(157, 123, 255, 0.25)',
            'border-radius: 16px',
            'padding: 16px',
            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif',
            'color: #F8F6FC',
            'box-sizing: border-box',
            'user-select: none'
        ].join(';');

        hud.innerHTML = `
            <!-- Header -->
            <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;">
                <div style="display:flex;align-items:center;gap:8px;">
                    <div style="width:26px;height:26px;border-radius:50%;background:#9D7BFF;display:flex;align-items:center;justify-content:center;box-shadow:0 0 10px rgba(157,123,255,0.6);">
                        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                        </svg>
                    </div>
                    <div>
                        <div style="font-size:13px;font-weight:800;letter-spacing:0.3px;color:#fff;">REDDIT DOWNLOADER</div>
                        <div style="font-size:11px;color:#B89BFF;font-weight:600;">${targetName}</div>
                    </div>
                </div>
                <div id="ss_r_badge" style="font-size:10px;font-weight:800;letter-spacing:0.5px;padding:3px 8px;border-radius:999px;background:rgba(157,123,255,0.2);color:#8A68F0;border:1px solid rgba(157,123,255,0.4);">
                    RUNNING
                </div>
            </div>

            <!-- Status Box -->
            <div style="margin-bottom:10px;">
                <div id="ss_r_status" style="font-size:12px;font-weight:700;color:#F8F6FC;margin-bottom:2px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">
                    Initializing download…
                </div>
                <div id="ss_r_substatus" style="font-size:11px;color:#B4AEC8;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">
                    Folder: ${targetFolder}
                </div>
            </div>

            <!-- Active File Progress Bar -->
            <div id="ss_r_prog_wrap" style="display:none;margin-bottom:12px;background:rgba(9,8,14,0.35);padding:10px;border-radius:10px;border:1px solid rgba(157,123,255,0.25);">
                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px;font-size:11px;">
                    <span id="ss_r_file_lbl" style="color:#d7dadc;max-width:180px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-family:monospace;">file.mp4</span>
                    <div style="display:flex;align-items:center;gap:8px;">
                        <span id="ss_r_speed_lbl" style="color:#3EE0A5;font-weight:600;">0 MB/s</span>
                        <button id="ss_r_btn_skip_item" type="button" title="Skip this item and download next" style="display:inline-flex;align-items:center;justify-content:center;width:20px;height:20px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                            <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                                <line x1="18" y1="6" x2="6" y2="18"></line>
                                <line x1="6" y1="6" x2="18" y2="18"></line>
                            </svg>
                        </button>
                    </div>
                </div>
                <div style="width:100%;height:7px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_r_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg,#9D7BFF,#B89BFF);border-radius:999px;transition:width 0.15s ease;"></div>
                </div>
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_r_bytes_lbl">0 MB / 0 MB</span>
                    <span id="ss_r_pct_lbl" style="font-weight:700;color:#8A68F0;">0%</span>
                </div>
            </div>

            <!-- Stats Counter Grid -->
            <div style="display:grid;grid-template-columns:1fr 1fr 1fr;gap:6px;margin-bottom:12px;text-align:center;">
                <div style="background:rgba(255,255,255,0.04);padding:8px 4px;border-radius:8px;">
                    <div id="ss_r_stat_scanned" style="font-size:15px;font-weight:800;color:#F8F6FC;">0</div>
                    <div style="font-size:10px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Scanned</div>
                </div>
                <div style="background:rgba(62,224,165,0.08);border:1px solid rgba(62,224,165,0.2);padding:8px 4px;border-radius:8px;">
                    <div id="ss_r_stat_downloaded" style="font-size:15px;font-weight:800;color:#3EE0A5;">0</div>
                    <div style="font-size:10px;color:#3EE0A5;text-transform:uppercase;font-weight:600;">Downloaded</div>
                </div>
                <div style="background:rgba(255,255,255,0.04);padding:8px 4px;border-radius:8px;">
                    <div id="ss_r_stat_skipped" style="font-size:15px;font-weight:800;color:#FFBE55;">0</div>
                    <div style="font-size:10px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Skipped</div>
                </div>
            </div>

            <!-- Controls -->
            <div style="display:flex;gap:8px;">
                <button id="ss_r_btn_pause" style="flex:1;height:34px;border-radius:999px;background:rgba(255,255,255,0.1);color:#fff;border:1px solid rgba(255,255,255,0.15);font-size:12px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                    Pause
                </button>
                <button id="ss_r_btn_stop" style="flex:1;height:34px;border-radius:999px;background:rgba(255,107,139,0.18);color:#FF8FA8;border:1px solid rgba(255,107,139,0.3);font-size:12px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                    Stop
                </button>
            </div>
        `;

        document.body.appendChild(hud);

        rHud = hud;
        rHudElements = {
            status: hud.querySelector('#ss_r_status'),
            substatus: hud.querySelector('#ss_r_substatus'),
            badge: hud.querySelector('#ss_r_badge'),
            progWrap: hud.querySelector('#ss_r_prog_wrap'),
            progFill: hud.querySelector('#ss_r_prog_fill'),
            fileLbl: hud.querySelector('#ss_r_file_lbl'),
            speedLbl: hud.querySelector('#ss_r_speed_lbl'),
            bytesLbl: hud.querySelector('#ss_r_bytes_lbl'),
            pctLbl: hud.querySelector('#ss_r_pct_lbl'),
            scanned: hud.querySelector('#ss_r_stat_scanned'),
            downloaded: hud.querySelector('#ss_r_stat_downloaded'),
            skipped: hud.querySelector('#ss_r_stat_skipped'),
            btnPause: hud.querySelector('#ss_r_btn_pause'),
            btnStop: hud.querySelector('#ss_r_btn_stop'),
            btnSkipItem: hud.querySelector('#ss_r_btn_skip_item')
        };

        if (rHudElements.btnSkipItem) {
            rHudElements.btnSkipItem.onmouseenter = function () {
                rHudElements.btnSkipItem.style.background = '#FF6B8B';
                rHudElements.btnSkipItem.style.color = '#ffffff';
                rHudElements.btnSkipItem.style.transform = 'scale(1.15)';
                rHudElements.btnSkipItem.style.boxShadow = '0 0 10px rgba(255,107,139,0.6)';
            };
            rHudElements.btnSkipItem.onmouseleave = function () {
                rHudElements.btnSkipItem.style.background = 'rgba(255,107,139,0.2)';
                rHudElements.btnSkipItem.style.color = '#FF6B8B';
                rHudElements.btnSkipItem.style.transform = 'scale(1)';
                rHudElements.btnSkipItem.style.boxShadow = 'none';
            };
            rHudElements.btnSkipItem.onclick = function (e) {
                e.preventDefault();
                e.stopPropagation();
                rSkipActiveDownload();
            };
        }

        rHudElements.btnPause.onclick = onPauseToggle;
        rHudElements.btnStop.onclick = onStop;

        return rHudElements;
    }

    function rUpdateHudProgress(bytesReceived, totalBytes, speed, percent, filename) {
        if (!rHudElements || !rHudElements.progWrap) return;
        rHudElements.progWrap.style.display = 'block';
        rHudElements.progFill.style.width = Math.min(100, Math.max(0, percent)) + '%';
        rHudElements.pctLbl.textContent = Math.round(percent) + '%';
        rHudElements.bytesLbl.textContent = rFormatBytes(bytesReceived) + ' / ' + rFormatBytes(totalBytes);
        rHudElements.speedLbl.textContent = rFormatSpeed(speed);
        if (filename) rHudElements.fileLbl.textContent = filename.split('/').pop();
    }

    function rHideHudProgress() {
        if (rHudElements && rHudElements.progWrap) {
            rHudElements.progWrap.style.display = 'none';
        }
    }

    // ─────────────────────────────────────────────────
    // SINGLE DOWNLOAD TOAST WITH REAL-TIME PROGRESS
    // ─────────────────────────────────────────────────
    var rSingleToast = null;
    var rSingleToastElements = null;
    var rToastCloseTimer = null;

    function rShowSingleDownloadToast(filename, itemIndex, totalItems) {
        if (rHud && rIsRunning) return null;

        if (rToastCloseTimer) {
            clearTimeout(rToastCloseTimer);
            rToastCloseTimer = null;
        }

        var label = (totalItems && totalItems > 1 && itemIndex) 
            ? ('[' + itemIndex + '/' + totalItems + '] ' + filename) 
            : filename;

        if (!rSingleToast) {
            var toast = document.createElement('div');
            toast.id = 'ss_r_single_toast';
            toast.style.cssText = [
                'position: fixed',
                'bottom: 24px',
                'right: 24px',
                'z-index: 2147483647',
                'width: 340px',
                'background: rgba(18, 16, 28, 0.96)',
                'backdrop-filter: blur(16px)',
                '-webkit-backdrop-filter: blur(16px)',
                'border: 1px solid rgba(157, 123, 255, 0.4)',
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
                        <span id="ss_r_toast_file" style="font-size:12px;font-weight:600;color:#F8F6FC;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-family:monospace;">${label}</span>
                    </div>
                    <button id="ss_r_toast_cross" type="button" title="Cancel download" style="display:inline-flex;align-items:center;justify-content:center;width:20px;height:20px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                        <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                            <line x1="18" y1="6" x2="6" y2="18"></line>
                            <line x1="6" y1="6" x2="18" y2="18"></line>
                        </svg>
                    </button>
                </div>
                <div style="width:100%;height:6px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_r_toast_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg,#9D7BFF,#B89BFF);border-radius:999px;transition:width 0.15s ease;"></div>
                </div>
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_r_toast_bytes">0 MB / 0 MB</span>
                    <div style="display:flex;gap:8px;">
                        <span id="ss_r_toast_speed" style="color:#3EE0A5;font-weight:600;">0 MB/s</span>
                        <span id="ss_r_toast_pct" style="font-weight:700;color:#8A68F0;">0%</span>
                    </div>
                </div>
            `;

            document.body.appendChild(toast);
            rSingleToast = toast;

            var crossBtn = toast.querySelector('#ss_r_toast_cross');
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
                rSkipActiveDownload();
            };

            rSingleToastElements = {
                file: toast.querySelector('#ss_r_toast_file'),
                fill: toast.querySelector('#ss_r_toast_prog_fill'),
                bytes: toast.querySelector('#ss_r_toast_bytes'),
                speed: toast.querySelector('#ss_r_toast_speed'),
                pct: toast.querySelector('#ss_r_toast_pct'),
                cross: crossBtn
            };
        } else {
            rSingleToast.style.display = 'block';
            rSingleToast.style.opacity = '1';
            rSingleToast.style.transform = 'translateY(0)';
            rSingleToastElements.file.textContent = label;
            rSingleToastElements.fill.style.width = '0%';
            rSingleToastElements.fill.style.background = 'linear-gradient(90deg,#9D7BFF,#B89BFF)';
            rSingleToastElements.pct.textContent = '0%';
            rSingleToastElements.bytes.textContent = '0 MB / 0 MB';
            rSingleToastElements.speed.textContent = '0 MB/s';
            rSingleToastElements.cross.style.display = 'inline-flex';
        }

        return rSingleToastElements;
    }

    function rUpdateSingleToast(bytesReceived, totalBytes, speed, percent) {
        if (!rSingleToastElements) return;
        rSingleToastElements.fill.style.width = Math.min(100, Math.max(0, percent)) + '%';
        rSingleToastElements.pct.textContent = Math.round(percent) + '%';
        rSingleToastElements.bytes.textContent = rFormatBytes(bytesReceived) + ' / ' + rFormatBytes(totalBytes);
        rSingleToastElements.speed.textContent = rFormatSpeed(speed);
    }

    function rCloseSingleToast(message, isSuccess, isFinal) {
        if (!rSingleToast) return;
        if (isFinal === undefined) isFinal = true;

        if (message && rSingleToastElements) {
            rSingleToastElements.file.textContent = message;
            rSingleToastElements.cross.style.display = 'none';
            if (isSuccess) {
                rSingleToastElements.fill.style.width = '100%';
                rSingleToastElements.fill.style.background = '#3EE0A5';
            }
        }

        if (isFinal) {
            if (rToastCloseTimer) clearTimeout(rToastCloseTimer);
            rToastCloseTimer = setTimeout(function () {
                if (rSingleToast) {
                    rSingleToast.style.opacity = '0';
                    rSingleToast.style.transform = 'translateY(10px)';
                    setTimeout(function () {
                        if (rSingleToast) {
                            rSingleToast.remove();
                            rSingleToast = null;
                            rSingleToastElements = null;
                        }
                    }, 300);
                }
            }, isSuccess ? 2200 : 1000);
        }
    }

    // ─────────────────────────────────────────────────
    // CONFIGURATION MODAL (Folder + Media Type Checkbox)
    // ─────────────────────────────────────────────────
    function rShowConfigModal(targetInfo, onStart) {
        var existing = document.getElementById('ss_r_config_modal');
        if (existing) existing.remove();

        var overlay = document.createElement('div');
        overlay.id = 'ss_r_config_modal';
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

        var defaultFolder = 'reddit_' + targetInfo.name;

        overlay.innerHTML = `
            <div style="width:440px;max-width:100%;background:#0e1113;border:1px solid rgba(157,123,255,0.3);border-radius:20px;padding:24px;box-shadow:0 24px 60px rgba(9,8,14,0.85);color:#F8F6FC;box-sizing:border-box;">
                <!-- Header -->
                <div style="display:flex;align-items:center;gap:12px;margin-bottom:18px;">
                    <div style="width:40px;height:40px;border-radius:50%;background:#9D7BFF;display:flex;align-items:center;justify-content:center;box-shadow:0 0 16px rgba(157,123,255,0.5);">
                        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                        </svg>
                    </div>
                    <div>
                        <div style="font-size:18px;font-weight:800;color:#fff;">Download All Posts</div>
                        <div style="font-size:13px;color:#B89BFF;font-weight:600;">${targetInfo.prefix} • One by one, multi-part engine</div>
                    </div>
                </div>

                <!-- Folder Location Input -->
                <div style="margin-bottom:18px;">
                    <label style="display:block;font-size:13px;font-weight:700;color:#F8F6FC;margin-bottom:6px;">
                        Folder Location / Subfolder
                    </label>
                    <input id="ss_r_input_folder" type="text" value="${defaultFolder}" placeholder="e.g. ${defaultFolder}" 
                        style="width:100%;height:40px;background:rgba(255,255,255,0.06);border:1px solid rgba(255,255,255,0.2);border-radius:10px;padding:0 12px;font-size:14px;color:#fff;outline:none;box-sizing:border-box;transition:border-color 0.2s;" />
                    <div style="font-size:11px;color:#B4AEC8;margin-top:6px;line-height:1.4;">
                        Files download one by one, each over many connections, into your <b style="color:#F8F6FC">Downloads/[folder]</b> through KaivoFlow's engine.<br>
                        No memory buffering (no massive ZIP).
                    </div>
                </div>

                <!-- Media Filter Checkbox / Selection -->
                <div style="margin-bottom:18px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.08);border-radius:12px;padding:12px 14px;">
                    <div style="font-size:13px;font-weight:700;color:#F8F6FC;margin-bottom:10px;">
                        What media would you like to download?
                    </div>
                    
                    <div style="display:flex;flex-direction:column;gap:10px;">
                        <label style="display:flex;align-items:center;gap:10px;cursor:pointer;user-select:none;font-size:13px;">
                            <input type="radio" name="ss_r_media_type" value="both" checked style="accent-color:#9D7BFF;width:17px;height:17px;" />
                            <span><b style="color:#fff">Both Videos & Images</b> <span style="color:#B4AEC8;">(Original HD resolution)</span></span>
                        </label>
                        <label style="display:flex;align-items:center;gap:10px;cursor:pointer;user-select:none;font-size:13px;">
                            <input type="radio" name="ss_r_media_type" value="video" style="accent-color:#9D7BFF;width:17px;height:17px;" />
                            <span><b style="color:#fff">Only Videos</b> <span style="color:#B4AEC8;">(Highest bitrate MP4 with audio)</span></span>
                        </label>
                        <label style="display:flex;align-items:center;gap:10px;cursor:pointer;user-select:none;font-size:13px;">
                            <input type="radio" name="ss_r_media_type" value="image" style="accent-color:#9D7BFF;width:17px;height:17px;" />
                            <span><b style="color:#fff">Only Images / Galleries</b></span>
                        </label>
                    </div>
                </div>

                <!-- Option: Use Post Caption as Filename -->
                <div style="margin-bottom:20px;">
                    <label style="display:flex;align-items:flex-start;gap:10px;cursor:pointer;user-select:none;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.1);border-radius:12px;padding:12px 14px;">
                        <input type="checkbox" id="ss_r_opt_caption_name" ${localStorage.getItem('ss_use_caption_name') === '1' ? 'checked' : ''} style="accent-color:#9D7BFF;width:18px;height:18px;margin-top:2px;cursor:pointer;" />
                        <div>
                            <div style="font-size:13px;font-weight:700;color:#fff;">Name files using post title</div>
                            <div style="font-size:11px;color:#B4AEC8;margin-top:2px;line-height:1.4;">
                                Uses title text e.g. <b style="color:#B89BFF;">Movie Review.jpg</b> with auto-numbering <b style="color:#B89BFF;">(2)</b> for duplicates.
                            </div>
                        </div>
                    </label>
                </div>

                <!-- Action Buttons -->
                <div style="display:flex;gap:10px;">
                    <button id="ss_r_btn_cancel" style="flex:1;height:42px;border-radius:999px;background:rgba(255,255,255,0.1);color:#fff;border:none;font-size:14px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                        Cancel
                    </button>
                    <button id="ss_r_btn_start" style="flex:1;height:42px;border-radius:999px;background:#9D7BFF;color:#fff;border:none;font-size:14px;font-weight:700;cursor:pointer;box-shadow:0 0 16px rgba(157,123,255,0.5);transition:background 0.2s;">
                        Start Downloading
                    </button>
                </div>
            </div>
        `;

        document.body.appendChild(overlay);

        var folderInput = overlay.querySelector('#ss_r_input_folder');
        folderInput.focus();
        folderInput.select();

        overlay.querySelector('#ss_r_btn_cancel').onclick = function () {
            overlay.remove();
        };

        overlay.querySelector('#ss_r_btn_start').onclick = function () {
            var folder = (folderInput.value || defaultFolder).trim();
            var selectedType = overlay.querySelector('input[name="ss_r_media_type"]:checked').value;
            var captionChecked = !!overlay.querySelector('#ss_r_opt_caption_name').checked;

            try {
                localStorage.setItem('ss_use_caption_name', captionChecked ? '1' : '0');
            } catch (e) {}

            overlay.remove();
            onStart({
                folder: folder,
                mediaType: selectedType, // 'both', 'video', 'image'
                useCaptionName: captionChecked
            });
        };
    }

    // ─────────────────────────────────────────────────
    // SEQUENTIAL DOWNLOADING RUNNER WITH VISIBLE SCROLLING
    // ─────────────────────────────────────────────────
    var rIsRunning = false;
    var rIsPaused = false;
    var rShouldStop = false;

    async function rRunSequentialDownload(targetInfo, options) {
        if (rIsRunning) return;
        rIsRunning = true;
        rIsPaused = false;
        rShouldStop = false;

        var folder = options.folder || ('reddit_' + targetInfo.name);
        var mediaTypeChoice = options.mediaType || 'both'; // 'both', 'video', 'image'
        var useCaptionName = !!options.useCaptionName;
        var captionCounts = {};

        var processedPostIds = new Set();
        var stats = { scanned: 0, downloaded: 0, skipped: 0 };
        // Files go to KaivoFlow's download engine one after another; the engine splits each over many connections.
        var rPool = Kaivo.pool();
        var rProg = Kaivo.progressGroup(rUpdateHudProgress);

        var hud = rCreateHud(
            targetInfo.prefix,
            folder,
            function onPauseToggle() {
                rIsPaused = !rIsPaused; try { var pausePort = rGetPort(); if (pausePort) pausePort.postMessage({ action: rIsPaused ? 'PAUSE_DOWNLOAD' : 'RESUME_DOWNLOAD' }); } catch (e) { }
                if (hud.btnPause) {
                    hud.btnPause.textContent = rIsPaused ? 'Resume' : 'Pause';
                    hud.btnPause.style.background = rIsPaused ? '#9D7BFF' : 'rgba(255,255,255,0.1)';
                }
                if (hud.badge) {
                    hud.badge.textContent = rIsPaused ? 'PAUSED' : 'RUNNING';
                    hud.badge.style.color = rIsPaused ? '#FFBE55' : '#9D7BFF';
                }
            },
            function onStop() {
                rShouldStop = true;
                rCancelActiveDownload();
                if (hud.status) hud.status.textContent = 'Stopping…';
            }
        );

        function updateStatsDisplay() {
            if (hud.scanned) hud.scanned.textContent = stats.scanned;
            if (hud.downloaded) hud.downloaded.textContent = stats.downloaded;
            if (hud.skipped) hud.skipped.textContent = stats.skipped;
        }

        var emptyScrollAttempts = 0;
        var MAX_EMPTY_SCROLLS = 8;

        try {
            while (!rShouldStop) {
                // Pause handler
                while (rIsPaused && !rShouldStop) {
                    await new Promise(function (r) { setTimeout(r, 400); });
                }
                if (rShouldStop) break;

                // 1. Scan current DOM for posts
                var posts = Array.from(document.querySelectorAll('shreddit-post'));
                var nextPost = null;
                var nextPostId = null;

                for (var i = 0; i < posts.length; i++) {
                    var p = posts[i];
                    var pid = p.id || p.getAttribute('id') || p.getAttribute('permalink');
                    if (pid && !processedPostIds.has(pid)) {
                        nextPost = p;
                        nextPostId = pid;
                        break;
                    }
                }

                // If no unprocessed post found in visible DOM, scroll down to load more
                if (!nextPost) {
                    emptyScrollAttempts++;
                    hud.status.textContent = 'Loading more posts from feed…';
                    hud.substatus.textContent = 'Scanning timeline (Attempt ' + emptyScrollAttempts + '/' + MAX_EMPTY_SCROLLS + ')';

                    window.scrollBy({ top: 850, behavior: 'smooth' });
                    var delay = emptyScrollAttempts < 3 ? 1200 : 2000;
                    await new Promise(function (r) { setTimeout(r, delay); });

                    var atBottom = (window.innerHeight + window.scrollY) >= (document.body.scrollHeight - 80);
                    if (atBottom && emptyScrollAttempts >= MAX_EMPTY_SCROLLS) {
                        hud.status.textContent = 'Reached end of feed.';
                        hud.substatus.textContent = 'Finished!';
                        break;
                    }
                    continue;
                }

                // Reset empty scroll counter since we found a post
                emptyScrollAttempts = 0;
                stats.scanned++;
                processedPostIds.add(nextPostId);
                updateStatsDisplay();

                // 2. Visible scroll to post with prominent orange highlight
                nextPost.scrollIntoView({ behavior: 'smooth', block: 'center' });

                var oldOutline = nextPost.style.outline;
                var oldOutlineOffset = nextPost.style.outlineOffset;
                var oldBoxShadow = nextPost.style.boxShadow;
                var oldBorderRadius = nextPost.style.borderRadius;
                var oldTransform = nextPost.style.transform;
                var oldZIndex = nextPost.style.zIndex;
                var oldTransition = nextPost.style.transition;
                var oldPosition = nextPost.style.position;

                nextPost.style.position = 'relative';
                nextPost.style.transition = 'all 0.35s cubic-bezier(0.34, 1.56, 0.64, 1)';
                nextPost.style.outline = '4px solid #9D7BFF';
                nextPost.style.outlineOffset = '3px';
                nextPost.style.borderRadius = '16px';
                nextPost.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.4), 0 0 35px rgba(157, 123, 255, 0.95), 0 12px 30px rgba(9,8,14,0.7)';
                nextPost.style.transform = 'scale(1.015)';
                nextPost.style.zIndex = '50';

                var rTargetBadge = document.createElement('div');
                rTargetBadge.className = 'ss_r_active_target_badge';
                rTargetBadge.innerHTML = '<span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#fff;box-shadow:0 0 8px #fff;animation:ss_pulse 1.2s infinite ease-in-out;"></span> TARGETING POST #' + stats.scanned;
                nextPost.appendChild(rTargetBadge);

                hud.status.textContent = 'Inspecting post #' + stats.scanned;
                hud.substatus.textContent = 'Post: ' + (nextPost.getAttribute('post-title') || nextPostId);

                await new Promise(function (r) { setTimeout(r, 450); });

                // 3. Fetch media data for this post
                var permalink = nextPost.getAttribute('permalink');
                hud.status.textContent = 'Fetching media information…';
                var postData = await rFetchPostMedia(permalink, 0, nextPost);

                var mediaList = (postData && postData.media) || [];

                // Filter by chosen media type
                var toDownload = [];
                if (mediaList.length > 0) {
                    mediaList.forEach(function (m) {
                        if (m.type === 'video' && (mediaTypeChoice === 'video' || mediaTypeChoice === 'both')) {
                            toDownload.push(m);
                        } else if (m.type === 'image' && (mediaTypeChoice === 'image' || mediaTypeChoice === 'both')) {
                            toDownload.push(m);
                        }
                    });
                }

                if (!toDownload.length) {
                    stats.skipped++;
                    updateStatsDisplay();
                    hud.status.textContent = 'Skipped: No matching media';
                    hud.substatus.textContent = 'Post #' + stats.scanned + ' has no matching ' + mediaTypeChoice;
                    if (rTargetBadge) rTargetBadge.remove();
                    nextPost.style.outline = '2px solid #FFBE55';
                    await new Promise(function (r) { setTimeout(r, 350); });

                    nextPost.style.outline = oldOutline;
                    nextPost.style.outlineOffset = oldOutlineOffset;
                    nextPost.style.boxShadow = oldBoxShadow;
                    nextPost.style.borderRadius = oldBorderRadius;
                    nextPost.style.transform = oldTransform;
                    nextPost.style.zIndex = oldZIndex;
                    nextPost.style.transition = oldTransition;
                    nextPost.style.position = oldPosition;
                    continue;
                }

                // 4. Hand the media items to the download engine
                var rawTitle = (postData && postData.title) || nextPost.getAttribute('post-title') || '';
                var safeCap = rSanitizeCaption(rawTitle, 45);
                var author = (postData && postData.username) || nextPost.getAttribute('author') || targetInfo.name;
                var cleanPid = rSanitizePart(nextPostId);

                for (var mi = 0; mi < toDownload.length; mi++) {
                    if (rShouldStop) break;
                    while (rIsPaused && !rShouldStop) {
                        await new Promise(function (r) { setTimeout(r, 400); });
                    }
                    if (rShouldStop) break;

                    var item = toDownload[mi];
                    var ext = item.ext || (item.type === 'video' ? 'mp4' : 'jpg');
                    var baseName = '';

                    if (useCaptionName && safeCap) {
                        var capKey = safeCap.toLowerCase();
                        if (!captionCounts[capKey]) {
                            captionCounts[capKey] = 1;
                        } else {
                            captionCounts[capKey]++;
                        }
                        var occ = captionCounts[capKey];
                        var baseCap = occ > 1 ? (safeCap + ' (' + occ + ')') : safeCap;
                        baseName = toDownload.length > 1 ? (baseCap + ' (' + (mi + 1) + ')') : baseCap;
                    } else {
                        var orderNum = toDownload.length > 1 ? ('_(' + String(mi + 1).padStart(2, '0') + ')') : '';
                        baseName = 'reddit_' + rSanitizePart(author) + '_' + cleanPid + orderNum;
                    }

                    var filename = baseName + '.' + ext;
                    var startLabel = 'Downloading ' + item.type + ' (' + (mi + 1) + '/' + toDownload.length + ')';

                    if (rTargetBadge) {
                        rTargetBadge.innerHTML = '<span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#3EE0A5;box-shadow:0 0 8px #3EE0A5;animation:ss_pulse 1.2s infinite ease-in-out;"></span> ITEM ' + (mi + 1) + '/' + toDownload.length + ' [' + item.type.toUpperCase() + ']';
                    }

                    var candidateUrls = [item.url];
                    var altUrl = rGetAlternateUrl(item.url);
                    if (altUrl && !candidateUrls.includes(altUrl)) candidateUrls.push(altUrl);
                    if (item.fallbackUrl && !candidateUrls.includes(item.fallbackUrl)) candidateUrls.push(item.fallbackUrl);

                    // One file at a time; the next starts when this one is saved.
                    await rPool.add(function (urls, baseName, filename, label) {
                        return async function () {
                            // Named only when it really starts, so the card matches the progress bar.
                            hud.status.textContent = label;
                            hud.substatus.textContent = filename;
                            var saved = false;
                            try {
                                for (var ui = 0; ui < urls.length && !rShouldStop; ui++) {
                                    var name = filename;
                                    var uMatch = urls[ui].match(/\.(jpe?g|png|gif|mp4|webp)(?:\?|$)/i);
                                    if (uMatch && baseName) name = baseName + '.' + uMatch[1].toLowerCase();
                                    try {
                                        await rDownloadFileDirect(urls[ui], name, folder, function (prog) { rProg.set(filename, prog); });
                                        saved = true;
                                        break;
                                    } catch (err) {
                                        if (err && err.isSkipped) break;
                                        console.warn('[Kaivo Reddit] URL attempt (' + (ui + 1) + '/' + urls.length + ') failed for:', urls[ui], err && err.message);
                                    }
                                }
                            } finally {
                                if (saved) stats.downloaded++; else stats.skipped++;
                                updateStatsDisplay();
                                rProg.done(filename);
                                if (!rProg.count) rHideHudProgress();
                            }
                        };
                    }(candidateUrls, baseName, filename, startLabel));
                }

                // Visual completion on post with glowing green outline & badge
                if (rTargetBadge) {
                    rTargetBadge.style.background = 'linear-gradient(135deg, #3EE0A5, #059669)';
                    rTargetBadge.innerHTML = 'Post #' + stats.scanned + ' · ' + toDownload.length + ' file' + (toDownload.length === 1 ? '' : 's') + ' downloading';
                }
                nextPost.style.outline = '4px solid #3EE0A5';
                nextPost.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.4), 0 0 35px rgba(62, 224, 165, 0.95), 0 12px 30px rgba(9,8,14,0.7)';
                await new Promise(function (r) { setTimeout(r, 500); });

                if (rTargetBadge) rTargetBadge.remove();

                nextPost.style.outline = oldOutline;
                nextPost.style.outlineOffset = oldOutlineOffset;
                nextPost.style.boxShadow = oldBoxShadow;
                nextPost.style.borderRadius = oldBorderRadius;
                nextPost.style.transform = oldTransform;
                nextPost.style.zIndex = oldZIndex;
                nextPost.style.transition = oldTransition;
                nextPost.style.position = oldPosition;

                await new Promise(function (r) { setTimeout(r, 400); });
            }
            // Scanning is done; wait for the files still downloading.
            if (rPool.active || rPool.waiting) {
                hud.status.textContent = 'Finishing downloads…';
                hud.substatus.textContent = (rPool.active + rPool.waiting) + ' file(s) left';
            }
            await rPool.drain();
        } finally {
            rIsRunning = false;
            if (hud.badge) {
                hud.badge.textContent = rShouldStop ? 'STOPPED' : 'FINISHED';
                hud.badge.style.color = rShouldStop ? '#FF6B8B' : '#3EE0A5';
            }
            if (hud.status) {
                hud.status.textContent = rShouldStop ? 'Download stopped.' : 'All posts completed';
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
                    if (rHud) rHud.remove();
                    rHud = null;
                };
            }
        }
    }

    // ─────────────────────────────────────────────────
    function rCreateProfileButton(targetInfo) {
        var btn = document.createElement('button');
        btn.className = 'ss_r_profile_dl_btn';
        btn.title = 'Download All Posts from ' + targetInfo.prefix;
        btn.innerHTML = `
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
            <span>Download All</span>
        `;

        btn.onclick = function (e) {
            e.preventDefault();
            e.stopPropagation();
            if (rIsRunning) {
                if (rHud) rHud.scrollIntoView({ behavior: 'smooth' });
                return;
            }
            rShowConfigModal(targetInfo, function (cfg) {
                rRunSequentialDownload(targetInfo, cfg);
            });
        };
        return btn;
    }

    function rInjectProfileButton() {
        var targetInfo = rGetTargetInfo();
        if (!targetInfo) return;

        // If profile buttons already exist, keep only the best one and remove all duplicates
        var existingBtns = Array.from(document.querySelectorAll('.ss_r_profile_dl_btn'));
        if (existingBtns.length > 0) {
            // If more than 1 button exists, keep only the one in the banner or first one
            var bestBtn = existingBtns.find(function (b) {
                var p = b.parentElement;
                return p && p.className.includes('items-center') && p.className.includes('gap-sm');
            }) || existingBtns[0];

            existingBtns.forEach(function (b) {
                if (b !== bestBtn) b.remove();
            });
            return;
        }

        // Priority 1: Subreddit banner action row next to Create Post
        var bannerWrapper = Array.from(document.querySelectorAll('create-post-entry-point-wrapper')).find(function (w) {
            var p = w.parentElement;
            return p && p.className.includes('items-center') && p.className.includes('gap-sm') && !p.className.includes('h-[40px]');
        });
        if (bannerWrapper && bannerWrapper.parentElement) {
            bannerWrapper.parentElement.insertBefore(rCreateProfileButton(targetInfo), bannerWrapper);
            return;
        }

        // Priority 2: User profile action buttons row (/user/... or /u/...)
        if (targetInfo.type === 'user') {
            var userBtn = Array.from(document.querySelectorAll('button, faceplate-tracker')).find(function (b) {
                var txt = (b.textContent || '').trim().toLowerCase();
                return (txt === 'follow' || txt === 'following' || txt === 'start chat' || txt === 'chat') && b.closest('div.flex');
            });
            if (userBtn) {
                var container = userBtn.closest('div.flex.items-center') || userBtn.closest('div.flex') || userBtn.parentElement;
                if (container) {
                    var uBtn = rCreateProfileButton(targetInfo);
                    uBtn.style.marginLeft = '8px';
                    container.appendChild(uBtn);
                    return;
                }
            }
        }

        // Priority 3: Subreddit header fallback
        var subHeader = document.querySelector('shreddit-subreddit-header');
        if (subHeader) {
            var subBtn = rCreateProfileButton(targetInfo);
            subBtn.setAttribute('slot', 'title-action');
            subHeader.appendChild(subBtn);
            return;
        }
    }

    // ─────────────────────────────────────────────────
    // SINGLE POST DOWNLOAD BUTTON INJECTION
    // ─────────────────────────────────────────────────
    function rInjectPostButton(post) {
        if (post.getAttribute('data-ss-r-dl')) return;

        var permalink = post.getAttribute('permalink');
        var mediaContainer = post.querySelector('[slot="post-media-container"]');

        // Check if post has media
        var postType = post.getAttribute('post-type');
        var isMedia = postType === 'image' || postType === 'video' || postType === 'gallery' ||
                      !!mediaContainer || !!post.querySelector('img, video, gallery-carousel, shreddit-player');

        if (!isMedia) return;

        var host = mediaContainer;
        if (!host) {
            // Fallback for slim cards or external links
            host = post.querySelector('div.grid, [slot="content"]');
        }
        if (!host) host = post;

        post.setAttribute('data-ss-r-dl', '1');

        if (window.getComputedStyle(host).position === 'static') {
            host.style.position = 'relative';
        }

        var btn = document.createElement('div');
        btn.className = 'ss_r_single_dl_btn';
        btn.title = 'Download Media – Kaivo';
        btn.innerHTML = `
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
        `;

        btn.onclick = async function (e) {
            e.preventDefault();
            e.stopPropagation();

            // 1. Smooth scroll post into view
            post.scrollIntoView({ behavior: 'smooth', block: 'center' });

            // 2. Save original styling and apply glowing orange spotlight
            var oldOutline = post.style.outline;
            var oldOutlineOffset = post.style.outlineOffset;
            var oldBoxShadow = post.style.boxShadow;
            var oldBorderRadius = post.style.borderRadius;
            var oldTransform = post.style.transform;
            var oldZIndex = post.style.zIndex;
            var oldTransition = post.style.transition;
            var oldPosition = post.style.position;

            post.style.position = 'relative';
            post.style.transition = 'all 0.35s cubic-bezier(0.34, 1.56, 0.64, 1)';
            post.style.outline = '4px solid #9D7BFF';
            post.style.outlineOffset = '3px';
            post.style.borderRadius = '16px';
            post.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.4), 0 0 35px rgba(157, 123, 255, 0.95), 0 12px 30px rgba(9,8,14,0.7)';
            post.style.transform = 'scale(1.015)';
            post.style.zIndex = '50';

            // 3. Create active target badge pinned on post card
            var targetBadge = document.createElement('div');
            targetBadge.className = 'ss_r_active_target_badge';
            targetBadge.innerHTML = '<span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#fff;box-shadow:0 0 8px #fff;animation:ss_pulse 1.2s infinite ease-in-out;"></span> TARGETING POST';
            post.appendChild(targetBadge);

            btn.style.pointerEvents = 'none';
            btn.innerHTML = `
                <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5">
                    <circle cx="12" cy="12" r="9" stroke-opacity="0.25"/>
                    <path d="M12 3a9 9 0 0 1 9 9">
                        <animateTransform attributeName="transform" type="rotate" from="0 12 12" to="360 12 12" dur="0.8s" repeatCount="indefinite"/>
                    </path>
                </svg>
            `;

            try {
                var data = await rFetchPostMedia(permalink, 0, post);
                var mediaList = (data && data.media) || [];

                if (!mediaList.length) {
                    throw new Error('No media found in post');
                }

                var author = (data && data.username) || post.getAttribute('author') || 'reddit_user';
                var postId = (data && data.postId) || post.id || 'post';
                
                // Comprehensive extraction of post caption/title across all Reddit layouts (Shreddit, New, Old)
                var rawTitle = (data && data.title) || 
                               post.getAttribute('post-title') || 
                               (post.querySelector && (post.querySelector('[slot="title"]') || post.querySelector('a[slot="title"], a[id*="post-title"], h1, h2'))?.innerText) || 
                               (document.querySelector('h1[slot="title"], shreddit-title, h1')?.innerText) || 
                               '';
                if (!rawTitle && document.title) {
                    rawTitle = document.title.split(' : ')[0].split(' - ')[0].trim();
                }

                var safeCap = rSanitizeCaption(rawTitle, 80);

                for (var mi = 0; mi < mediaList.length; mi++) {
                    var item = mediaList[mi];
                    var ext = item.ext || (item.type === 'video' ? 'mp4' : 'jpg');
                    var baseName = '';

                    // For single downloads, ALWAYS prefer post caption/title as the file name
                    if (safeCap) {
                        baseName = mediaList.length > 1 ? (safeCap + ' (' + (mi + 1) + ')') : safeCap;
                    } else {
                        var order = mediaList.length > 1 ? ('_(' + String(mi + 1).padStart(2, '0') + ')') : '';
                        baseName = 'reddit_' + rSanitizePart(author) + '_' + rSanitizePart(postId) + order;
                    }

                    var filename = baseName + '.' + ext;

                    if (targetBadge) {
                        targetBadge.innerHTML = '<span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#3EE0A5;box-shadow:0 0 8px #3EE0A5;animation:ss_pulse 1.2s infinite ease-in-out;"></span> ITEM ' + (mi + 1) + '/' + mediaList.length + ' [' + item.type.toUpperCase() + ']';
                    }

                    rShowSingleDownloadToast(filename, mi + 1, mediaList.length);

                    var isFinal = (mi === mediaList.length - 1);
                    var candidateUrls = [item.url];
                    var altUrl = rGetAlternateUrl(item.url);
                    if (altUrl && !candidateUrls.includes(altUrl)) candidateUrls.push(altUrl);
                    if (item.fallbackUrl && !candidateUrls.includes(item.fallbackUrl)) candidateUrls.push(item.fallbackUrl);

                    var downloadSuccess = false;
                    var lastErr = null;

                    for (var ui = 0; ui < candidateUrls.length; ui++) {
                        var targetUrl = candidateUrls[ui];
                        var currentFilename = filename;
                        var uMatch = targetUrl.match(/\.(jpe?g|png|gif|mp4|webp)(?:\?|$)/i);
                        if (uMatch && baseName) {
                            currentFilename = baseName + '.' + uMatch[1].toLowerCase();
                        }

                        try {
                            await rDownloadFileDirect(targetUrl, currentFilename, '', function (prog) {
                                rUpdateSingleToast(prog.bytesReceived, prog.totalBytes, prog.speed, prog.percent);
                            });
                            rCloseSingleToast('Saved: ' + currentFilename, true, isFinal);
                            downloadSuccess = true;
                            break;
                        } catch (err) {
                            lastErr = err;
                            if (err && err.isSkipped) {
                                break;
                            }
                            console.warn('[Kaivo Reddit] Single download attempt (' + (ui + 1) + '/' + candidateUrls.length + ') failed for:', targetUrl, err.message);
                        }
                    }

                    if (!downloadSuccess) {
                        rCloseSingleToast((lastErr && lastErr.isSkipped) ? 'Cancelled' : 'Download failed', false, isFinal);
                    }
                }

                // Completion styling on post card & badge
                if (targetBadge) {
                    targetBadge.style.background = 'linear-gradient(135deg, #3EE0A5, #059669)';
                    targetBadge.innerHTML = 'Complete (' + mediaList.length + '/' + mediaList.length + ' saved)';
                }
                post.style.outline = '4px solid #3EE0A5';
                post.style.boxShadow = '0 0 0 2px rgba(255,255,255,0.4), 0 0 35px rgba(62, 224, 165, 0.95), 0 12px 30px rgba(9,8,14,0.7)';

                btn.innerHTML = `
                    <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="#3EE0A5" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                        <polyline points="20 6 9 17 4 12"/>
                    </svg>
                `;

                setTimeout(function () {
                    if (targetBadge) targetBadge.remove();
                    post.style.outline = oldOutline;
                    post.style.outlineOffset = oldOutlineOffset;
                    post.style.boxShadow = oldBoxShadow;
                    post.style.borderRadius = oldBorderRadius;
                    post.style.transform = oldTransform;
                    post.style.zIndex = oldZIndex;
                    post.style.transition = oldTransition;
                    post.style.position = oldPosition;

                    btn.innerHTML = `
                        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                        </svg>
                    `;
                    btn.style.pointerEvents = 'auto';
                }, 2000);

            } catch (err) {
                console.error('[Kaivo Reddit] Single download error:', err);
                if (targetBadge) targetBadge.remove();
                post.style.outline = oldOutline;
                post.style.outlineOffset = oldOutlineOffset;
                post.style.boxShadow = oldBoxShadow;
                post.style.borderRadius = oldBorderRadius;
                post.style.transform = oldTransform;
                post.style.zIndex = oldZIndex;
                post.style.transition = oldTransition;
                post.style.position = oldPosition;

                btn.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>';
                setTimeout(function () {
                    btn.innerHTML = `
                        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                        </svg>
                    `;
                    btn.style.pointerEvents = 'auto';
                }, 2000);
            }
        };

        host.appendChild(btn);
    }

    // ─────────────────────────────────────────────────
    // PAGE SCANNER & OBSERVER
    // ─────────────────────────────────────────────────
    function rScanPage() {
        try {
            var posts = document.querySelectorAll('shreddit-post');
            posts.forEach(rInjectPostButton);
            if (rIsTargetPage()) {
                rInjectProfileButton();
            }
        } catch (e) {
            console.error('[Kaivo Reddit] Scan error:', e);
        }
    }

    var rScanTimer = null;
    function rScheduleScan() {
        if (rScanTimer) clearTimeout(rScanTimer);
        rScanTimer = setTimeout(function () {
            rScanTimer = null;
            rScanPage();
        }, 300);
    }

    var rObserver = new MutationObserver(function (mutations) {
        var shouldScan = false;
        for (var i = 0; i < mutations.length; i++) {
            if (mutations[i].addedNodes && mutations[i].addedNodes.length > 0) {
                shouldScan = true;
                break;
            }
        }
        if (shouldScan) rScheduleScan();
    });

    // INIT
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', function () {
            rScanPage();
            rObserver.observe(document.body, { childList: true, subtree: true });
        });
    } else {
        rScanPage();
        rObserver.observe(document.body, { childList: true, subtree: true });
    }

    console.log('[Kaivo] Reddit Content Script v3.0 initialized.');
})();
