package com.kaivoflow.feature.browser.engine

import org.json.JSONObject

/**
 * Page scripts for sign-ins, privacy and media. Like the others, they only report and restyle: the app decides.
 *
 * The sign-in script reports the name and password a person submitted so the app can offer to save them. It
 * never reads saved passwords; filling is a separate script the app runs only after the person taps "Fill".
 */
internal object PrivacyScripts {
    private const val B = SnifferScript.BRIDGE

    val LOGIN_WATCH: String = """
        (function(){
          if (window.__kaivoLogin) return; window.__kaivoLogin = true;
          var B = window.$B; if (!B || !B.onLogin) return;
          function userBefore(p, root){
            var inputs = Array.prototype.slice.call((p.form || root || document).querySelectorAll('input'));
            for (var j = inputs.indexOf(p) - 1; j >= 0; j--) {
              var t = (inputs[j].type || 'text').toLowerCase();
              if ((t === 'text' || t === 'email' || t === 'tel') && inputs[j].value) return inputs[j].value;
            }
            var u = document.querySelector('input[autocomplete=username],input[type=email],input[name*=user i],input[name*=login i]');
            return u && u.value ? u.value : '';
          }
          function grab(root){
            var list = (root || document).querySelectorAll('input[type=password]');
            var p = null; for (var i = 0; i < list.length; i++) { if (list[i].value) { p = list[i]; break; } }
            if (!p) return;
            var now = Date.now(); if (window.__kaivoLoginT && now - window.__kaivoLoginT < 1500) return; window.__kaivoLoginT = now;
            try { B.onLogin(userBefore(p, root), p.value); } catch(e) {}
          }
          document.addEventListener('submit', function(e){ grab(e.target); }, true);
          document.addEventListener('click', function(e){
            var b = e.target && e.target.closest ? e.target.closest('button,input[type=submit],[role=button],a') : null;
            if (!b) return;
            var f = b.form || (b.closest && b.closest('form'));
            if (f && f.querySelector('input[type=password]')) setTimeout(function(){ grab(f); }, 0);
            else if (!f && document.querySelector('input[type=password]')) setTimeout(function(){ grab(null); }, 0);
          }, true);
          document.addEventListener('keydown', function(e){ if (e.key === 'Enter' && e.target && e.target.type === 'password') grab(e.target.form); }, true);
          if (window.top !== window) return;
          var told = false;
          function check(){ if (!told && document.querySelector('input[type=password]')) { told = true; try { B.onLoginForm(); } catch(e) {} } return told; }
          document.addEventListener('DOMContentLoaded', function(){ if (!check()) { var n = 0; var t = setInterval(function(){ if (check() || ++n > 12) clearInterval(t); }, 1000); } });
        })();
    """.trimIndent()

    /** Fills [username] and [password] into the page's sign-in form. Values are JSON-quoted, never spliced raw. */
    fun fill(username: String, password: String, submit: Boolean = false): String = """
        (function(u, p, go){
          var pw = document.querySelector('input[type=password]');
          var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
          function set(el, v){ el.focus(); setter.call(el, v); el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true })); }
          var user = null;
          var scope = pw ? (pw.form || document) : document;
          var inputs = Array.prototype.slice.call(scope.querySelectorAll('input'));
          for (var j = (pw ? inputs.indexOf(pw) : inputs.length) - 1; j >= 0; j--) {
            var t = (inputs[j].type || 'text').toLowerCase();
            if ((t === 'text' || t === 'email' || t === 'tel') && inputs[j].offsetParent !== null) { user = inputs[j]; break; }
          }
          if (!user) user = document.querySelector('input[autocomplete=username],input[type=email]');
          if (user && u) set(user, u);
          if (pw) set(pw, p);
          // One-tap sign in: press the form's own button (frameworks listen to the click), else submit the form.
          if (go && (pw || user)) setTimeout(function(){
            var f = (pw || user).form;
            var b = (f || document).querySelector('button[type=submit],input[type=submit],button:not([type])');
            if (b) b.click(); else if (f) { if (f.requestSubmit) f.requestSubmit(); else f.submit(); }
          }, 350);
          return pw ? 'filled' : (user ? 'user' : 'none');
        })(${JSONObject.quote(username)}, ${JSONObject.quote(password)}, $submit);
    """.trimIndent()

