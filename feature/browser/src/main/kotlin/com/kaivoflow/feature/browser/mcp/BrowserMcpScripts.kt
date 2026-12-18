package com.kaivoflow.feature.browser.mcp

import org.json.JSONObject

/**
 * In-page JavaScript helpers for KaivoFlow BrowserMCP.
 * Supports shadow DOM + same-origin iframe scanning, Human-Touch `find:` target resolution,
 * verified form read-back, and compact token-saving DOM snapshots.
 */
object BrowserMcpScripts {
    val PAGE_SCRIPT: String = """
        (() => {
          const u = new URL(location.href);
          [...u.searchParams.keys()].filter(k => /token|auth|password|secret|session|code|api.?key|jwt/i.test(k)).forEach(k => u.searchParams.delete(k));
          u.hash = '';
          return {
            title: document.title,
            url: u.href,
            readyState: document.readyState,
            viewport: { width: innerWidth, height: innerHeight },
            document: {
              width: document.documentElement ? document.documentElement.scrollWidth : 0,
              height: document.documentElement ? document.documentElement.scrollHeight : 0
            },
            userAgent: navigator.userAgent
          };
        })()
    """.trimIndent()

    val PERFORMANCE_SCRIPT: String = """
        (() => {
          const n = performance.getEntriesByType('navigation')[0];
          return {
            timeOrigin: performance.timeOrigin,
            now: performance.now(),
            navigation: n ? {
              duration: n.duration,
              domContentLoaded: n.domContentLoadedEventEnd,
              load: n.loadEventEnd,
              transferSize: n.transferSize,
              encodedBodySize: n.encodedBodySize
            } : null,
            resources: performance.getEntriesByType('resource').length,
            memory: performance.memory ? {
              usedJSHeapSize: performance.memory.usedJSHeapSize,
              totalJSHeapSize: performance.memory.totalJSHeapSize
            } : null
          };
        })()
    """.trimIndent()

    val RESOURCE_TIMING_SCRIPT: String = """
        (() => {
          const entries = performance.getEntriesByType('resource').slice(-120);
          return entries.map(e => ({
            url: String(e.name || '').slice(0, 1024),
            initiator: String(e.initiatorType || ''),
            durationMs: Math.round(e.duration || 0),
            transferSize: e.transferSize || 0,
            status: typeof e.responseStatus === 'number' && e.responseStatus > 0 ? e.responseStatus : null
          }));
        })()
    """.trimIndent()

