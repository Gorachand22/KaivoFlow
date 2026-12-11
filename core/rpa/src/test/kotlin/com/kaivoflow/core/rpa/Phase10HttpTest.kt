package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.HttpActions
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PhoneFolder
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files as NioFiles

/** Phase 10: HTTP — pages, files, REST APIs and SOAP against a small local server. */
class Phase10HttpTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private val folder = NioFiles.createTempDirectory("rpa-http").toFile()
    private val seen = mutableListOf<String>()

    @Before fun startServer() {
        HttpActions.clearCookies()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun route(path: String, handler: (com.sun.net.httpserver.HttpExchange) -> Pair<Int, String>) = server.createContext(path) { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            seen += "${ex.requestMethod} ${ex.requestURI.path} ${ex.requestHeaders.getFirst("Content-Type").orEmpty()} ${ex.requestHeaders.getFirst("Authorization").orEmpty()} ${ex.requestHeaders.getFirst("Cookie").orEmpty()} $body".trim()
            val (status, text) = handler(ex)
            val bytes = text.toByteArray()
            ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
        }
        route("/page") { 200 to "<h1>Hello</h1>" }
        route("/login") { ex -> ex.responseHeaders.add("Set-Cookie", "session=abc; Path=/"); ex.responseHeaders.add("Location", "/page"); 302 to "" }
        route("/api/orders") { ex ->
            ex.responseHeaders.add("Content-Type", "application/json")
            if (ex.requestMethod == "POST") 201 to """{"id": 7, "status": "created"}""" else 200 to """[{"id": 1, "total": 9.5}, {"id": 2, "total": 20}]"""
        }
        route("/missing") { 404 to "Not here" }
        route("/files/report.pdf") { ex -> ex.responseHeaders.add("Content-Type", "application/pdf"); 200 to "%PDF-1.4 fake" }
        route("/soap") { ex -> ex.responseHeaders.add("Content-Type", "text/xml"); 200 to "<Envelope><Body><Rate>83.2</Rate></Body></Envelope>" }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun stop() { server.stop(0); folder.deleteRecursively() }

    private val phone = object : DevicePort {
        override fun installedApps() = emptyList<AppInfo>()
        override fun isInstalled(packageName: String) = false
        override fun appOnScreen(): String? = null
        override fun openApp(packageName: String, link: String?) = Unit
        override fun closeApp(packageName: String) = true
        override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
        override val savedValues = MemorySavedValues()
        override fun now() = 0L
        override fun appFolder() = folder.path
        override fun phoneFolder(folder: PhoneFolder) = this@Phase10HttpTest.folder.path
    }

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)
    private fun run(vararg steps: RpaStep, vars: Map<String, RpaValue> = emptyMap()): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), initialVariables = vars, device = phone)
        r.start(); while (!r.isDone) r.executeNext()
        return r
    }
    private fun ok(r: RpaRun) = assertEquals("run failed: ${r.lastError?.code} ${r.lastError?.message}", RunState.Finished, r.state)

    @Test fun pagesAndFilesDownload() {
        val r = run(
            step("HTTP.Download", "Url" to "$base/page"),
            step("HTTP.Download", "Url" to "$base/files/report.pdf", "SaveAs" to "File", "Destination" to "downloads/"),
            step("HTTP.Download", "Url" to "$base/files/report.pdf", "SaveAs" to "File", "Destination" to "downloads/", outputs = mapOf("File" to "Second")),
        )
        ok(r)
        assertEquals(Text("<h1>Hello</h1>"), r.variables["WebPageText"])
        assertEquals("report.pdf", (r.variables["DownloadedFile"] as RpaValue.Obj).fields["Name"]!!.asText())
        assertEquals("report (2).pdf", (r.variables["Second"] as RpaValue.Obj).fields["Name"]!!.asText())
        assertEquals("%PDF-1.4 fake", File(folder, "downloads/report.pdf").readText())
    }

    @Test fun redirectsKeepCookiesLikeABrowser() {
        val r = run(step("HTTP.Download", "Url" to "$base/login"), step("HTTP.Download", "Url" to "$base/page", outputs = mapOf("Text" to "Again")))
        ok(r)
        assertEquals(Text("<h1>Hello</h1>"), r.variables["WebPageText"])
        assertTrue(seen.toString(), seen.last().contains("session=abc"))
    }

    @Test fun restCallsReadJsonAndSendBodiesAndTokens() {
        val r = run(
            step("HTTP.CallService", "Url" to "$base/api/orders"),
            step("Variables.SetVariable", "Value" to "%ResponseJson[1].total%", outputs = mapOf("Variable" to "Total")),
            step("HTTP.CallService", "Url" to "$base/api/orders", "Method" to "POST", "Body" to """{"item": "%Item%"}""", "Auth" to "Bearer", "Token" to "t0k",
                outputs = mapOf("Json" to "Created", "StatusCode" to "Code")),
            vars = mapOf("Item" to Text("Tea")),
        )
        ok(r)
        assertEquals(Num(20.0), r.variables["Total"])
        assertEquals(Num(201.0), r.variables["Code"])
        assertEquals(Text("created"), (r.variables["Created"] as RpaValue.Obj).fields["status"])
        assertTrue(seen.toString(), seen.last().startsWith("POST /api/orders application/json; charset=utf-8 Bearer t0k"))
        assertTrue(seen.last().endsWith("""{"item": "Tea"}"""))
    }

    @Test fun errorStatusesAreValuesOrErrorsAsChosen() {
        val soft = run(step("HTTP.CallService", "Url" to "$base/missing"))
        ok(soft)
        assertEquals(Num(404.0), soft.variables["StatusCode"])
        val hard = run(step("HTTP.CallService", "Url" to "$base/missing", "FailOnStatus" to "True"))
        assertEquals("HttpStatusError", hard.lastError!!.code)
        assertTrue(hard.lastError!!.message.contains("404") && hard.lastError!!.message.contains("Not here"))
        assertEquals("HttpStatusError", run(step("HTTP.Download", "Url" to "$base/missing")).lastError!!.code)
        assertEquals("InvalidInputError", run(step("HTTP.Download", "Url" to "ftp://x")).lastError!!.code)
        assertEquals("InvalidHeaderError", run(step("HTTP.CallService", "Url" to "$base/page", "Headers" to "no colon here")).lastError!!.code)
        assertEquals("HttpError", run(step("HTTP.Download", "Url" to "http://does-not-exist.invalid/")).lastError!!.code)
    }

    @Test fun soapServicesGetTheirEnvelopeAndAction() {
        val r = run(step("HTTP.CallSoap", "Url" to "$base/soap", "SoapAction" to "urn:GetRate", "Body" to "<Envelope/>"))
        ok(r)
        assertTrue(r.variables["SoapServiceResponse"]!!.asText().contains("<Rate>83.2</Rate>"))
        assertTrue(seen.toString(), seen.last().startsWith("POST /soap text/xml; charset=utf-8"))
    }

    @Test fun summaries() {
        assertEquals("Call POST 'https://x/api' and save the answer as WebServiceResponse", StepSummary.plain(step("HTTP.CallService", "Url" to "https://x/api", "Method" to "POST")))
        assertEquals("Get the text of 'https://x' into WebPageText", StepSummary.plain(step("HTTP.Download", "Url" to "https://x")))
    }
}
