package com.example.shiina.core.cap.web

import com.example.shiina.core.safety.guard.JsSource
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * The entry point handing `shiina.*` calls in page scripts (web_script) to Shiina. The port only relays:
 * every call goes to [call] exactly as written, and the return value (`{ok, value}` or `{ok:false, error, message}`) goes back to the script exactly as returned.
 * Page-reading calls (query, queryAll, text) return `{ok:true, read:{...}}`: arguments already validated and counted, read by the port in the reading world as directed.
 */
interface ScriptBridge {
    /** Throw [ScriptAbort] to end the whole script (over the cap, confirmation needed, guard stopped it, page handed to the user). */
    suspend fun call(op: String, args: JsonObject): JsonObject
    /** `shiina.log`: does not wait for a reply. */
    fun log(text: String)
}

class ScriptAbort(val error: String, message: String) : Exception(message)

sealed interface ScriptRun {
    /** Finished; [valueJson] is the return value's JSON (null when there is no return value). */
    data class Done(val valueJson: String?) : ScriptRun
    /** The whole page navigated away; the script stops here. */
    data object Navigated : ScriptRun
    /** [error]: script_error | timeout | devtools_unavailable | no_tab_open, or [ScriptAbort]'s error code. [line] is the line number in the script (from 1). */
    data class Failed(val error: String, val message: String, val line: Int? = null) : ScriptRun
}

/** One `shiina.*` call in a page script. [id] 0 means do not wait for a reply (log). */
data class ScriptCall(val id: Int, val op: String, val args: JsonObject)

/**
 * How page scripts work: model code gets no page object at all (by construction, not by a ban list).
 * - Script world: a fresh isolated world whose prelude does two things - compile the model code with a previously stored AsyncFunction, and shadow every name on
 *   this world's global object (prototype chain included) as a parameter with undefined, allowlisting only [ALLOWED_GLOBALS] (pure ECMAScript built-ins, cannot touch the DOM);
 *   then seal every route that runs a string as code or reaches the global object (the Function constructor family, eval, call-stack APIs). Model code can use only `shiina`,
 *   and every `shiina` call is a JSON message sent to Shiina; what comes back is JSON too.
 * - Reading world: another isolated world holding only the fixed [READER] (written by Shiina itself), reading the DOM by validated arguments and returning plain data (password-like values masked);
 *   model code is not in that world and cannot reach any object it holds.
 */
object PageScriptProtocol {
    const val SOURCE_URL = "shiina-script.js"
    const val PRELUDE_URL = "shiina-prelude.js"
    /** Cap for a single shiina.wait (milliseconds). */
    const val MAX_WAIT_MS = 10_000
    const val WORLD_PREFIX = "shiina-script-"
    const val READER_WORLD_PREFIX = "shiina-reader-"
    /** What a script gets for a password-like input's value (the same masking as the run record). */
    const val SECRET_MASK = "***"

    /**
     * Inputs whose values are not read: the same rule as the page-reading script (page.js) - password fields, hidden fields,
     * and fields whose autocomplete marks them as password or bank card. Verification-code fields (one-time-code) are read normally: a code is meant to be seen by Shiina and filled in.
     */
    val SECRET_AUTOCOMPLETE = listOf("current-password", "new-password", "cc-number", "cc-csc", "cc-exp", "cc-exp-month", "cc-exp-year")
    val SECRET_INPUT_TYPES = listOf("password", "hidden")

    /** Global names usable in model code: only ECMAScript's own values and functions; none can reach the DOM or the global object. */
    val ALLOWED_GLOBALS = listOf(
        "undefined", "NaN", "Infinity", "Object", "Array", "Number", "Boolean", "String", "Symbol", "BigInt", "Date", "RegExp", "Promise",
        "Map", "Set", "WeakMap", "WeakSet", "WeakRef", "JSON", "Math", "Intl", "Reflect", "Proxy",
        "Error", "AggregateError", "EvalError", "RangeError", "ReferenceError", "SyntaxError", "TypeError", "URIError",
        "ArrayBuffer", "DataView", "Int8Array", "Uint8Array", "Uint8ClampedArray", "Int16Array", "Uint16Array", "Int32Array", "Uint32Array",
        "Float32Array", "Float64Array", "BigInt64Array", "BigUint64Array",
        "parseInt", "parseFloat", "isNaN", "isFinite", "encodeURI", "encodeURIComponent", "decodeURI", "decodeURIComponent", "Iterator",
    )

