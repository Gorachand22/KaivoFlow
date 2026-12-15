package com.kaivoflow.feature.browser.engine

import com.kaivoflow.core.browser.FingerprintApi
import org.json.JSONArray

/**
 * Page code for Shields, run at document start in every frame of a site: fingerprint "farbling", the procedural
 * cosmetic engine, and the "Block all cookies" shim. Scriptlets come from [com.kaivoflow.feature.browser.data.ShieldResources].
 */
internal object ShieldScripts {

    /**
     * Fingerprint protection the way Brave does it: details trackers read are answered with per-site noise. [seed]
     * is fixed for one site for the whole session, so a site sees stable values (and keeps working) while two sites
     * never see the same ones. Canvas and audio always get noise when protection is on; the rest follow [apis].
     */
    fun farbling(seed: Int, apis: Set<FingerprintApi>): String {
        fun on(a: FingerprintApi) = if (a in apis) "1" else "0"
        return """
(function(){
  if (window.__kaivoFarble) return; window.__kaivoFarble = 1;
  var SEED = ${seed} >>> 0;
  var ON = { dm:${on(FingerprintApi.DeviceMemory)}, font:${on(FingerprintApi.Font)}, hc:${on(FingerprintApi.HardwareConcurrency)},
    kb:${on(FingerprintApi.Keyboard)}, lang:${on(FingerprintApi.Language)}, md:${on(FingerprintApi.MediaDevices)}, pl:${on(FingerprintApi.Plugins)},
    scr:${on(FingerprintApi.Screen)}, ua:${on(FingerprintApi.UserAgent)}, gl:${on(FingerprintApi.WebGL)}, gpu:${on(FingerprintApi.WebGPU)} };
  // Deterministic noise: the same input on the same site always gives the same answer.
  function h(i){ var t = (SEED ^ Math.imul(i | 0, 0x9E3779B1)) >>> 0; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }
  // Every replaced function must still read as built in, also through Function.prototype.toString.call(fn): bot
  // checks (YouTube's and reCAPTCHA's BotGuard) look there, and a page that sees changed natives stops streaming.
  var NATIVE = new WeakMap(), fts = Function.prototype.toString;
  var mask = function toString(){ return fts.call(NATIVE.get(this) || this); };
  NATIVE.set(mask, fts);
  try { Object.defineProperty(Function.prototype, 'toString', { value: mask, writable: true, configurable: true, enumerable: false }); } catch(e) {}
  function same(w, orig){ try { Object.defineProperty(w, 'name', { value: orig.name, configurable: true }); Object.defineProperty(w, 'length', { value: orig.length, configurable: true }); } catch(e) {} NATIVE.set(w, orig); }
  function def(o, p, get){ try { if (!o) return; var od = Object.getOwnPropertyDescriptor(o, p); if (od && od.get) same(get, od.get); Object.defineProperty(o, p, { get: get, configurable: true, enumerable: od ? od.enumerable : true }); } catch(e) {} }
  function wrap(o, p, fn){ try { var orig = o && o[p]; if (typeof orig !== 'function') return; var w = fn(orig); same(w, orig); o[p] = w; } catch(e) {} }

  // Canvas: a few low bits change, at positions chosen by the site's seed (Brave's canvas farbling).
  function noisePixels(d){ var n = d.length >> 2; if (!n) return; var step = 37 + Math.floor(h(1) * 61); for (var i = Math.floor(h(2) * step); i < n; i += step) { var k = i * 4 + (i % 3); d[k] = d[k] ^ (h(i) < 0.5 ? 1 : 0); } }
  wrap(CanvasRenderingContext2D && CanvasRenderingContext2D.prototype, 'getImageData', function(o){ return function(){ var r = o.apply(this, arguments); try { noisePixels(r.data); } catch(e) {} return r; }; });
  function farbleCanvas(c){ try { if (!c.width || !c.height) return; var x = c.getContext('2d'); if (!x) return; var w = Math.min(c.width, 16), hh = Math.min(c.height, 16); var gid = CanvasRenderingContext2D.prototype.getImageData; var d = gid.call(x, 0, 0, w, hh); x.putImageData(d, 0, 0); } catch(e) {} }
  wrap(HTMLCanvasElement.prototype, 'toDataURL', function(o){ return function(){ farbleCanvas(this); return o.apply(this, arguments); }; });
  wrap(HTMLCanvasElement.prototype, 'toBlob', function(o){ return function(){ farbleCanvas(this); return o.apply(this, arguments); }; });
  // Audio: tiny, seeded changes to what an audio fingerprint reads back.
  if (window.AudioBuffer) wrap(AudioBuffer.prototype, 'getChannelData', function(o){ return function(){ var d = o.apply(this, arguments); try { if (!d.__kf) { for (var i = Math.floor(h(3) * 97); i < d.length; i += 97) d[i] = d[i] + (h(i) - 0.5) * 1e-7; d.__kf = 1; } } catch(e) {} return d; }; });
  if (window.AnalyserNode) wrap(AnalyserNode.prototype, 'getFloatFrequencyData', function(o){ return function(a){ o.apply(this, arguments); try { for (var i = 0; i < a.length; i += 7) a[i] = a[i] + (h(i) - 0.5) * 0.1; } catch(e) {} }; });

  if (ON.hc) { var real = navigator.hardwareConcurrency || 4; var hc = 2 + Math.floor(h(4) * Math.max(1, real - 1)); def(Navigator.prototype, 'hardwareConcurrency', function(){ return hc; }); }
  if (ON.dm) { var dm = [2, 4, 8][Math.floor(h(5) * 3)]; def(Navigator.prototype, 'deviceMemory', function(){ return dm; }); }
  if (ON.lang) { var l1 = navigator.language; def(Navigator.prototype, 'languages', function(){ return Object.freeze([l1]); }); }
  if (ON.kb && navigator.keyboard) wrap(Object.getPrototypeOf(navigator.keyboard), 'getLayoutMap', function(){ return function(){ return Promise.resolve(new Map()); }; });
  if (ON.scr) {
    // The screen is reported as no bigger than the window: the exact panel size stays private. Real values are
    // read first (before the page sets its viewport the window can be 980px wide, wider than the phone).
    var sp = Screen.prototype, d = function(p){ var g = Object.getOwnPropertyDescriptor(sp, p); return g && g.get; };
    var rw = d('width'), rh = d('height'), aw = d('availWidth'), ah = d('availHeight');
    if (rw && rh) {
      def(sp, 'width', function(){ return Math.min(rw.call(this), window.innerWidth || 1e5); });
      def(sp, 'height', function(){ return Math.min(rh.call(this), window.innerHeight || 1e5); });
      if (aw) def(sp, 'availWidth', function(){ return Math.min(aw.call(this), window.innerWidth || 1e5); });
      if (ah) def(sp, 'availHeight', function(){ return Math.min(ah.call(this), window.innerHeight || 1e5); });
      def(sp, 'availLeft', function(){ return 0; }); def(sp, 'availTop', function(){ return 0; });
    }
  }
  if (ON.pl) {
    var names = ['Chrome PDF Viewer', 'Chromium PDF Viewer', 'Microsoft Edge PDF Viewer', 'WebKit built-in PDF'];
    var count = Math.floor(h(6) * 3);
    var fake = []; for (var p = 0; p < count; p++) { var nm = names[Math.floor(h(10 + p) * names.length)] + ' ' + Math.floor(h(20 + p) * 1e6).toString(36); fake.push({ name: nm, filename: nm.toLowerCase().replace(/ /g, '-') + '.so', description: 'Portable Document Format', length: 0 }); }
    fake.item = function(i){ return fake[i] || null; }; fake.namedItem = function(n){ return fake.filter(function(x){ return x.name === n; })[0] || null; }; fake.refresh = function(){};
    def(Navigator.prototype, 'plugins', function(){ return fake; });
  }
  if (ON.ua) {
    var ua = navigator.userAgent.replace(/\(Linux; Android [^)]*\)/, '(Linux; Android 10; K)').replace(/Chrome\/(\d+)[\d.]*/, 'Chrome/$1.0.0.0');
    var av = navigator.appVersion.replace(/\(Linux; Android [^)]*\)/, '(Linux; Android 10; K)').replace(/Chrome\/(\d+)[\d.]*/, 'Chrome/$1.0.0.0');
    def(Navigator.prototype, 'userAgent', function(){ return ua; }); def(Navigator.prototype, 'appVersion', function(){ return av; });
    if (window.NavigatorUAData) wrap(NavigatorUAData.prototype, 'getHighEntropyValues', function(o){ return function(){ return o.apply(this, arguments).then(function(v){
      try { v = Object.assign({}, v); if ('model' in v) v.model = ''; if ('platformVersion' in v) v.platformVersion = '10.0.0';
        if (v.fullVersionList) v.fullVersionList = v.fullVersionList.map(function(b){ return { brand: b.brand, version: String(b.version).split('.')[0] + '.0.0.0' }; });
        if ('uaFullVersion' in v) v.uaFullVersion = String(v.uaFullVersion).split('.')[0] + '.0.0.0'; } catch(e) {}
      return v; }); }; });
  }
  if (ON.md && navigator.mediaDevices) wrap(navigator.mediaDevices, 'enumerateDevices', function(o){ return function(){ return o.apply(this, arguments).then(function(list){
    try { var out = list.map(function(d, i){ var id = d.deviceId ? (Math.floor(h(100 + i) * 1e16).toString(16) + Math.floor(h(200 + i) * 1e16).toString(16)) : ''; return { deviceId: id, groupId: d.groupId ? Math.floor(h(300 + i) * 1e16).toString(16) : '', kind: d.kind, label: d.label, toJSON: function(){ return { deviceId: this.deviceId, groupId: this.groupId, kind: this.kind, label: this.label }; } }; });
      for (var i = out.length - 1; i > 0; i--) { var j = Math.floor(h(400 + i) * (i + 1)); var t = out[i]; out[i] = out[j]; out[j] = t; } return out; } catch(e) { return list; } }); }; });
  if (ON.gl) {
    function gl(proto){ if (!proto) return;
      wrap(proto, 'getParameter', function(o){ return function(p){ if (p === 37445) return 'Google Inc.'; if (p === 37446) return 'ANGLE (Generic GPU)'; return o.apply(this, arguments); }; });
      wrap(proto, 'readPixels', function(o){ return function(){ o.apply(this, arguments); try { var px = arguments[6]; if (px && px.length) noisePixels(px); } catch(e) {} }; });
    }
    gl(window.WebGLRenderingContext && WebGLRenderingContext.prototype); gl(window.WebGL2RenderingContext && WebGL2RenderingContext.prototype);
  }
  if (ON.gpu && navigator.gpu) wrap(Object.getPrototypeOf(navigator.gpu), 'requestAdapter', function(o){ return function(){ return o.apply(this, arguments).then(function(a){
    if (!a) return a; try { var blank = { vendor: '', architecture: '', device: '', description: '' }; def(a, 'info', function(){ return blank; }); a.requestAdapterInfo = function(){ return Promise.resolve(blank); }; } catch(e) {} return a; }); }; });
  if (ON.font) {
    var base = /^(serif|sans-serif|monospace|cursive|fantasy|system-ui|roboto|noto|droid|arial|helvetica|times|times new roman|courier|courier new|georgia|verdana)$/i;
    if (document.fonts && document.fonts.check) wrap(Object.getPrototypeOf(document.fonts), 'check', function(o){ return function(spec){
      try { var fams = String(spec).replace(/^.*?\d+(px|pt|em|rem|%)\s*(\/\s*\S+\s*)?/, '').split(','); for (var i = 0; i < fams.length; i++) { var f = fams[i].trim().replace(/^['"]|['"]$/g, ''); if (f && !base.test(f)) return false; } } catch(e) {}
      return o.apply(this, arguments); }; });
    wrap(CanvasRenderingContext2D.prototype, 'measureText', function(o){ return function(t){ var m = o.apply(this, arguments); try { var w = m.width; var n = (h(String(t).length + 7) - 0.5) * 0.004 * (w || 1); def(m, 'width', function(){ return w + n; }); } catch(e) {} return m; }; });
  }
})();
""".trimIndent()
    }

