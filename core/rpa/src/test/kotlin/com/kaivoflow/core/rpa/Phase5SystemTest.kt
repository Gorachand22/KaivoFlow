package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.actions.SavedValueStore
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.actions.DeviceNeeds
import com.kaivoflow.core.rpa.actions.SystemErrors
import com.kaivoflow.core.rpa.data.ValueCodec
import com.kaivoflow.core.rpa.model.ErrorHandler
import com.kaivoflow.core.rpa.model.ErrorRule
import com.kaivoflow.core.rpa.model.OnErrorPolicy
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 5: System — apps, waiting, ping and saved values, against a fake phone. */
class Phase5SystemTest {

    /** A phone whose open app, clock and network the test controls. */
    private class FakePhone : DevicePort {
        val apps = mutableListOf(AppInfo("com.whatsapp", "WhatsApp"), AppInfo("com.android.chrome", "Chrome"))
        var onScreen: String? = "com.launcher"
        var usageAccess = true
        var clock = 0L
        val opened = mutableListOf<Pair<String, String?>>()
        val closed = mutableListOf<String>()
        /** Called on every look at the screen, so a test can change what is open over time. */
        var onLook: () -> Unit = {}
        override fun installedApps() = apps
        override fun isInstalled(packageName: String) = apps.any { it.packageName == packageName }
        override fun appOnScreen(): String? { if (!usageAccess) throw SystemErrors.usageAccess(); onLook(); return onScreen }
        override fun openApp(packageName: String, link: String?) { opened += packageName to link; onScreen = packageName }
        override fun closeApp(packageName: String): Boolean { closed += packageName; if (onScreen == packageName) onScreen = "com.launcher"; return true }
        override fun ping(host: String, timeoutMs: Int) = if (host == "nowhere.invalid") throw RpaError("PingError", "Unknown host") else PingReply(host != "10.255.255.1", 23)
        override val savedValues: SavedValueStore = MemorySavedValues()
        override fun now() = clock
    }

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap(), onError: OnErrorPolicy = OnErrorPolicy()) =
        RpaStep("s${n++}", action, params.toMap(), outputs, onError = onError)
    private fun set(name: String, value: String) = step("Variables.SetVariable", "Value" to value, outputs = mapOf("Variable" to name))
    private fun end() = step("Control.End")
    private fun app(pkg: String) = arrayOf("App" to pkg, "AppName" to pkg.substringAfterLast('.'))

    private fun flow(vararg steps: RpaStep, id: String = "f") = RpaFlow(id, subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList())))

    /** Runs to the end; each poll advances the fake clock by its delay (like the app waiting for real). */
    private fun run(phone: FakePhone, vararg steps: RpaStep, id: String = "f"): RpaRun {
        val r = RpaRun(flow(*steps, id = id), device = phone)
        r.start()
        var guard = 0
        while (!r.isDone && guard++ < 10_000) r.executeNext()?.pollInMs?.let { phone.clock += it }
        return r
    }

    // region Apps

    @Test fun ifAppChecksTheScreenAndInstalledApps() {
        val phone = FakePhone().apply { onScreen = "com.whatsapp" }
        val r = run(phone,
            step("Control.IfApp", "Condition" to "OnScreen", *app("com.whatsapp")), set("A", "open"), end(),
            step("Control.IfApp", "Condition" to "NotInstalled", *app("com.missing")), set("B", "missing"), end(),
            step("Control.IfApp", "Condition" to "Installed", *app("com.android.chrome")), set("C", "yes"), step("Control.Else"), set("C", "no"), end(),
        )
        assertEquals(RunState.Finished, r.state)
        assertEquals(Text("open"), r.variables["A"]); assertEquals(Text("missing"), r.variables["B"]); assertEquals(Text("yes"), r.variables["C"])
    }

    @Test fun ifAppWithoutUsageAccessCanBeHandledByItsOwnOnError() {
        val phone = FakePhone().apply { usageAccess = false }
        val failing = run(phone, step("Control.IfApp", "Condition" to "OnScreen", *app("com.whatsapp")), end())
        assertEquals(SystemErrors.USAGE_ACCESS.code, failing.lastError!!.code)
        val handled = OnErrorPolicy(handlers = listOf(ErrorHandler(rules = listOf(ErrorRule(ErrorRule.Kind.SetVariable, "Note", "no access")), outcome = ErrorHandler.Outcome.GoToNextAction)))
        val ok = run(phone, step("Control.IfApp", "Condition" to "OnScreen", *app("com.whatsapp"), onError = handled), end(), set("After", "1"))
        assertEquals(RunState.Finished, ok.state)
        assertEquals(Text("no access"), ok.variables["Note"])
    }

    @Test fun waitForAppPollsUntilItOpens() {
        val phone = FakePhone()
        phone.onLook = { if (phone.clock >= 1500) phone.onScreen = "com.whatsapp" }
        val r = run(phone, step("System.WaitForApp", *app("com.whatsapp"), "WaitFor" to "Open"), set("After", "1"))
        assertEquals(RunState.Finished, r.state)
        assertTrue(phone.clock >= 1500)
        assertEquals(Num(1.0), r.variables["After"])
    }

    @Test fun waitForAppTimesOut() {
        val phone = FakePhone()
        val r = run(phone, step("System.WaitForApp", *app("com.whatsapp"), "WaitFor" to "Open", "FailAfter" to "True", "Timeout" to "3"))
        assertEquals(RunState.Failed, r.state)
        assertEquals("TimeoutError", r.lastError!!.code)
        assertTrue(phone.clock in 3000..3600)
    }

    @Test fun openAppOpensOnceThenWaitsUntilClosed() {
        val phone = FakePhone()
        phone.onLook = { if (phone.clock >= 2000) phone.onScreen = "com.launcher" }
        val r = run(phone, step("System.OpenApp", *app("com.android.chrome"), "Link" to "https://example.com", "After" to "Closed"))
        assertEquals(RunState.Finished, r.state)
        assertEquals(listOf("com.android.chrome" to "https://example.com"), phone.opened)
    }

    @Test fun openAndCloseFailForMissingApps() {
        val phone = FakePhone()
        assertEquals("AppNotInstalledError", run(phone, step("System.OpenApp", *app("com.missing"))).lastError!!.code)
        val r = run(phone, step("System.OpenApp", *app("com.whatsapp")), step("System.CloseApp", *app("com.whatsapp")))
        assertEquals(RunState.Finished, r.state)
        assertEquals(listOf("com.whatsapp"), phone.closed)
        assertEquals("com.launcher", phone.onScreen)
    }

    // endregion

    @Test fun pingGivesTheAnswerAndTime() {
        val phone = FakePhone()
        val r = run(phone, step("System.Ping", "Host" to "example.com", "Timeout" to "5000"), step("System.Ping", "Host" to "10.255.255.1", outputs = mapOf("PingResult" to "Dead", "RoundTripTime" to "DeadTime")))
        assertEquals(RpaValue.Bool(true), r.variables["PingResult"]); assertEquals(Num(23.0), r.variables["RoundTripTime"])
        assertEquals(RpaValue.Bool(false), r.variables["Dead"])
        assertEquals("PingError", run(phone, step("System.Ping", "Host" to "nowhere.invalid")).lastError!!.code)
    }

    // region Saved values

    @Test fun savedValuesKeepTheirKindAndScope() {
        val phone = FakePhone()
        run(phone, set("L", "%[1, 2, 3]%"), step("System.SaveValue", "Name" to "Numbers", "Value" to "%L%", "Scope" to "Flow"),
            step("System.SaveValue", "Name" to "Shared", "Value" to "42", "Scope" to "All"), id = "first")
        val other = run(phone,
            step("System.GetSavedValue", "Name" to "Shared", "Scope" to "Flow", outputs = mapOf("SavedValue" to "S")),
            step("System.GetSavedValue", "Name" to "Numbers", "Scope" to "Flow", outputs = mapOf("SavedValue" to "N")), id = "second")
        assertEquals("falls back to the values shared by all flows", Text("42"), other.variables["S"])
        assertEquals("another flow can't see this flow's values", "SavedValueNotFoundError", other.lastError!!.code)
        val again = run(phone, step("System.GetSavedValue", "Name" to "Numbers", outputs = mapOf("SavedValue" to "N")), id = "first")
        assertEquals(3, (again.variables["N"] as RpaValue.ListV).items.size)
    }

    @Test fun deleteSavedValue() {
        val phone = FakePhone()
        val r = run(phone, step("System.SaveValue", "Name" to "Token", "Value" to "abc"), step("System.DeleteSavedValue", "Name" to "Token"),
            step("System.DeleteSavedValue", "Name" to "Token"))
        assertEquals("SavedValueNotFoundError", r.lastError!!.code)
    }

    @Test fun valueCodecKeepsEveryKind() {
        val table = RpaValue.Table(listOf("A", "B"), listOf(listOf(Num(1.0), Text("x"))))
        val obj = RpaValue.Obj(linkedMapOf("k" to RpaValue.Bool(true)), kind = "Error")
        for (v in listOf(Text("hi"), Num(2.5), RpaValue.Bool(false), RpaValue.ListV(listOf(Num(1.0), Text("a"))), table, obj, RpaValue.Blank)) {
            assertEquals(v, ValueCodec.decode(ValueCodec.encode(v)))
        }
    }

    // endregion

    @Test fun usageAccessIsNeededOnlyForLookingAtTheScreen() {
        assertTrue(DeviceNeed.UsageAccess in DeviceNeeds.of(step("Control.IfApp", "Condition" to "OnScreen")))
        assertFalse(DeviceNeed.UsageAccess in DeviceNeeds.of(step("Control.IfApp", "Condition" to "Installed")))
        assertFalse(DeviceNeed.UsageAccess in DeviceNeeds.of(step("System.OpenApp", "After" to "Continue")))
        assertTrue(DeviceNeed.UsageAccess in DeviceNeeds.of(step("System.OpenApp", "After" to "Closed")))
        assertTrue(DeviceNeed.UsageAccess in DeviceNeeds.of(step("System.WaitForApp")))
        assertFalse(DeviceNeed.UsageAccess in DeviceNeeds.of(step("System.Ping")))
    }

    @Test fun summariesReadWell() {
        assertEquals("If whatsapp is on screen then", StepSummary.plain(step("Control.IfApp", "Condition" to "OnScreen", *app("com.whatsapp"))))
        assertEquals("Open chrome on 'https://x.com' and wait until it's on screen", StepSummary.plain(step("System.OpenApp", *app("com.android.chrome"), "Link" to "https://x.com", "After" to "OnScreen")))
        assertEquals("Wait until whatsapp closes (at most 5 seconds)", StepSummary.plain(step("System.WaitForApp", *app("com.whatsapp"), "WaitFor" to "Close", "FailAfter" to "True", "Timeout" to "5")))
        assertEquals("Save 42 as 'Count' for all flows", StepSummary.plain(step("System.SaveValue", "Name" to "Count", "Value" to "42", "Scope" to "All")))
        assertNotNull(StepSummary.plain(step("System.Ping", "Host" to "example.com")))
        assertFalse(StepSummary.plain(step("System.CloseApp", *app("com.whatsapp"))).isBlank())
    }
}