    /** Not usable as parameter names (strict-mode reserved words); eval is sealed separately. */
    internal val RESERVED = listOf(
        "eval", "arguments", "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete", "do", "else", "enum",
        "export", "extends", "false", "finally", "for", "function", "if", "import", "in", "instanceof", "new", "null", "return", "super",
        "switch", "this", "throw", "true", "try", "typeof", "var", "void", "while", "with", "yield", "let", "static", "implements",
        "interface", "package", "private", "protected", "public", "await", "async", "shiina",
    )

    /** Lines before line 1 of the model code in the compiled source (`(async function anonymous(...`, `) {`, `'use strict';`, `return (async () => {`). */
    private const val LINE_OFFSET = 4

    private val json = ShiinaJson.lenientKeys

    private fun js(v: List<String>): String = v.joinToString(",", "[", "]") { JsonPrimitive(it).toString() }

    /**
     * The prelude installed into the script world: stash the needed originals, seal the string-as-code routes, compute the names to shadow, define `__shiinaRun`.
     * Each shiina call goes into the outbox with a number; Kotlin keeps one [TAKE] hanging (handed back on the next message), and results return through `__shiinaSettle(id, r)`;
     * `__shiinaEnd()` fails every later call and hands the hanging [TAKE] null. No DevTools binding: binding opens Runtime, and with it open the page can notice the debugger.
     */
    val PRELUDE: String = """
(() => {
  'use strict';
  const G = globalThis, O = Object;
  if (O.prototype.hasOwnProperty.call(G, '__shiinaRun')) return;
  const AsyncFunction = O.getPrototypeOf(async function () {}).constructor;
  const stringify = JSON.stringify, apply = Reflect.apply, timer = G.setTimeout, freeze = O.freeze;
  const fixed = (o, k, v) => { try { O.defineProperty(o, k, { value: v, writable: false, enumerable: false, configurable: false }); } catch (e) {} };
  const unavailable = function () { throw new TypeError('not available in web_script: the script has no access to the page; use shiina.*'); };
  // Running strings as code (runs in global scope, can reach the global object), call-stack APIs (can reach functions and this)
  for (const f of [function () {}, async function () {}, function* () {}, async function* () {}]) fixed(O.getPrototypeOf(f), 'constructor', unavailable);
  fixed(G, 'eval', unavailable);
  fixed(G, 'Function', unavailable);
  fixed(G.Error, 'prepareStackTrace', undefined);

  const pending = new Map();
  let seq = 0, ended = false;
  // Outbox: the __shiinaTake Kotlin is hanging on waits in takers, handed back one per message
  const outbox = [], takers = [];
  const post = (s) => { const t = takers.shift(); if (t) t(s); else outbox.push(s); };
  fixed(G, '__shiinaTake', () => new Promise((r) => {
    if (outbox.length) r(outbox.shift()); else if (ended) r(null); else takers.push(r);
  }));
  const call = (op, args) => new Promise((resolve, reject) => {
    if (ended) { reject(new Error('script_ended')); return; }
    const id = ++seq;
    pending.set(id, { resolve, reject });
    post(stringify({ id, op, args: args || {} }));
  });
  fixed(G, '__shiinaSettle', (id, r) => {
    const p = pending.get(id);
    if (!p) return;
    pending.delete(id);
    if (r && r.ok) { p.resolve(r.value); return; }
    const e = new Error(((r && r.error) || 'failed') + (r && r.message ? ': ' + r.message : ''));
    e.code = r && r.error;
    p.reject(e);
  });
  fixed(G, '__shiinaEnd', () => {
    ended = true;
    for (const p of pending.values()) p.reject(new Error('script_ended'));
    pending.clear();
    for (const t of takers.splice(0)) t(null);
  });
  const sleep = (ms) => new Promise((r) => timer(r, ms));
  const refOf = (r) => (r && typeof r === 'object') ? r.ref : r;
  const str = (x) => { if (typeof x === 'string') return x; try { return stringify(x); } catch (e) { return String(x); } };
  const shiina = freeze({
    snapshot: () => call('snapshot'),
    read: (opts) => call('read', opts || {}),
    query: (selector, opts) => call('query', { selector, ...(opts || {}) }),
    queryAll: (selector, opts) => call('queryAll', { selector, ...(opts || {}) }),
    text: (selector, opts) => call('text', { selector: selector || 'body', ...(opts || {}) }),
    tap: (ref) => call('tap', { ref: refOf(ref) }),
    type: (ref, text, opts) => call('type', { ref: refOf(ref), text, enter: !!(opts && opts.enter) }),
    scroll: (direction, opts) => call('scroll', { direction, ...(opts || {}) }),
    navigate: (url) => call('navigate', { url }),
    wait: async (w) => {
      if (typeof w === 'number') { await sleep(Math.max(0, Math.min(w, $MAX_WAIT_MS))); return true; }
      if (!w || typeof w.text !== 'string' || !w.text) throw new Error('invalid_arguments: shiina.wait takes milliseconds or {text, timeoutMs}');
      return call('waitText', { text: w.text, timeoutMs: w.timeoutMs });
    },
    log: (...xs) => { if (!ended) post(stringify({ id: 0, op: 'log', args: { text: xs.map(str).join(' ') } })); },
  });

  // Shadow every name on this world's global object (prototype chain included), allowlisting only pure ECMAScript built-ins
  const ALLOWED = new Set(${js(ALLOWED_GLOBALS)});
  const RESERVED = new Set(${js(RESERVED)});
  const names = new Set(['globalThis', 'window', 'self', 'document', 'location', 'top', 'parent', 'frames', 'opener']);
  for (let o = G; o; o = O.getPrototypeOf(o)) for (const k of O.getOwnPropertyNames(o)) {
    if (/^[A-Za-z_$][\w$]*$/.test(k) && !ALLOWED.has(k) && !RESERVED.has(k)) names.add(k);
  }
  names.add('__shiinaRun');
  const shadow = [...names];
  const blanks = shadow.map(() => undefined);
  fixed(G, '__shiinaRun', (code) => {
    // Model code sits inside an inner arrow function: names it declares (even ones shadowing the same names) live in their own scope and do not collide with parameters
    const fn = new AsyncFunction(...shadow, 'shiina', "'use strict';\nreturn (async () => {\n" + code + '\n})();\n//# sourceURL=$SOURCE_URL');
    return apply(fn, undefined, [...blanks, shiina]).then((r) => (r === undefined ? null : stringify(r)));
  });
})();
//# sourceURL=$PRELUDE_URL
""".trimStart()