    fun snapshotScript(selector: String, compact: Boolean): String = """
        (() => {
          const scopeSelector = ${JSONObject.quote(selector)};
          const compactMode = $compact;
          window.__kfDevRefs = {};
          let n = 0;

          const isVisible = (e, ox, oy) => {
            if (!e || e.nodeType !== 1) return false;
            const s = getComputedStyle(e);
            if (!s || s.visibility === 'hidden' || s.display === 'none' || Number(s.opacity) === 0) return false;
            const r = e.getBoundingClientRect();
            return r.width > 1 && r.height > 1 && (r.bottom + oy) > 0 && (r.top + oy) < innerHeight && (r.right + ox) > 0 && (r.left + ox) < innerWidth;
          };

          const isInteractive = (e) => {
            const t = e.tagName;
            if (t === 'A' || t === 'BUTTON' || t === 'INPUT' || t === 'SELECT' || t === 'TEXTAREA' || t === 'SUMMARY') return true;
            const role = (e.getAttribute('role') || '').toLowerCase();
            if (['button','link','checkbox','radio','tab','menuitem','textbox','combobox','searchbox','switch','option'].includes(role)) return true;
            if (e.hasAttribute('onclick') || e.isContentEditable) return true;
            const ti = e.getAttribute('tabindex');
            return ti !== null && ti !== '-1';
          };

          const labelFor = (e) => {
            const aria = e.getAttribute('aria-label') || e.getAttribute('title') || '';
            if (aria.trim()) return aria.trim();
            if (e.id) {
              try {
                const lbl = document.querySelector('label[for="' + CSS.escape(e.id) + '"]');
                if (lbl && lbl.innerText) return lbl.innerText.trim();
              } catch (_) {}
            }
            const wrapLbl = e.closest && e.closest('label');
            if (wrapLbl && wrapLbl.innerText) return wrapLbl.innerText.trim();
            const ph = e.getAttribute('placeholder') || '';
            if (ph.trim()) return ph.trim();
            if (e.tagName === 'INPUT' && (e.type === 'submit' || e.type === 'button') && e.value) return e.value;
            return (e.innerText || e.textContent || '').trim();
          };

          const sanitizeUrl = (raw) => {
            try {
              const u = new URL(raw);
              [...u.searchParams.keys()].filter(k => /token|auth|password|secret|session|code|api.?key|jwt/i.test(k)).forEach(k => u.searchParams.delete(k));
              u.hash = '';
              return u.href;
            } catch (_) { return ''; }
          };

          const collected = [];
          const walk = (root, ox, oy) => {
            if (!root || collected.length >= 250) return;
            const all = root.querySelectorAll('*');
            for (const e of all) {
              if (collected.length >= 250) break;
              if (!isVisible(e, ox, oy)) continue;
              const inter = isInteractive(e);
              const t = e.tagName;
              const heading = /^H[1-6]$/.test(t);
              const directText = !inter && !heading && e.children.length === 0 && (e.innerText || '').trim().length > 0;
              if (inter || heading || (!compactMode && directText) || (compactMode && directText && (e.innerText || '').trim().length <= 140)) {
                const r = e.getBoundingClientRect();
                const ref = 'e' + (++n);
                window.__kfDevRefs[ref] = e;
                const label = labelFor(e).replace(/\s+/g, ' ').slice(0, 140);
                const role = (e.getAttribute('role') || '').toLowerCase();
                const type = (e.getAttribute('type') || '').toLowerCase();
                const val = ('value' in e && e.type !== 'password') ? String(e.value || '').slice(0, 80) : '';
                const checked = ('checked' in e && (e.type === 'checkbox' || e.type === 'radio')) ? !!e.checked : null;
                collected.push({
                  ref,
                  tag: t.toLowerCase(),
                  role,
                  type,
                  id: e.id || '',
                  text: label,
                  value: val,
                  checked,
                  interactive: inter,
                  href: t === 'A' ? sanitizeUrl(e.href) : '',
                  rect: { x: Math.round(r.x + ox), y: Math.round(r.y + oy), w: Math.round(r.width), h: Math.round(r.height) }
                });
              }
              if (e.shadowRoot) walk(e.shadowRoot, ox, oy);
              if (t === 'IFRAME') {
                try {
                  if (e.contentDocument && e.contentDocument.body) {
                    const ir = e.getBoundingClientRect();
                    walk(e.contentDocument.body, ox + ir.x, oy + ir.y);
                  }
                } catch (_) {}
              }
            }
          };

          let startRoot = document.body || document.documentElement;
          if (scopeSelector) {
            try { startRoot = document.querySelector(scopeSelector) || startRoot; } catch (_) {}
          }
          if (startRoot) walk(startRoot, 0, 0);

          const lines = collected.map(it => {
            const kind = it.type ? it.tag + '[' + it.type + ']' : (it.role ? it.tag + ':' + it.role : it.tag);
            const state = (it.checked !== null ? (it.checked ? ' *checked' : '') : '') + (it.value ? ' val="' + it.value + '"' : '');
            const lbl = it.text ? ' "' + it.text + '"' : '';
            return '[' + it.ref + '] ' + kind + lbl + state + ' (' + it.rect.x + ',' + it.rect.y + ' ' + it.rect.w + 'x' + it.rect.h + ')';
          });

          return {
            title: document.title,
            url: sanitizeUrl(location.href),
            readyState: document.readyState,
            vw: innerWidth,
            vh: innerHeight,
            count: collected.length,
            tree: lines.join('\n'),
            elements: compactMode ? [] : collected,
            marks: collected.filter(c => c.interactive)
          };
        })()
    """.trimIndent()

