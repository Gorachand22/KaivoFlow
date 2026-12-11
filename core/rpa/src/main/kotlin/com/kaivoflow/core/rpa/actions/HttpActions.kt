package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.data.JsonCodec
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import java.io.File
import java.io.InputStream
import java.net.CookieManager
import java.net.HttpCookie
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.Base64

/**
 * Phase 10: the **HTTP** group — talking to websites and web services directly, without a browser: download a
 * page or a file, call a REST API (JSON in and out), or call a SOAP service. Uses Java's own HTTP client, so it
 * behaves the same on the phone and in tests. Cookies are kept between requests (like a browser session) until a
 * step clears them. A Stop ends a request at once.
 */
object HttpActions {
    const val GROUP = "HTTP"

    val FAILED = ErrorSpec("HttpError", "The request failed", "The address couldn't be reached, or the connection broke.")
    val STATUS = ErrorSpec("HttpStatusError", "The server said no", "The server answered with an error status (400 or higher).")
    val TIMEOUT = ErrorSpec("TimeoutError", "Timed out", "The server didn't answer in time.")
    val BAD_HEADER = ErrorSpec("InvalidHeaderError", "Invalid header", "A header line isn't written as Name: value.")

    /** Cookies kept between requests, like a browser keeps them between pages, until a step clears them. */
    private val cookies = CookieManager()
    private const val MAX_TEXT = 20L * 1024 * 1024

    // region Shared options

    private fun advanced() = listOf(
        ParamSpec("Timeout", "Give up after (seconds)", ParamType.Number, "How long to wait for the server", default = "30", advanced = true),
        ParamSpec("FollowRedirects", "Follow redirects", ParamType.Bool, "Go on to the new address when the server says the page moved", default = "True", advanced = true),
        ParamSpec("ClearCookies", "Clear cookies first", ParamType.Bool, "Start without the cookies earlier requests received", default = "False", advanced = true),
        ParamSpec("UserAgent", "Identify as", ParamType.Text, "The browser name sent to the server (empty: KaivoFlow's own)", optional = true, advanced = true),
        ParamSpec("Auth", "Sign in with", ParamType.Choice, "How to prove who you are", default = "None", options = listOf(
            Option("None", "Nothing"), Option("Basic", "User name and password (Basic)"), Option("Bearer", "A token (Bearer)"),
        ), advanced = true),
        ParamSpec("User", "User name", ParamType.Text, "The user name", visibleWhen = mapOf("Auth" to setOf("Basic")), advanced = true),
        ParamSpec("Password", "Password", ParamType.Text, "The password (use a %variable% to keep it out of the step)", visibleWhen = mapOf("Auth" to setOf("Basic")), advanced = true),
        ParamSpec("Token", "Token", ParamType.Text, "The access token", visibleWhen = mapOf("Auth" to setOf("Bearer")), advanced = true),
    )

    private fun saveParams(textName: String) = listOf(
        ParamSpec("SaveAs", "Save the answer", ParamType.Choice, "As text in a variable, or as a file", default = "Text", options = listOf(
            Option("Text", "As text in a variable (pages, JSON)"), Option("File", "As a file (pictures, PDFs, downloads)"),
        )),
        ParamSpec("Destination", "Save to", ParamType.FilePath, "A folder (the file keeps its name) or a full file path, like Download/report.pdf", visibleWhen = mapOf("SaveAs" to setOf("File"))),
        ParamSpec("IfExists", "If a file with that name is there", ParamType.Choice, "Replace it or keep both", default = "KeepBoth", options = listOf(
            Option("Overwrite", "Replace it"), Option("KeepBoth", "Keep both (add a number)"),
        ), visibleWhen = mapOf("SaveAs" to setOf("File"))),
    )

    // endregion

    /** One request as the step describes it. */
    private class Request(val url: String, val method: String, val headers: List<Pair<String, String>>, val body: ByteArray?, val contentType: String?)

