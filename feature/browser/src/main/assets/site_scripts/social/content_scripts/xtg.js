/**
 * Kaivo - Unified X-TG Video & Album Downloader Engine
 * 
 * Features:
 *  1. Multi-Connection Parallel Chunk Downloader (Neat Download Manager style):
 *     - Splits large videos into N parallel byte ranges (1, 4, 8, 16, 32 connections)
 *     - Smashes server throttling, achieving 4x - 8x faster download speeds
 *     - Throttled non-blocking progress tracker with live byte counter, percentage, and speed
 *     - Instant in-memory chunk assembly into MP4 Blob (~10ms in RAM)
 *     - Full Pause & Resume support inside in-flight chunk streams (zero data loss)
 *     - Automatic fallback to single-stream if server does not support partial content
 *  2. Instagram-Style Profile / Channel "Download All Videos":
 *     - Row-by-row video card scanning with smooth centered scrolling
 *     - Real-time download progress HUD with live byte counter, percentage, speed, and cancel cross
 *     - Config modal with range filtering (All Pages, Current Page, Limit Count) and Max Connections selector
 *  3. Full Album & Image Downloader (Single Image + Download All Photos):
 *     - 1-Click sleek Instagram-gradient download button on every single photo thumbnail
 *     - Sleek "Download All Photos" button next to Album title
 *     - Auto-expands all album photos via AJAX ("Show More Photos")
 *     - Sequential image downloading with smooth centered scrolling and live badges
 *  4. Multi-Page Auto-Pagination Engine (The Twist):
 *     - Downloads videos page by page
 *     - Smoothly scrolls to bottom pagination when current page finishes
 *     - Automatically clicks the ">" (icon-chevron-right) button to load the next page
 *     - Waits for the slow page load to settle before resuming sequential downloads
 *     - Detects when the last page is reached (disabled ">" button) and gracefully completes
 *     - Retains full state (Scanned, Downloaded, Skipped, and Processed IDs) across page reloads via sessionStorage
 *  5. Instant Pause & Resume Control:
 *     - Clicking Pause immediately pauses active chunk readers and download loops
 *     - Clicking Resume continues streaming from the exact same byte without restarting
 */