    /**
     * Procedural cosmetic engine: runs the site's procedural rules (`:has-text`, `:upward`, `:matches-css`,
     * `:remove()`…) now and again whenever the page changes, hiding (or removing) what they match.
     */
    fun procedural(selectors: List<String>): String {
        if (selectors.isEmpty()) return ""
        return "(function(RULES){\n$PROCEDURAL_ENGINE\n})(${JSONArray(selectors)});"
    }

    private const val PROCEDURAL_ENGINE = """
  if (window.__kaivoProc) return; window.__kaivoProc = 1;
  var OPS = ['has-text','-abp-contains','contains','has','-abp-has','upward','nth-ancestor','matches-css','matches-css-before','matches-css-after',
    'min-text-length','matches-attr','matches-path','matches-media','xpath','not','remove','remove-attr','remove-class','style','watch-attr','others','shadow','matches-prop'];
  function toRe(arg){ var m = /^\/(.+)\/([imsu]*)$/.exec(arg); if (m) { try { return new RegExp(m[1], m[2]); } catch(e) { return null; } }
    return { test: function(s){ return s.indexOf(arg) !== -1; } }; }
  function unq(a){ a = a.trim(); if ((a[0] === '"' || a[0] === "'") && a[a.length - 1] === a[0]) return a.slice(1, -1); return a; }
  // Splits "div.card:has-text(Ad) > span:upward(2)" into a CSS start and a chain of operations.
  function parse(sel){
    var steps = [], i = 0, css = '', depth = 0, q = null;
    function flushCss(){ if (css.trim()) steps.push({ op: 'css', arg: css }); css = ''; }
    while (i < sel.length) {
      var c = sel[i];
      if (q) { css += c; if (c === q && sel[i - 1] !== '\\') q = null; i++; continue; }
      if (c === '"' || c === "'") { q = c; css += c; i++; continue; }
      if (c === '[' || c === '(') depth++; if (c === ']' || c === ')') depth--;
      if (c === ':' && depth === 0) {
        var name = null;
        for (var k = 0; k < OPS.length; k++) { var o = OPS[k]; if (sel.substr(i + 1, o.length + 1) === o + '(') { if (!name || o.length > name.length) name = o; } }
        if (name && (name !== 'has' && name !== 'not' || /:(has-text|-abp-|contains|upward|nth-ancestor|matches-|min-text|xpath|remove|style|others|shadow|watch-attr)/.test(sel.slice(i)))) {
          var start = i + name.length + 2, d = 1, j = start, qq = null;
          while (j < sel.length && d > 0) { var cj = sel[j]; if (qq) { if (cj === qq && sel[j - 1] !== '\\') qq = null; } else if (cj === '"' || cj === "'") qq = cj; else if (cj === '(') d++; else if (cj === ')') d--; j++; }
          flushCss(); steps.push({ op: name, arg: sel.slice(start, j - 1) }); i = j; continue;
        }
      }
      css += c; i++;
    }
    flushCss();
    return steps;
  }
  function textOf(e){ return e.textContent || ''; }
  function run(steps, roots){
    var els = roots;
    for (var s = 0; s < steps.length; s++) {
      var st = steps[s], out = [], a = st.arg;
      if (st.op === 'remove' || st.op === 'remove-attr' || st.op === 'remove-class' || st.op === 'style' || st.op === 'watch-attr' || st.op === 'others' || st.op === 'shadow' || st.op === 'matches-prop') { if (st.op !== 'watch-attr') els.__action = st; continue; }
      for (var n = 0; n < els.length; n++) {
        var e = els[n];
        try {
          switch (st.op) {
            case 'css': var list = (e === document) ? document.querySelectorAll(a) : e.querySelectorAll(/^\s*:scope/.test(a) ? a : ':scope ' + a); for (var x = 0; x < list.length; x++) out.push(list[x]); break;
            case 'has-text': case '-abp-contains': case 'contains': var re = st.re || (st.re = toRe(unq(a))); if (re && re.test(textOf(e))) out.push(e); break;
            case 'min-text-length': if (textOf(e).length >= parseInt(a, 10)) out.push(e); break;
            case 'has': case '-abp-has': var sub = st.sub || (st.sub = parse(a.trim().replace(/^>/, ':scope >'))); if (run(sub, [e]).length) out.push(e); break;
            case 'not': var ns = st.sub || (st.sub = parse(a)); if (!run(ns, [e]).length) out.push(e); break;
            case 'upward': case 'nth-ancestor': var p = e; if (/^\d+$/.test(a.trim())) { var k = parseInt(a, 10); while (p && k-- > 0) p = p.parentElement; } else { p = e.parentElement && e.parentElement.closest(a); } if (p && p !== document.documentElement) out.push(p); break;
            case 'matches-css': case 'matches-css-before': case 'matches-css-after':
              var pe = st.op === 'matches-css' ? null : (st.op === 'matches-css-before' ? '::before' : '::after');
              var prop = a.slice(0, a.indexOf(':')).trim(), val = a.slice(a.indexOf(':') + 1).trim();
              var rv = st.re || (st.re = toRe(val)); if (rv && rv.test(getComputedStyle(e, pe).getPropertyValue(prop))) out.push(e); break;
            case 'matches-attr': var parts = a.split('='), an = unq(parts[0] || ''), av = parts.length > 1 ? unq(parts.slice(1).join('=')) : null;
              var rn = toRe(an); for (var ai = 0; ai < e.attributes.length; ai++) { var at = e.attributes[ai]; if (rn && rn.test(at.name) && (av === null || toRe(av).test(at.value))) { out.push(e); break; } } break;
            case 'matches-path': var rp = toRe(unq(a)); if (rp && rp.test(location.pathname + location.search)) out.push(e); break;
            case 'matches-media': if (matchMedia(a).matches) out.push(e); break;
            case 'xpath': var r = document.evaluate(a, e, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null); for (var xi = 0; xi < r.snapshotLength; xi++) if (r.snapshotItem(xi).nodeType === 1) out.push(r.snapshotItem(xi)); break;
          }
        } catch(err) {}
      }
      out.__action = els.__action; els = out;
    }
    return els;
  }
  var compiled = []; for (var r = 0; r < RULES.length; r++) { try { var st = parse(RULES[r]); if (st.length) compiled.push(st); } catch(e) {} }
  function apply(){
    for (var c = 0; c < compiled.length; c++) {
      var found; try { found = run(compiled[c], [document]); } catch(e) { continue; }
      var act = found.__action;
      for (var f = 0; f < found.length; f++) {
        var el = found[f];
        try {
          if (!act) { el.style.setProperty('display', 'none', 'important'); }
          else if (act.op === 'remove') el.remove();
          else if (act.op === 'remove-attr') el.removeAttribute(unq(act.arg));
          else if (act.op === 'remove-class') el.classList.remove(unq(act.arg));
          else if (act.op === 'style') act.arg.split(';').forEach(function(d){ var i = d.indexOf(':'); if (i > 0) el.style.setProperty(d.slice(0, i).trim(), d.slice(i + 1).replace('!important', '').trim(), 'important'); });
        } catch(e) {}
      }
    }
  }
  var pending = false;
  function schedule(){ if (pending) return; pending = true; setTimeout(function(){ pending = false; apply(); }, 120); }
  function start(){ apply(); try { new MutationObserver(schedule).observe(document.documentElement, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ['class', 'style', 'id'] }); } catch(e) {} }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
"""