    /** The server's answer. [file] is set when the body was saved to disk instead of read. */
    private class Response(val status: Int, val headers: Map<String, List<String>>, val text: String?, val file: File?, val contentType: String)

    private fun parseHeaders(ctx: ActionContext, key: String): List<Pair<String, String>> =
        ctx.text(key).lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
            val i = line.indexOf(':')
            if (i <= 0) throw RpaError(BAD_HEADER.code, "Headers: '$line' isn't written as Name: value.")
            line.substring(0, i).trim() to line.substring(i + 1).trim()
        }

    private fun send(ctx: ActionContext, req: Request): Response {
        val url = try { URL(req.url.trim()) } catch (e: Exception) { throw RpaError.invalidInput("Address: '${req.url}' isn't a web address (it should start with https://).") }
        if (url.protocol !in setOf("http", "https")) throw RpaError.invalidInput("Address: only http:// and https:// addresses work.")
        if (ctx.bool("ClearCookies")) cookies.cookieStore.removeAll()
        val timeoutMs = (ctx.number("Timeout").coerceIn(1.0, 3600.0) * 1000).toInt()
        var current = url
        var method = req.method
        var body = req.body
        var hops = 0
        while (true) {
            val conn = current.openConnection() as HttpURLConnection
            val hook = ctx.services?.cancellation?.onCancel { conn.disconnect() }
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
                conn.requestMethod = method
                conn.setRequestProperty("User-Agent", ctx.text("UserAgent").ifBlank { "KaivoFlow-RPA/1.0 (Android)" })
                when (ctx.raw("Auth")) {
                    "Basic" -> conn.setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString("${ctx.text("User")}:${ctx.text("Password")}".toByteArray()))
                    "Bearer" -> conn.setRequestProperty("Authorization", "Bearer " + ctx.text("Token").trim())
                }
                cookies.get(current.toURI(), emptyMap())["Cookie"]?.takeIf { it.isNotEmpty() }?.let { conn.setRequestProperty("Cookie", it.joinToString("; ")) }
                req.contentType?.let { conn.setRequestProperty("Content-Type", it) }
                req.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                if (body != null && method !in setOf("GET", "HEAD")) {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                }
                val status = conn.responseCode
                conn.headerFields.filterKeys { it != null && it.equals("Set-Cookie", true) }.values.flatten()
                    .forEach { c -> runCatching { HttpCookie.parse(c).forEach { cookies.cookieStore.add(current.toURI(), it) } } }
                val location = conn.getHeaderField("Location")
                if (status in 300..399 && location != null && ctx.bool("FollowRedirects")) {
                    if (++hops > 10) throw RpaError(FAILED.code, "Too many redirects (more than 10).")
                    current = URL(current, location)
                    // 303 (and 301/302 after a POST, as browsers do) continue with GET and no body.
                    if (status == 303 || (status in 301..302 && method == "POST")) { method = "GET"; body = null }
                    continue
                }
                val stream: InputStream? = if (status >= 400) conn.errorStream else conn.inputStream
                val type = conn.contentType.orEmpty()
                val headers = conn.headerFields.filterKeys { it != null }.mapKeys { it.key!! }
                if (ctx.raw("SaveAs") == "File" && status < 400) {
                    val target = target(ctx, current, conn)
                    stream?.use { input -> target.outputStream().use { input.copyTo(it) } } ?: target.writeBytes(ByteArray(0))
                    ctx.device().fileChanged(target.path)
                    return Response(status, headers, null, target, type)
                }
                val bytes = stream?.use { readCapped(it) } ?: ByteArray(0)
                return Response(status, headers, String(bytes, charsetOf(type)), null, type)
            } catch (e: RpaError) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw RpaError(TIMEOUT.code, "${current.host} didn't answer within ${timeoutMs / 1000} seconds.")
            } catch (e: UnknownHostException) {
                throw RpaError(FAILED.code, "'${current.host}' couldn't be found. Check the address and the internet connection.")
            } catch (e: Exception) {
                if (ctx.services?.cancellation?.isCancelled == true) throw RpaError("RunStoppedError", "The run was stopped.")
                throw RpaError(FAILED.code, "The request to ${current.host} failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                hook?.close()
                conn.disconnect()
            }
        }
    }

    private fun readCapped(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_TEXT) throw RpaError(FAILED.code, "The answer is bigger than 20 MB; save it as a file instead.")
        }
        return out.toByteArray()
    }

    private fun charsetOf(contentType: String): Charset =
        Regex("charset=([^;\\s]+)", RegexOption.IGNORE_CASE).find(contentType)?.groupValues?.get(1)?.trim('"')
            ?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8

    /** Where a downloaded file goes: a folder keeps the server's file name; a path is used as given. */
    private fun target(ctx: ActionContext, url: URL, conn: HttpURLConnection): File {
        if (!ctx.isSet("Destination")) throw RpaError.invalidInput("Save to: choose a folder or file.")
        val dest = Files.one(ctx, "Destination", "Save to")
        var file = if (dest.isDirectory || ctx.raw("Destination").trimEnd().endsWith("/")) {
            dest.mkdirs()
            val fromHeader = conn.getHeaderField("Content-Disposition")?.let { Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
            val name = (fromHeader ?: url.path.substringAfterLast('/')).let { java.net.URLDecoder.decode(it, "UTF-8") }
                .replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "download" }
            File(dest, name)
        } else dest.also { it.parentFile?.mkdirs() }
        if (file.exists() && ctx.raw("IfExists") != "Overwrite") file = Files.freeName(file)
        return file
    }

    private fun headersValue(h: Map<String, List<String>>) = RpaValue.Obj(LinkedHashMap<String, RpaValue>().apply { h.forEach { (k, v) -> put(k, RpaValue.Text(v.joinToString(", "))) } })

    private fun failOnStatus(ctx: ActionContext, r: Response, url: String) {
        if (r.status >= 400 && ctx.bool("FailOnStatus")) {
            val snippet = r.text?.replace(Regex("\\s+"), " ")?.take(160)?.let { if (it.isNotBlank()) " — $it" else "" }.orEmpty()
            throw RpaError(STATUS.code, "The server answered ${r.status} for $url$snippet")
        }
    }

    // region Actions

    val download = action(ActionSpec(
        id = "HTTP.Download", name = "Download from web", group = GROUP, icon = "download",
        description = "Gets a web page's text, or downloads a file (a picture, a PDF, a zip) from a web address.",
        params = listOf(
            ParamSpec("Url", "Address", ParamType.Text, "The page or file address, like https://example.com/report.pdf"),
            ParamSpec("Method", "Method", ParamType.Choice, "GET for almost everything; POST to send form fields", default = "GET", options = listOf(Option("GET", "GET (just get it)"), Option("POST", "POST (send form fields)"))),
            ParamSpec("Form", "Form fields", ParamType.Text, "One per line: name=value", optional = true, visibleWhen = mapOf("Method" to setOf("POST"))),
        ) + saveParams("WebPageText") + listOf(ParamSpec("FailOnStatus", "Fail when the server says no", ParamType.Bool, "Stop with an error for a status of 400 or more", default = "True", advanced = true)) + advanced(),
        outputs = listOf(
            OutputSpec("Text", "WebPageText", "Text value", "The page's text", visibleWhen = mapOf("SaveAs" to setOf("Text"))),
            OutputSpec("File", "DownloadedFile", "File", "The downloaded file", visibleWhen = mapOf("SaveAs" to setOf("File"))),
        ),
        errors = listOf(FAILED, STATUS, TIMEOUT, FileErrors.ACCESS),
        summary = { s -> (if (s["SaveAs"] == "File") "Download ${s.p("Url")} to ${s.p("Destination")}" else "Get the text of ${s.p("Url")}") +
            if (s["SaveAs"] == "File") s.store("File", " and save it as ") else s.store("Text", " into ") },
    )) {
        val form = if (raw("Method") == "POST") text("Form").lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("&") { line ->
            val i = line.indexOf('='); val k = if (i < 0) line else line.substring(0, i); val v = if (i < 0) "" else line.substring(i + 1)
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }.toByteArray() else null
        val url = text("Url")
        val r = send(this, Request(url, raw("Method").ifBlank { "GET" }, emptyList(), form, if (form != null) "application/x-www-form-urlencoded" else null))
        failOnStatus(this, r, url)
        if (r.file != null) output("File", Files.fileValue(r.file)) else output("Text", RpaValue.Text(r.text.orEmpty()))
    }

    private val CONTENT_TYPES = listOf(
        Option("application/json", "JSON"), Option("application/x-www-form-urlencoded", "Form fields"), Option("text/plain", "Plain text"),
        Option("application/xml", "XML"), Option("Custom", "Something else"),
    )

    val callService = action(ActionSpec(
        id = "HTTP.CallService", name = "Call web service", group = GROUP, icon = "plug",
        description = "Calls a web API (REST): choose the method, add headers and a body, and get the answer — JSON answers are also read into an object.",
        params = listOf(
            ParamSpec("Url", "Address", ParamType.Text, "The API address, like https://api.example.com/orders"),
            ParamSpec("Method", "Method", ParamType.Choice, "What to do", default = "GET", options = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS").map { Option(it, it) }),
            ParamSpec("Headers", "Headers", ParamType.Text, "One per line: Name: value", optional = true),
            ParamSpec("ContentType", "Body type", ParamType.Choice, "What the body is", default = "application/json", options = CONTENT_TYPES, visibleWhen = mapOf("Method" to setOf("POST", "PUT", "PATCH", "DELETE"))),
            ParamSpec("CustomType", "Custom body type", ParamType.Text, "Like text/csv", visibleWhen = mapOf("ContentType" to setOf("Custom"))),
            ParamSpec("Body", "Body", ParamType.Text, "What to send, e.g. {\"name\": \"%Name%\"}", optional = true, visibleWhen = mapOf("Method" to setOf("POST", "PUT", "PATCH", "DELETE"))),
            ParamSpec("Accept", "Accept", ParamType.Text, "The answer type you want (empty: any)", optional = true, advanced = true),
        ) + saveParams("WebServiceResponse") + listOf(
            ParamSpec("FailOnStatus", "Fail when the server says no", ParamType.Bool, "Off: keep going and look at StatusCode yourself", default = "False", advanced = true),
            ParamSpec("Trim", "Trim spaces from the answer", ParamType.Bool, "Remove spaces and blank lines at the start and end", default = "True", advanced = true),
        ) + advanced(),
        outputs = listOf(
            OutputSpec("Response", "WebServiceResponse", "Text value", "The answer as text", visibleWhen = mapOf("SaveAs" to setOf("Text"))),
            OutputSpec("Json", "ResponseJson", "Custom object", "The answer read as JSON (blank when it isn't JSON)", visibleWhen = mapOf("SaveAs" to setOf("Text"))),
            OutputSpec("File", "DownloadedFile", "File", "The answer saved as a file", visibleWhen = mapOf("SaveAs" to setOf("File"))),
            OutputSpec("StatusCode", "StatusCode", "Numeric value", "200 = OK, 201 = created, 404 = not found…"),
            OutputSpec("Headers", "ResponseHeaders", "Custom object", "The answer's headers, like %ResponseHeaders['Content-Type']%"),
        ),
        errors = listOf(FAILED, STATUS, TIMEOUT, BAD_HEADER, FileErrors.ACCESS),
        summary = { s -> "Call ${s["Method"].ifBlank { "GET" }} ${s.p("Url")}" + s.store("Response", " and save the answer as ") },
    )) {
        val method = raw("Method").ifBlank { "GET" }
        val hasBody = method in setOf("POST", "PUT", "PATCH", "DELETE") && isSet("Body")
        val type = if (!hasBody) null else if (raw("ContentType") == "Custom") text("CustomType").trim() else raw("ContentType").ifBlank { "application/json" }
        val headers = parseHeaders(this, "Headers") + (if (isSet("Accept")) listOf("Accept" to text("Accept")) else emptyList())
        val url = text("Url")
        val r = send(this, Request(url, method, headers, if (hasBody) text("Body").toByteArray(Charsets.UTF_8) else null, type?.let { if (it.startsWith("text/") || it.contains("json") || it.contains("xml")) "$it; charset=utf-8" else it }))
        failOnStatus(this, r, url)
        output("StatusCode", RpaValue.Num(r.status.toDouble()))
        output("Headers", headersValue(r.headers))
        if (r.file != null) { output("File", Files.fileValue(r.file)); return@action }
        val body = r.text.orEmpty().let { if (bool("Trim")) it.trim() else it }
        output("Response", RpaValue.Text(body))
        val looksJson = r.contentType.contains("json", true) || body.startsWith("{") || body.startsWith("[")
        output("Json", if (looksJson) runCatching { JsonCodec.parse(body) }.getOrDefault(RpaValue.Blank) else RpaValue.Blank)
    }

    val callSoap = action(ActionSpec(
        id = "HTTP.CallSoap", name = "Call SOAP web service", group = GROUP, icon = "plug",
        description = "Calls an older XML (SOAP) web service: sends the XML envelope you write and gets the XML answer.",
        params = listOf(
            ParamSpec("Url", "Endpoint", ParamType.Text, "The service address"),
            ParamSpec("SoapAction", "SOAP action", ParamType.Text, "The operation's action name (from the service's description)", optional = true),
            ParamSpec("Version", "SOAP version", ParamType.Choice, "Which kind of envelope", default = "1.1", options = listOf(Option("1.1", "SOAP 1.1"), Option("1.2", "SOAP 1.2"))),
            ParamSpec("Body", "Request (XML)", ParamType.Text, "The whole <soap:Envelope>…</soap:Envelope>"),
            ParamSpec("Headers", "Extra headers", ParamType.Text, "One per line: Name: value", optional = true, advanced = true),
            ParamSpec("FailOnStatus", "Fail when the server says no", ParamType.Bool, "Stop with an error for a status of 400 or more (SOAP faults use 500)", default = "False", advanced = true),
            ParamSpec("Trim", "Trim spaces from the answer", ParamType.Bool, "Remove spaces at the start and end", default = "True", advanced = true),
        ) + advanced(),
        outputs = listOf(
            OutputSpec("Response", "SoapServiceResponse", "Text value", "The XML answer"),
            OutputSpec("StatusCode", "StatusCode", "Numeric value", "200 = OK, 500 = a SOAP fault"),
            OutputSpec("Headers", "SoapServiceResponseHeaders", "Custom object", "The answer's headers"),
        ),
        errors = listOf(FAILED, STATUS, TIMEOUT, BAD_HEADER),
        summary = { s -> "Call the SOAP service ${s.p("Url")}" + s.store("Response", " and save the answer as ") },
    )) {
        val v12 = raw("Version") == "1.2"
        val action = text("SoapAction").trim()
        val type = if (v12) "application/soap+xml; charset=utf-8" + (if (action.isNotEmpty()) "; action=\"$action\"" else "") else "text/xml; charset=utf-8"
        val headers = parseHeaders(this, "Headers") + if (!v12 && action.isNotEmpty()) listOf("SOAPAction" to "\"$action\"") else emptyList()
        val url = text("Url")
        val r = send(this, Request(url, "POST", headers, text("Body").toByteArray(Charsets.UTF_8), type))
        failOnStatus(this, r, url)
        output("Response", RpaValue.Text(r.text.orEmpty().let { if (bool("Trim")) it.trim() else it }))
        output("StatusCode", RpaValue.Num(r.status.toDouble()))
        output("Headers", headersValue(r.headers))
    }

    // endregion

    val all: List<RpaAction> = listOf(download, callService, callSoap)

    /** For tests: forget the kept cookies. */
    internal fun clearCookies() = cookies.cookieStore.removeAll()
}
