package com.kaivoflow.feature.browser.engine

import org.json.JSONObject

/** Page scripts behind the developer tools. Each returns a string (often JSON) to the app. */
internal object DevScripts {

    /** Runs code typed in the console and returns its value as text (objects as pretty JSON). */
    fun run(code: String): String = """
        (function(){
          try {
            var r = (0, eval)(${JSONObject.quote(code)});
            if (r === undefined) return 'undefined';
            if (r === null) return 'null';
            if (typeof r === 'function') return String(r).slice(0, 2000);
            if (r instanceof Element) return r.outerHTML.slice(0, 4000);
            if (r instanceof NodeList || r instanceof HTMLCollection) return Array.prototype.map.call(r, function(e){ return e.outerHTML ? e.outerHTML.slice(0, 200) : String(e); }).join('\n').slice(0, 8000);
            if (typeof r === 'object') { try { return JSON.stringify(r, null, 2).slice(0, 20000); } catch(e) { return String(r); } }
            return String(r).slice(0, 20000);
          } catch(e) { return '⚠ ' + e; }
        })();
    """.trimIndent()

    const val PAGE_INFO = """(function(){
        var t = performance.timing || {}; var nav = performance.getEntriesByType ? performance.getEntriesByType('navigation')[0] : null;
        var res = performance.getEntriesByType ? performance.getEntriesByType('resource') : [];
        var bytes = 0; res.forEach(function(r){ bytes += r.transferSize || 0; }); if (nav) bytes += nav.transferSize || 0;
        function meta(n){ var m = document.querySelector('meta[name="' + n + '"],meta[property="' + n + '"]'); return m ? m.content : ''; }
        var ls = 0; try { ls = localStorage.length; } catch(e) {}
        return JSON.stringify({
          title: document.title, url: location.href, lang: document.documentElement.lang || '', charset: document.characterSet,
          description: meta('description') || meta('og:description'), generator: meta('generator'),
          load: nav ? Math.round(nav.loadEventEnd || nav.domComplete) : (t.loadEventEnd && t.navigationStart ? t.loadEventEnd - t.navigationStart : 0),
          dom: nav ? Math.round(nav.domContentLoadedEventEnd) : 0,
          requests: res.length + 1, bytes: bytes, nodes: document.getElementsByTagName('*').length,
          scripts: document.scripts.length, styles: document.styleSheets.length, images: document.images.length,
          links: document.links.length, forms: document.forms.length, iframes: document.querySelectorAll('iframe').length,
          videos: document.querySelectorAll('video').length, cookies: document.cookie ? document.cookie.split(';').length : 0, localStorage: ls,
          viewport: innerWidth + '×' + innerHeight + ' @' + devicePixelRatio + 'x', ua: navigator.userAgent
        });
    })();"""

    const val STORAGE_LIST = """(function(){
        function dump(s){ var out = []; try { for (var i = 0; i < s.length; i++) { var k = s.key(i); out.push([k, String(s.getItem(k)).slice(0, 1000)]); } } catch(e) {} return out; }
        var o = { local: [], session: [] }; try { o.local = dump(localStorage); } catch(e) {} try { o.session = dump(sessionStorage); } catch(e) {}
        return JSON.stringify(o);
    })();"""

    fun storageSet(session: Boolean, key: String, value: String) =
        "(function(){try{${if (session) "sessionStorage" else "localStorage"}.setItem(${JSONObject.quote(key)}, ${JSONObject.quote(value)});return 'ok'}catch(e){return ''+e}})();"

    fun storageDelete(session: Boolean, key: String) =
        "(function(){try{${if (session) "sessionStorage" else "localStorage"}.removeItem(${JSONObject.quote(key)});return 'ok'}catch(e){return ''+e}})();"

    const val DESIGN_MODE = "(function(){document.designMode = document.designMode === 'on' ? 'off' : 'on'; return document.designMode;})();"

    const val TOGGLE_CSS = """(function(){
        var off = !window.__kaivoCssOff; window.__kaivoCssOff = off;
        for (var i = 0; i < document.styleSheets.length; i++) { try { var s = document.styleSheets[i]; if (!s.ownerNode || !/^kaivo-/.test(s.ownerNode.id || '')) s.disabled = off; } catch(e) {} }
        return off ? 'off' : 'on';
    })();"""

    const val REVEAL_PASSWORDS = """(function(){
        var n = 0; document.querySelectorAll('input[type=password]').forEach(function(i){ i.type = 'text'; i.setAttribute('data-kaivo-pw', '1'); n++; });
        if (!n) document.querySelectorAll('input[data-kaivo-pw]').forEach(function(i){ i.type = 'password'; i.removeAttribute('data-kaivo-pw'); n--; });
        return String(n);
    })();"""