    /** Expression that runs the model code (evaluated in the script world, awaiting the Promise). */
    fun run(code: String): String = "globalThis.__shiinaRun(${JsonPrimitive(code)})"

    /**
     * Model code may not contain import (checked lexically; blocked when it appears outside strings, comments and regexes): dynamic import runs a module in global scope and can reach the global object.
     * Returns a problem description, or null when there is none.
     */
    fun codeProblem(code: String): String? =
        if (JsSource.usesImport(code)) "import is not available in page scripts (write the word only inside strings or comments)" else null

    /**
     * The fixed reader in the reading world: reads the DOM by `{mode, selector, fields, limit, maxChars}` and returns plain data only.
     * mode: one (the first), all (list and total), count (how many), text (joined visible text), has (whether this page text contains [selector]).
     * Password-like values and the value attribute are masked; on* attributes are not given.
     */
    val READER: String = """
(() => {
  'use strict';
  if (Object.prototype.hasOwnProperty.call(globalThis, '__shiinaRead')) return;
  const MASK = '$SECRET_MASK';
  const SECRET_AC = new Set(${js(SECRET_AUTOCOMPLETE)});
  const SECRET_TYPES = new Set(${js(SECRET_INPUT_TYPES)});
  const secret = (el) => {
    if (el instanceof HTMLInputElement && SECRET_TYPES.has(String(el.type).toLowerCase())) return true;
    if (!(el instanceof HTMLInputElement) && !(el instanceof HTMLTextAreaElement)) return false;
    const ac = el.getAttribute('autocomplete');
    return !!ac && ac.toLowerCase().split(/\s+/).some((t) => SECRET_AC.has(t));
  };
  const clip = (s, n) => (s.length > n ? s.slice(0, n) : s);
  const textOf = (el) => (secret(el) ? '' : String(el.innerText ?? el.textContent ?? '').trim());
  const item = (el, f, n) => {
    const o = { tag: el.tagName.toLowerCase() };
    if (f.includes('text')) o.text = clip(textOf(el), n);
    if (f.includes('attrs')) {
      o.attrs = {};
      for (const a of el.attributes) {
        const k = a.name.toLowerCase();
        if (k.startsWith('on')) continue;
        o.attrs[k] = k === 'value' && secret(el) ? (a.value ? MASK : '') : clip(a.value, n);
      }
    }
    if (f.includes('value')) {
      o.value = 'value' in el ? (secret(el) ? (el.value ? MASK : '') : clip(String(el.value), n)) : null;
      if (el instanceof HTMLInputElement && (el.type === 'checkbox' || el.type === 'radio')) o.checked = el.checked;
      if (el instanceof HTMLSelectElement) o.selected = Array.from(el.selectedOptions, (x) => clip(x.text, n));
    }
    if (f.includes('box')) {
      const r = el.getBoundingClientRect(), w = innerWidth || 1, h = innerHeight || 1;
      o.box = { x: Math.round(r.x), y: Math.round(r.y), width: Math.round(r.width), height: Math.round(r.height),
        center: { x: Math.round(Math.min(999, Math.max(0, (r.x + r.width / 2) / w * 999))), y: Math.round(Math.min(999, Math.max(0, (r.y + r.height / 2) / h * 999)) ) },
        visible: r.width > 0 && r.height > 0 && r.bottom > 0 && r.right > 0 && r.top < h && r.left < w };
    }
    return o;
  };
  Object.defineProperty(globalThis, '__shiinaRead', { value: (q) => {
    if (q.mode === 'has') return { ok: true, value: String(document.body ? document.body.innerText : '').includes(q.selector) };
    let list;
    try { list = document.querySelectorAll(q.selector); } catch (e) { return { ok: false, error: 'invalid_selector', message: String(e.message) }; }
    if (q.mode === 'count') return { ok: true, value: list.length };
    if (q.mode === 'text') {
      let t = '';
      for (const el of list) { const s = textOf(el); if (s) t += (t ? '\n' : '') + s; if (t.length >= q.maxChars) break; }
      return { ok: true, value: clip(t, q.maxChars) };
    }
    const items = [];
    for (let i = 0; i < list.length && items.length < q.limit; i++) items.push(item(list[i], q.fields, q.maxChars));
    return { ok: true, value: q.mode === 'one' ? (items[0] || null) : { items, total: list.length } };
  } });
})();
""".trimStart()

