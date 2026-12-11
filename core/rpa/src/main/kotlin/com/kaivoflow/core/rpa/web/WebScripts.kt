package com.kaivoflow.core.rpa.web

import kotlinx.serialization.json.JsonPrimitive

/**
 * What Browser automation needs from KaivoFlow's built-in browser. The app connects it to the browser engine, so
 * flows share the browser's cookies, sign-ins, ad blocking and settings. Tabs a flow opens work in the background
 * (the person can keep using the phone); [show] puts a page in front in the browser. Every method is called off
 * the main thread and may block briefly.
 */
interface BrowserPort {
    /** Opens [url] in a new background tab and returns the tab's id. */
    fun open(url: String, desktop: Boolean): String
    /** Tabs the flow opened that are still open. */
    fun tabs(): List<WebTab>
    fun go(tabId: String, url: String)
    /** −1 back, +1 forward, 0 reload. */
    fun history(tabId: String, step: Int)
    fun isLoading(tabId: String): Boolean
    fun url(tabId: String): String
    fun title(tabId: String): String
    /** Runs [script] in the page and gives back its result as JSON (null when the tab is gone or it timed out). */
    fun script(tabId: String, script: String, timeoutMs: Long): String?
    fun close(tabId: String)
    /** Saves what the page shows as a PNG (or the part in [area], in page pixels). */
    fun screenshot(tabId: String, path: String, area: IntArray?)
    /** Shows [url] in the browser screen (a normal visible tab). */
    fun show(url: String)

    /**
     * Records the person using [url] in the browser, which comes to the front with a recording bar. [onEvent] gets
     * each recorded action as JSON (see [WebScripts.recorder]); [onEnd] gets true for Finish, false for Cancel. With
     * [pickOnly] the first tapped element (kind "Pick") is the whole result. False when this browser can't record.
     */
    fun record(url: String, pickOnly: Boolean, onEvent: (String) -> Unit, onEnd: (Boolean) -> Unit): Boolean = false

    /** Runs [script] in the page being recorded (the recorder's element menu acting on the page). */
    fun recordCommand(script: String) {}

    /** Ends the page recording, if one runs (the browser goes back). */
    fun recordStop() {}
}

data class WebTab(val id: String, val url: String, val title: String)

/**
 * The page-side helpers every Browser automation step sends with its script: finding an element (by its words,
 * a CSS selector or an XPath), and doing what a person would do with it. Written once here so every action finds
 * elements the same way.
 *
 * Finding by words looks at what people see or hear: the text, a field's value or placeholder, its label, its
 * aria-label, title or alt text. Exact matches win over partial ones; among nested matches the innermost is kept
 * (a click on it reaches its button anyway); visible elements win over hidden ones; a <label> leads to its field.
 */
object WebScripts {

    /** A web element as a step describes it. */
    data class Target(val by: String, val value: String, val index: Int = 1, val label: String = "") {
        fun toJs(): String = "{by:${JsonPrimitive(by)},value:${JsonPrimitive(value)},index:$index}"
    }

    /** Wraps [body] (which uses `KF` and `el`/`t`) with the helpers; the result is whatever [body] returns. */
    fun wrap(body: String, popups: String = "accept"): String = "(function(){$HELPERS\n${WebSelectors.ENGINE}\nKF.popups(${JsonPrimitive(popups)});\n$body\n})()"

