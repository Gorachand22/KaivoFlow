package com.kaivoflow.core.rpa.script

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import com.kaivoflow.core.rpa.actions.RunCancellation
import com.kaivoflow.core.rpa.data.JsonCodec
import com.kaivoflow.core.rpa.model.RpaValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** What a script produced: its result, what it printed, and the variables it set with `setVar`. */
data class ScriptOutcome(
    val result: RpaValue,
    val printed: String,
    val setVariables: Map<String, RpaValue>,
)

/** Why a script didn't finish: it threw / didn't parse ([message] says where), ran out of time, or was stopped. */
class ScriptFailure(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { Error, Timeout, Stopped }
}

/**
 * Runs JavaScript (ES2020) in the embedded QuickJS engine, sandboxed: no files, network or phone access, a memory
 * cap, and an optional time limit. A fresh engine per run, so scripts never see each other.
 *
 * What a script gets:
 *  • `vars` — the flow's variables, by name, as plain JavaScript values (lists → arrays, data tables → arrays of
 *    row objects, custom objects → objects);
 *  • `setVar(name, value)` — sets (or creates) a flow variable;
 *  • `print(...)` and `console.log/info/warn/error(...)` — lines of the printed output.
 *
 * The result is what the script `return`s, or else the value of its last statement (so `vars.Price * 2` alone
 * works). Values come back with their type: numbers, text, true/false, lists and custom objects.
 */
object JavaScript {
    private const val MEMORY_LIMIT = 64L * 1024 * 1024
    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val json = Json { ignoreUnknownKeys = true }

    fun run(code: String, variables: Map<String, RpaValue>, timeLimitMs: Long? = null, cancellation: RunCancellation? = null): ScriptOutcome {
        if (cancellation?.isCancelled == true) throw ScriptFailure(ScriptFailure.Kind.Stopped, "The run was stopped.")
        val varsJson = JsonObject(variables.filterKeys { NAME.matches(it) }.mapValues { JsonCodec.toElement(it.value) }).toString()
        val program = PRELUDE + "var vars = $varsJson;\n" + "__finish(__run(${JsonPrimitive(code)}));"
        var stopped = false
        val raw: String = try {
            runBlocking(Dispatchers.Unconfined) {
                val js = QuickJs.create(Dispatchers.Unconfined)
                try {
                    js.memoryLimit = MEMORY_LIMIT
                    if (timeLimitMs != null) js.evaluationTimeoutMillis = timeLimitMs.coerceAtLeast(1)
                    val hook = cancellation?.onCancel { stopped = true; js.interruptEvaluation() }
                    try {
                        js.evaluate<String>(program, "script.js", false)
                    } finally {
                        hook?.close()
                    }
                } finally {
                    js.close()
                }
            }
        } catch (e: QuickJsInterruptedException) {
            throw if (stopped) ScriptFailure(ScriptFailure.Kind.Stopped, "The run was stopped.")
            else ScriptFailure(ScriptFailure.Kind.Timeout, "The script didn't finish within ${seconds(timeLimitMs)}.")
        } catch (e: QuickJsException) {
            if (stopped) throw ScriptFailure(ScriptFailure.Kind.Stopped, "The run was stopped.")
            if (timeLimitMs != null && e.message.orEmpty().contains("interrupted", ignoreCase = true)) {
                throw ScriptFailure(ScriptFailure.Kind.Timeout, "The script didn't finish within ${seconds(timeLimitMs)}.")
            }
            throw ScriptFailure(ScriptFailure.Kind.Error, describe(e))
        } catch (e: OutOfMemoryError) {
            throw ScriptFailure(ScriptFailure.Kind.Error, "The script used too much memory.")
        }
        val out = json.parseToJsonElement(raw).jsonObject
        return ScriptOutcome(
            result = out["r"]?.let(JsonCodec::fromElement) ?: RpaValue.Blank,
            printed = out["o"]?.jsonArray?.joinToString("\n") { it.jsonPrimitive.content }.orEmpty(),
            setVariables = (out["s"] as? JsonObject)?.mapValues { JsonCodec.fromElement(it.value) }.orEmpty(),
        )
    }

    /** "ReferenceError: total is not defined (line 3)" from QuickJS's message and stack. */
    private fun describe(e: QuickJsException): String {
        val message = e.message.orEmpty().lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty().ifEmpty { "The script failed." }
        val line = LINE.find(e.stack.orEmpty())?.groupValues?.get(1) ?: LINE.find(e.message.orEmpty())?.groupValues?.get(1)
        return if (line != null) "$message (line $line)" else message
    }

    /** Lines inside the person's code: the indirect eval runs it as its own source named "<input>". */
    private val LINE = Regex("""<input>:(\d+)""")

    private fun seconds(ms: Long?) = when {
        ms == null -> "the time allowed"
        ms % 1000 == 0L -> "${ms / 1000} second" + if (ms == 1000L) "" else "s"
        else -> "${"%.1f".format(ms / 1000.0)} seconds"
    }

    /**
     * Runs the code as a script, so its last statement is the result; code that uses `return` at the top runs as a
     * function body instead. `__finish` turns the result into JSON the flow can read (functions and other values
     * JSON can't hold become blank; dates become their ISO text).
     */
    private val PRELUDE = """
        var __out = [];
        var __set = {};
        function __show(v) {
            if (typeof v === 'string') return v;
            if (v === undefined) return 'undefined';
            try { var s = JSON.stringify(v); return s === undefined ? String(v) : s; } catch (e) { return String(v); }
        }
        function print() { __out.push(Array.prototype.map.call(arguments, __show).join(' ')); }
        var console = { log: print, info: print, warn: print, error: print, debug: print };
        function setVar(name, value) {
            if (typeof name !== 'string' || !/^[A-Za-z_][A-Za-z0-9_]*$/.test(name)) throw new TypeError('setVar: "' + name + '" is not a valid variable name');
            __set[name] = value === undefined ? null : value;
        }
        function __run(src) {
            try {
                return (0, eval)(src);
            } catch (e) {
                // Wrapped on the same line, so line numbers in errors still match the person's code.
                if (e instanceof SyntaxError && /return/.test(String(e.message))) return (0, eval)('(function () {' + src + '\n})()');
                throw e;
            }
        }
        function __finish(r) {
            if (typeof r === 'function' || typeof r === 'symbol') r = null;
            var s = JSON.stringify({ r: r === undefined ? null : r, o: __out, s: __set });
            return s;
        }
    """.trimIndent() + "\n"
}
