package com.kaivoflow.feature.browser.engine

/**
 * Injected into every page. Reports media elements (video, audio, source, track) as they appear or start
 * playing, including ones added later by single-page apps. It only reports; deciding what is media and what
 * to show is done natively by MediaSniffer, so the page can never inject a decision.
 *
 * Also exposes a helper the browser calls to fetch a blob: URL and hand it back as base64 for saving.
 */
internal object SnifferScript {
    const val BRIDGE = "KaivoBridge"

    val SOURCE: String = """
        (function(){
          if (window.__kaivoSniff) return; window.__kaivoSniff = true;
          var B = window.$BRIDGE; if (!B) return;
          var seen = {};
          function abs(u){ try { return new URL(u, location.href).href; } catch(e) { return null; } }
          function report(u, tag){
            u = abs(u); if (!u || seen[u]) return;
            if (u.indexOf('http') !== 0) return;
            seen[u] = 1;
            try { B.onMedia(u, tag || '', document.title || ''); } catch(e) {}
          }
          function scan(root){
            try {
              root.querySelectorAll('video,audio,source,track').forEach(function(el){
                var tag = el.tagName.toLowerCase();
                // A <source> takes its kind from the player it sits in.
                if (tag === 'source' && el.parentElement) tag = el.parentElement.tagName.toLowerCase();
                if (el.src) report(el.src, tag);
                if (el.currentSrc) report(el.currentSrc, tag);
              });
            } catch(e) {}
          }
          scan(document);
          try {
            new MutationObserver(function(ms){
              ms.forEach(function(m){
                if (m.type === 'attributes') { if (m.target && m.target.src) report(m.target.src, (m.target.tagName||'').toLowerCase()); return; }
                m.addedNodes && m.addedNodes.forEach(function(n){
                  if (n.nodeType !== 1) return;
                  var t = n.tagName;
                  if ((t === 'VIDEO' || t === 'AUDIO' || t === 'SOURCE' || t === 'TRACK') && n.src) report(n.src, t.toLowerCase());
                  if (n.querySelectorAll) scan(n);
                });
              });
            }).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
          } catch(e) {}
          document.addEventListener('play', function(e){
            var t = e.target; if (t && (t.currentSrc || t.src)) report(t.currentSrc || t.src, 'play');
          }, true);
        })();
    """.trimIndent()

    /** Reads a blob: URL in the page and sends it to the bridge in base64. */
    fun blobFetch(url: String, fileName: String): String {
        val u = url.replace("\\", "\\\\").replace("'", "\\'")
        val n = fileName.replace("\\", "\\\\").replace("'", "\\'")
        return """
            (function(){
              fetch('$u').then(function(r){ return r.blob(); }).then(function(b){
                var fr = new FileReader();
                fr.onloadend = function(){ window.$BRIDGE.onBlob(fr.result, b.type || '', '$n'); };
                fr.readAsDataURL(b);
              }).catch(function(e){ window.$BRIDGE.onBlobError(String(e)); });
            })();
        """.trimIndent()
    }

    /** Forces text selection on pages that disable it. */
    const val FORCE_SELECT = "(function(){var s=document.createElement('style');s.innerHTML='*{-webkit-user-select:text!important;user-select:text!important}';document.head&&document.head.appendChild(s);document.oncontextmenu=null;document.onselectstart=null;})();"

    /** Blocks WebRTC peer connections so the real IP cannot leak through them. */
    const val BLOCK_WEBRTC = "(function(){try{window.RTCPeerConnection=undefined;window.webkitRTCPeerConnection=undefined;window.RTCDataChannel=undefined;}catch(e){}})();"
}