    /**
     * "Block all cookies" on a site: the page can neither read nor set cookies, and its storage lasts only as long
     * as the page (an in-memory stand-in), so nothing it saves survives. Cookies its server sets are removed natively.
     */
    const val BLOCK_ALL_COOKIES = """
(function(){
  if (window.__kaivoNoCookies) return; window.__kaivoNoCookies = 1;
  try { Object.defineProperty(Document.prototype, 'cookie', { get: function(){ return ''; }, set: function(){}, configurable: true }); } catch(e) {}
  function mem(){ var d = {}; return { getItem: function(k){ k = String(k); return Object.prototype.hasOwnProperty.call(d, k) ? d[k] : null; }, setItem: function(k, v){ d[String(k)] = String(v); },
    removeItem: function(k){ delete d[String(k)]; }, clear: function(){ d = {}; }, key: function(i){ return Object.keys(d)[i] || null; }, get length(){ return Object.keys(d).length; } }; }
  try { var ls = mem(), ss = mem(); Object.defineProperty(window, 'localStorage', { get: function(){ return ls; }, configurable: true }); Object.defineProperty(window, 'sessionStorage', { get: function(){ return ss; }, configurable: true }); } catch(e) {}
  try { if (window.cookieStore) Object.defineProperty(window, 'cookieStore', { get: function(){ return undefined; }, configurable: true }); } catch(e) {}
})();
"""

    /** De-AMP: an AMP page that names its publisher's own page (rel=canonical) is swapped for that page. */
    const val DE_AMP = """
(function(){
  if (window !== window.top || window.__kaivoDeAmp) return; window.__kaivoDeAmp = 1;
  function check(){
    try {
      var h = document.documentElement; if (!h || !(h.hasAttribute('amp') || h.hasAttribute('\u26a1'))) return;
      var l = document.querySelector('head > link[rel="canonical"]'); if (!l || !l.href) return;
      var c = new URL(l.href, location.href); if (c.protocol.indexOf('http') !== 0 || c.href === location.href) return;
      var key = '__kaivoDeAmp:' + location.href; if (sessionStorage.getItem(key)) return; sessionStorage.setItem(key, '1');
      location.replace(c.href);
    } catch(e) {}
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', check, { once: true }); else check();
})();
"""
}