    /** Puts a generated password into every new-password field (sign-up forms). */
    fun fillNewPassword(password: String): String = """
        (function(p){
          var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
          var n = 0;
          document.querySelectorAll('input[type=password]').forEach(function(el){ setter.call(el, p); el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true })); n++; });
          return n;
        })(${JSONObject.quote(password)});
    """.trimIndent()

    /** Adds noise to canvas, audio and WebGL read-outs and hides hardware details trackers use to recognise a phone. */
    val ANTI_FINGERPRINT: String = """
        (function(){
          try {
            var step = 3 + Math.floor(Math.random() * 7);
            var gid = CanvasRenderingContext2D.prototype.getImageData;
            CanvasRenderingContext2D.prototype.getImageData = function(){ var r = gid.apply(this, arguments); for (var i = 0; i < r.data.length; i += 4 * step) r.data[i] ^= 1; return r; };
            function noisy(c){ try { var x = c.getContext('2d'); if (!x || !c.width || !c.height) return; var w = Math.min(c.width, 8), h = Math.min(c.height, 8); var d = gid.call(x, 0, 0, w, h); for (var i = 0; i < d.data.length; i += 4 * step) d.data[i] ^= 1; x.putImageData(d, 0, 0); } catch(e) {} }
            var tdu = HTMLCanvasElement.prototype.toDataURL; HTMLCanvasElement.prototype.toDataURL = function(){ noisy(this); return tdu.apply(this, arguments); };
            var tb = HTMLCanvasElement.prototype.toBlob; HTMLCanvasElement.prototype.toBlob = function(){ noisy(this); return tb.apply(this, arguments); };
            function gl(proto){ if (!proto) return; var gp = proto.getParameter; proto.getParameter = function(p){ if (p === 37445) return 'Google Inc.'; if (p === 37446) return 'ANGLE (Generic GPU)'; return gp.apply(this, arguments); }; }
            gl(window.WebGLRenderingContext && WebGLRenderingContext.prototype); gl(window.WebGL2RenderingContext && WebGL2RenderingContext.prototype);
            if (window.AudioBuffer) { var gcd = AudioBuffer.prototype.getChannelData; AudioBuffer.prototype.getChannelData = function(){ var d = gcd.apply(this, arguments); for (var i = 0; i < d.length; i += 400) d[i] += 1e-7; return d; }; }
            Object.defineProperty(Navigator.prototype, 'hardwareConcurrency', { get: function(){ return 4; } });
            Object.defineProperty(Navigator.prototype, 'deviceMemory', { get: function(){ return 4; } });
            if (navigator.getBattery) navigator.getBattery = undefined;
          } catch(e) {}
        })();
    """.trimIndent()

    /** Keeps pages believing they are on screen, so videos and music keep playing when the app is in the background. */
    val KEEP_VISIBLE: String = """
        (function(){
          try {
            Object.defineProperty(document, 'hidden', { get: function(){ return false; }, configurable: true });
            Object.defineProperty(document, 'visibilityState', { get: function(){ return 'visible'; }, configurable: true });
            Object.defineProperty(document, 'webkitVisibilityState', { get: function(){ return 'visible'; }, configurable: true });
            document.addEventListener('visibilitychange', function(e){ e.stopImmediatePropagation(); }, true);
            document.addEventListener('webkitvisibilitychange', function(e){ e.stopImmediatePropagation(); }, true);
            window.addEventListener('pagehide', function(e){ e.stopImmediatePropagation(); }, true);
            var B = window.$B;
            if (B && B.onPlayback) {
              document.addEventListener('play', function(){ try { B.onPlayback(true, document.title); } catch(x) {} }, true);
              document.addEventListener('pause', function(){
                setTimeout(function(){
                  var any = Array.prototype.some.call(document.querySelectorAll('video,audio'), function(m){ return !m.paused; });
                  if (!any) try { B.onPlayback(false, document.title); } catch(x) {}
                }, 400);
              }, true);
            }
          } catch(e) {}
        })();
    """.trimIndent()

