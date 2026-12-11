package com.kaivoflow.feature.browser.engine

import com.kaivoflow.core.browser.UrlPattern
import com.kaivoflow.core.browser.UserScript
import org.json.JSONObject

/** Wraps user scripts so one broken script cannot stop the page or the others. */
internal object UserScriptRunner {
    fun wrap(script: UserScript): String =
        "(function(){try{\n${script.code}\n}catch(e){console.error('KaivoFlow userscript \"' + ${JSONObject.quote(script.name)} + '\" failed', e);}})();"

    /** One document-start script that runs each start script only where its patterns match. */
    fun documentStart(scripts: List<UserScript>): String = buildString {
        append("(function(){var u=location.href;")
        scripts.forEach { s ->
            val inc = s.matches.joinToString(",") { JSONObject.quote(UrlPattern.toJsRegex(it)) }
            val exc = s.excludes.joinToString(",") { JSONObject.quote(UrlPattern.toJsRegex(it)) }
            append("if([").append(inc).append("].some(function(p){return new RegExp(p).test(u);})&&![").append(exc)
                .append("].some(function(p){return new RegExp(p).test(u);})){").append(wrap(s)).append("}")
        }
        append("})();")
    }
}
