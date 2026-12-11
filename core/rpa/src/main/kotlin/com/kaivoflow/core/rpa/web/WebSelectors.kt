package com.kaivoflow.core.rpa.web

import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiAttribute
import com.kaivoflow.core.rpa.ui.UiCondition
import com.kaivoflow.core.rpa.ui.UiElement
import com.kaivoflow.core.rpa.ui.UiLevel
import com.kaivoflow.core.rpa.ui.UiOperator
import com.kaivoflow.core.rpa.ui.UiSelector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Saved web elements: their selectors as the page-side engine reads them, the engine itself (finding an element by
 * a selector, and writing selectors for an element someone tapped), and turning what the page captured into a
 * [UiElement] for the flow's Elements pane.
 *
 * Every element gets up to three selectors, tried in order:
 *  - **Default**: from the nearest ancestor with a steady id down to it, each step by its tag (and its position
 *    among its brothers only when needed), the element itself by its id, name, label, placeholder or words;
 *  - **Text**: the element anywhere on the page by what it says;
 *  - **Position**: the Default path without the element's words, for a value that changes (a price);
 *  - **Ordinal**: the full path from the top of the page by positions (`html > body > div:eq(1) > a:eq(0)`).
 */
object WebSelectors {
    private val json = Json { ignoreUnknownKeys = true }

    /** The element's ticked selectors in the compact form the page engine reads. [resolve] fills in %variables%. */
    fun toJson(el: UiElement, resolve: (String) -> String = { it }): String = buildJsonArray {
        for (s in el.selectors) {
            if (!s.enabled || s.levels.none { it.enabled }) continue
            add(buildJsonObject {
                put("w", if (s.anywhere) 1 else 0)
                put("l", buildJsonArray {
                    var afterSkipped = false
                    for (l in s.levels) {
                        if (!l.enabled) { afterSkipped = true; continue }
                        add(buildJsonObject {
                            put("t", l.role)
                            put("k", if (l.child && !afterSkipped) 1 else 0)
                            put("q", l.ordinal)
                            put("c", buildJsonArray {
                                for (c in l.conditions) if (c.enabled) add(buildJsonObject {
                                    put("a", c.attribute.name); put("n", c.name); put("o", c.operator.name); put("v", resolve(c.value))
                                })
                            })
                        })
                        afterSkipped = false
                    }
                })
            })
        }
    }.toString()

    /**
     * The element the page captured (the object [ENGINE]'s `capture` returns), as an element for the flow: a name
     * people recognise and its selectors. [id] is the new element's id; [taken] are names already in use.
     */
    fun fromCapture(captured: String, id: String, taken: Set<String> = emptySet(), url: String = ""): UiElement? {
        val o = runCatching { json.parseToJsonElement(captured).jsonObject }.getOrNull() ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val selectors = (o["sels"] as? JsonArray)?.mapNotNull { sel(it as? JsonObject) }.orEmpty()
        if (selectors.isEmpty()) return null
        val base = nameFor(str("tag"), str("type"), str("text").ifBlank { str("label") }.ifBlank { str("placeholder") }.ifBlank { str("name") }.ifBlank { str("id") })
        val name = if (base !in taken) base else (2..999).map { "$base $it" }.first { it !in taken }
        val r = o["rect"] as? JsonArray
        val bounds = r?.takeIf { it.size == 4 }?.map { it.jsonPrimitive.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0 }?.let { Bounds(it[0], it[1], it[0] + it[2], it[1] + it[3]) }
        return UiElement(id, name, app = "", appName = hostOf(url), selectors = selectors, pickedBounds = bounds, kind = UiElement.WEB, url = url)
    }