    private val HELPERS = """
var KF = (function(){
  function visible(e){ if(!e||!e.getBoundingClientRect) return false; var r=e.getBoundingClientRect(); var s=getComputedStyle(e);
    return r.width>0&&r.height>0&&s.visibility!=='hidden'&&s.display!=='none'&&s.opacity!=='0'; }
  function words(e){
    var out=[e.innerText,e.value,e.getAttribute&&e.getAttribute('aria-label'),e.getAttribute&&e.getAttribute('placeholder'),e.getAttribute&&e.getAttribute('title'),
      e.getAttribute&&e.getAttribute('alt'),e.getAttribute&&e.getAttribute('name'),e.id];
    if(e.labels&&e.labels.length) out.push(e.labels[0].innerText);
    return out.filter(function(t){return t!=null&&String(t).trim()!=='';}).map(function(t){return String(t).replace(/\s+/g,' ').trim().toLowerCase();});
  }
  function inner(list){ return list.filter(function(e){ return !list.some(function(o){ return o!==e&&e.contains(o); }); }); }
  function find(t){
    var all=[];
    if(t.by==='el'){ return KF.sel.find(JSON.parse(t.value)); }
    if(t.by==='css'){ all=[].slice.call(document.querySelectorAll(t.value)); }
    else if(t.by==='xpath'){ var r=document.evaluate(t.value,document,null,7,null); for(var i=0;i<r.snapshotLength;i++) all.push(r.snapshotItem(i)); }
    else {
      var want=String(t.value).replace(/\s+/g,' ').trim().toLowerCase(); var exact=[], part=[];
      var nodes=document.querySelectorAll('a,button,input,select,textarea,label,summary,option,[role],[onclick],[contenteditable],[tabindex],img,li,td,th,dt,dd,span,div,p,h1,h2,h3,h4,h5,h6,b,strong,em,i');
      for(var j=0;j<nodes.length;j++){ var w=words(nodes[j]);
        if(w.indexOf(want)>=0) exact.push(nodes[j]); else if(w.some(function(x){return x.indexOf(want)>=0;})) part.push(nodes[j]); }
      all=inner(exact); var p=inner(part).filter(function(e){return all.indexOf(e)<0&&!all.some(function(a){return e.contains(a);});}); all=all.concat(p);
      all=all.map(function(e){ if(e.tagName==='LABEL'){ var c=e.control||(e.htmlFor&&document.getElementById(e.htmlFor)); if(c) return c; } return e; });
    }
    var shown=all.filter(visible); var list=shown.length?shown:all;
    return list[(t.index||1)-1]||null;
  }
  function field(e){
    if(!e) return null;
    if(e.matches&&e.matches('input,textarea,select,[contenteditable=""],[contenteditable=true]')) return e;
    var c=e.querySelector&&e.querySelector('input:not([type=hidden]),textarea,select,[contenteditable]'); if(c) return c;
    var n=e; for(var k=0;k<3&&n;k++){ n=n.parentElement; var d=n&&n.querySelector('input:not([type=hidden]),textarea,select'); if(d) return d; }
    return e;
  }
  function touch(e){ try{ e.scrollIntoView({block:'center',inline:'center'}); }catch(x){} }
  function fire(e,type){ var ev; try{ ev=new MouseEvent(type,{bubbles:true,cancelable:true,view:window}); }catch(x){ ev=document.createEvent('MouseEvents'); ev.initEvent(type,true,true); } e.dispatchEvent(ev); }
  function click(e,times){ touch(e); if(e.focus) try{ e.focus(); }catch(x){}
    for(var n=0;n<(times||1);n++){ ['pointerdown','mousedown','pointerup','mouseup'].forEach(function(t){fire(e,t);}); e.click(); }
    if((times||1)>1) fire(e,'dblclick'); }
  function setValue(e,v){
    touch(e); if(e.focus) e.focus();
    if(e.isContentEditable){ e.innerText=v; }
    else { var proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype; var d=Object.getOwnPropertyDescriptor(proto,'value');
      if(d&&d.set) d.set.call(e,v); else e.value=v; }
    e.dispatchEvent(new Event('input',{bubbles:true})); e.dispatchEvent(new Event('change',{bubbles:true}));
  }
  function key(e,k){ ['keydown','keypress','keyup'].forEach(function(t){ e.dispatchEvent(new KeyboardEvent(t,{key:k,code:k,keyCode:k==='Enter'?13:0,which:k==='Enter'?13:0,bubbles:true})); });
    if(k==='Enter'&&e.form){ if(e.form.requestSubmit) e.form.requestSubmit(); else e.form.submit(); } }
  function text(e){ return (e.innerText!=null?e.innerText:e.textContent||'').replace(/[ \t]+\n/g,'\n').trim(); }
  function popups(mode){ var ok=mode!=='dismiss'; window.alert=function(){}; window.confirm=function(){return ok;}; window.prompt=function(m,d){return ok?(d||''):null;}; }
  return {find:find,field:field,click:click,setValue:setValue,key:key,text:text,visible:visible,popups:popups,touch:touch};
})();
""".trimIndent()

