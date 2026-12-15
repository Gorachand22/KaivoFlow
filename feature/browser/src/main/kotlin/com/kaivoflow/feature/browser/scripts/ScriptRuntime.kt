package com.kaivoflow.feature.browser.scripts

import com.kaivoflow.core.browser.SiteScript
import com.kaivoflow.feature.browser.engine.SnifferScript
import org.json.JSONObject

/**
 * The JavaScript side of site scripts.
 *
 * [HOST] is set up once per page. It gives each script its own `chrome` object (runtime messaging, ports,
 * storage, getURL) that behaves like a Chrome extension's content-script API, so extension scripts run as they
 * are, plus a small `Kaivo` helper API for new scripts. Downloads, storage and toasts go to the app through the
 * bridge; the app answers through `__kaivoExtHost.dispatch`.
 */
internal object ScriptRuntime {
    private const val B = SnifferScript.BRIDGE

    val HOST: String = """
        (function(){
          if (window.__kaivoExtHost) return;
          var B = window.$B;
          var ports = {}, listeners = {}, seq = 0, hooked = false;
          function send(id, pid, name, msg){ try { B.extPort(id, pid, name, JSON.stringify(msg || {})); } catch(e) {} }

          function makePort(id, name){
            var pid = 'p' + (++seq) + '_' + id;
            var msgL = [], discL = [];
            var port = {
              name: name, sender: { id: 'kaivo-' + id },
              postMessage: function(m){
                if (m && (m.action === 'DOWNLOAD_FILE' || m.action === 'DOWNLOAD_WITH_NEAT') && /^(blob|data):/.test(m.url || '')) return saveBlob(id, pid, m);
                send(id, pid, name, m);
              },
              disconnect: function(){ send(id, pid, name, { action: '__DISCONNECT' }); delete ports[pid]; },
              onMessage: { addListener: function(f){ msgL.push(f); }, removeListener: function(f){ var i = msgL.indexOf(f); if (i >= 0) msgL.splice(i, 1); }, hasListener: function(f){ return msgL.indexOf(f) >= 0; } },
              onDisconnect: { addListener: function(f){ discL.push(f); }, removeListener: function(f){ var i = discL.indexOf(f); if (i >= 0) discL.splice(i, 1); } }
            };
            ports[pid] = { port: port, msgL: msgL };
            return port;
          }

          // Files made inside the page (blob:/data:) are read here and handed over in one piece.
          function saveBlob(id, pid, m){
            fetch(m.url).then(function(r){ return r.blob(); }).then(function(b){
              var fr = new FileReader();
              fr.onload = function(){ try { B.extBlob(id, pid, m.filename || 'file', m.folder || '', String(fr.result), m.rid || ''); } catch(e) {} };
              fr.readAsDataURL(b);
            }).catch(function(e){ dispatch(pid, JSON.stringify({ type: 'ERROR', filename: m.filename, rid: m.rid, error: String(e) })); });
          }

          function dispatch(pid, json){
            var p = ports[pid]; if (!p) return;
            var msg; try { msg = JSON.parse(json); } catch(e) { return; }
            p.msgL.slice().forEach(function(f){ try { f(msg, p.port); } catch(e) { console.error(e); } });
          }

          function hookTokens(){
            if (hooked) return; hooked = true;
            function report(v){ if (v && /^Bearer /i.test(v)) { var t = v.replace(/^Bearer /i, '').trim(); if (t.length > 50) window.postMessage({ type: 'OMNISAVER_TOKEN_CAPTURED', token: t }, '*'); } }
            var of = window.fetch;
            window.fetch = function(url, options){
              try { var h = (options && options.headers) || {}; report(h.get ? h.get('authorization') : (h['Authorization'] || h['authorization'])); } catch(e) {}
              return of.apply(this, arguments);
            };
            var sh = XMLHttpRequest.prototype.setRequestHeader;
            XMLHttpRequest.prototype.setRequestHeader = function(k, v){ try { if (String(k).toLowerCase() === 'authorization') report(v); } catch(e) {} return sh.apply(this, arguments); };
          }

          function chromeFor(id, storeJson){
            var store = {}; try { store = JSON.parse(storeJson || '{}'); } catch(e) {}
            function save(){ try { B.extStorageSet(id, JSON.stringify(store)); } catch(e) {} }
            function done(cb, v){ if (cb) setTimeout(function(){ cb(v); }, 0); return Promise.resolve(v); }
            var area = {
              get: function(keys, cb){
                var out = {};
                if (typeof keys === 'function') { cb = keys; keys = null; }
                if (keys == null) out = JSON.parse(JSON.stringify(store));
                else if (typeof keys === 'string') { if (keys in store) out[keys] = store[keys]; }
                else if (Array.isArray(keys)) keys.forEach(function(k){ if (k in store) out[k] = store[k]; });
                else Object.keys(keys).forEach(function(k){ out[k] = (k in store) ? store[k] : keys[k]; });
                return done(cb, out);
              },
              set: function(obj, cb){ Object.keys(obj || {}).forEach(function(k){ store[k] = obj[k]; }); save(); return done(cb); },
              remove: function(keys, cb){ [].concat(keys).forEach(function(k){ delete store[k]; }); save(); return done(cb); },
              clear: function(cb){ store = {}; save(); return done(cb); }
            };
            var onMsg = listeners[id] = listeners[id] || [];
            function handle(msg){
              msg = msg || {};
              if (msg.type === 'SAVE_BEARER_TOKEN' && msg.token) { store.x_bearer_token = msg.token; save(); return { success: true, message: 'Bearer token saved' }; }
              if (msg.type === 'INJECT_FETCH_HOOK') { hookTokens(); return { success: true }; }
              return { success: true };
            }
            var ev = { addListener: function(){}, removeListener: function(){}, hasListener: function(){ return false; } };
            return {
              runtime: {
                id: 'kaivo-' + id, lastError: undefined,
                getURL: function(p){ try { return B.extAsset(id, String(p)); } catch(e) { return ''; } },
                getManifest: function(){ return { name: id, version: '1.0', manifest_version: 3 }; },
                sendMessage: function(a, b, c){
                  var msg = a, cb = (typeof b === 'function') ? b : c;
                  if (a === null || typeof a === 'string') { msg = b; cb = (typeof c === 'function') ? c : null; }
                  return done(cb, handle(msg));
                },
                connect: function(info){ return makePort(id, (info && info.name) || 'port'); },
                onMessage: { addListener: function(f){ onMsg.push(f); }, removeListener: function(f){ var i = onMsg.indexOf(f); if (i >= 0) onMsg.splice(i, 1); }, hasListener: function(f){ return onMsg.indexOf(f) >= 0; } },
                onConnect: ev, onInstalled: ev, reload: function(){ location.reload(); }
              },
              storage: { local: area, sync: area, session: area, onChanged: ev },
              i18n: { getMessage: function(){ return ''; }, getUILanguage: function(){ return navigator.language; } },
              extension: { getURL: function(p){ try { return B.extAsset(id, String(p)); } catch(e) { return ''; } } }
            };
          }

          function kaivoFor(id, chromeObj, scriptName, parallel){
            var port = makePort(id, 'kaivo'), pending = {};
            port.onMessage.addListener(function(m){
              var p = m && m.rid && pending[m.rid]; if (!p) return;
              if (m.type === 'PROGRESS') { if (p.prog) p.prog(m); return; }
              delete pending[m.rid];
              if (m.type === 'COMPLETE' || m.type === 'FETCHED') p.res(m.type === 'FETCHED' ? m.text : m);
              else p.rej(new Error(m.error || m.type));
            });
            function call(msg, onProgress){ var rid = 'r' + (++seq); msg.rid = rid; return new Promise(function(res, rej){ pending[rid] = { res: res, rej: rej, prog: onProgress }; port.postMessage(msg); }); }
            var K = {
              download: function(url, name, folder, onProgress){
                var abs = new URL(url, location.href).href;
                return call({ action: 'DOWNLOAD_FILE', url: abs, filename: name || abs.split('?')[0].split('/').pop() || 'file', folder: folder || '' }, onProgress);
              },
              downloadAll: async function(items, folder, onEach){
                var ok = 0, done = 0, pool = K.pool();
                for (var i = 0; i < items.length; i++) {
                  var it = typeof items[i] === 'string' ? { url: items[i] } : items[i];
                  await pool.add(function(it){ return function(){
                    return K.download(it.url, it.name, folder).then(function(){ ok++; }, function(e){ console.warn('[Kaivo] failed', it.url, e); })
                      .then(function(){ done++; if (onEach) try { onEach(done, items.length, it); } catch(e) {} });
                  }; }(it));
                }
                await pool.drain();
                return ok;
              },
              /**
               * Joins the progress of files downloading at the same time into one figure for a progress bar:
               * `g.set(name, p)` on each update, `g.done(name)` when a file ends; `update(bytes, total, speed, percent, label)`.
               */
              progressGroup: function(update){
                var files = {};
                function emit(){
                  var b = 0, t = 0, s = 0, names = Object.keys(files);
                  names.forEach(function(k){ var p = files[k]; b += p.bytesReceived || 0; t += p.totalBytes || 0; s += p.speed || 0; });
                  if (names.length) try { update(b, t, s, t > 0 ? b * 100 / t : 0, names.length > 1 ? names.length + ' files downloading' : names[0]); } catch(e) {}
                }
                return {
                  set: function(name, p){ files[name] = p || {}; emit(); },
                  done: function(name){ delete files[name]; emit(); },
                  get count(){ return Object.keys(files).length; }
                };
              },
              /** How many files a script hands the engine at once: one; the engine splits each file over many connections. */
              parallel: parallel,
              /**
               * A download queue: `await pool.add(job)` waits for a free slot (one by default, so files go one after
               * another) and `await pool.drain()` waits for the last one. Pass a limit for more at once.
               */
              pool: function(limit){
                limit = Math.max(1, limit || parallel || 3);
                var running = 0, waiting = [], all = [];
                function next(){ while (waiting.length && running < limit) { running++; waiting.shift()(); } }
                function drain(){ var n = all.length; return Promise.all(all).then(function(){ return all.length > n ? drain() : null; }); }
                return {
                  add: function(job){
                    var started = new Promise(function(r){ waiting.push(r); next(); });
                    all.push(started.then(function(){ return job(); }).catch(function(e){ console.warn('[Kaivo] job failed', e); })
                      .then(function(){ running--; next(); }));
                    return started;
                  },
                  drain: drain,
                  get active(){ return running; },
                  get waiting(){ return waiting.length; }
                };
              },
              fetchText: function(url){ return call({ action: 'FETCH', url: new URL(url, location.href).href }); },
              toast: function(t){ try { B.extToast(String(t)); } catch(e) {} },
              storage: {
                get: function(k){ return chromeObj.storage.local.get(k).then(function(o){ return o[k]; }); },
                set: function(k, v){ var o = {}; o[k] = v; return chromeObj.storage.local.set(o); }
              },
              button: function(label, onClick){
                var bar = document.getElementById('kaivo-script-bar');
                if (!bar) {
                  bar = document.createElement('div'); bar.id = 'kaivo-script-bar';
                  bar.style.cssText = 'position:fixed;right:12px;bottom:84px;z-index:2147483646;display:flex;flex-direction:column;gap:8px;align-items:flex-end';
                  (document.body || document.documentElement).appendChild(bar);
                }
                var b = document.createElement('button'); b.textContent = label;
                b.style.cssText = 'font:600 14px system-ui,sans-serif;color:#111;background:linear-gradient(135deg,#f3c978,#e8a94b);border:0;border-radius:22px;padding:11px 18px;box-shadow:0 6px 20px rgba(0,0,0,.35);transition:transform .15s';
                b.onclick = function(){ b.style.transform = 'scale(.94)'; setTimeout(function(){ b.style.transform = ''; }, 150); try { onClick(); } catch(e) { console.error(e); } };
                bar.appendChild(b); return b;
              },
              name: scriptName
            };
            return K;
          }

          window.__kaivoExtHost = {
            loaded: {}, chromeFor: chromeFor, kaivoFor: kaivoFor, dispatch: dispatch,
            /** Sends a message to every script's chrome.runtime.onMessage, like the extension's toolbar button does. */
            broadcast: function(json){
              var msg; try { msg = JSON.parse(json); } catch(e) { return 0; }
              var n = 0;
              Object.keys(listeners).forEach(function(id){ listeners[id].slice().forEach(function(f){ try { f(msg, { id: 'kaivo' }, function(){}); n++; } catch(e) { console.error(e); } }); });
              return n;
            },
            style: function(id, css){ if (!css) return; var s = document.createElement('style'); s.id = 'kaivo-ext-' + id; s.textContent = css; (document.head || document.documentElement).appendChild(s); }
          };
        })();
    """.trimIndent()

