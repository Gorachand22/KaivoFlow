package com.kaivoflow.feature.browser.engine

import com.kaivoflow.core.browser.MediaMask

/**
 * Scripts the browser runs inside pages. They only report and restyle; every decision (is it media, is it an
 * ad, what to hide) is made natively. Strings are passed through JSON.stringify-safe escaping.
 */
internal object PageScripts {
    private const val B = SnifferScript.BRIDGE

    /**
     * Runs at document start on every page: asks the app for this site's ad-hiding CSS and media-mask CSS
     * (a synchronous bridge call returns them), injects both, and wires tap-to-reveal for masked media.
     */
    val BOOTSTRAP: String = """
        (function(){
          if (window.__kaivoBoot) return; window.__kaivoBoot = true;
          var B = window.$B; if (!B) return;
          function addStyle(id, css){
            if (!css) return;
            var s = document.getElementById(id);
            if (!s) { s = document.createElement('style'); s.id = id; (document.head || document.documentElement).appendChild(s); }
            s.textContent = css;
          }
          window.__kaivoStyle = addStyle;
          try { addStyle('kaivo-cosmetic', B.cosmeticCss(location.hostname)); } catch(e) {}
          var mask = '';
          try { mask = B.maskCss(location.hostname); } catch(e) {}
          if (mask) {
            addStyle('kaivo-mask', mask);
            // Players built from web components (Reddit, YouTube embeds…) keep their <video> inside a shadow root,
            // where page CSS cannot reach: every shadow root gets its own copy of the mask, and its own reveal-on-play.
            var shadowCss = mask.split('html:not(.${MediaMask.OFF_CLASS}) ').join('');
            window.__kaivoShadows = [];
            function maskShadow(root){
              try {
                var st = document.createElement('style'); st.className = 'kaivo-mask-shadow'; st.textContent = shadowCss;
                st.disabled = document.documentElement.classList.contains('${MediaMask.OFF_CLASS}');
                root.appendChild(st); window.__kaivoShadows.push(st);
                root.addEventListener('play', function(e){ var v = e.target; if (v && v.setAttribute) v.setAttribute('${MediaMask.REVEALED_ATTR}', '1'); }, true);
              } catch(e) {}
            }
            var origAttach = Element.prototype.attachShadow;
            Element.prototype.attachShadow = function(){ var r = origAttach.apply(this, arguments); maskShadow(r); return r; };
            // First tap on a masked image or video reveals it instead of following the link.
            document.addEventListener('click', function(e){
              if (document.documentElement.classList.contains('${MediaMask.OFF_CLASS}')) return;
              // A video player (often a web component) plays on the first tap and is revealed at the same time.
              var host = e.target;
              if (host && host.shadowRoot) { var hv = host.shadowRoot.querySelector('video'); if (hv) { hv.setAttribute('${MediaMask.REVEALED_ATTR}', '1'); return; } }
              if (host && host.closest && host.closest('video')) { host.closest('video').setAttribute('${MediaMask.REVEALED_ATTR}', '1'); return; }
              var path = e.composedPath ? e.composedPath() : [];
              for (var q = 0; q < path.length && q < 12; q++) { var pn = path[q]; if (pn && pn.shadowRoot) { var pv = pn.shadowRoot.querySelector('video'); if (pv) { pv.setAttribute('${MediaMask.REVEALED_ATTR}', '1'); return; } } }
              for (var p = 0; p < path.length && p < 8; p++) {
                var n = path[p];
                if (n && (n.tagName === 'VIDEO' || n.tagName === 'IMG') && !n.hasAttribute('${MediaMask.REVEALED_ATTR}')) {
                  n.setAttribute('${MediaMask.REVEALED_ATTR}', '1');
                  if (n.tagName === 'IMG') { e.preventDefault(); e.stopPropagation(); }
                  return;
                }
              }
              var el = e.target;
              for (var i = 0; el && i < 4; i++, el = el.parentElement) {
                var t = el.tagName;
                if ((t === 'IMG' || t === 'VIDEO' || t === 'PICTURE' || t === 'CANVAS' || el.hasAttribute && el.hasAttribute('data-kaivo-bg')) && !el.hasAttribute('${MediaMask.REVEALED_ATTR}')) {
                  el.setAttribute('${MediaMask.REVEALED_ATTR}', '1');
                  var inner = el.querySelectorAll ? el.querySelectorAll('img,video') : [];
                  for (var j = 0; j < inner.length; j++) inner[j].setAttribute('${MediaMask.REVEALED_ATTR}', '1');
                  e.preventDefault(); e.stopPropagation(); return;
                }
              }
            }, true);
            // Pressing play on a video means "show it": the player's own controls do not send page clicks.
            document.addEventListener('play', function(e){
              var v = e.target; if (v && v.setAttribute) v.setAttribute('${MediaMask.REVEALED_ATTR}', '1');
            }, true);
            // Background images: tag elements that show one so the mask covers them too.
            var tagBg = function(root){
              try {
                var els = (root || document).querySelectorAll('div,a,span,section,figure,li');
                for (var i = 0; i < els.length && i < 1500; i++) {
                  var el = els[i];
                  if (el.hasAttribute('data-kaivo-bg')) continue;
                  var bg = el.style.backgroundImage || getComputedStyle(el).backgroundImage;
                  if (bg && bg.indexOf('url(') >= 0 && el.offsetWidth > 40 && el.offsetHeight > 40) el.setAttribute('data-kaivo-bg', '1');
                }
              } catch(e) {}
            };
            document.addEventListener('DOMContentLoaded', function(){ tagBg(); setTimeout(tagBg, 1500); });
            try { new MutationObserver(function(){ clearTimeout(window.__kaivoBgT); window.__kaivoBgT = setTimeout(tagBg, 600); }).observe(document.documentElement, { childList: true, subtree: true }); } catch(e) {}
          }
        })();
    """.trimIndent()

