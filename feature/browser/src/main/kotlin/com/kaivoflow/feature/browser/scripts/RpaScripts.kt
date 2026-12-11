package com.kaivoflow.feature.browser.scripts

import com.kaivoflow.core.browser.RpaAction
import com.kaivoflow.core.browser.RpaStep
import com.kaivoflow.feature.browser.engine.SnifferScript
import org.json.JSONObject

/**
 * Page scripts for recorded automations. The recorder watches taps, typing, choices, Enter and scrolling and
 * reports each as a step with three ways to find the element again (CSS selector, XPath, visible text). The
 * runner finds an element by those, shows a glow on it, and acts like a person would.
 */
internal object RpaScripts {
    private const val B = SnifferScript.BRIDGE

    /** Shared helpers: selector / XPath builders, element finder and the highlight glow. */
    private val HELPERS = """
        var K = window.__kaivoRpa = window.__kaivoRpa || {};
        K.esc = function(s){ return (window.CSS && CSS.escape) ? CSS.escape(s) : String(s).replace(/[^\w-]/g, '\\$&'); };
        K.unique = function(sel){ try { return document.querySelectorAll(sel).length === 1; } catch(e) { return false; } };
        K.stable = function(v){ return v && v.length < 60 && !/\d{4,}|[0-9a-f]{8,}/i.test(v); };
        K.selector = function(el){
          if (!el || el.nodeType !== 1) return '';
          if (el.id && K.stable(el.id) && K.unique('#' + K.esc(el.id))) return '#' + K.esc(el.id);
          var attrs = ['data-testid', 'data-test', 'data-qa', 'aria-label', 'name', 'placeholder', 'title', 'alt'];
          for (var i = 0; i < attrs.length; i++) {
            var v = el.getAttribute(attrs[i]);
            if (v && v.length < 80) { var s = el.tagName.toLowerCase() + '[' + attrs[i] + '="' + v.replace(/"/g, '\\"') + '"]'; if (K.unique(s)) return s; }
          }
          var parts = [], n = el;
          while (n && n.nodeType === 1 && n !== document.documentElement) {
            var part = n.tagName.toLowerCase();
            if (n.id && K.stable(n.id)) { parts.unshift('#' + K.esc(n.id)); break; }
            var p = n.parentElement;
            if (p) { var same = Array.prototype.filter.call(p.children, function(c){ return c.tagName === n.tagName; }); if (same.length > 1) part += ':nth-of-type(' + (same.indexOf(n) + 1) + ')'; }
            parts.unshift(part);
            var sel = parts.join(' > ');
            if (K.unique(sel)) return sel;
            n = p;
          }
          return parts.join(' > ');
        };
        K.xpath = function(el){
          if (!el || el.nodeType !== 1) return '';
          if (el.id && K.stable(el.id)) return '//*[@id="' + el.id + '"]';
          var path = '';
          for (var n = el; n && n.nodeType === 1; n = n.parentElement) {
            var i = 1; for (var s = n.previousElementSibling; s; s = s.previousElementSibling) if (s.tagName === n.tagName) i++;
            path = '/' + n.tagName.toLowerCase() + '[' + i + ']' + path;
          }
          return path;
        };
        K.text = function(el){ return ((el.innerText || el.value || el.getAttribute('aria-label') || el.title || el.alt || '') + '').replace(/\s+/g, ' ').trim().slice(0, 80); };
        K.find = function(sel, xp, text){
          var el = null;
          if (sel) try { el = document.querySelector(sel); } catch(e) {}
          if (!el && xp) try { el = document.evaluate(xp, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue; } catch(e) {}
          if (!el && text) {
            var all = document.querySelectorAll('a,button,input,select,textarea,label,[role=button],[role=link],[role=tab],[role=menuitem],[onclick],summary,span,div,li');
            for (var i = 0; i < all.length && !el; i++) if (K.text(all[i]) === text && all[i].offsetParent !== null) el = all[i];
            for (var j = 0; j < all.length && !el; j++) if (K.text(all[j]).indexOf(text) === 0 && all[j].offsetParent !== null) el = all[j];
          }
          return el;
        };
        K.glow = function(el, color){
          try {
            var r = el.getBoundingClientRect(); var g = document.createElement('div');
            g.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;border-radius:10px;transition:all .45s ease;box-shadow:0 0 0 3px ' + color + ',0 0 24px ' + color + ';left:' + (r.left - 4) + 'px;top:' + (r.top - 4) + 'px;width:' + (r.width + 8) + 'px;height:' + (r.height + 8) + 'px;opacity:1';
            document.documentElement.appendChild(g);
            setTimeout(function(){ g.style.opacity = '0'; g.style.transform = 'scale(1.08)'; }, 450);
            setTimeout(function(){ g.remove(); }, 950);
          } catch(e) {}
        };
    """.trimIndent()