    /** One script ready to run: its CSS, then all its JS files joined in one scope with its own `chrome` and `Kaivo`. */
    fun injection(s: SiteScript, code: String, css: String, storage: String, parallel: Int): String = buildString {
        append(HOST).append('\n')
        append("(function(){var H=window.__kaivoExtHost; if(!H||H.loaded[").append(JSONObject.quote(s.id)).append("]) return; H.loaded[").append(JSONObject.quote(s.id)).append("]=true;\n")
        append("H.style(").append(JSONObject.quote(s.id)).append(',').append(JSONObject.quote(css)).append(");\n")
        append("var __c=H.chromeFor(").append(JSONObject.quote(s.id)).append(',').append(JSONObject.quote(storage)).append(");\n")
        append("var __k=H.kaivoFor(").append(JSONObject.quote(s.id)).append(",__c,").append(JSONObject.quote(s.name)).append(',').append(parallel).append(");\n")
        append("try{(function(chrome, browser, Kaivo){\n").append(code).append("\n})(__c, __c, __k);}catch(e){console.error('[Kaivo script] ").append(s.name.replace("'", "")).append("', e);}\n")
        append("})();")
    }

    fun broadcast(json: String) = "(function(){return window.__kaivoExtHost ? window.__kaivoExtHost.broadcast(${JSONObject.quote(json)}) : -1;})();"

    fun dispatch(pid: String, json: String) = "window.__kaivoExtHost && window.__kaivoExtHost.dispatch(${JSONObject.quote(pid)}, ${JSONObject.quote(json)});"
}