    fun setMask(on: Boolean): String =
        "document.documentElement.classList.${if (on) "remove" else "add"}('${MediaMask.OFF_CLASS}');" +
            "(window.__kaivoShadows||[]).forEach(function(s){s.disabled=${!on};});"

    /**
     * What is under the finger at (x, y) in CSS pixels: link, link text, image, video and a CSS selector
     * for "Hide element". Returns JSON.
     */
    fun hitTest(x: Float, y: Float): String = """
        (function(){
          var el = document.elementFromPoint($x, $y); if (!el) return '{}';
          var r = { tag: el.tagName };
          function abs(u){ try { return new URL(u, location.href).href; } catch(e) { return null; } }
          for (var n = el; n && n !== document; n = n.parentElement) {
            if (!r.link && n.tagName === 'A' && n.href) { r.link = n.href; r.text = (n.innerText || n.title || '').trim().slice(0, 300); }
            if (!r.video && n.tagName === 'VIDEO') { r.video = n.currentSrc || n.src || (n.querySelector('source') && n.querySelector('source').src) || null; r.hasVideo = true; }
            if (!r.img && n.tagName === 'IMG') r.img = n.currentSrc || n.src;
            if (!r.img && !r.video) {
              var bg = getComputedStyle(n).backgroundImage;
              var m = bg && bg.match(/url\(["']?([^"')]+)["']?\)/); if (m) r.img = abs(m[1]);
            }
          }
          if (!r.video) { var v = el.querySelector && el.querySelector('video'); if (v) { r.video = v.currentSrc || v.src; r.hasVideo = true; } }
          if (!r.img) { var i = el.querySelector && el.querySelector('img'); if (i) r.img = i.currentSrc || i.src; }
          r.masked = !!(el.closest && el.closest('img,video,[data-kaivo-bg]') && !document.documentElement.classList.contains('${MediaMask.OFF_CLASS}'));
          function sel(n){
            if (!n || n === document.body) return 'body';
            if (n.id && /^[A-Za-z][\w-]*$/.test(n.id)) return '#' + n.id;
            var s = n.tagName.toLowerCase();
            var cls = (typeof n.className === 'string' ? n.className : '').trim().split(/\s+/).filter(function(c){ return /^[A-Za-z][\w-]*$/.test(c) && c.indexOf('kaivo') < 0; }).slice(0, 2);
            if (cls.length) s += '.' + cls.join('.');
            var p = n.parentElement;
            if (p && !cls.length) { var same = Array.prototype.filter.call(p.children, function(c){ return c.tagName === n.tagName; }); if (same.length > 1) s += ':nth-of-type(' + (same.indexOf(n) + 1) + ')'; }
            return s;
          }
          var chain = []; var cur = el;
          for (var k = 0; cur && k < 5 && cur !== document.body; k++, cur = cur.parentElement) {
            var path = sel(cur); var up = cur.parentElement;
            if (path[0] !== '#' && up && up !== document.body) path = sel(up) + ' > ' + path;
            chain.push({ sel: path, w: cur.offsetWidth, h: cur.offsetHeight, tag: cur.tagName.toLowerCase() });
          }
          r.chain = chain;
          window.__kaivoLastHit = el;
          return JSON.stringify(r);
        })();
    """.trimIndent()