    /** What is playing: JSON {playing, title, video, w, h}. */
    const val MEDIA_STATE = """(function(){
        var all = Array.prototype.slice.call(document.querySelectorAll('video,audio'));
        var m = all.filter(function(x){ return !x.paused && !x.ended; })[0];
        var v = all.filter(function(x){ return x.tagName === 'VIDEO'; }).sort(function(a, b){ return (b.videoWidth * b.videoHeight) - (a.videoWidth * a.videoHeight); })[0];
        return JSON.stringify({ playing: !!m, title: document.title, video: !!v, w: v ? v.videoWidth : 0, h: v ? v.videoHeight : 0, mediaVideo: !!(m && m.tagName === 'VIDEO') });
    })();"""

    const val PAUSE_ALL = "document.querySelectorAll('video,audio').forEach(function(m){ if (!m.paused) m.pause(); });"

    /** Play/pause/seek the main media element, for notification, headset and picture-in-picture buttons. */
    fun media(command: String): String = """
        (function(){
          var all = Array.prototype.slice.call(document.querySelectorAll('video,audio'));
          var m = all.filter(function(x){ return !x.paused; })[0] || window.__kaivoLastMedia || all[0];
          if (!m) return '';
          window.__kaivoLastMedia = m;
          ${when (command) {
            "play" -> "m.play();"
            "pause" -> "m.pause();"
            "toggle" -> "if (m.paused) m.play(); else m.pause();"
            "back" -> "m.currentTime = Math.max(0, m.currentTime - 10);"
            "forward" -> "m.currentTime = m.currentTime + 10;"
            else -> ""
          }}
          return m.paused ? 'paused' : 'playing';
        })();
    """.trimIndent()

    /**
     * Lifts the page's main video into a black layer over the whole page, for picture-in-picture outside the
     * full-screen player. The video element is moved (not copied), so it keeps playing; a marker remembers where
     * it came from.
     */
    const val VIDEO_FILL_ON = """(function(){
        if (document.getElementById('kaivo-pip-layer')) return 'ok';
        var v = Array.prototype.slice.call(document.querySelectorAll('video')).sort(function(a, b){ return (b.paused ? 0 : 1) - (a.paused ? 0 : 1) || (b.videoWidth * b.videoHeight) - (a.videoWidth * a.videoHeight); })[0];
        if (!v) return 'none';
        var mark = document.createComment('kaivo-pip'); v.parentNode.insertBefore(mark, v);
        window.__kaivoPip = { v: v, mark: mark, style: v.getAttribute('style') };
        var layer = document.createElement('div'); layer.id = 'kaivo-pip-layer';
        layer.style.cssText = 'position:fixed;left:0;top:0;width:100vw;height:100vh;z-index:2147483647;background:#000;display:flex;align-items:center;justify-content:center';
        document.documentElement.appendChild(layer);
        layer.appendChild(v);
        v.setAttribute('data-kaivo-shown', '1');
        v.style.cssText = 'width:100%!important;height:100%!important;max-width:none!important;max-height:none!important;object-fit:contain!important;filter:none!important;margin:0!important';
        document.documentElement.style.overflow = 'hidden';
        if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function(){}); }
        return 'ok';
    })();"""

    const val VIDEO_FILL_OFF = """(function(){
        var s = window.__kaivoPip; var layer = document.getElementById('kaivo-pip-layer');
        if (s && s.mark && s.mark.parentNode) { s.mark.parentNode.insertBefore(s.v, s.mark); s.mark.remove(); if (s.style == null) s.v.removeAttribute('style'); else s.v.setAttribute('style', s.style); }
        if (layer) layer.remove();
        document.documentElement.style.overflow = '';
        window.__kaivoPip = null;
    })();"""
}