    /** The expression that reads in the reading world by [spec]. */
    fun read(spec: JsonObject): String = "globalThis.__shiinaRead($spec)"

    /**
     * Fallback: when a script still sent a request, `Network.requestWillBeSent`'s initiator call stack holds the model script or the prelude.
     * Look at the whole stack (async parent chain included).
     */
    fun requestFromScript(params: JsonObject): Boolean {
        var stack = (params["initiator"] as? JsonObject)?.get("stack") as? JsonObject
        var depth = 0
        while (stack != null && depth++ < 32) {
            val frames = stack["callFrames"] as? JsonArray
            if (frames != null && frames.any { ((it as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull in SCRIPT_URLS }) return true
            stack = stack["parent"] as? JsonObject
        }
        return false
    }

    /** Fallback: while a script runs and no shiina action is in flight, the main frame wants to navigate - not caused by a shiina action, so block it all. */
    fun navigationOutsideAction(params: JsonObject, mainFrameId: String, inAction: Boolean): Boolean =
        !inAction && (params["frameId"] as? JsonPrimitive)?.contentOrNull == mainFrameId

    private val SCRIPT_URLS = setOf(SOURCE_URL, PRELUDE_URL)

    /** Expression taking the next message from the outbox (evaluated in the script world, awaiting the Promise; null after finishing). */
    const val TAKE = "globalThis.__shiinaTake()"

    /** One message from the outbox; null when it is not a valid call. */
    fun parseCall(payload: String): ScriptCall? {
        val o = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return null
        val id = (o["id"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it >= 0 } ?: return null
        val op = (o["op"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val args = o["args"] as? JsonObject ?: JsonObject(emptyMap())
        return ScriptCall(id, op, args)
    }

    /** Send back the result of call [id]. The result is a JSON object literal, embedded directly in the expression. */
    fun settle(id: Int, result: JsonObject): String = "globalThis.__shiinaSettle && globalThis.__shiinaSettle($id, $result)"

    const val END = "globalThis.__shiinaEnd && globalThis.__shiinaEnd()"

    private val STACK_LINE = Regex(Regex.escape(SOURCE_URL) + ":(\\d+):\\d+")

    /**
     * `Runtime.evaluate` exceptionDetails -> (description, line number in the script). The line comes from the model script's position in the call stack, converted to the model-written line (from 1);
     * syntax errors have no such stack, so no line number is reported.
     */
    fun error(details: JsonObject): Pair<String, Int?> {
        val exception = details["exception"] as? JsonObject
        val description = (exception?.get("description") as? JsonPrimitive)?.contentOrNull
            ?: (exception?.get("value") as? JsonPrimitive)?.contentOrNull
        val text = (details["text"] as? JsonPrimitive)?.contentOrNull
        val message = description?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() } ?: text ?: "script failed"
        val line = description?.let { STACK_LINE.find(it) }?.groupValues?.get(1)?.toIntOrNull()?.let { it - LINE_OFFSET }?.takeIf { it >= 1 }
        return message to line
    }
}