    /** Removes pop-overs, sticky bars and scroll locks that cover the page (cookie walls, "subscribe" boxes). */
    const val CLEAN_PAGE = """(function(){
        var n = 0, vw = innerWidth, vh = innerHeight;
        document.querySelectorAll('body *').forEach(function(e){
          var cs = getComputedStyle(e);
          if ((cs.position === 'fixed' || cs.position === 'sticky') && e.tagName !== 'VIDEO') {
            var r = e.getBoundingClientRect();
            if (r.width * r.height > vw * vh * 0.04 || parseInt(cs.zIndex || '0') > 100) { e.style.setProperty('display', 'none', 'important'); n++; }
          }
        });
        [document.documentElement, document.body].forEach(function(e){ if (e) { e.style.setProperty('overflow', 'auto', 'important'); e.style.setProperty('position', 'static', 'important'); } });
        document.querySelectorAll('[class*=blur],[style*=blur]').forEach(function(e){ if (!e.closest('img,video')) e.style.setProperty('filter', 'none', 'important'); });
        return String(n);
    })();"""

    /** Turns copy, right-click and text selection back on for pages that block them. */
    const val UNLOCK_PAGE = """(function(){
        ['copy','cut','paste','contextmenu','selectstart','dragstart','mousedown','keydown'].forEach(function(t){ document.addEventListener(t, function(e){ e.stopPropagation(); }, true); });
        var s = document.createElement('style'); s.id = 'kaivo-unlock'; s.textContent = '*{user-select:text!important;-webkit-user-select:text!important}'; (document.head || document.documentElement).appendChild(s);
        document.oncontextmenu = null; document.onselectstart = null; document.oncopy = null; if (document.body) { document.body.oncontextmenu = null; document.body.onselectstart = null; document.body.oncopy = null; }
        return 'ok';
    })();"""

    fun autoScroll(speed: Int) = if (speed <= 0) "(function(){clearInterval(window.__kaivoScroll);window.__kaivoScroll=null;return 'off'})();"
    else "(function(){clearInterval(window.__kaivoScroll);window.__kaivoScroll=setInterval(function(){window.scrollBy(0,$speed)},40);return 'on'})();"

    /** Pulls things out of the page: links, images, emails, phone numbers, or every table as CSV. */
    fun extract(kind: String): String = """
        (function(){
          var out = [];
          function uniq(a){ return a.filter(function(x, i){ return x && a.indexOf(x) === i; }); }
          var text = document.body ? document.body.innerText : '';
          ${when (kind) {
            "links" -> "out = uniq(Array.prototype.map.call(document.links, function(a){ return a.href; }));"
            "images" -> "out = uniq(Array.prototype.map.call(document.images, function(i){ return i.currentSrc || i.src; }));"
            "emails" -> "out = uniq((text.match(/[\\w.+-]+@[\\w-]+\\.[\\w.-]+/g) || []).concat(Array.prototype.filter.call(document.links, function(a){ return a.protocol === 'mailto:'; }).map(function(a){ return a.href.slice(7).split('?')[0]; })));"
            "phones" -> "out = uniq((text.match(/\\+?\\d[\\d\\s().-]{7,}\\d/g) || []).map(function(s){ return s.trim(); }).concat(Array.prototype.filter.call(document.links, function(a){ return a.protocol === 'tel:'; }).map(function(a){ return a.href.slice(4); })));"
            "tables" -> """document.querySelectorAll('table').forEach(function(t, n){
                out.push('# Table ' + (n + 1));
                t.querySelectorAll('tr').forEach(function(r){ out.push(Array.prototype.map.call(r.cells, function(c){ var v = c.innerText.replace(/"/g, '""').trim(); return /[",\n]/.test(v) ? '"' + v + '"' : v; }).join(',')); });
                out.push('');
              });"""
            else -> ""
          }}
          return out.join('\n');
        })();
    """.trimIndent()

    const val OUTER_HTML = "(function(){return '<!DOCTYPE html>\\n' + document.documentElement.outerHTML;})();"

    /** Loads Eruda (MIT-licensed mobile devtools: elements, console, network, resources, sources) into the page. */
    const val INSPECTOR = """(function(){
        if (window.eruda) { eruda.show(); return 'shown'; }
        var s = document.createElement('script'); s.src = 'https://cdn.jsdelivr.net/npm/eruda@3';
        s.onload = function(){ try { eruda.init(); eruda.show(); } catch(e) {} };
        s.onerror = function(){ alert('This site blocks outside scripts, so the full inspector cannot load here. The Console, Network and Storage tabs still work.'); };
        (document.head || document.documentElement).appendChild(s);
        return 'loading';
    })();"""
}