    private fun sel(o: JsonObject?): UiSelector? {
        o ?: return null
        val levels = (o["l"] as? JsonArray)?.mapNotNull { l ->
            val lo = l as? JsonObject ?: return@mapNotNull null
            UiLevel(
                role = (lo["t"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                child = (lo["k"] as? JsonPrimitive)?.intOrNull == 1,
                ordinal = (lo["q"] as? JsonPrimitive)?.intOrNull ?: -1,
                conditions = (lo["c"] as? JsonArray)?.mapNotNull { c ->
                    val co = c as? JsonObject ?: return@mapNotNull null
                    val attr = runCatching { UiAttribute.valueOf(co["a"]!!.jsonPrimitive.content) }.getOrNull() ?: return@mapNotNull null
                    val op = runCatching { UiOperator.valueOf(co["o"]?.jsonPrimitive?.content ?: "Equals") }.getOrDefault(UiOperator.Equals)
                    UiCondition(attr, op, co["v"]?.jsonPrimitive?.contentOrNull.orEmpty(), name = co["n"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }.orEmpty(),
            )
        }.orEmpty()
        if (levels.isEmpty()) return null
        return UiSelector(name = (o["n"] as? JsonPrimitive)?.contentOrNull ?: "Default", levels = levels, anywhere = (o["w"] as? JsonPrimitive)?.intOrNull != 0)
    }

    /** "Link 'Sign in'", "Text field 'Email'", "Button 'Search'", "Image 'Logo'". */
    fun nameFor(tag: String, type: String, what: String): String {
        val t = tag.lowercase(); val ty = type.lowercase()
        val kind = when {
            t == "a" -> "Link"
            t == "button" || t == "input" && ty in setOf("button", "submit", "reset", "image") -> "Button"
            t == "input" && ty == "checkbox" -> "Checkbox"
            t == "input" && ty == "radio" -> "Radio button"
            t == "input" || t == "textarea" -> "Text field"
            t == "select" -> "Drop-down"
            t == "img" -> "Image"
            t == "label" -> "Label"
            t == "option" -> "Option"
            t.matches(Regex("h[1-6]")) -> "Heading"
            t == "li" -> "List item"
            t == "td" || t == "th" -> "Cell"
            t == "table" -> "Table"
            t == "video" -> "Video"
            t.isBlank() -> "Element"
            what.isNotBlank() && t in TEXT_TAGS -> "Text"
            else -> "Element <$t>"
        }
        val w = what.replace(Regex("\\s+"), " ").trim().trimEnd(':', '*', ' ').let { if (it.length > 28) it.take(27).trimEnd() + "…" else it }
        return if (w.isBlank()) kind else "$kind '$w'"
    }

    private val TEXT_TAGS = setOf("span", "p", "b", "strong", "em", "i", "small", "font", "div")

    private fun hostOf(url: String) = url.substringAfter("://", "").substringBefore('/').removePrefix("www.")

    /**
     * The page-side engine, added to the step helpers as `KF.sel`:
     * `KF.sel.find(sels)` the element a saved element points at (the first selector finding exactly one visible
     * element, else the first finding any); `KF.sel.all(sel)` every match of one selector; `KF.sel.capture(el)` an
     * element's details and its three selectors. `:eq(n)` counts matches inside the same parent, in page order.
     */
    val ENGINE = """
KF.sel = (function(){
  function norm(t){ return String(t==null?'':t).replace(/\s+/g,' ').trim(); }
  function own(e){ var tg=e.tagName; if(tg==='INPUT'||tg==='TEXTAREA'||tg==='SELECT') return ''; return norm(e.innerText!=null?e.innerText:e.textContent); }
  function cls(e){ return typeof e.className==='string'?e.className:(e.getAttribute('class')||''); }
  function at(e,n){ return (e.getAttribute&&e.getAttribute(n))||''; }
  function attr(e,c){
    switch(c.a){
      case 'Text': return own(e);
      case 'Id': return e.id||'';
      case 'ClassName': return cls(e);
      case 'Href': return at(e,'href');
      case 'Name': return at(e,'name');
      case 'Title': return at(e,'title');
      case 'Value': return e.value!=null?String(e.value):at(e,'value');
      case 'Placeholder': return at(e,'placeholder');
      case 'AriaLabel': return at(e,'aria-label');
      case 'Type': return at(e,'type');
      case 'Src': return at(e,'src');
      case 'Alt': return at(e,'alt');
      case 'Role': return at(e,'role');
      case 'Index': { var p=e.parentElement; return p?String([].indexOf.call(p.children,e)):'0'; }
      case 'Enabled': return String(!e.disabled);
      case 'Checked': return String(!!e.checked);
      case 'Custom': return at(e,c.n);
    }
    return '';
  }
  function test(e,c){
    var a=attr(e,c), v=String(c.v==null?'':c.v);
    if(c.a==='Text'){ a=a.toLowerCase(); v=norm(v).toLowerCase(); }
    switch(c.o){
      case 'Equals': return a===v;
      case 'NotEquals': return a!==v;
      case 'Contains': return a.indexOf(v)>=0;
      case 'StartsWith': return a.indexOf(v)===0;
      case 'EndsWith': return v.length<=a.length&&a.lastIndexOf(v)===a.length-v.length;
      case 'Regex': try{ return new RegExp(c.v).test(attr(e,c)); }catch(x){ return false; }
    }
    return false;
  }
  function matches(e,l){
    if(!e||e.nodeType!==1) return false;
    if(l.t&&l.t!=='*'&&e.tagName.toLowerCase()!==String(l.t).toLowerCase()) return false;
    for(var i=0;i<(l.c||[]).length;i++) if(!test(e,l.c[i])) return false;
    return true;
  }
  function q(l){ return l.t&&l.t!=='*'?l.t:'*'; }
  // Keeps the l.q-th match inside each parent (all matches when l.q < 0).
  function nth(list,l){
    if(l.q==null||l.q<0) return list;
    var seen=[], count=[], out=[];
    list.forEach(function(e){ var p=e.parentElement, i=seen.indexOf(p); if(i<0){ seen.push(p); count.push(0); i=seen.length-1; } if(count[i]===l.q) out.push(e); count[i]++; });
    return out;
  }
  function all(sel){
    var cur=null;
    for(var i=0;i<sel.l.length;i++){
      var l=sel.l[i];
      if(cur===null){
        var c0 = sel.w ? [].slice.call(document.querySelectorAll(q(l))) : [document.documentElement];
        cur = nth(c0.filter(function(e){ return matches(e,l); }), l);
      } else {
        var next=[];
        cur.forEach(function(p){
          var inside = l.k ? [].slice.call(p.children) : [].slice.call(p.querySelectorAll(q(l)));
          nth(inside.filter(function(e){ return matches(e,l); }), l).forEach(function(e){ if(next.indexOf(e)<0) next.push(e); });
        });
        cur=next;
      }
      if(!cur.length) return [];
    }
    return cur||[];
  }
  function find(sels){
    var lists=sels.map(function(s){ var r=all(s); var v=r.filter(KF.visible); return v.length?v:r; });
    for(var i=0;i<lists.length;i++) if(lists[i].length===1) return lists[i][0];
    for(var j=0;j<lists.length;j++) if(lists[j].length) return lists[j][0];
    return null;
  }
  // Made-up ids (long numbers, hashes, framework ids) change between visits; a__b names (BEM) are steady.
  function steady(v){ return !!v && v.length<60 && !/\d{5,}|[0-9a-f]{8,}|^:r|^ember\d|^__|^\d/i.test(v); }
  function lvl(e,c,k){ return {t:e.tagName.toLowerCase(), c:c||[], k:k?1:0, q:-1}; }
  function withEq(e,l){ var p=e.parentElement; if(!p) return l; var s=[].slice.call(p.children).filter(function(x){ return matches(x,l); }); if(s.length>1) l.q=s.indexOf(e); return l; }
  function unique(sel,e){ var r=all(sel); return r.length===1&&r[0]===e; }
  // The few things that best tell this element apart.
  function key(e){
    if(steady(e.id)) return [{a:'Id',o:'Equals',v:e.id}];
    var out=[], tg=e.tagName;
    [['name','Name'],['aria-label','AriaLabel'],['placeholder','Placeholder'],['data-testid','Custom'],['data-test','Custom'],['title','Title'],['alt','Alt']].forEach(function(p){
      var v=at(e,p[0]); if(out.length<2&&v&&v.length<80) out.push(p[1]==='Custom'?{a:'Custom',n:p[0],o:'Equals',v:v}:{a:p[1],o:'Equals',v:v});
    });
    if(tg==='INPUT'&&at(e,'type')&&out.length<2) out.push({a:'Type',o:'Equals',v:at(e,'type')});
    var t=own(e);
    if(out.length<2&&t&&t.length<=50&&!/^(HTML|BODY|DIV|SECTION|MAIN|FORM|UL|OL|TABLE|TBODY|NAV|HEADER|FOOTER)$/.test(tg)) out.push({a:'Text',o:'Equals',v:t});
    if(!out.length&&tg==='A'){ var h=at(e,'href'); if(h&&h.length<120&&h.indexOf('javascript:')!==0) out.push({a:'Href',o:'Equals',v:h}); }
    return out;
  }
  function chain(from,e){ var c=[]; for(var n=e;n&&n!==from;n=n.parentElement) c.unshift(n); return c; }
  // An ancestor on the way is told apart by a steady class name when it has one.
  function madeUp(x){ return /[a-z][A-Z]/.test(x) && /\d/.test(x) && x.length<=10; }
  function anc(n){ var c=cls(n).split(/\s+/).filter(function(x){ return x&&steady(x)&&!madeUp(x)&&x.length<40; })[0]; return c?[{a:'ClassName',o:'Contains',v:c}]:[]; }
  function nearestNamed(e){ for(var n=e.parentElement;n&&n!==document.body&&n!==document.documentElement;n=n.parentElement){ if(steady(n.id)) return [n,[{a:'Id',o:'Equals',v:n.id}]]; var a=anc(n); if(a.length&&all({w:1,l:[lvl(n,a,false)]}).length===1) return [n,a]; } return null; }
  function capture(e){
    var sels=[];
    // Default: from the nearest ancestor with a steady id (or the body) down to the element.
    var levels;
    if(steady(e.id)) levels=[lvl(e,[{a:'Id',o:'Equals',v:e.id}],false)];
    else {
      var anchor=null;
      for(var n=e.parentElement;n&&n!==document.body&&n!==document.documentElement;n=n.parentElement){ if(steady(n.id)){ anchor=n; break; } }
      var top=anchor||document.body;
      // Under a named ancestor the steps between are plain tags (div > div > span), as the desktop product writes
      // them: page class names like "aviV4d" are made up and change, the id and the shape don't.
      var tail=chain(top,e).map(function(n){ return withEq(n,lvl(n,n===e?key(n):(anchor?[]:anc(n)),true)); });
      levels=[lvl(top,anchor?[{a:'Id',o:'Equals',v:anchor.id}]:[],false)].concat(tail);
      // As short as it can be while still finding only this element; a path under a named ancestor keeps it (like
      // div[Id="quote"] > div > span[Text="410.65"]), so a moved or changed element is still looked for there.
      for(var cut=1;!anchor&&cut<levels.length;cut++){
        var shorter=levels.slice(cut).map(function(x,i){ return i===0?{t:x.t,c:x.c,k:0,q:x.q}:x; });
        if(unique({w:1,l:shorter},e)) levels=shorter; else break;
      }
    }
    sels.push({n:'Default',w:1,l:levels});
    // Position: the same path without its words, for a value that changes (a price): still found in its place.
    var last=levels[levels.length-1], place=null;
    if(levels.length>1 && last.c.some(function(c){ return c.a==='Text'; })){
      var kept=last.c.filter(function(c){ return c.a!=='Text'; });
      place={n:'Position',w:1,l:levels.slice(0,-1).concat([withEq(e,{t:last.t,c:kept,k:last.k,q:-1})])};
      if(!unique(place,e)) place=null;
    }
    var t=own(e);
    // Text: the element by its words; inside its nearest named ancestor when the words alone aren't enough.
    if(t&&t.length<=60){
      var ts={n:'Text',w:1,l:[withEq(e,lvl(e,[{a:'Text',o:'Equals',v:t}],false))]};
      if(!unique(ts,e)){ var nn=nearestNamed(e); ts=nn?{n:'Text',w:1,l:[lvl(nn[0],nn[1],false),lvl(e,[{a:'Text',o:'Equals',v:t}],false)]}:null; }
      if(ts&&unique(ts,e)) sels.push(ts);
    }
    if(place) sels.push(place);
    sels.push({n:'Ordinal',w:1,l:[lvl(document.documentElement,[],false)].concat(chain(document.documentElement,e).map(function(n){ return withEq(n,lvl(n,[],true)); }))});
    var r=e.getBoundingClientRect();
    var label=(e.labels&&e.labels.length)?norm(e.labels[0].innerText):at(e,'aria-label');
    // A field's typed value isn't its name: fields are named by their label, placeholder or name instead.
    return {tag:e.tagName.toLowerCase(), type:at(e,'type'), text:t, label:label, placeholder:at(e,'placeholder'), name:at(e,'name'), id:e.id||'',
      href:at(e,'href'), rect:[Math.round(r.left),Math.round(r.top),Math.round(r.width),Math.round(r.height)], sels:sels};
  }
  return {all:all, find:find, capture:capture, matches:matches};
})();
""".trimIndent()

    /** Reads the `sels` part of a capture back to JSON for [toJson]-style use (tests and the recorder). */
    fun selectorsJson(captured: String): String = runCatching { json.parseToJsonElement(captured).jsonObject["sels"]!!.jsonArray.toString() }.getOrDefault("[]")
}