    fun hideSelector(selector: String): String {
        val s = selector.replace("\\", "\\\\").replace("'", "\\'")
        return "(function(){try{document.querySelectorAll('$s').forEach(function(e){e.style.setProperty('display','none','important');});}catch(e){}})();"
    }

    fun revealAt(): String =
        "(function(){var e=window.__kaivoLastHit;for(var i=0;e&&i<4;i++,e=e.parentElement){e.setAttribute('${MediaMask.REVEALED_ATTR}','1');}" +
            "if(window.__kaivoLastHit&&window.__kaivoLastHit.querySelectorAll){window.__kaivoLastHit.querySelectorAll('img,video').forEach(function(x){x.setAttribute('${MediaMask.REVEALED_ATTR}','1');});}})();"

    /** Every link, image and media URL on the page, for "Grab files from this page". JSON array of [url, tag]. */
    val GRAB_ALL: String = """
        (function(){
          var out = {}; function add(u, t){ try { u = new URL(u, location.href).href; if (u.indexOf('http') === 0 && u.length < 4096) out[u] = t; } catch(e) {} }
          document.querySelectorAll('a[href]').forEach(function(a){ add(a.href, 'a'); });
          document.querySelectorAll('img').forEach(function(i){ add(i.currentSrc || i.src, 'img'); });
          document.querySelectorAll('video,audio,source,track').forEach(function(m){ var t = m.tagName === 'SOURCE' && m.parentElement ? m.parentElement.tagName.toLowerCase() : m.tagName.toLowerCase(); add(m.currentSrc || m.src, t); });
          return JSON.stringify(Object.keys(out).map(function(k){ return [k, out[k]]; }));
        })();
    """.trimIndent()

    /** Readable article extraction for reader mode: the block with the most paragraph text wins. */
    val READER_EXTRACT: String = """
        (function(){
          function score(n){ var t = 0; n.querySelectorAll('p').forEach(function(p){ t += (p.innerText || '').length; }); return t; }
          var best = document.querySelector('article'), bestScore = best ? score(best) : 0;
          document.querySelectorAll('main, [role=main], .post, .article, .entry-content, .content, #content, section, div').forEach(function(n){
            var s = score(n); if (s > bestScore * 1.2) { best = n; bestScore = s; }
          });
          if (!best) best = document.body;
          var parts = [];
          best.querySelectorAll('h1,h2,h3,h4,p,li,blockquote,pre,img,figure figcaption').forEach(function(n){
            var tag = n.tagName.toLowerCase();
            if (tag === 'img') { var src = n.currentSrc || n.src; if (src && n.naturalWidth > 120) parts.push({ t: 'img', v: src }); return; }
            var text = (n.innerText || '').trim(); if (text.length < 2) return;
            if (tag === 'li' && n.closest('nav,footer,header')) return;
            parts.push({ t: tag, v: text });
          });
          var og = document.querySelector('meta[property="og:image"]');
          return JSON.stringify({ title: document.title, site: location.hostname, image: og ? og.content : null, parts: parts.slice(0, 1500) });
        })();
    """.trimIndent()

    const val PAGE_TEXT = "(function(){return (document.body && document.body.innerText || '').slice(0, 200000);})();"

    /** Control the playing (or full-screen) video. */
    fun video(command: String): String = """
        (function(){
          var v = document.fullscreenElement && (document.fullscreenElement.tagName === 'VIDEO' ? document.fullscreenElement : document.fullscreenElement.querySelector('video'));
          if (!v) { var all = Array.prototype.slice.call(document.querySelectorAll('video')); v = all.filter(function(x){ return !x.paused; })[0] || all[0]; }
          if (!v) return '';
          $command
          return JSON.stringify({ src: v.currentSrc || v.src, rate: v.playbackRate, loop: v.loop, muted: v.muted, t: v.currentTime, d: v.duration, fit: v.style.objectFit || 'contain', paused: v.paused });
        })();
    """.trimIndent()
}