    /**
     * The web recorder, run in the page the person uses in the built-in browser while a flow is being recorded.
     * Through [bridge]`.rpaStep(json)` it reports each click, typed text (live, as the person types; passwords
     * never), choice in a drop-down, ticked box, chosen radio button and Enter, with the element's details,
     * selectors and place ("rect", in the page's pixels). While a finger rests it shows the red box with the
     * element's kind ("Aim" also lets the recorder take a picture); a two-finger tap or a long press opens the
     * element menu ("Menu", with the element's live values), which `__kfRec.parent()`, `.child()`, `.act('click')`
     * and `.clear()` answer. When `__kfRec.mode` is "Pick", the next tap picks an element instead of acting.
     */
    fun recorder(bridge: String): String = """
(function(){
$HELPERS
${WebSelectors.ENGINE}
var R = window.__kfRec = window.__kfRec || {};
if (R.on) return; R.on = true; R.mode = R.mode || '';
var B = window[${JsonPrimitive(bridge)}]; if (!B) return;
var box, tag;
function layer(){
  if (box && box.isConnected) return;
  box=document.createElement('div'); tag=document.createElement('div');
  box.style.cssText='position:fixed;pointer-events:none;z-index:2147483646;border:2.5px solid #e5484d;background:rgba(229,72,77,.10);border-radius:4px;box-shadow:0 0 0 4px rgba(255,255,255,.35);display:none;transition:all .08s ease-out';
  tag.style.cssText='position:fixed;pointer-events:none;z-index:2147483647;background:#e5484d;color:#fff;font:600 12px/1.2 system-ui,sans-serif;padding:4px 8px;border-radius:6px;display:none;max-width:70vw;white-space:nowrap;overflow:hidden;text-overflow:ellipsis';
  document.documentElement.appendChild(box); document.documentElement.appendChild(tag);
}
function kindOf(el){
  var t=el.tagName.toLowerCase(), ty=(el.type||'').toLowerCase();
  if(t==='a') return 'Link'; if(t==='button'||(t==='input'&&/^(button|submit|reset|image)$/.test(ty))) return 'Button';
  if(t==='input'&&ty==='checkbox') return 'Checkbox'; if(t==='input'&&ty==='radio') return 'Radio button';
  if(t==='input'||t==='textarea') return 'Text field'; if(t==='select') return 'Drop-down'; if(t==='img') return 'Image';
  if(/^h[1-6]$/.test(t)) return 'Heading'; if(t==='li') return 'List item'; if(t==='td'||t==='th') return 'Cell';
  if(/^(span|p|b|strong|em|i|small|font|label)$/.test(t)) return 'Text'; return t.charAt(0).toUpperCase()+t.slice(1);
}
function show(el){
  layer(); var r=el.getBoundingClientRect();
  box.style.left=(r.left-2)+'px'; box.style.top=(r.top-2)+'px'; box.style.width=(r.width+4)+'px'; box.style.height=(r.height+4)+'px'; box.style.display='block';
  var w=(KF.text(el)||el.value||el.getAttribute('aria-label')||el.placeholder||'').replace(/\s+/g,' ').trim();
  tag.textContent=kindOf(el)+(w?' · '+w.slice(0,30):''); tag.style.display='block';
  var top=r.top-28; if(top<4) top=r.bottom+6; tag.style.left=Math.max(4,r.left)+'px'; tag.style.top=top+'px';
}
function hide(){ if(box){ box.style.display='none'; tag.style.display='none'; } }
function rectOf(el){ var r=el.getBoundingClientRect(), d=window.devicePixelRatio||1; return [Math.round(r.left*d),Math.round(r.top*d),Math.round(r.right*d),Math.round(r.bottom*d)]; }
function post(o){ try { B.rpaStep(JSON.stringify(o)); } catch(x) {} }
function send(kind, el, extra){
  if (!R.on) return;
  var o = extra || {}; o.rpa = 1; o.kind = kind; o.url = location.href;
  if (el) { try { o.el = KF.sel.capture(el); o.rect = rectOf(el); } catch(x) {} show(el); setTimeout(hide, 450); }
  post(o);
}
function typing(el){ if(!el||!el.tagName) return false; var t=(el.type||'').toLowerCase(); return el.tagName==='TEXTAREA'||el.isContentEditable||(el.tagName==='INPUT'&&['text','email','search','tel','url','number','password',''].indexOf(t)>=0); }
function target(el){ var c=el&&el.closest?el.closest('a,button,input,select,textarea,label,summary,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=switch],[role=radio],[onclick]'):null; return c||el; }
function values(el){ return {Text:KF.text(el), Value:(el.value!=null?String(el.value):''), Href:(el.href||(el.closest&&el.closest('a')&&el.closest('a').href)||''), Src:(el.currentSrc||el.src||''), Title:(el.title||''), Disabled:!!el.disabled}; }
function sendMenu(){
  var el=R.menuEl; if(!el) return; show(el);
  var p=el.parentElement;
  post({rpa:1, kind:'Menu', url:location.href, el:KF.sel.capture(el), rect:rectOf(el), values:values(el), editable:typing(el),
    canParent:!!(p&&p!==document.body&&p!==document.documentElement), canChild:R.stack.length>1});
}
function menu(el){ if(!el||el.nodeType!==1) return; R.menuEl=el; R.stack=[el]; sendMenu();
  // A long press also selects words on the page: drop that selection.
  setTimeout(function(){ try { window.getSelection().removeAllRanges(); } catch(x) {} }, 60); }
R.parent=function(){ var p=R.menuEl&&R.menuEl.parentElement; if(p&&p!==document.body&&p!==document.documentElement){ R.stack.push(p); R.menuEl=p; sendMenu(); } };
R.child=function(){ if(R.stack&&R.stack.length>1){ R.stack.pop(); R.menuEl=R.stack[R.stack.length-1]; sendMenu(); } };
R.act=function(what){ var el=R.menuEl; R.menuEl=null; hide(); if(!el) return; if(what==='click'){ send('WebClick', el, {}); KF.click(el); } };
R.clear=function(){ R.menuEl=null; hide(); };
// Aiming: the red box follows a resting finger; two fingers or a long press open the menu.
var start=null, two=null, scrollTimer=0;
// A scrolled page: pictures taken before it are stale.
window.addEventListener('scroll', function(){ clearTimeout(scrollTimer); scrollTimer=setTimeout(function(){ post({rpa:1,kind:'Moved'}); }, 250); }, {capture:true, passive:true});
document.addEventListener('touchstart', function(e){
  if (!R.on) return;
  var t=e.touches[0]; if(!t) return;
  if (e.touches.length===1) {
    start={x:t.clientX,y:t.clientY,el:target(document.elementFromPoint(t.clientX,t.clientY))}; two=null;
    post({rpa:1,kind:'Aim'});
    if (start.el) show(start.el);
  } else if (e.touches.length===2 && start) { two={el:start.el,t:Date.now()}; if(start.el) show(start.el); }
}, {capture:true, passive:true});
document.addEventListener('touchmove', function(e){
  var t=e.touches[0]; if(!t||!start) return;
  // Moving is scrolling: the box goes away (a tap is only a finger that didn't move).
  if (Math.abs(t.clientX-start.x)>12||Math.abs(t.clientY-start.y)>12) { two=null; if(!R.menuEl) hide(); }
}, {capture:true, passive:true});
document.addEventListener('touchend', function(e){
  if (e.touches.length>0) return;
  if (two && Date.now()-two.t<600 && two.el) { var el=two.el; two=null; start=null; menu(el); return; }
  start=null; if(!R.menuEl) setTimeout(function(){ if(!R.menuEl) hide(); }, 300);
}, {capture:true, passive:true});
// The browser's own long press (on a picture or video the page gets no contextmenu): the element menu all the same.
R.hold=function(){ if(!R.on||R.menuEl||!start||!start.el) return; var el=start.el; start=null; menu(el); };
// The element under the finger itself (the browser's long press may settle on a nearby link instead).
document.addEventListener('contextmenu', function(e){ if(!R.on) return; e.preventDefault(); if(R.menuEl) return; menu(start&&start.el ? start.el : target(e.target)); start=null; }, true);
document.addEventListener('click', function(e){
  if (!e.isTrusted || !R.on) return;
  var el = target(e.target); if (!el || el.nodeType!==1) return;
  if (R.mode) { e.preventDefault(); e.stopPropagation(); var k=R.mode; R.mode=''; send(k, el, {}); return; }
  if (el.tagName==='LABEL' && el.control) el = el.control;
  var tg=el.tagName, ty=(el.type||'').toLowerCase(), role=(el.getAttribute('role')||'');
  if (tg==='INPUT' && ty==='checkbox') { setTimeout(function(){ send('WebCheck', el, {checked: !!el.checked}); }, 0); return; }
  if (tg==='INPUT' && ty==='radio') { send('WebRadio', el, {}); return; }
  if (role==='checkbox' || role==='switch') { setTimeout(function(){ send('WebCheck', el, {checked: el.getAttribute('aria-checked')==='true'}); }, 0); return; }
  if (typing(el) || tg==='SELECT' || tg==='OPTION') return;
  // A tap on empty space in a page section (no link, button or anything that reacts) isn't a step.
  // Unless the page then moves on: pages that handle taps in script (a filter chip made of a plain div) give no
  // sign before; the page changing right after the tap shows it was one.
  if (el===e.target && /^(HTML|BODY|DIV|SECTION|MAIN|FORM|FIELDSET|LEGEND|UL|OL|TABLE|TBODY|TR|HEADER|FOOTER|NAV|ARTICLE|ASIDE)$/.test(tg)
      && !el.onclick && !el.getAttribute('tabindex') && getComputedStyle(el).cursor!=='pointer') { quiet={el:el, at:Date.now(), url:location.href}; setTimeout(checkQuiet, 700); return; }
  quiet=null;
  send('WebClick', el, {});
}, true);
var quiet=null;
function checkQuiet(){ var q=quiet; if(!q||Date.now()-q.at>1500) return; if(location.href!==q.url){ quiet=null; send('WebClick', q.el, {}); } }
window.addEventListener('pagehide', function(){ var q=quiet; quiet=null; if(q&&Date.now()-q.at<1500) send('WebClick', q.el, {}); }, true);
var timers = new WeakMap();
function typed(el){ var pw=(el.type||'').toLowerCase()==='password'; send('WebType', el, {value: pw ? '' : (el.isContentEditable ? el.innerText : el.value), sensitive: pw}); }
document.addEventListener('input', function(e){ var el=e.target; if(!e.isTrusted||!typing(el)) return; clearTimeout(timers.get(el)); timers.set(el, setTimeout(function(){ typed(el); }, 350)); }, true);
document.addEventListener('change', function(e){
  var el=e.target; if(!e.isTrusted||!el||!el.tagName) return;
  if (el.tagName==='SELECT') { var o=el.options[el.selectedIndex]; send('WebSelect', el, {value: o ? o.text.replace(/\s+/g,' ').trim() : el.value}); }
  else if (typing(el)) { clearTimeout(timers.get(el)); typed(el); }
}, true);
// Enter in a field: from a key, or the keyboard's Search/Go button submitting the field's form.
var entered = null;
function enter(el){ if (entered===el) return; entered=el; setTimeout(function(){ entered=null; }, 800); clearTimeout(timers.get(el)); typed(el); send('WebKey', el, {value:'Enter'}); }
function onKey(e){
  if (!e.isTrusted || !(e.key==='Enter' || e.keyCode===13)) return; var el=e.target; if (!typing(el)) return;
  // In a text area Enter is a new line, unless the page takes it (a search box that's a text area).
  if (el.tagName==='TEXTAREA') { var before=el.value; setTimeout(function(){ if (el.value===before || el.value.slice(-1)!=='\n') enter(el); }, 40); return; }
  enter(el);
}
// On the window too: some pages stop key events before they reach the document.
['keydown','keyup'].forEach(function(t){ window.addEventListener(t, onKey, true); });
document.addEventListener('submit', function(e){ var el=document.activeElement; if (typing(el)) enter(el); }, true);
// The page moving on right after typing, with no tap in between, was the keyboard's Enter/Search.
var lastTyped = null;
document.addEventListener('input', function(e){ if (e.isTrusted && typing(e.target)) lastTyped={el:e.target, t:Date.now()}; }, true);
document.addEventListener('pointerdown', function(){ lastTyped=null; }, true);
function leaving(){ var l=lastTyped; lastTyped=null; if (l && Date.now()-l.t < 6000 && entered!==l.el) enter(l.el); }
window.addEventListener('pagehide', leaving, true);
window.addEventListener('beforeunload', leaving, true);
['pushState'].forEach(function(m){ var o=history[m]; if (o && !o.__kf) { history[m]=function(){ var r=o.apply(this, arguments); leaving(); return r; }; history[m].__kf=true; } });
})();
""".trimIndent()

    /** The next tap in the recorded page picks an element for [kind] ("Pick"); empty = normal. */
    fun recorderMode(kind: String) = "(function(){ if(window.__kfRec) window.__kfRec.mode=${JsonPrimitive(kind)}; })();"

    /** The browser saw a long press in the recorded page: open the element menu (once) for what's under the finger. */
    const val RECORDER_HOLD = "(function(){ if(window.__kfRec&&window.__kfRec.hold) window.__kfRec.hold(); })();"

    const val RECORDER_STOP = "(function(){ if(window.__kfRec){ window.__kfRec.on=false; window.__kfRec.mode=''; if(window.__kfRec.clear) window.__kfRec.clear(); } })();"
}
