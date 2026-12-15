package com.kaivoflow.feature.browser.engine

import android.webkit.WebView
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.feature.browser.download.Http
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * YouTube extras, run only on YouTube pages:
 *  - SponsorBlock: community-marked sponsor / self-promotion / "subscribe" reminders are skipped (and drawn on the
 *    progress bar). The lookup sends only the first 4 hex characters of the video id's SHA-256 (k-anonymity).
 *  - Return YouTube Dislike: the dislike count is shown next to the dislike button again.
 * The page asks through the bridge; the app fetches (so the site's CSP never blocks it) and hands the answer back.
 */
internal object MediaScripts {
    val YOUTUBE_ORIGINS = setOf("https://*.youtube.com", "https://youtube.com")
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")

    fun isYouTube(host: String?): Boolean = host != null && (host == "youtube.com" || host.endsWith(".youtube.com"))

    fun youtube(s: BrowserSettings): String? {
        if (!s.sponsorBlock && !s.showDislikes) return null
        val skip = JSONArray(if (s.sponsorBlock) s.sponsorCategories.toList() else emptyList<String>()).toString()
        return """
        (function(){
          if (window.__kaivoYt) return;
          var SKIP = $skip, DISLIKES = ${s.showDislikes};
          var B = window.${SnifferScript.BRIDGE};
          if (!B || !B.ytData) return;
          var state = { id: null, segs: [], skipped: {}, dislikes: null };
          var COLORS = { sponsor:'#00d400', selfpromo:'#ffff00', interaction:'#cc00ff', intro:'#00ffff', outro:'#0202ed', preview:'#008fd6', music_offtopic:'#ff9900', filler:'#7300FF' };
          var NAMES = { sponsor:'sponsor', selfpromo:'self-promotion', interaction:'subscribe reminder', intro:'intro', outro:'end cards', preview:'preview', music_offtopic:'non-music part', filler:'filler' };
          function videoId(){
            var m = location.pathname.match(/^\/(?:shorts|live|embed)\/([A-Za-z0-9_-]{11})/);
            if (m) return m[1];
            if (location.pathname === '/watch') return new URLSearchParams(location.search).get('v');
            return null;
          }
          function fmt(n){ return n >= 1e6 ? (n/1e6).toFixed(n >= 1e7 ? 0 : 1) + 'M' : n >= 1e3 ? (n/1e3).toFixed(n >= 1e4 ? 0 : 1) + 'K' : String(n); }
          window.__kaivoYt = function(kind, id, json){
            if (id !== state.id) return;
            try { var data = JSON.parse(json); } catch(e) { return; }
            if (kind === 'segments') { state.segs = data; markers(); }
            if (kind === 'votes') { state.dislikes = data.dislikes; dislikes(); }
          };
          function player(){ return document.querySelector('video.html5-main-video') || document.querySelector('#player video, video'); }
          function markers(){
            var bar = document.querySelector('.ytp-progress-bar, .ytm-progress-bar, .YtProgressBarLineHost, ytm-progress-bar');
            var v = player(); if (!bar || !v || !v.duration) return;
            var old = bar.querySelector('.kaivo-sb'); if (old) old.remove();
            if (!state.segs.length) return;
            var box = document.createElement('div'); box.className = 'kaivo-sb';
            box.style.cssText = 'position:absolute;left:0;right:0;top:0;bottom:0;pointer-events:none;z-index:40';
            state.segs.forEach(function(s){
              var d = document.createElement('div');
              d.style.cssText = 'position:absolute;top:0;bottom:0;opacity:.8;background:' + (COLORS[s.category] || '#0f0') +
                ';left:' + (s.start / v.duration * 100) + '%;width:' + Math.max(0.3, (s.end - s.start) / v.duration * 100) + '%';
              box.appendChild(d);
            });
            if (getComputedStyle(bar).position === 'static') bar.style.position = 'relative';
            bar.appendChild(box);
          }
          function dislikes(){
            if (!DISLIKES || state.dislikes == null) return;
            var btn = document.querySelector('dislike-button-view-model button, #segmented-dislike-button button, ytm-segmented-like-dislike-button-renderer button[aria-label*="islike"], button[aria-label^="Dislike"]');
            if (!btn) return;
            var tag = btn.querySelector('.kaivo-dislikes');
            var text = fmt(state.dislikes);
            if (tag) { if (tag.textContent !== text) tag.textContent = text; return; }
            tag = document.createElement('span'); tag.className = 'kaivo-dislikes'; tag.textContent = text;
            tag.style.cssText = 'margin-left:6px;font-size:14px;font-weight:500;white-space:nowrap';
            btn.appendChild(tag);
            if (btn.style.width) btn.style.width = 'auto';
          }
          function tick(){
            var v = player(); if (!v || !state.segs.length || v.paused) return;
            var t = v.currentTime;
            for (var i = 0; i < state.segs.length; i++) {
              var s = state.segs[i];
              if (t >= s.start && t < s.end - 0.35 && !state.skipped[s.uuid]) {
                state.skipped[s.uuid] = true;
                v.currentTime = s.end;
                try { B.extToast('Skipped ' + (NAMES[s.category] || s.category)); } catch(e) {}
                return;
              }
            }
          }
          function check(){
            var id = videoId();
            if (id !== state.id) {
              state = { id: id, segs: [], skipped: {}, dislikes: null };
              var old = document.querySelector('.kaivo-sb'); if (old) old.remove();
              document.querySelectorAll('.kaivo-dislikes').forEach(function(e){ e.remove(); });
              if (id) { if (SKIP.length) B.ytData('segments', id); if (DISLIKES) B.ytData('votes', id); }
            }
            if (id) { if (state.segs.length && !document.querySelector('.kaivo-sb')) markers(); dislikes(); }
          }
          setInterval(check, 1000);
          document.addEventListener('timeupdate', tick, true);
          document.addEventListener('loadedmetadata', function(){ setTimeout(markers, 300); }, true);
        })();
        """.trimIndent()
    }

    /** Fetches what the YouTube script asked for and hands it back to [view] (blocking: call off the main thread). */
    fun answer(view: WebView, kind: String, id: String, categories: Set<String>, post: (Runnable) -> Unit) {
        if (!VIDEO_ID.matches(id)) return
        val json = runCatching {
            when (kind) {
                "segments" -> segments(id, categories)
                "votes" -> votes(id)
                else -> null
            }
        }.getOrNull() ?: return
        val js = "window.__kaivoYt && window.__kaivoYt(${JSONObject.quote(kind)}, ${JSONObject.quote(id)}, ${JSONObject.quote(json)});"
        post { if (isYouTube(android.net.Uri.parse(view.url ?: "").host)) view.evaluateJavascript(js, null) }
    }

    private fun get(url: String): String? =
        Http.client.newCall(Request.Builder().url(url).header("User-Agent", "KaivoBrowser").build()).execute().use { r ->
            when {
                r.code == 404 -> "[]"
                r.isSuccessful -> r.body?.string()
                else -> null
            }
        }

    private fun segments(id: String, categories: Set<String>): String? {
        if (categories.isEmpty()) return "[]"
        val prefix = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)
        val cats = android.net.Uri.encode(JSONArray(categories.toList()).toString())
        val body = get("https://sponsor.ajay.app/api/skipSegments/$prefix?categories=$cats&actionTypes=%5B%22skip%22%5D") ?: return null
        val out = JSONArray()
        val all = JSONArray(body)
        for (i in 0 until all.length()) {
            val video = all.optJSONObject(i) ?: continue
            if (video.optString("videoID") != id) continue
            val segs = video.optJSONArray("segments") ?: continue
            for (j in 0 until segs.length()) {
                val s = segs.optJSONObject(j) ?: continue
                val range = s.optJSONArray("segment") ?: continue
                out.put(JSONObject().put("start", range.optDouble(0)).put("end", range.optDouble(1)).put("category", s.optString("category")).put("uuid", s.optString("UUID")))
            }
        }
        return out.toString()
    }

    private fun votes(id: String): String? {
        val o = JSONObject(get("https://returnyoutubedislikeapi.com/votes?videoId=$id") ?: return null)
        if (!o.has("dislikes")) return null
        return JSONObject().put("dislikes", o.optLong("dislikes")).put("likes", o.optLong("likes")).toString()
    }
}