    /** Starts recording in this page (once per document). */
    val RECORDER: String = """
        (function(){
          $HELPERS
          if (K.recording) return; K.recording = true; K.mode = K.mode || 'tap';
          var B = window.$B; if (!B) return;
          function report(o, el){ try { B.rpaStep(JSON.stringify(o)); } catch(e) {} if (el) K.glow(el, o.action === 'Extract' ? '#7dd3fc' : '#f3c978'); }
          function describe(el){ return { selector: K.selector(el), xpath: K.xpath(el), text: K.text(el) }; }
          function typing(el){ var t = (el.type || '').toLowerCase(); return el.tagName === 'TEXTAREA' || el.isContentEditable || (el.tagName === 'INPUT' && ['text','email','search','tel','url','number','password',''].indexOf(t) >= 0); }
          document.addEventListener('click', function(e){
            if (!e.isTrusted) return;
            var el = e.target.closest ? (e.target.closest('a,button,input,select,textarea,label,summary,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[onclick],[tabindex]') || e.target) : e.target;
            if (K.mode === 'extract') { e.preventDefault(); e.stopPropagation(); K.mode = 'tap'; var d = describe(el); d.action = 'Extract'; d.value = K.text(el); report(d, el); return; }
            if (typing(el) || el.tagName === 'SELECT') return;
            var o = describe(el); o.action = 'Click'; report(o, el);
          }, true);
          document.addEventListener('change', function(e){
            var el = e.target; if (!e.isTrusted || !el || !el.tagName) return;
            var o = describe(el);
            if (el.tagName === 'SELECT') { o.action = 'Select'; o.value = el.value; }
            else if (typing(el)) { o.action = 'Type'; if ((el.type || '').toLowerCase() === 'password') { o.fromVault = true; o.value = ''; } else o.value = el.value; }
            else return;
            report(o, el);
          }, true);
          // Typing is saved as it happens (debounced), so it is not lost when Enter loads the next page first.
          var typeTimers = new WeakMap();
          function reportTyping(el){
            var o = describe(el); o.action = 'Type';
            if ((el.type || '').toLowerCase() === 'password') { o.fromVault = true; o.value = ''; } else o.value = el.isContentEditable ? el.innerText : el.value;
            report(o, null);
          }
          document.addEventListener('input', function(e){
            var el = e.target; if (!e.isTrusted || !el || !typing(el)) return;
            clearTimeout(typeTimers.get(el)); typeTimers.set(el, setTimeout(function(){ reportTyping(el); }, 450));
          }, true);
          document.addEventListener('keydown', function(e){
            if (!e.isTrusted || e.key !== 'Enter') return;
            var el = e.target; if (!el || !typing(el)) return;
            clearTimeout(typeTimers.get(el));
            var o = describe(el); o.action = 'Type'; if ((el.type || '').toLowerCase() === 'password') { o.fromVault = true; } else o.value = el.value; report(o, null);
            report({ action: 'Key', value: 'Enter', selector: o.selector, xpath: o.xpath }, null);
          }, true);
          var st = null;
          window.addEventListener('scroll', function(){ clearTimeout(st); st = setTimeout(function(){ if (Math.abs(window.scrollY - (K.lastY || 0)) > 200) { K.lastY = window.scrollY; report({ action: 'Scroll', value: String(Math.round(window.scrollY)) }, null); } }, 700); }, true);
        })();
    """.trimIndent()

    fun setMode(mode: String) = "(function(){ if (window.__kaivoRpa) window.__kaivoRpa.mode = ${JSONObject.quote(mode)}; })();"

    const val STOP = "(function(){ if (window.__kaivoRpa) { window.__kaivoRpa.recording = false; window.__kaivoRpa.mode = 'off'; } })();"

    /** Does one step. Returns JSON {status: ok | notfound | error, text}. [value] is the text to type (vault already resolved). */
    fun exec(step: RpaStep, value: String = step.value): String = """
        (function(){
          $HELPERS
          var sel = ${JSONObject.quote(step.selector)}, xp = ${JSONObject.quote(step.xpath)}, txt = ${JSONObject.quote(step.text)}, val = ${JSONObject.quote(value)};
          var action = ${JSONObject.quote(step.action.name)};
          function out(s, t){ return JSON.stringify({ status: s, text: t || '' }); }
          try {
            if (action === 'Scroll') { window.scrollTo({ top: parseInt(val || '0'), behavior: 'smooth' }); return out('ok'); }
            if (action === 'RunJs') { var r = (0, eval)(val); return out('ok', r === undefined ? '' : String(r)); }
            if (action === 'Key') {
              var t = document.activeElement || document.body;
              if (sel || xp) { var f = K.find(sel, xp, ''); if (f) { f.focus(); t = f; } }
              ['keydown', 'keypress', 'keyup'].forEach(function(type){ t.dispatchEvent(new KeyboardEvent(type, { key: val, code: val, keyCode: val === 'Enter' ? 13 : 0, which: val === 'Enter' ? 13 : 0, bubbles: true })); });
              if (val === 'Enter' && t.form) { if (t.form.requestSubmit) t.form.requestSubmit(); else t.form.submit(); }
              return out('ok');
            }
            var el = K.find(sel, xp, txt);
            if (!el) return out('notfound');
            el.scrollIntoView({ block: 'center', behavior: 'instant' });
            K.glow(el, '#f3c978');
            if (action === 'WaitFor') return out('ok');
            if (action === 'Extract') return out('ok', K.text(el) || (el.innerText || '').trim());
            if (action === 'Click') {
              var r = el.getBoundingClientRect(), o = { bubbles: true, cancelable: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2 };
              ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(t){ try { el.dispatchEvent(t.indexOf('pointer') === 0 ? new PointerEvent(t, o) : new MouseEvent(t, o)); } catch(e) {} });
              el.click();
              return out('ok');
            }
            if (action === 'Type') {
              el.focus();
              if (el.isContentEditable) { el.textContent = val; el.dispatchEvent(new InputEvent('input', { bubbles: true })); return out('ok'); }
              var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
              Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, val);
              el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true }));
              return out('ok');
            }
            if (action === 'Select') {
              var opt = Array.prototype.find.call(el.options || [], function(o){ return o.value === val || o.text.trim() === val; });
              el.value = opt ? opt.value : val; el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true }));
              return out('ok');
            }
            return out('ok');
          } catch(e) { return out('error', String(e)); }
        })();
    """.trimIndent()

    @Suppress("unused") private val keep = RpaAction.Click
}