    fun waitForScript(selector: String, text: String): String = """
        (() => {
          const sel = ${JSONObject.quote(selector)};
          const txt = ${JSONObject.quote(text)}.toLowerCase();
          if (sel) {
            const el = document.querySelector(sel);
            if (!el) return false;
            const s = getComputedStyle(el);
            const r = el.getBoundingClientRect();
            return s.display !== 'none' && s.visibility !== 'hidden' && r.width > 0 && r.height > 0;
          }
          if (txt) {
            return (document.body ? document.body.innerText : '').toLowerCase().includes(txt);
          }
          return true;
        })()
    """.trimIndent()

    fun interactStepScript(
        op: String,
        target: String,
        value: String,
        key: String,
        deltaX: Int,
        deltaY: Int,
    ): String = """
        (() => {
          const op = ${JSONObject.quote(op)};
          const rawTarget = ${JSONObject.quote(target)}.trim();
          const val = ${JSONObject.quote(value)};
          const keyName = ${JSONObject.quote(key)};

          const resolveTarget = (t) => {
            if (!t) return null;
            if (window.__kfDevRefs && window.__kfDevRefs[t]) return window.__kfDevRefs[t];
            if (t.startsWith('css:')) {
              try { return document.querySelector(t.slice(4)); } catch (_) { return null; }
            }
            if (t.startsWith('find:')) {
              let spec = t.slice(5).trim();
              let wantRole = '';
              const colon = spec.indexOf(':');
              if (colon > 0 && !spec.startsWith('#')) {
                const prefix = spec.slice(0, colon).trim().toLowerCase();
                if (['button','link','input','textarea','select','checkbox','radio','a','tab'].includes(prefix)) {
                  wantRole = prefix;
                  spec = spec.slice(colon + 1).trim();
                }
              }
              const needle = spec.toLowerCase();
              const isVis = (el) => {
                const s = getComputedStyle(el);
                const r = el.getBoundingClientRect();
                return s.display !== 'none' && s.visibility !== 'hidden' && r.width > 0 && r.height > 0;
              };
              const getLabel = (el) => {
                const parts = [
                  el.getAttribute('aria-label'),
                  el.getAttribute('placeholder'),
                  el.getAttribute('title'),
                  el.id ? ('#' + el.id) : '',
                  el.tagName === 'INPUT' && (el.type === 'submit' || el.type === 'button') ? el.value : '',
                  el.innerText || el.textContent || ''
                ];
                if (el.id) {
                  try { const l = document.querySelector('label[for="' + CSS.escape(el.id) + '"]'); if (l) parts.unshift(l.innerText); } catch (_) {}
                }
                const wrap = el.closest && el.closest('label');
                if (wrap) parts.push(wrap.innerText);
                return parts.map(x => String(x || '').trim().replace(/\s+/g, ' ')).filter(Boolean);
              };
              const isInter = (el) => ['A','BUTTON','INPUT','SELECT','TEXTAREA','SUMMARY'].includes(el.tagName) ||
                ['button','link','checkbox','radio','tab','menuitem','textbox','combobox','switch'].includes((el.getAttribute('role') || '').toLowerCase());
              const candidates = [];
              const scan = (root) => {
                for (const el of root.querySelectorAll('*')) {
                  if (el.shadowRoot) scan(el.shadowRoot);
                  if (!isVis(el)) continue;
                  const tag = el.tagName.toLowerCase();
                  const role = (el.getAttribute('role') || '').toLowerCase();
                  if (wantRole && tag !== wantRole && role !== wantRole && !(wantRole === 'link' && tag === 'a')) continue;
                  const labels = getLabel(el);
                  let score = 0;
                  for (const lbl of labels) {
                    const low = lbl.toLowerCase();
                    if (low === needle) { score = Math.max(score, 100); break; }
                    if (low.startsWith(needle)) score = Math.max(score, 70);
                    else if (low.includes(needle)) score = Math.max(score, 40);
                  }
                  if (score > 0) {
                    if (isInter(el)) score += 20;
                    candidates.push({ el, score });
                  }
                }
              };
              scan(document);
              candidates.sort((a, b) => b.score - a.score);
              return candidates.length ? candidates[0].el : null;
            }
            return null;
          };

          if (op === 'scroll' && !rawTarget) {
            window.scrollBy($deltaX, $deltaY);
            return { scrolled: true };
          }
          const e = resolveTarget(rawTarget);
          if (!e) return { error: 'Unknown or missing target: ' + rawTarget };

          if (op === 'scroll_into_view') {
            e.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
            return { scrolledIntoView: true };
          }
          if (op === 'hover') {
            e.scrollIntoView({ behavior: 'instant', block: 'nearest' });
            for (const t of ['pointerover','mouseover','pointerenter','mouseenter']) {
              e.dispatchEvent(new MouseEvent(t, { bubbles: true, cancelable: true }));
            }
            return { hovered: true };
          }
          if (op === 'click') {
            e.scrollIntoView({ behavior: 'instant', block: 'nearest' });
            e.focus && e.focus();
            e.click();
            return { clicked: true };
          }
          if (op === 'fill') {
            e.scrollIntoView({ behavior: 'instant', block: 'nearest' });
            e.focus && e.focus();
            if ('value' in e) {
              const proto = Object.getPrototypeOf(e);
              const desc = Object.getOwnPropertyDescriptor(proto, 'value');
              if (desc && desc.set) desc.set.call(e, val);
              else e.value = val;
              e.dispatchEvent(new Event('input', { bubbles: true }));
              e.dispatchEvent(new Event('change', { bubbles: true }));
              const actual = String(e.value ?? '');
              return { filled: true, verified: actual === val, actual: actual.slice(0, 120) };
            } else if (e.isContentEditable) {
              e.textContent = val;
              e.dispatchEvent(new Event('input', { bubbles: true }));
              const actual = String(e.textContent ?? '');
              return { filled: true, verified: actual === val, actual: actual.slice(0, 120) };
            }
            return { error: 'Target is not an editable field' };
          }
          if (op === 'type') {
            e.scrollIntoView({ behavior: 'instant', block: 'nearest' });
            e.focus && e.focus();
            document.execCommand('insertText', false, val);
            const actual = ('value' in e) ? String(e.value ?? '') : String(e.textContent ?? '');
            return { typed: true, verified: actual.includes(val), actual: actual.slice(0, 120) };
          }
          if (op === 'select_option') {
            if (e.tagName !== 'SELECT') return { error: 'Target is not a <select> element' };
            const needle = val.toLowerCase();
            let matched = [...e.options].find(o => o.value === val || o.text.trim() === val)
              || [...e.options].find(o => o.value.toLowerCase() === needle || o.text.trim().toLowerCase().includes(needle));
            if (!matched) return { error: 'Option not found: ' + val };
            e.value = matched.value;
            e.dispatchEvent(new Event('input', { bubbles: true }));
            e.dispatchEvent(new Event('change', { bubbles: true }));
            return { selected: true, value: e.value, label: matched.text.trim(), verified: e.value === matched.value };
          }
          if (op === 'key') {
            e.focus && e.focus();
            for (const t of ['keydown','keypress','keyup']) {
              e.dispatchEvent(new KeyboardEvent(t, { key: keyName, bubbles: true, cancelable: true }));
            }
            if (keyName === 'Enter' && e.form && typeof e.form.requestSubmit === 'function') {
              e.form.requestSubmit();
            }
            return { key: keyName, dispatched: true };
          }
          if (op === 'scroll') {
            e.scrollBy ? e.scrollBy($deltaX, $deltaY) : window.scrollBy($deltaX, $deltaY);
            return { scrolled: true };
          }
          return { error: 'Unsupported action: ' + op };
        })()
    """.trimIndent()
}