(function () {
    "use strict";

    // Only run in top window
    if (window !== window.top) return;

    // Guard against duplicate initialization
    if (window.__ssXTGContentScriptLoaded) return;
    window.__ssXTGContentScriptLoaded = true;

    // ─────────────────────────────────────────────────
    // SECTION 1: CORE UTILITIES & HELPERS
    // ─────────────────────────────────────────────────

    var XTG_STATE_KEY = '__ss_xtg_batch_state';
    var XTG_CONNS_KEY = '__ss_xtg_max_conns';
    var XTG_ENGINE_KEY = '__ss_xtg_engine';

    var xtgIsPaused = false;
    var xtgIsStopped = false;
    var xtgIsRunning = false;

    function xtgGetSavedEngine() {
        try {
            var val = localStorage.getItem(XTG_ENGINE_KEY);
            if (val && ['neat', 'omni', 'browser'].includes(val)) return val;
        } catch (e) {}
        return 'neat'; // Default to Neat Download Manager (Rocket Speed)
    }

    function xtgSetSavedEngine(val) {
        try {
            localStorage.setItem(XTG_ENGINE_KEY, String(val));
        } catch (e) {}
    }

    function xtgGetSavedConnections() {
        try {
            var val = parseInt(localStorage.getItem(XTG_CONNS_KEY), 10);
            if (val && [1, 2, 4, 8, 16, 32].includes(val)) return val;
        } catch (e) {}
        return 32; // 32 connections for maximum speed
    }

    function xtgSetSavedConnections(val) {
        try {
            localStorage.setItem(XTG_CONNS_KEY, String(val));
        } catch (e) {}
    }

    function xtgSanitize(str, fallback) {
        return String(str || fallback || "unknown")
            .normalize("NFD").replace(/[\u0300-\u036f]/g, "")
            .replace(/[^\w.-]+/g, "_")
            .replace(/^_+|_+$/g, "")
            .replace(/_{2,}/g, "_") || String(fallback || "unknown");
    }

    function xtgFormatBytes(bytes) {
        if (!bytes || bytes <= 0) return '0 MB';
        var mb = bytes / (1024 * 1024);
        if (mb >= 1024) return (mb / 1024).toFixed(2) + ' GB';
        return mb.toFixed(1) + ' MB';
    }

    function xtgFormatSpeed(bytesPerSec) {
        if (!bytesPerSec || bytesPerSec <= 0) return '0 MB/s';
        var mb = bytesPerSec / (1024 * 1024);
        if (mb < 0.1) return (bytesPerSec / 1024).toFixed(0) + ' KB/s';
        return mb.toFixed(1) + ' MB/s';
    }

    function xtgGetChannelOrModelName() {
        var path = location.pathname;
        var modelMatch = path.match(/\/models\/([^\/?#]+)/i);
        if (modelMatch && modelMatch[1]) {
            return decodeURIComponent(modelMatch[1]);
        }
        var albumMatch = path.match(/\/albums\/(\d+)\/([^\/?#]+)/i);
        if (albumMatch && albumMatch[2]) {
            return decodeURIComponent(albumMatch[2]);
        }
        var catMatch = path.match(/\/categories\/([^\/?#]+)/i);
        if (catMatch && catMatch[1]) {
            return decodeURIComponent(catMatch[1]);
        }
        var tagMatch = path.match(/\/tags\/([^\/?#]+)/i);
        if (tagMatch && tagMatch[1]) {
            return decodeURIComponent(tagMatch[1]);
        }
        var headingTitle = document.querySelector('.heading h1.title, h1.title');
        if (headingTitle && headingTitle.innerText) {
            var raw = headingTitle.innerText.split('-')[0].trim();
            if (raw) return xtgSanitize(raw, 'xtg_channel');
        }
        return 'xtg_channel';
    }

    function xtgBuildFilename(modelName, videoId, videoTitle) {
        var cleanModel = xtgSanitize(modelName, 'xtg');
        var cleanId = xtgSanitize(videoId, '0');
        var cleanTitle = xtgSanitize(videoTitle, 'video');
        if (cleanTitle.length > 50) cleanTitle = cleanTitle.slice(0, 50);
        return `xtg_${cleanModel}_${cleanId}_${cleanTitle}.mp4`;
    }

    function xtgBuildImageFilename(albumName, albumId, imgIndex, origId) {
        var cleanAlbum = xtgSanitize(albumName, 'album');
        if (cleanAlbum.length > 40) cleanAlbum = cleanAlbum.slice(0, 40);
        var cleanId = xtgSanitize(albumId, '0');
        var idxStr = String(imgIndex || 1).padStart(3, '0');
        var cleanOrig = origId ? ('_' + origId) : '';
        return `xtg_${cleanAlbum}_${cleanId}_img_${idxStr}${cleanOrig}.jpg`;
    }

    // ─────────────────────────────────────────────────
    // SECTION 2: VIDEO URL RESOLVER
    // ─────────────────────────────────────────────────

    async function xtgResolveVideoDetails(videoHref) {
        var res = await fetch(videoHref);
        if (!res.ok) throw new Error('HTTP ' + res.status + ' fetching video details');
        var html = await res.text();

        var title = 'video';
        var titleMatch = html.match(/video_title\s*:\s*['"]([^'"]+)['"]/);
        if (titleMatch && titleMatch[1]) {
            title = titleMatch[1];
        } else {
            var doc = new DOMParser().parseFromString(html, 'text/html');
            var h1 = doc.querySelector('.headline h1, h1.title, .heading h1, h1');
            if (h1 && h1.innerText && !h1.innerText.includes('X -TG')) {
                title = h1.innerText.trim();
            }
        }

        var vuMatch = html.match(/video_url\s*:\s*['"]([^'"]+)['"]/);
        if (vuMatch && vuMatch[1] && vuMatch[1].startsWith('http') && vuMatch[1].includes('.mp4')) {
            return { videoUrl: vuMatch[1], title: title };
        }

        var vaMatch = html.match(/video_alt_url[0-9]*\s*:\s*['"]([^'"]+)['"]/);
        if (vaMatch && vaMatch[1] && vaMatch[1].startsWith('http') && vaMatch[1].includes('.mp4')) {
            return { videoUrl: vaMatch[1], title: title };
        }

        var evMatch = html.match(/event_reporting2\s*:\s*['"]([^'"]+)['"]/);
        if (evMatch && evMatch[1] && evMatch[1].startsWith('http') && evMatch[1].includes('.mp4')) {
            return { videoUrl: evMatch[1], title: title };
        }

        var anyMp4 = html.match(/https?:\/\/[^'"]+\/get_file\/[^'"]+\.mp4[^'"]*/i);
        if (anyMp4 && anyMp4[0]) {
            return { videoUrl: anyMp4[0], title: title };
        }

        var docFallback = new DOMParser().parseFromString(html, 'text/html');
        var videoEl = docFallback.querySelector('video[src], video source[src]');
        if (videoEl && videoEl.src) {
            return { videoUrl: videoEl.src, title: title };
        }

        throw new Error('Could not locate direct video stream URL');
    }

    // ─────────────────────────────────────────────────
    // SECTION 3: DOWNLOAD PORT & KEEP-ALIVE
    // ─────────────────────────────────────────────────

    var xtgDownloadPort = null;
    var xtgKeepAliveTimer = null;
    var xtgActiveDownloadSkip = null;

    function xtgSkipActiveDownload() {
        if (typeof xtgActiveDownloadSkip === 'function') {
            xtgActiveDownloadSkip();
            return true;
        }
        return false;
    }

    function xtgPauseActiveDownload() {
        if (xtgDownloadPort) {
            try { xtgDownloadPort.postMessage({ action: 'PAUSE_DOWNLOAD' }); } catch (e) {}
        }
    }

    function xtgResumeActiveDownload() {
        if (xtgDownloadPort) {
            try { xtgDownloadPort.postMessage({ action: 'RESUME_DOWNLOAD' }); } catch (e) {}
        }
    }

    var xtgSkipToNextRequested = false;

    function xtgGetPort() {
        if (!xtgDownloadPort) {
            try {
                xtgDownloadPort = chrome.runtime.connect({ name: 'xtg_downloader_channel' });
                xtgDownloadPort.onDisconnect.addListener(function () {
                    xtgDownloadPort = null;
                    if (xtgKeepAliveTimer) {
                        clearInterval(xtgKeepAliveTimer);
                        xtgKeepAliveTimer = null;
                    }
                });
                if (xtgKeepAliveTimer) clearInterval(xtgKeepAliveTimer);
                xtgKeepAliveTimer = setInterval(function () {
                    if (xtgDownloadPort) {
                        try { xtgDownloadPort.postMessage({ type: 'PING' }); } catch (e) {}
                    }
                }, 10000);
            } catch (e) {
                console.error('[Kaivo XTG] Port connect error:', e);
            }
        }
        return xtgDownloadPort;
    }

    function xtgCheckNeatAvailable() {
        return new Promise(function (resolve) {
            var port = xtgGetPort();
            if (!port) return resolve(false);
            var settled = false;

            function onMsg(msg) {
                if (settled || !msg) return;
                if (msg.type === 'NEAT_STATUS' || msg.type === 'ENGINES_STATUS') {
                    settled = true;
                    try { port.onMessage.removeListener(onMsg); } catch (e) {}
                    resolve(!!(msg.available || msg.neat));
                }
            }

            try { port.onMessage.addListener(onMsg); } catch (e) {}
            try {
                port.postMessage({ action: 'PROBE_NEAT' });
            } catch (e) {
                settled = true;
                resolve(false);
            }

            setTimeout(function () {
                if (!settled) {
                    settled = true;
                    try { port.onMessage.removeListener(onMsg); } catch (e) {}
                    resolve(false);
                }
            }, 1200);
        });
    }

    function xtgShowNeatPromptModal(onReady) {
        var existing = document.getElementById('ss_xtg_neat_prompt_modal');
        if (existing) existing.remove();

        var overlay = document.createElement('div');
        overlay.id = 'ss_xtg_neat_prompt_modal';
        overlay.style.cssText = [
            'position: fixed',
            'inset: 0',
            'background: rgba(9, 8, 14, 0.82)',
            'backdrop-filter: blur(12px)',
            '-webkit-backdrop-filter: blur(12px)',
            'z-index: 2147483647',
            'display: flex',
            'align-items: center',
            'justify-content: center',
            'padding: 16px',
            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif'
        ].join(';');

        overlay.innerHTML = `
            <div style="width:420px;max-width:100%;background:#141414;border:1px solid rgba(255,255,255,0.18);border-radius:20px;padding:26px;box-shadow:0 24px 60px rgba(9,8,14,0.9);color:#f5f5f5;box-sizing:border-box;text-align:center;">
                <div style="width:54px;height:54px;border-radius:14px;background:linear-gradient(45deg, #3EE0A5 0%, #00915f 100%);margin:0 auto 16px auto;display:flex;align-items:center;justify-content:center;box-shadow:0 0 20px rgba(62,224,165,0.4);">
                    <svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">
                        <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"></path>
                        <polyline points="7 10 12 15 17 10"></polyline>
                        <line x1="12" y1="15" x2="12" y2="3"></line>
                    </svg>
                </div>
                <div style="font-size:18px;font-weight:800;margin-bottom:8px;color:#fff;">
                    Download engine not ready
                </div>
                <div style="font-size:13px;color:#B4AEC8;line-height:1.5;margin-bottom:20px;">
                    The KaivoFlow download engine isn't ready yet. Try again in a moment.<br/>
                    Once opened, click below or wait a moment.
                </div>
                <div id="ss_xtg_neat_checking_text" style="font-size:11px;color:#B4AEC8;margin-bottom:16px;display:flex;align-items:center;justify-content:center;gap:6px;">
                    <span style="display:inline-block;width:6px;height:6px;border-radius:50%;background:#3EE0A5;animation:ss_xtg_pulse 1.2s infinite;"></span>
                    <span>Checking the download engine…</span>
                </div>
                <div style="display:flex;gap:10px;">
                    <button id="ss_xtg_neat_cancel_btn" style="flex:1;height:42px;border-radius:999px;background:rgba(255,255,255,0.08);color:#fff;border:1px solid rgba(255,255,255,0.15);font-size:13px;font-weight:700;cursor:pointer;">
                        Cancel
                    </button>
                    <button id="ss_xtg_neat_retry_btn" style="flex:1.5;height:42px;border-radius:999px;background:linear-gradient(45deg, #3EE0A5 0%, #00915f 100%);color:#fff;border:none;font-size:13px;font-weight:700;cursor:pointer;box-shadow:0 4px 14px rgba(62,224,165,0.4);">
                        Check Again & Continue
                    </button>
                </div>
            </div>
        `;

        document.body.appendChild(overlay);

        var pollTimer = null;
        var isDone = false;

        function cleanup() {
            if (pollTimer) {
                clearInterval(pollTimer);
                pollTimer = null;
            }
            if (overlay && overlay.parentNode) overlay.remove();
            isDone = true;
        }

        async function attempt() {
            if (isDone) return;
            var live = await xtgCheckNeatAvailable();
            if (live && !isDone) {
                cleanup();
                if (typeof onReady === 'function') onReady();
            }
        }

        overlay.querySelector('#ss_xtg_neat_cancel_btn').onclick = function () {
            cleanup();
        };

        overlay.querySelector('#ss_xtg_neat_retry_btn').onclick = function () {
            attempt();
        };

        pollTimer = setInterval(attempt, 1500);
    }

    async function xtgEnsureNeatReady(onReady) {
        var isLive = await xtgCheckNeatAvailable();
        if (isLive) {
            if (typeof onReady === 'function') onReady();
            return true;
        }

        xtgShowNeatPromptModal(onReady);
        return false;
    }

    async function xtgProbeHeadInfo(url) {
        try {
            var resp = await fetch(url, { method: 'HEAD' });
            if (resp && resp.ok) {
                var len = parseInt(resp.headers.get('content-length'), 10) || 0;
                var type = resp.headers.get('content-type') || '';
                return { contentLength: len, contentType: type };
            }
        } catch (e) {
            // Safe fallback if server or CORS rejects HEAD
        }
        return { contentLength: 0, contentType: '' };
    }

    async function xtgWaitWithPacing(pacingMode, estSeconds, totalBytes, filename, itemLabelText, hudEl) {
        xtgSkipToNextRequested = false;
        if (hudEl && hudEl.progWrap) {
            hudEl.progWrap.style.display = 'block';
            if (hudEl.fileLbl) hudEl.fileLbl.textContent = filename;
            if (hudEl.itemLabel) hudEl.itemLabel.textContent = itemLabelText;
            if (hudEl.bytesLbl) hudEl.bytesLbl.textContent = totalBytes > 0 ? xtgFormatBytes(totalBytes) : 'KaivoFlow';
            if (hudEl.speedLbl) hudEl.speedLbl.textContent = 'KaivoFlow engine';
            if (hudEl.connsBadge) {
                hudEl.connsBadge.textContent = 'Multi-part';
                hudEl.connsBadge.style.color = '#3EE0A5';
            }
        }

        if (pacingMode === 'manual') {
            // Step-by-Step: Wait until user clicks [ Next >> ] when NeatDM completes
            if (hudEl) {
                if (hudEl.status) hudEl.status.textContent = 'Added to downloads • Tap Next when done';
                if (hudEl.badge) {
                    hudEl.badge.textContent = 'DOWNLOADING';
                    hudEl.badge.style.color = '#3EE0A5';
                    hudEl.badge.style.borderColor = '#3EE0A5';
                }
                if (hudEl.pctLbl) hudEl.pctLbl.textContent = 'Click Next >>';
                if (hudEl.progFill) {
                    hudEl.progFill.style.width = '100%';
                    hudEl.progFill.style.background = '#3EE0A5';
                }
            }

            while (!xtgSkipToNextRequested && !xtgIsStopped) {
                while (xtgIsPaused && !xtgIsStopped) {
                    if (hudEl && hudEl.badge) {
                        hudEl.badge.textContent = 'PAUSED';
                        hudEl.badge.style.color = '#FFBE55';
                        hudEl.badge.style.borderColor = '#FFBE55';
                    }
                    await new Promise(function (r) { setTimeout(r, 200); });
                }
                if (xtgIsStopped || xtgSkipToNextRequested) break;
                await new Promise(function (r) { setTimeout(r, 200); });
            }
        } else {
            // Auto-Paced: Countdown with live override via [ Next >> ]
            var totalSteps = Math.max(1, estSeconds);
            for (var s = totalSteps; s >= 0; s--) {
                if (xtgIsStopped || xtgSkipToNextRequested) break;

                while (xtgIsPaused && !xtgIsStopped) {
                    if (hudEl && hudEl.badge) {
                        hudEl.badge.textContent = 'PAUSED';
                        hudEl.badge.style.color = '#FFBE55';
                        hudEl.badge.style.borderColor = '#FFBE55';
                    }
                    await new Promise(function (r) { setTimeout(r, 200); });
                }
                if (xtgIsStopped || xtgSkipToNextRequested) break;

                var pct = Math.round(((totalSteps - s) / totalSteps) * 100);
                if (hudEl) {
                    if (hudEl.status) hudEl.status.textContent = 'Downloading in KaivoFlow';
                    if (hudEl.badge) {
                        hudEl.badge.textContent = 'DOWNLOADING';
                        hudEl.badge.style.color = '#3EE0A5';
                        hudEl.badge.style.borderColor = '#3EE0A5';
                    }
                    if (hudEl.pctLbl) hudEl.pctLbl.textContent = s > 0 ? `Next in ${s}s` : 'Next';
                    if (hudEl.progFill) {
                        hudEl.progFill.style.width = pct + '%';
                        hudEl.progFill.style.background = 'linear-gradient(90deg, #3EE0A5, #F3C677)';
                    }
                }

                if (s > 0) {
                    await new Promise(function (r) { setTimeout(r, 1000); });
                }
            }
        }

        if (hudEl && hudEl.progFill) hudEl.progFill.style.width = '100%';
        xtgSkipToNextRequested = false;
    }

    /**
     * Hands one file to KaivoFlow's download engine. With [hudEl] (batch runs) it waits until the file is saved and
     * shows the engine's live progress, so files go one after another; without it (single buttons) it returns as
     * soon as the engine has the file.
     */
    function xtgDispatchToNeat(payload, hudEl) {
        return new Promise(function (resolve, reject) {
            var port = xtgGetPort();
            if (!port) return reject(new Error('Extension port unavailable'));
            var settled = false;
            var waitForFinish = !!hudEl;

            function onMsg(msg) {
                if (!msg || settled) return;
                if (msg.filename && msg.filename !== payload.filename) return;
                if (msg.type === 'PROGRESS' && waitForFinish) {
                    if (xtgIsStopped) { try { port.postMessage({ action: 'CANCEL_DOWNLOAD', filename: payload.filename }); } catch (e) {} return; }
                    if (hudEl.progWrap) hudEl.progWrap.style.display = 'block';
                    if (hudEl.fileLbl) hudEl.fileLbl.textContent = payload.filename;
                    if (hudEl.progFill) hudEl.progFill.style.width = Math.min(100, msg.percent || 0) + '%';
                    if (hudEl.pctLbl) hudEl.pctLbl.textContent = Math.round(msg.percent || 0) + '%';
                    if (hudEl.bytesLbl) hudEl.bytesLbl.textContent = xtgFormatBytes(msg.bytesReceived || 0) + ' / ' + xtgFormatBytes(msg.totalBytes || 0);
                    if (hudEl.speedLbl) hudEl.speedLbl.textContent = xtgFormatBytes(msg.speed || 0) + '/s';
                } else if (msg.type === 'CANCELED') {
                    settled = true;
                    try { port.onMessage.removeListener(onMsg); } catch (e) {}
                    resolve({ skipped: true });
                } else if (msg.type === 'COMPLETE' && msg.filename === payload.filename) {
                    settled = true;
                    try { port.onMessage.removeListener(onMsg); } catch (e) {}
                    resolve({ success: true, engine: 'neat' });
                } else if (msg.type === 'ERROR' && msg.filename === payload.filename) {
                    settled = true;
                    try { port.onMessage.removeListener(onMsg); } catch (e) {}
                    reject(new Error(msg.error || 'Download error'));
                }
            }

            try { port.onMessage.addListener(onMsg); } catch (e) {}
            try {
                port.postMessage({
                    action: 'DOWNLOAD_WITH_NEAT',
                    url: payload.url,
                    filename: payload.filename,
                    title: payload.title || payload.filename || '',
                    category: payload.category || 'normal',
                    origin: payload.origin || window.location.origin,
                    referer: payload.referer || window.location.href,
                    cookies: document.cookie || '',
                    contentLength: payload.contentLength || '',
                    contentType: payload.contentType || ''
                });
            } catch (err) {
                settled = true;
                try { port.onMessage.removeListener(onMsg); } catch (e) {}
                return reject(err);
            }

            if (!waitForFinish) setTimeout(function () {
                if (!settled) {
                    settled = true;
                    try { port.onMessage.removeListener(onMsg); } catch (e) {}
                    resolve({ success: true, engine: 'neat' });
                }
            }, 1200);
        });
    }

    // ─────────────────────────────────────────────────
    // SECTION 5: INSTAGRAM-THEMED FLOATING PROGRESS HUD
    // ─────────────────────────────────────────────────

    var xtgHud = null;
    var xtgHudElements = null;

    function xtgCreateHud(modelName, onPauseToggle, onStop) {
        if (xtgHud) xtgHud.remove();

        var hud = document.createElement('div');
        hud.id = 'ss_xtg_floating_hud';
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
                        <div id="ss_xtg_status" style="font-size:13px;font-weight:800;letter-spacing:0.3px;color:#fff;">Kaivo • X-TG</div>
                        <div id="ss_xtg_substatus" style="font-size:11px;color:#B4AEC8;">@${modelName} • Sequential Stream</div>
                    </div>
                </div>
                <div id="ss_xtg_badge" style="font-size:10px;font-weight:700;padding:3px 8px;border-radius:999px;background:rgba(157,123,255,0.2);color:#9D7BFF;border:1px solid rgba(157,123,255,0.3);text-transform:uppercase;letter-spacing:0.5px;">
                    SCANNING
                </div>
            </div>

            <!-- Stats Bar -->
            <div style="display:grid;grid-template-columns:1fr 1fr 1fr;gap:6px;background:rgba(255,255,255,0.05);border-radius:10px;padding:8px 10px;margin-bottom:12px;">
                <div style="text-align:center;">
                    <div style="font-size:9px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Scanned</div>
                    <div id="ss_xtg_stat_scanned" style="font-size:14px;font-weight:700;color:#fff;">0</div>
                </div>
                <div style="text-align:center;border-left:1px solid rgba(255,255,255,0.08);border-right:1px solid rgba(255,255,255,0.08);">
                    <div style="font-size:9px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Downloaded</div>
                    <div id="ss_xtg_stat_downloaded" style="font-size:14px;font-weight:700;color:#3EE0A5;">0</div>
                </div>
                <div style="text-align:center;">
                    <div style="font-size:9px;color:#B4AEC8;text-transform:uppercase;font-weight:600;">Skipped</div>
                    <div id="ss_xtg_stat_skipped" style="font-size:14px;font-weight:700;color:#FF8FA8;">0</div>
                </div>
            </div>

            <!-- Active Download Card with Next & Skip Buttons -->
            <div id="ss_xtg_prog_wrap" style="display:none;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.08);border-radius:10px;padding:10px;margin-bottom:12px;">
                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px;">
                    <div id="ss_xtg_item_label" style="font-size:11px;font-weight:700;color:#9D7BFF;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:210px;">
                        Item #1 • Title
                    </div>
                    <div style="display:flex;align-items:center;gap:6px;">
                        <!-- Next Button (Fast advance) -->
                        <button id="ss_xtg_btn_next_item" type="button" title="Start the next video now" style="display:inline-flex;align-items:center;justify-content:center;height:22px;padding:0 8px;border-radius:999px;background:rgba(62,224,165,0.18);border:1px solid rgba(62,224,165,0.45);color:#3EE0A5;font-size:10px;font-weight:800;cursor:pointer;outline:none;transition:all 0.15s ease;">
                            Next &gt;&gt;
                        </button>
                        <!-- Red Cross Skip Button -->
                        <button id="ss_xtg_btn_skip_item" type="button" title="Skip this item" style="display:inline-flex;align-items:center;justify-content:center;width:22px;height:22px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                            <svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                                <line x1="18" y1="6" x2="6" y2="18"></line>
                                <line x1="6" y1="6" x2="18" y2="18"></line>
                            </svg>
                        </button>
                    </div>
                </div>
                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px;">
                    <span id="ss_xtg_file_lbl" style="font-size:11px;color:#F8F6FC;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:210px;font-family:monospace;">
                        xtg_media.mp4
                    </span>
                    <span id="ss_xtg_conns_badge" style="font-size:10px;font-weight:700;color:#3EE0A5;background:rgba(62,224,165,0.15);padding:1px 6px;border-radius:4px;border:1px solid rgba(62,224,165,0.3);">
                        Multi-part
                    </span>
                </div>
                <!-- Progress Track -->
                <div style="width:100%;height:6px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_xtg_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg, #3EE0A5, #F3C677);border-radius:999px;transition:width 0.2s ease;"></div>
                </div>
                <!-- Numbers -->
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_xtg_bytes_lbl">KaivoFlow</span>
                    <div style="display:flex;gap:8px;">
                        <span id="ss_xtg_speed_lbl" style="color:#3EE0A5;font-weight:600;">KaivoFlow engine</span>
                        <span id="ss_xtg_pct_lbl" style="font-weight:700;color:#fff;">0%</span>
                    </div>
                </div>
            </div>

            <!-- Controls -->
            <div style="display:flex;gap:8px;">
                <button id="ss_xtg_btn_pause" style="flex:1;height:34px;border-radius:999px;background:rgba(255,255,255,0.1);color:#fff;border:1px solid rgba(255,255,255,0.15);font-size:12px;font-weight:700;cursor:pointer;transition:all 0.2s;">
                    Pause
                </button>
                <button id="ss_xtg_btn_stop" style="flex:1;height:34px;border-radius:999px;background:rgba(255,107,139,0.18);color:#FF8FA8;border:1px solid rgba(255,107,139,0.3);font-size:12px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                    Stop
                </button>
            </div>
        `;

        document.body.appendChild(hud);

        xtgHud = hud;
        xtgHudElements = {
            status: hud.querySelector('#ss_xtg_status'),
            substatus: hud.querySelector('#ss_xtg_substatus'),
            badge: hud.querySelector('#ss_xtg_badge'),
            scanned: hud.querySelector('#ss_xtg_stat_scanned'),
            downloaded: hud.querySelector('#ss_xtg_stat_downloaded'),
            skipped: hud.querySelector('#ss_xtg_stat_skipped'),
            progWrap: hud.querySelector('#ss_xtg_prog_wrap'),
            itemLabel: hud.querySelector('#ss_xtg_item_label'),
            fileLbl: hud.querySelector('#ss_xtg_file_lbl'),
            connsBadge: hud.querySelector('#ss_xtg_conns_badge'),
            progFill: hud.querySelector('#ss_xtg_prog_fill'),
            bytesLbl: hud.querySelector('#ss_xtg_bytes_lbl'),
            speedLbl: hud.querySelector('#ss_xtg_speed_lbl'),
            pctLbl: hud.querySelector('#ss_xtg_pct_lbl'),
            btnPause: hud.querySelector('#ss_xtg_btn_pause'),
            btnStop: hud.querySelector('#ss_xtg_btn_stop'),
            btnNextItem: hud.querySelector('#ss_xtg_btn_next_item'),
            btnSkipItem: hud.querySelector('#ss_xtg_btn_skip_item')
        };

        if (xtgHudElements.btnNextItem) {
            xtgHudElements.btnNextItem.onmouseenter = function () {
                xtgHudElements.btnNextItem.style.background = '#3EE0A5';
                xtgHudElements.btnNextItem.style.color = '#ffffff';
                xtgHudElements.btnNextItem.style.boxShadow = '0 0 10px rgba(62,224,165,0.5)';
            };
            xtgHudElements.btnNextItem.onmouseleave = function () {
                xtgHudElements.btnNextItem.style.background = 'rgba(62,224,165,0.18)';
                xtgHudElements.btnNextItem.style.color = '#3EE0A5';
                xtgHudElements.btnNextItem.style.boxShadow = 'none';
            };
            xtgHudElements.btnNextItem.onclick = function (e) {
                e.preventDefault();
                e.stopPropagation();
                xtgSkipToNextRequested = true;
            };
        }

        if (xtgHudElements.btnSkipItem) {
            xtgHudElements.btnSkipItem.onmouseenter = function () {
                xtgHudElements.btnSkipItem.style.background = '#FF6B8B';
                xtgHudElements.btnSkipItem.style.color = '#ffffff';
                xtgHudElements.btnSkipItem.style.transform = 'scale(1.15)';
                xtgHudElements.btnSkipItem.style.boxShadow = '0 0 10px rgba(255,107,139,0.6)';
            };
            xtgHudElements.btnSkipItem.onmouseleave = function () {
                xtgHudElements.btnSkipItem.style.background = 'rgba(255,107,139,0.2)';
                xtgHudElements.btnSkipItem.style.color = '#FF6B8B';
                xtgHudElements.btnSkipItem.style.transform = 'scale(1)';
                xtgHudElements.btnSkipItem.style.boxShadow = 'none';
            };
            xtgHudElements.btnSkipItem.onclick = function (e) {
                e.preventDefault();
                e.stopPropagation();
                xtgSkipActiveDownload();
                xtgSkipToNextRequested = true;
            };
        }

        xtgHudElements.btnPause.onclick = onPauseToggle;
        xtgHudElements.btnStop.onclick = onStop;

        return xtgHudElements;
    }

    function xtgUpdateHudProgress(bytesReceived, totalBytes, speed, percent, filename, itemLabel, connections, engineName) {
        if (!xtgHudElements || !xtgHudElements.progWrap) return;

        if (xtgIsPaused) {
            xtgHudElements.speedLbl.textContent = 'PAUSED';
            xtgHudElements.speedLbl.style.color = '#FFBE55';
            if (xtgHudElements.badge) {
                xtgHudElements.badge.textContent = 'PAUSED';
                xtgHudElements.badge.style.color = '#FFBE55';
                xtgHudElements.badge.style.borderColor = '#FFBE55';
            }
            return;
        }

        xtgHudElements.progWrap.style.display = 'block';
        xtgHudElements.progFill.style.width = Math.min(100, Math.max(0, percent)) + '%';
        xtgHudElements.pctLbl.textContent = Math.round(percent) + '%';
        xtgHudElements.bytesLbl.textContent = xtgFormatBytes(bytesReceived) + ' / ' + xtgFormatBytes(totalBytes);
        xtgHudElements.speedLbl.textContent = xtgFormatSpeed(speed);
        xtgHudElements.speedLbl.style.color = '#3EE0A5';
        if (filename) xtgHudElements.fileLbl.textContent = filename.split('/').pop();
        if (itemLabel) xtgHudElements.itemLabel.textContent = itemLabel;

        if (xtgHudElements.connsBadge) {
            if (engineName === 'neat') {
                xtgHudElements.connsBadge.textContent = 'Multi-part';
                xtgHudElements.connsBadge.style.color = '#3EE0A5';
            } else if (engineName === 'omni') {
                xtgHudElements.connsBadge.textContent = `Multi-part`;
                xtgHudElements.connsBadge.style.color = '#F3C677';
            } else if (connections) {
                xtgHudElements.connsBadge.textContent = connections > 1 ? `${connections} connections` : '1 Conn';
                xtgHudElements.connsBadge.style.color = '#F3C677';
            }
        }
    }

    function xtgHideHudProgress() {
        if (xtgHudElements && xtgHudElements.progWrap) {
            xtgHudElements.progWrap.style.display = 'none';
        }
    }

    // ─────────────────────────────────────────────────
    // SECTION 6: SINGLE DOWNLOAD TOAST
    // ─────────────────────────────────────────────────

    var xtgSingleToast = null;
    var xtgSingleToastElements = null;

    function xtgShowSingleDownloadToast(filename, connections) {
        if (xtgHud && xtgIsRunning) return null;

        var connLabel = connections > 1 ? `${connections}× faster` : 'Direct';

        if (!xtgSingleToast) {
            var toast = document.createElement('div');
            toast.id = 'ss_xtg_single_toast';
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
                    <div style="display:flex;align-items:center;gap:8px;max-width:240px;overflow:hidden;">
                        <div style="width:22px;height:22px;border-radius:6px;background:linear-gradient(45deg,#F3C677,#C99A9F,#9D7BFF);display:flex;align-items:center;justify-content:center;flex-shrink:0;">
                            <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                            </svg>
                        </div>
                        <span id="ss_xtg_toast_file" style="font-size:12px;font-weight:600;color:#F8F6FC;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${filename}</span>
                    </div>
                    <div style="display:flex;align-items:center;gap:6px;">
                        <span id="ss_xtg_toast_conns" style="font-size:10px;font-weight:700;color:#F3C677;background:rgba(56,189,248,0.15);padding:1px 5px;border-radius:4px;">${connLabel}</span>
                        <button id="ss_xtg_toast_cross" type="button" title="Cancel download" style="display:inline-flex;align-items:center;justify-content:center;width:20px;height:20px;border-radius:50%;background:rgba(255,107,139,0.2);border:1px solid rgba(255,107,139,0.5);color:#FF6B8B;cursor:pointer;padding:0;transition:all 0.15s ease;outline:none;flex-shrink:0;">
                            <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                                <line x1="18" y1="6" x2="6" y2="18"></line>
                                <line x1="6" y1="6" x2="18" y2="18"></line>
                            </svg>
                        </button>
                    </div>
                </div>
                <div style="width:100%;height:6px;background:rgba(255,255,255,0.1);border-radius:999px;overflow:hidden;margin-bottom:6px;">
                    <div id="ss_xtg_toast_prog_fill" style="height:100%;width:0%;background:linear-gradient(90deg,#F3C677,#C99A9F,#9D7BFF);border-radius:999px;transition:width 0.15s ease;"></div>
                </div>
                <div style="display:flex;justify-content:space-between;font-size:11px;color:#B4AEC8;">
                    <span id="ss_xtg_toast_bytes">0 MB / 0 MB</span>
                    <div style="display:flex;gap:8px;">
                        <span id="ss_xtg_toast_speed" style="color:#3EE0A5;font-weight:600;">0 MB/s</span>
                        <span id="ss_xtg_toast_pct" style="font-weight:700;color:#9D7BFF;">0%</span>
                    </div>
                </div>
            `;

            document.body.appendChild(toast);
            xtgSingleToast = toast;

            var crossBtn = toast.querySelector('#ss_xtg_toast_cross');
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
                xtgSkipActiveDownload();
            };

            xtgSingleToastElements = {
                file: toast.querySelector('#ss_xtg_toast_file'),
                fill: toast.querySelector('#ss_xtg_toast_prog_fill'),
                bytes: toast.querySelector('#ss_xtg_toast_bytes'),
                speed: toast.querySelector('#ss_xtg_toast_speed'),
                pct: toast.querySelector('#ss_xtg_toast_pct'),
                conns: toast.querySelector('#ss_xtg_toast_conns'),
                cross: crossBtn
            };
        } else {
            xtgSingleToast.style.display = 'block';
            xtgSingleToast.style.opacity = '1';
            xtgSingleToast.style.transform = 'translateY(0)';
            xtgSingleToastElements.file.textContent = filename;
            xtgSingleToastElements.fill.style.width = '0%';
            xtgSingleToastElements.fill.style.background = 'linear-gradient(90deg,#F3C677,#C99A9F,#9D7BFF)';
            xtgSingleToastElements.pct.textContent = '0%';
            xtgSingleToastElements.bytes.textContent = '0 MB / 0 MB';
            xtgSingleToastElements.speed.textContent = '0 MB/s';
            xtgSingleToastElements.conns.textContent = connLabel;
            xtgSingleToastElements.cross.style.display = 'inline-flex';
        }

        return xtgSingleToastElements;
    }

    function xtgUpdateSingleToast(bytesReceived, totalBytes, speed, percent) {
        if (!xtgSingleToastElements) return;
        xtgSingleToastElements.fill.style.width = Math.min(100, Math.max(0, percent)) + '%';
        xtgSingleToastElements.pct.textContent = Math.round(percent) + '%';
        xtgSingleToastElements.bytes.textContent = xtgFormatBytes(bytesReceived) + ' / ' + xtgFormatBytes(totalBytes);
        xtgSingleToastElements.speed.textContent = xtgFormatSpeed(speed);
    }

    function xtgCloseSingleToast(message, isSuccess) {
        if (!xtgSingleToast) return;
        if (message && xtgSingleToastElements) {
            xtgSingleToastElements.file.textContent = message;
            xtgSingleToastElements.cross.style.display = 'none';
            if (isSuccess) {
                xtgSingleToastElements.fill.style.width = '100%';
                xtgSingleToastElements.fill.style.background = '#3EE0A5';
            }
        }
        setTimeout(function () {
            if (xtgSingleToast) {
                xtgSingleToast.style.opacity = '0';
                xtgSingleToast.style.transform = 'translateY(10px)';
                setTimeout(function () {
                    if (xtgSingleToast) {
                        xtgSingleToast.remove();
                        xtgSingleToast = null;
                        xtgSingleToastElements = null;
                    }
                }, 300);
            }
        }, isSuccess ? 1800 : 800);
    }

    // ─────────────────────────────────────────────────
    // SECTION 7: INSTAGRAM-THEMED CONFIG MODAL
    // ─────────────────────────────────────────────────

    function xtgShowConfigModal(titleText, defaultFolder, isAlbum, onStart) {
        var existing = document.getElementById('ss_xtg_config_modal');
        if (existing) existing.remove();

        var overlay = document.createElement('div');
        overlay.id = 'ss_xtg_config_modal';
        overlay.style.cssText = [
            'position: fixed',
            'inset: 0',
            'background: rgba(9, 8, 14, 0.78)',
            'backdrop-filter: blur(10px)',
            '-webkit-backdrop-filter: blur(10px)',
            'z-index: 2147483646',
            'display: flex',
            'align-items: center',
            'justify-content: center',
            'padding: 16px',
            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif'
        ].join(';');

        var mainTitle = isAlbum ? 'X-TG Album Downloader' : 'X-TG Video Downloader';
        var itemTypeLabel = isAlbum ? 'Photos' : 'Videos';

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
                        <div style="font-size:18px;font-weight:800;letter-spacing:0.3px;">${mainTitle}</div>
                        <div style="font-size:13px;color:#B4AEC8;">${titleText}</div>
                    </div>
                </div>

                <!-- NeatDM Engine Status Banner -->
                <div style="background:rgba(62,224,165,0.12);border:1px solid rgba(62,224,165,0.3);border-radius:12px;padding:12px 14px;margin-bottom:18px;display:flex;align-items:center;gap:12px;">
                    <div style="width:34px;height:34px;border-radius:8px;background:rgba(62,224,165,0.2);display:flex;align-items:center;justify-content:center;color:#3EE0A5;font-size:18px;flex-shrink:0;">
                        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v11M7 10l5 5 5-5M5 20h14"/></svg>
                    </div>
                    <div>
                        <div style="font-size:12px;font-weight:700;color:#3EE0A5;letter-spacing:0.3px;">KaivoFlow multi-part engine</div>
                        <div style="font-size:11px;color:#B4AEC8;margin-top:2px;">Fast downloads straight into your KaivoFlow download folder.</div>
                    </div>
                </div>

                <!-- Queue Flow Control -->
                <div style="margin-bottom:20px;">
                    <label style="display:block;font-size:11px;font-weight:700;color:#F8F6FC;margin-bottom:8px;text-transform:uppercase;letter-spacing:0.5px;">
                        Queue Flow Control
                    </label>
                    <div style="display:grid;grid-template-columns:1fr 1fr;gap:8px;">
                        <label style="display:flex;align-items:flex-start;gap:8px;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.1);padding:10px;border-radius:10px;cursor:pointer;">
                            <input type="radio" name="ss_xtg_pacing" value="paced" checked style="margin-top:2px;accent-color:#3EE0A5;" />
                            <div>
                                <div style="font-size:12px;font-weight:700;color:#fff;">Auto-Paced</div>
                                <div style="font-size:10px;color:#B4AEC8;margin-top:2px;">Paced timer with [Next &gt;&gt;] override</div>
                            </div>
                        </label>
                        <label style="display:flex;align-items:flex-start;gap:8px;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.1);padding:10px;border-radius:10px;cursor:pointer;">
                            <input type="radio" name="ss_xtg_pacing" value="manual" style="margin-top:2px;accent-color:#3EE0A5;" />
                            <div>
                                <div style="font-size:12px;font-weight:700;color:#fff;">Step-by-Step</div>
                                <div style="font-size:10px;color:#B4AEC8;margin-top:2px;">Waits for your [Next &gt;&gt;] click</div>
                            </div>
                        </label>
                    </div>
                </div>

                <!-- Download Range -->
                <div style="margin-bottom:20px;">
                    <label style="display:block;font-size:11px;font-weight:700;color:#F8F6FC;margin-bottom:8px;text-transform:uppercase;letter-spacing:0.5px;">
                        Download Range
                    </label>
                    <div style="display:flex;flex-direction:column;gap:8px;">
                        <label style="display:flex;align-items:flex-start;gap:10px;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.1);padding:10px 12px;border-radius:10px;cursor:pointer;">
                            <input type="radio" name="ss_xtg_range" value="all" checked style="margin-top:3px;accent-color:#9D7BFF;" />
                            <div>
                                <div style="font-size:12px;font-weight:700;color:#fff;">All ${itemTypeLabel} ${isAlbum ? '(Auto-expands all album photos)' : '(Multi-Page Auto-Pagination)'}</div>
                                <div style="font-size:11px;color:#B4AEC8;">${isAlbum ? 'Loads and downloads every photo in this album.' : 'Automatically clicks ">" to download page-by-page until the last page.'}</div>
                            </div>
                        </label>
                        <label style="display:flex;align-items:flex-start;gap:10px;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.1);padding:10px 12px;border-radius:10px;cursor:pointer;">
                            <input type="radio" name="ss_xtg_range" value="current_page" style="margin-top:3px;accent-color:#9D7BFF;" />
                            <div>
                                <div style="font-size:12px;font-weight:700;color:#fff;">Visible ${itemTypeLabel} Only</div>
                                <div style="font-size:11px;color:#B4AEC8;">Downloads only the currently visible ${itemTypeLabel.toLowerCase()} on this page.</div>
                            </div>
                        </label>
                        <label style="display:flex;align-items:center;gap:10px;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.1);padding:10px 12px;border-radius:10px;cursor:pointer;">
                            <input type="radio" name="ss_xtg_range" value="limit" style="accent-color:#9D7BFF;" />
                            <div style="display:flex;align-items:center;gap:8px;flex:1;">
                                <span style="font-size:12px;font-weight:700;color:#fff;">Limit to First</span>
                                <input id="ss_xtg_limit_input" type="number" min="1" max="1000" value="50" style="width:65px;height:26px;background:rgba(255,255,255,0.1);border:1px solid rgba(255,255,255,0.2);border-radius:6px;color:#fff;text-align:center;font-size:12px;outline:none;" />
                                <span style="font-size:12px;color:#B4AEC8;">${itemTypeLabel.toLowerCase()}</span>
                            </div>
                        </label>
                    </div>
                </div>

                <!-- Action Buttons -->
                <div style="display:flex;gap:10px;">
                    <button id="ss_xtg_modal_cancel" style="flex:1;height:42px;border-radius:999px;background:rgba(255,255,255,0.08);color:#fff;border:1px solid rgba(255,255,255,0.15);font-size:14px;font-weight:700;cursor:pointer;transition:background 0.2s;">
                        Cancel
                    </button>
                    <button id="ss_xtg_modal_start" style="flex:1.4;height:42px;border-radius:999px;background:linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%);color:#fff;border:none;font-size:14px;font-weight:700;cursor:pointer;box-shadow:0 4px 14px rgba(157,123,255,0.4);transition:transform 0.15s ease, box-shadow 0.15s ease;">
                        Start Download
                    </button>
                </div>
            </div>
        `;

        document.body.appendChild(overlay);

        var cancelBtn = overlay.querySelector('#ss_xtg_modal_cancel');
        cancelBtn.onclick = function () {
            overlay.remove();
        };

        var startBtn = overlay.querySelector('#ss_xtg_modal_start');
        startBtn.onclick = function () {
            var selectedRange = overlay.querySelector('input[name="ss_xtg_range"]:checked')?.value || 'all';
            var selectedPacing = overlay.querySelector('input[name="ss_xtg_pacing"]:checked')?.value || 'paced';
            var limitVal = parseInt(overlay.querySelector('#ss_xtg_limit_input').value, 10) || 50;

            xtgEnsureNeatReady(function () {
                overlay.remove();
                if (typeof onStart === 'function') {
                    onStart({
                        mode: selectedRange,
                        pacingMode: selectedPacing,
                        limitCount: limitVal,
                        isAlbum: isAlbum
                    });
                }
            });
        };
    }

    // ─────────────────────────────────────────────────
    // SECTION 8: TARGETING BADGE PINNED ON ITEMS
    // ─────────────────────────────────────────────────

    function xtgSetCardTargetBadge(card, status, message) {
        if (!card) return;
        var existingBadge = card.querySelector('.ss_xtg_card_status_badge');
        if (existingBadge) existingBadge.remove();

        var badge = document.createElement('div');
        badge.className = 'ss_xtg_card_status_badge';
        badge.style.cssText = [
            'position: absolute',
            'top: 8px',
            'left: 8px',
            'z-index: 50',
            'padding: 3px 7px',
            'border-radius: 6px',
            'font-size: 10px',
            'font-weight: 800',
            'letter-spacing: 0.4px',
            'display: inline-flex',
            'align-items: center',
            'gap: 4px',
            'pointer-events: none',
            'box-shadow: 0 4px 12px rgba(9,8,14,0.5)',
            'font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif'
        ].join(';');

        if (status === 'downloading') {
            badge.style.background = 'rgba(18, 16, 28, 0.9)';
            badge.style.border = '1px solid #9D7BFF';
            badge.style.color = '#fff';
            badge.innerHTML = `
                <span style="display:inline-block;width:6px;height:6px;border-radius:50%;background:#9D7BFF;animation:ss_xtg_pulse 1s infinite;"></span>
                <span>${message || 'DOWNLOADING...'}</span>
            `;
        } else if (status === 'completed') {
            badge.style.background = 'rgba(62, 224, 165, 0.9)';
            badge.style.border = '1px solid #3EE0A5';
            badge.style.color = '#ffffff';
            badge.innerHTML = `${message || 'Saved'}`;
        } else if (status === 'skipped') {
            badge.style.background = 'rgba(255, 107, 139, 0.9)';
            badge.style.border = '1px solid #FF6B8B';
            badge.style.color = '#ffffff';
            badge.innerHTML = `${message || 'Skipped'}`;
        }

        if (getComputedStyle(card).position === 'static') {
            card.style.position = 'relative';
        }
        card.appendChild(badge);
    }

    // ─────────────────────────────────────────────────
    // SECTION 9: ALBUM IMAGES BATCH DOWNLOAD ENGINE
    // ─────────────────────────────────────────────────

    async function xtgRunAlbumBatchEngine(config) {
        xtgIsRunning = true;
        xtgIsStopped = false;
        xtgIsPaused = false;

        var albumTitle = document.querySelector('h1.title')?.innerText.trim() || 'Album';
        var albumIdMatch = location.pathname.match(/\/albums\/(\d+)\//);
        var albumId = albumIdMatch ? albumIdMatch[1] : '0';
        var conns = config.connections || xtgGetSavedConnections();

        var hudEl = xtgCreateHud(
            albumTitle,
            function onPauseToggle() {
                xtgIsPaused = !xtgIsPaused;
                if (xtgIsPaused) {
                    xtgPauseActiveDownload();
                } else {
                    xtgResumeActiveDownload();
                }
                if (hudEl && hudEl.btnPause) {
                    hudEl.btnPause.textContent = xtgIsPaused ? 'Resume' : 'Pause';
                    hudEl.btnPause.style.background = xtgIsPaused ? '#9D7BFF' : 'rgba(255,255,255,0.1)';
                    hudEl.badge.textContent = xtgIsPaused ? 'PAUSED' : 'STREAMING';
                    hudEl.badge.style.color = xtgIsPaused ? '#FFBE55' : '#9D7BFF';
                    hudEl.speedLbl.textContent = '0 MB/s';
                }
            },
            function onStop() {
                xtgIsStopped = true;
                xtgIsRunning = false;
                xtgClearBatchState();
                xtgSkipActiveDownload();
                if (hudEl && hudEl.status) {
                    hudEl.status.textContent = 'Download Stopped';
                    hudEl.badge.textContent = 'STOPPED';
                    hudEl.badge.style.color = '#FF6B8B';
                    hudEl.badge.style.borderColor = '#FF6B8B';
                }
                setTimeout(function () {
                    if (xtgHud) {
                        xtgHud.style.opacity = '0';
                        setTimeout(function () { if (xtgHud) xtgHud.remove(); xtgHud = null; }, 300);
                    }
                }, 2500);
            }
        );

        hudEl.status.textContent = 'Preparing Photos...';
        hudEl.substatus.textContent = `@${albumTitle} • Photos Sequential Stream`;

        // If mode === 'all', auto-click "Show More Photos" to load entire album
        if (config.mode === 'all') {
            var showMoreBtn = document.querySelector('.js-ajax-images2, .pagination a');
            if (showMoreBtn) {
                hudEl.status.textContent = 'Expanding full album photos...';
                try {
                    showMoreBtn.click();
                    await new Promise(function (r) { setTimeout(r, 2200); });
                } catch (e) {}
            }
        }

        var photoItems = Array.from(document.querySelectorAll('.grid .item, .grid a.grid-item'));
        // Dedup if anchor and parent item both match
        var uniqueAnchors = [];
        var seenUrls = new Set();
        for (var p = 0; p < photoItems.length; p++) {
            var it = photoItems[p];
            var a = it.tagName === 'A' ? it : it.querySelector('a');
            if (a && a.href && a.href.includes('/get_image/') && !seenUrls.has(a.href)) {
                seenUrls.add(a.href);
                uniqueAnchors.push({ anchor: a, card: (it.tagName === 'A' ? it : it) });
            }
        }

        if (!uniqueAnchors.length) {
            hudEl.status.textContent = 'No photos found in album.';
            hudEl.badge.textContent = 'IDLE';
            xtgIsRunning = false;
            return;
        }

        var totalTarget = config.mode === 'limit' ? Math.min(config.limitCount, uniqueAnchors.length) : uniqueAnchors.length;
        var downloaded = 0;
        var skipped = 0;

        for (var i = 0; i < totalTarget; i++) {
            if (xtgIsStopped) break;

            while (xtgIsPaused && !xtgIsStopped) {
                await new Promise(function (r) { setTimeout(r, 200); });
            }
            if (xtgIsStopped) break;

            var itemObj = uniqueAnchors[i];
            var a = itemObj.anchor;
            var card = itemObj.card;

            hudEl.scanned.textContent = (i + 1);

            try {
                card.scrollIntoView({ behavior: 'smooth', block: 'center' });
            } catch (e) {}

            var origIdMatch = a.href.match(/\/(\d+)\.jpg/i);
            var origId = origIdMatch ? origIdMatch[1] : '';
            var filename = xtgBuildImageFilename(albumTitle, albumId, i + 1, origId);

            xtgSetCardTargetBadge(card, 'downloading', 'SAVING...');
            hudEl.status.textContent = `Downloading Photo ${i + 1} of ${totalTarget}`;
            hudEl.badge.textContent = 'STREAMING';
            hudEl.badge.style.color = '#9D7BFF';
            hudEl.itemLabel.textContent = `Photo #${i + 1} of ${totalTarget}`;
            hudEl.fileLbl.textContent = filename;

            var maxRetries = 2;
            var attempt = 0;
            var photoSuccess = false;

            while (!photoSuccess && attempt <= maxRetries && !xtgIsStopped) {
                while (xtgIsPaused && !xtgIsStopped) {
                    await new Promise(function (r) { setTimeout(r, 200); });
                }
                if (xtgIsStopped) break;

                try {
                    xtgSetCardTargetBadge(card, 'downloading', 'NEATDM');
                    hudEl.status.textContent = `Photo ${i + 1} of ${totalTarget}`;
                    hudEl.badge.textContent = 'NEATDM';
                    hudEl.badge.style.color = '#3EE0A5';

                    await xtgDispatchToNeat({
                        url: a.href,
                        filename: filename,
                        title: albumTitle + ' ' + (i + 1),
                        category: 'normal',
                        origin: window.location.origin,
                        referer: window.location.href
                    }, hudEl);

                    // The file is saved; step-by-step mode still waits for [Next >>]
                    if ((config.pacingMode || 'paced') === 'manual') await xtgWaitWithPacing('manual', 3, 0, filename, `Photo #${i + 1} of ${totalTarget}`, hudEl);

                    downloaded++;
                    hudEl.downloaded.textContent = downloaded;
                    xtgSetCardTargetBadge(card, 'completed', 'DOWNLOADING');
                    photoSuccess = true;
                } catch (err) {
                    attempt++;
                    if (attempt <= maxRetries && !xtgIsStopped) {
                        hudEl.status.textContent = `Retrying Photo (${attempt}/${maxRetries})...`;
                        await new Promise(function (r) { setTimeout(r, 1200); });
                    } else {
                        console.warn('[Kaivo XTG] Image download failed after retries:', a.href, err);
                        skipped++;
                        hudEl.skipped.textContent = skipped;
                        xtgSetCardTargetBadge(card, 'skipped', 'FAILED');
                        photoSuccess = true;
                    }
                }
            }

            await new Promise(function (r) { setTimeout(r, 200); });
        }

        xtgHideHudProgress();

        if (xtgIsStopped) return;

        hudEl.status.textContent = 'All Photos Downloaded!';
        hudEl.substatus.textContent = `Saved ${downloaded} photos`;
        hudEl.badge.textContent = 'COMPLETED';
        hudEl.badge.style.color = '#3EE0A5';
        hudEl.badge.style.borderColor = '#3EE0A5';
        xtgIsRunning = false;
    }

    // ─────────────────────────────────────────────────
    // SECTION 10: MULTI-PAGE VIDEO BATCH DOWNLOAD ENGINE
    // ─────────────────────────────────────────────────

    function xtgSaveBatchState(state) {
        try {
            sessionStorage.setItem(XTG_STATE_KEY, JSON.stringify(state));
        } catch (e) {}
    }

    function xtgGetBatchState() {
        try {
            var raw = sessionStorage.getItem(XTG_STATE_KEY);
            return raw ? JSON.parse(raw) : null;
        } catch (e) {
            return null;
        }
    }

    function xtgClearBatchState() {
        try {
            sessionStorage.removeItem(XTG_STATE_KEY);
        } catch (e) {}
    }

    async function xtgRunBatchEngine(config) {
        xtgIsRunning = true;
        xtgIsStopped = false;
        xtgIsPaused = false;

        var modelName = xtgGetChannelOrModelName();
        var conns = config.connections || xtgGetSavedConnections();

        // Initialize state or load from sessionStorage
        var state = xtgGetBatchState() || {
            isActive: true,
            folder: config.folder || ('xtg_' + xtgSanitize(modelName, 'channel')),
            mode: config.mode || 'all',
            pacingMode: config.pacingMode || 'paced',
            limitCount: config.limitCount || 1000,
            connections: conns,
            scannedCount: 0,
            downloadedCount: 0,
            skippedCount: 0,
            processedIds: [],
            pageNumber: 1
        };

        // Create or restore HUD
        var hudEl = xtgCreateHud(
            modelName,
            function onPauseToggle() {
                xtgIsPaused = !xtgIsPaused;
                if (xtgIsPaused) {
                    xtgPauseActiveDownload();
                } else {
                    xtgResumeActiveDownload();
                }
                if (hudEl && hudEl.btnPause) {
                    hudEl.btnPause.textContent = xtgIsPaused ? 'Resume' : 'Pause';
                    hudEl.btnPause.style.background = xtgIsPaused ? '#9D7BFF' : 'rgba(255,255,255,0.1)';
                    hudEl.badge.textContent = xtgIsPaused ? 'PAUSED' : 'STREAMING';
                    hudEl.badge.style.color = xtgIsPaused ? '#FFBE55' : '#9D7BFF';
                    hudEl.speedLbl.textContent = '0 MB/s';
                }
            },
            function onStop() {
                xtgIsStopped = true;
                xtgIsRunning = false;
                xtgClearBatchState();
                xtgSkipActiveDownload();
                if (hudEl && hudEl.status) {
                    hudEl.status.textContent = 'Download Stopped';
                    hudEl.badge.textContent = 'STOPPED';
                    hudEl.badge.style.color = '#FF6B8B';
                    hudEl.badge.style.borderColor = '#FF6B8B';
                }
                setTimeout(function () {
                    if (xtgHud) {
                        xtgHud.style.opacity = '0';
                        setTimeout(function () { if (xtgHud) xtgHud.remove(); xtgHud = null; }, 300);
                    }
                }, 2500);
            }
        );

        // Update stats on HUD from state
        hudEl.scanned.textContent = state.scannedCount;
        hudEl.downloaded.textContent = state.downloadedCount;
        hudEl.skipped.textContent = state.skippedCount;
        hudEl.substatus.textContent = `@${modelName} • Page ${state.pageNumber} • one by one`;

        // Wait for page cards to settle
        hudEl.status.textContent = 'Scanning video cards...';
        hudEl.badge.textContent = 'SCANNING';

        // Scan all video items on the page
        var cards = Array.from(document.querySelectorAll('.item.thumb.thumb--videos'));
        if (!cards.length) {
            hudEl.status.textContent = 'No videos found on this page.';
            hudEl.badge.textContent = 'IDLE';
            xtgClearBatchState();
            xtgIsRunning = false;
            return;
        }

        // Sequential download loop on this page
        for (var i = 0; i < cards.length; i++) {
            if (xtgIsStopped) break;

            while (xtgIsPaused && !xtgIsStopped) {
                await new Promise(function (r) { setTimeout(r, 200); });
            }
            if (xtgIsStopped) break;

            // Check if limit count reached
            if (state.mode === 'limit' && state.downloadedCount >= state.limitCount) {
                break;
            }

            var card = cards[i];
            var anchor = card.querySelector('a[href*="/video/"]');
            if (!anchor || !anchor.href) continue;

            var idMatch = anchor.href.match(/\/video\/(\d+)\//);
            var videoId = idMatch ? idMatch[1] : ('card_' + i);

            // Skip if already downloaded in this batch
            if (state.processedIds.includes(videoId)) {
                continue;
            }

            state.scannedCount++;
            hudEl.scanned.textContent = state.scannedCount;

            // Smooth scroll to center the card
            try {
                card.scrollIntoView({ behavior: 'smooth', block: 'center' });
            } catch (e) {}

            var cardTitleEl = card.querySelector('.thumb-spot__title') || anchor;
            var videoTitle = (cardTitleEl && cardTitleEl.innerText && cardTitleEl.innerText.trim()) || anchor.getAttribute('title') || 'video';
            var filename = xtgBuildFilename(modelName, videoId, videoTitle);

            var maxRetries = 2;
            var attempt = 0;
            var videoSuccess = false;

            while (!videoSuccess && attempt <= maxRetries && !xtgIsStopped) {
                while (xtgIsPaused && !xtgIsStopped) {
                    await new Promise(function (r) { setTimeout(r, 200); });
                }
                if (xtgIsStopped) break;

                try {
                    xtgSetCardTargetBadge(card, 'downloading', 'NEATDM');
                    hudEl.status.textContent = 'Resolving video stream...';
                    hudEl.badge.textContent = 'RESOLVING';
                    hudEl.badge.style.color = '#9D7BFF';
                    hudEl.itemLabel.textContent = `Video #${state.downloadedCount + 1} • ${videoTitle}`;
                    hudEl.fileLbl.textContent = filename;

                    // 1. Resolve direct mp4 URL
                    var details = await xtgResolveVideoDetails(anchor.href);
                    var directMp4Url = details.videoUrl;

                    // 2. Probe Content-Length for accurate pacing
                    var headInfo = await xtgProbeHeadInfo(directMp4Url);
                    var fileBytes = headInfo.contentLength || 0;
                    var estSeconds = fileBytes > 0 
                        ? Math.max(12, Math.min(60, Math.ceil(fileBytes / (4 * 1024 * 1024))))
                        : 20;

                    hudEl.status.textContent = 'Adding to downloads';
                    hudEl.badge.textContent = 'NEATDM';
                    hudEl.badge.style.color = '#3EE0A5';
                    hudEl.badge.style.borderColor = '#3EE0A5';

                    // 3. Dispatch to NeatDM
                    await xtgDispatchToNeat({
                        url: directMp4Url,
                        filename: filename,
                        title: videoTitle,
                        category: 'media',
                        origin: window.location.origin,
                        referer: anchor.href,
                        contentLength: fileBytes || '',
                        contentType: headInfo.contentType || 'video/mp4'
                    }, hudEl);

                    // 4. One by one: the engine has saved the file; step-by-step mode still waits for [Next >>]
                    if ((state.pacingMode || 'paced') === 'manual') await xtgWaitWithPacing(
                        'manual',
                        estSeconds,
                        fileBytes,
                        filename,
                        `Video #${state.downloadedCount + 1} • ${videoTitle}`,
                        hudEl
                    );

                    state.downloadedCount++;
                    hudEl.downloaded.textContent = state.downloadedCount;
                    xtgSetCardTargetBadge(card, 'completed', 'DOWNLOADING');
                    videoSuccess = true;
                } catch (err) {
                    attempt++;
                    if (attempt <= maxRetries && !xtgIsStopped) {
                        hudEl.status.textContent = `Retrying Video (${attempt}/${maxRetries})...`;
                        hudEl.badge.textContent = 'RETRYING';
                        hudEl.badge.style.color = '#FFBE55';
                        await new Promise(function (r) { setTimeout(r, 1500); });
                    } else {
                        console.warn('[Kaivo XTG] Download failed after retries for video ID:', videoId, err);
                        state.skippedCount++;
                        hudEl.skipped.textContent = state.skippedCount;
                        xtgSetCardTargetBadge(card, 'skipped', 'FAILED');
                        videoSuccess = true;
                    }
                }
            }

            state.processedIds.push(videoId);
            xtgSaveBatchState(state);

            // Brief pause between videos
            await new Promise(function (r) { setTimeout(r, 400); });
        }

        xtgHideHudProgress();

        if (xtgIsStopped) return;

        // Check completion condition
        if (state.mode === 'current_page' || (state.mode === 'limit' && state.downloadedCount >= state.limitCount)) {
            hudEl.status.textContent = 'All Downloads Complete!';
            hudEl.substatus.textContent = `Downloaded ${state.downloadedCount} videos`;
            hudEl.badge.textContent = 'DONE';
            hudEl.badge.style.color = '#3EE0A5';
            hudEl.badge.style.borderColor = '#3EE0A5';
            xtgClearBatchState();
            xtgIsRunning = false;
            return;
        }

        // ─────────────────────────────────────────────────
        // THE MULTI-PAGE TWIST: Check Pagination & Next Page
        // ─────────────────────────────────────────────────
        if (state.mode === 'all' || (state.mode === 'limit' && state.downloadedCount < state.limitCount)) {
            var pagHolder = document.querySelector('.pagination-holder');
            if (pagHolder) {
                pagHolder.scrollIntoView({ behavior: 'smooth', block: 'center' });
                await new Promise(function (r) { setTimeout(r, 600); });
            }

            var nextChevron = document.querySelector('.pagination-holder i.icon-chevron-right');
            var nextBtn = nextChevron ? nextChevron.closest('a') : null;

            var isLastPage = false;
            if (!nextBtn) {
                isLastPage = true;
            } else if (nextBtn.classList.contains('disabled') || nextBtn.closest('li')?.classList.contains('disabled')) {
                isLastPage = true;
            } else if (!nextBtn.href || nextBtn.getAttribute('href') === '#' || nextBtn.getAttribute('href').startsWith('javascript')) {
                isLastPage = true;
            }

            if (isLastPage) {
                hudEl.status.textContent = 'Reached Final Page!';
                hudEl.substatus.textContent = `All pages processed. Total: ${state.downloadedCount} downloaded.`;
                hudEl.badge.textContent = 'COMPLETED';
                hudEl.badge.style.color = '#3EE0A5';
                hudEl.badge.style.borderColor = '#3EE0A5';
                xtgClearBatchState();
                xtgIsRunning = false;
                return;
            }

            var nextUrl = nextBtn.href;
            hudEl.status.textContent = 'Page Finished. Loading Next Page...';
            hudEl.substatus.textContent = `Navigating to Page ${state.pageNumber + 1}...`;
            hudEl.badge.textContent = 'NEXT PAGE';
            hudEl.badge.style.color = '#F3C677';
            hudEl.badge.style.borderColor = '#F3C677';

            state.pageNumber++;
            xtgSaveBatchState(state);

            await new Promise(function (r) { setTimeout(r, 1500); });
            window.location.href = nextUrl;
        }
    }

    // ─────────────────────────────────────────────────
    // SECTION 11: 1-CLICK SINGLE BUTTONS (VIDEOS & IMAGES)
    // ─────────────────────────────────────────────────

    async function xtgHandleSingleVideoDownload(videoHref, cardTitle) {
        var modelName = xtgGetChannelOrModelName();
        var idMatch = videoHref.match(/\/video\/(\d+)\//);
        var videoId = idMatch ? idMatch[1] : 'video';

        var isReady = await xtgEnsureNeatReady();
        if (!isReady) return;

        xtgShowSingleDownloadToast('Resolving video stream...', 'Multi-part');

        try {
            var details = await xtgResolveVideoDetails(videoHref);
            var title = cardTitle || details.title || 'video';
            var filename = xtgBuildFilename(modelName, videoId, title);

            xtgShowSingleDownloadToast(filename, 'Multi-part');

            var headInfo = await xtgProbeHeadInfo(details.videoUrl);

            await xtgDispatchToNeat({
                url: details.videoUrl,
                filename: filename,
                title: title,
                category: 'media',
                origin: window.location.origin,
                referer: videoHref,
                contentLength: headInfo.contentLength || '',
                contentType: headInfo.contentType || 'video/mp4'
            });

            xtgCloseSingleToast('Added to KaivoFlow downloads', true);
        } catch (err) {
            console.error('[Kaivo XTG] Single download error:', err);
            xtgCloseSingleToast('Download failed: ' + (err.message || 'Error'), false);
        }
    }

    async function xtgHandleSingleImageDownload(imageSrcUrl, albumTitle, origId) {
        var isReady = await xtgEnsureNeatReady();
        if (!isReady) return;

        var albumMatch = location.pathname.match(/\/albums\/(\d+)\//);
        var albumId = albumMatch ? albumMatch[1] : '0';
        var filename = xtgBuildImageFilename(albumTitle || 'album', albumId, 1, origId);

        xtgShowSingleDownloadToast(filename, 'Multi-part');

        try {
            await xtgDispatchToNeat({
                url: imageSrcUrl,
                filename: filename,
                title: albumTitle,
                category: 'normal',
                origin: window.location.origin,
                referer: window.location.href
            });
            xtgCloseSingleToast('Added to KaivoFlow downloads', true);
        } catch (err) {
            console.error('[Kaivo XTG] Single image download error:', err);
            xtgCloseSingleToast('Download failed: ' + (err.message || 'Error'), false);
        }
    }

    function xtgInjectCardButtons() {
        // 1. Video Cards
        var videoCards = document.querySelectorAll('.item.thumb.thumb--videos');
        for (var i = 0; i < videoCards.length; i++) {
            var vCard = videoCards[i];
            if (vCard.querySelector('.ss_xtg_card_btn')) continue;

            var vAnchor = vCard.querySelector('a[href*="/video/"]');
            if (!vAnchor) continue;

            var imgHolder = vCard.querySelector('.img-holder') || vCard;
            if (getComputedStyle(imgHolder).position === 'static') {
                imgHolder.style.position = 'relative';
            }

            var btn = document.createElement('div');
            btn.className = 'ss_xtg_card_btn';
            btn.title = 'Download video directly with Kaivo (Turbo Speed)';
            btn.style.cssText = [
                'position: absolute',
                'top: 8px',
                'right: 8px',
                'z-index: 40',
                'width: 32px',
                'height: 32px',
                'border-radius: 50%',
                'background: linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%)',
                'display: flex',
                'align-items: center',
                'justify-content: center',
                'cursor: pointer',
                'box-shadow: 0 4px 12px rgba(9,8,14,0.4), 0 0 10px rgba(157,123,255,0.4)',
                'transition: transform 0.15s ease, box-shadow 0.15s ease',
                'user-select: none'
            ].join(';');

            btn.innerHTML = `
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#ffffff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                    <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                </svg>
            `;

            btn.onmouseenter = function () {
                this.style.transform = 'scale(1.15)';
                this.style.boxShadow = '0 6px 16px rgba(9,8,14,0.5), 0 0 16px rgba(157,123,255,0.7)';
            };
            btn.onmouseleave = function () {
                this.style.transform = 'scale(1)';
                this.style.boxShadow = '0 4px 12px rgba(9,8,14,0.4), 0 0 10px rgba(157,123,255,0.4)';
            };

            (function (targetAnchor, targetCard) {
                btn.onclick = function (e) {
                    e.preventDefault();
                    e.stopPropagation();
                    var titleEl = targetCard.querySelector('.thumb-spot__title') || targetAnchor;
                    var title = titleEl ? titleEl.innerText.trim() : '';
                    xtgHandleSingleVideoDownload(targetAnchor.href, title);
                };
            })(vAnchor, vCard);

            imgHolder.appendChild(btn);
        }

        // 2. Album Photo Items (.grid > .item or .item) - NO DUPLICATES
        var photoCards = document.querySelectorAll('.grid > .item, .item.thumb--photos');
        if (!photoCards.length) {
            photoCards = document.querySelectorAll('.grid .item:not(.grid-item)');
        }
        if (!photoCards.length) {
            photoCards = document.querySelectorAll('.grid .item');
        }

        for (var j = 0; j < photoCards.length; j++) {
            var pItem = photoCards[j];
            if (pItem.querySelector('.ss_xtg_img_dl_btn')) continue;

            var a = pItem.tagName === 'A' ? pItem : pItem.querySelector('a[href*="/get_image/"]');
            if (!a || !a.href || !a.href.includes('/get_image/')) continue;

            if (getComputedStyle(pItem).position === 'static') {
                pItem.style.position = 'relative';
            }

            var imgBtn = document.createElement('div');
            imgBtn.className = 'ss_xtg_img_dl_btn';
            imgBtn.title = 'Download full-resolution photo (Kaivo)';
            imgBtn.style.cssText = [
                'position: absolute',
                'top: 8px',
                'right: 8px',
                'z-index: 50',
                'width: 32px',
                'height: 32px',
                'border-radius: 50%',
                'background: linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%)',
                'display: flex',
                'align-items: center',
                'justify-content: center',
                'cursor: pointer',
                'box-shadow: 0 4px 12px rgba(9,8,14,0.5), 0 0 10px rgba(157,123,255,0.4)',
                'transition: transform 0.15s ease, box-shadow 0.15s ease',
                'user-select: none'
            ].join(';');

            imgBtn.innerHTML = `
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                    <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
                </svg>
            `;

            imgBtn.onmouseenter = function () {
                this.style.transform = 'scale(1.15)';
                this.style.boxShadow = '0 6px 16px rgba(9,8,14,0.6), 0 0 16px rgba(157,123,255,0.8)';
            };
            imgBtn.onmouseleave = function () {
                this.style.transform = 'scale(1)';
                this.style.boxShadow = '0 4px 12px rgba(9,8,14,0.5), 0 0 10px rgba(157,123,255,0.4)';
            };

            (function (targetA) {
                imgBtn.onclick = function (e) {
                    e.preventDefault();
                    e.stopPropagation();
                    var albumTitle = document.querySelector('h1.title')?.innerText.trim() || 'Album';
                    var origMatch = targetA.href.match(/\/(\d+)\.jpg/i);
                    var origId = origMatch ? origMatch[1] : '';
                    xtgHandleSingleImageDownload(targetA.href, albumTitle, origId);
                };
            })(a);

            pItem.appendChild(imgBtn);
        }
    }

    function xtgInjectProfileButton() {
        var existingBtn = document.querySelector('.ss_xtg_profile_btn');
        if (existingBtn) return;

        var headerContainer = document.querySelector('.heading .buttons.pull-right') ||
                              document.querySelector('.heading') ||
                              document.querySelector('.content-holder');
        if (!headerContainer) return;

        var btn = document.createElement('div');
        btn.className = 'ss_xtg_profile_btn';
        btn.style.cssText = [
            'cursor: pointer',
            'display: inline-flex',
            'align-items: center',
            'gap: 8px',
            'padding: 8px 18px',
            'background: linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%)',
            'color: #ffffff',
            'border-radius: 8px',
            'font-weight: 700',
            'font-size: 13px',
            'box-shadow: 0 4px 14px rgba(157,123,255,0.35)',
            'transition: transform 0.15s ease, box-shadow 0.15s ease',
            'user-select: none',
            'margin-left: 8px'
        ].join(';');

        btn.innerHTML = `
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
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

        btn.onclick = function (e) {
            e.preventDefault();
            e.stopPropagation();
            var modelName = xtgGetChannelOrModelName();
            var defaultFolder = 'xtg_' + xtgSanitize(modelName, 'channel');
            xtgShowConfigModal(`@${modelName} • Multi-Page Sequential Stream`, defaultFolder, false, xtgRunBatchEngine);
        };

        if (headerContainer.classList.contains('pull-right')) {
            headerContainer.insertBefore(btn, headerContainer.firstChild);
        } else {
            headerContainer.appendChild(btn);
        }
    }

    function xtgInjectAlbumButton() {
        if (!location.pathname.includes('/albums/')) return;
        if (document.querySelector('.ss_xtg_album_dl_all_btn')) return;

        var h1 = document.querySelector('h1.title');
        if (!h1) return;

        var btn = document.createElement('div');
        btn.className = 'ss_xtg_album_dl_all_btn';
        btn.style.cssText = [
            'cursor: pointer',
            'display: inline-flex',
            'align-items: center',
            'gap: 8px',
            'padding: 8px 18px',
            'background: linear-gradient(45deg, #F3C677 0%, #E3B07E 25%, #C99A9F 50%, #B08AD8 75%, #9D7BFF 100%)',
            'color: #ffffff',
            'border-radius: 8px',
            'font-weight: 700',
            'font-size: 13px',
            'box-shadow: 0 4px 14px rgba(157,123,255,0.35)',
            'transition: transform 0.15s ease, box-shadow 0.15s ease',
            'user-select: none',
            'margin-left: 16px',
            'vertical-align: middle'
        ].join(';');

        btn.innerHTML = `
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
            <span>Download All Photos</span>
        `;

        btn.onmouseenter = function () {
            btn.style.transform = 'translateY(-1px)';
            btn.style.boxShadow = '0 6px 18px rgba(157,123,255,0.5)';
        };
        btn.onmouseleave = function () {
            btn.style.transform = 'translateY(0)';
            btn.style.boxShadow = '0 4px 14px rgba(157,123,255,0.35)';
        };

        btn.onclick = function (e) {
            e.preventDefault();
            e.stopPropagation();
            var albumTitle = h1.innerText.trim();
            var defaultFolder = 'xtg_album_' + xtgSanitize(albumTitle, 'album');
            xtgShowConfigModal(albumTitle, defaultFolder, true, xtgRunAlbumBatchEngine);
        };

        h1.appendChild(btn);
    }

    function xtgInjectSinglePageButton() {
        if (!location.pathname.includes('/video/')) return;
        if (document.querySelector('.ss_xtg_video_page_dl_btn')) return;

        var targetContainer = document.querySelector('.info-bar__buttons') ||
                              document.querySelector('.info-bar') ||
                              document.querySelector('.headline');
        if (!targetContainer) return;

        var btn = document.createElement('a');
        btn.className = 'info-bar__button ss_xtg_video_page_dl_btn';
        btn.title = 'Download Video (Full HD) with Kaivo Turbo';
        btn.style.cssText = [
            'display: inline-flex',
            'align-items: center',
            'gap: 6px',
            'background: linear-gradient(45deg, #F3C677 0%, #C99A9F 60%, #9D7BFF 100%)',
            'color: #ffffff !important',
            'border-radius: 8px',
            'padding: 7px 14px',
            'font-weight: 700',
            'font-size: 13px',
            'text-decoration: none',
            'box-shadow: 0 4px 12px rgba(157,123,255,0.4)',
            'cursor: pointer',
            'transition: transform 0.15s ease',
            'margin-left: 6px'
        ].join(';');

        btn.innerHTML = `
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v13M5 14l7 7 7-7M3 21h18"/>
            </svg>
            <span>Download HD</span>
        `;

        btn.onmouseenter = function () { btn.style.transform = 'scale(1.05)'; };
        btn.onmouseleave = function () { btn.style.transform = 'scale(1)'; };

        btn.onclick = function (e) {
            e.preventDefault();
            e.stopPropagation();
            xtgHandleSingleVideoDownload(location.href, document.title);
        };

        targetContainer.insertBefore(btn, targetContainer.firstChild);
    }

    // ─────────────────────────────────────────────────
    // SECTION 12: AUTO-RESUME CHECK ON PAGE LOAD
    // ─────────────────────────────────────────────────

    async function xtgCheckAutoResume() {
        var state = xtgGetBatchState();
        if (state && state.isActive) {
            var modelName = xtgGetChannelOrModelName();
            var hudEl = xtgCreateHud(modelName, function onPauseToggle() {
                xtgIsPaused = !xtgIsPaused;
                if (xtgIsPaused) {
                    xtgPauseActiveDownload();
                } else {
                    xtgResumeActiveDownload();
                }
                if (hudEl && hudEl.btnPause) {
                    hudEl.btnPause.textContent = xtgIsPaused ? 'Resume' : 'Pause';
                    hudEl.btnPause.style.background = xtgIsPaused ? '#9D7BFF' : 'rgba(255,255,255,0.1)';
                    hudEl.badge.textContent = xtgIsPaused ? 'PAUSED' : 'STREAMING';
                    hudEl.badge.style.color = xtgIsPaused ? '#FFBE55' : '#9D7BFF';
                    hudEl.speedLbl.textContent = '0 MB/s';
                }
            }, function onStop() {
                xtgIsStopped = true;
                xtgClearBatchState();
                if (xtgHud) xtgHud.remove();
            });

            hudEl.status.textContent = 'Waiting for page load to settle...';
            hudEl.substatus.textContent = `@${modelName} • Page ${state.pageNumber} • Resuming Stream`;
            hudEl.badge.textContent = 'WAITING';
            hudEl.badge.style.color = '#FFBE55';
            hudEl.badge.style.borderColor = '#FFBE55';
            hudEl.scanned.textContent = state.scannedCount;
            hudEl.downloaded.textContent = state.downloadedCount;
            hudEl.skipped.textContent = state.skippedCount;

            // Wait 3 seconds for DOM, images, ads, and network to settle
            await new Promise(function (r) { setTimeout(r, 3000); });

            // Resume downloading on this page!
            xtgRunBatchEngine(state);
        }
    }

    // ─────────────────────────────────────────────────
    // SECTION 13: SCANNER & MUTATION OBSERVER
    // ─────────────────────────────────────────────────

    function xtgScan() {
        xtgInjectProfileButton();
        xtgInjectAlbumButton();
        xtgInjectCardButtons();
        xtgInjectSinglePageButton();
    }

    // Initial injection
    xtgScan();

    // Check for auto-resume across pagination
    xtgCheckAutoResume();

    // Observe DOM changes for dynamically loaded content
    var observer = new MutationObserver(function () {
        xtgScan();
    });

    try {
        observer.observe(document.body, { childList: true, subtree: true });
    } catch (e) {}

    // Expose for manual triggering or tests if needed
    window.xtgStartDownloadAll = function () {
        var modelName = xtgGetChannelOrModelName();
        var defaultFolder = 'xtg_' + xtgSanitize(modelName, 'channel');
        xtgShowConfigModal(`@${modelName} • Multi-Page Sequential Stream`, defaultFolder, false, xtgRunBatchEngine);
    };

    console.log('[Kaivo] X-TG Turbo Downloader Engine (Videos + Albums + Full Pause/Resume) initialized.');
})();
