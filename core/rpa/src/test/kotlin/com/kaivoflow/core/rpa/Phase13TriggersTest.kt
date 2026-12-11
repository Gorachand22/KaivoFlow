package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import com.kaivoflow.core.rpa.trigger.PhoneEvent
import com.kaivoflow.core.rpa.trigger.RpaTrigger
import com.kaivoflow.core.rpa.trigger.TriggerEvent
import com.kaivoflow.core.rpa.trigger.TriggerKinds
import com.kaivoflow.core.rpa.trigger.TriggerMatcher
import com.kaivoflow.core.rpa.trigger.TriggerSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Phase 13: Triggers — which events start which flows, what the run receives, schedules, and waiting for a notification. */
class Phase13TriggersTest {
    private val phonePe = TriggerEvent.Notification("com.phonepe.app", "PhonePe", "Payment received", "₹1,250.50 received from Ravi Kumar", 1_000)
    private val whatsapp = TriggerEvent.Notification("com.whatsapp", "WhatsApp", "Mom", "Call me when free", 2_000)

    private fun t(kind: String, vararg p: Pair<String, String>, enabled: Boolean = true) = RpaTrigger("t1", kind, p.toMap(), enabled)

    @Test fun notificationTriggersFilterByAppAndWords() {
        assertTrue(TriggerMatcher.matches(t(TriggerKinds.NOTIFICATION, "App" to "com.phonepe.app", "Text" to "received"), phonePe))
        assertFalse(TriggerMatcher.matches(t(TriggerKinds.NOTIFICATION, "App" to "com.phonepe.app", "Text" to "sent"), phonePe))
        assertFalse(TriggerMatcher.matches(t(TriggerKinds.NOTIFICATION, "App" to "com.phonepe.app"), whatsapp))
        assertTrue(TriggerMatcher.matches(t(TriggerKinds.NOTIFICATION, "Title" to "mom"), whatsapp))
        assertTrue(TriggerMatcher.matches(t(TriggerKinds.NOTIFICATION, "Text" to "₹[0-9,.]+ received", "Match" to "Regex"), phonePe))
        assertFalse(TriggerMatcher.matches(t(TriggerKinds.NOTIFICATION, enabled = false), phonePe))
        assertFalse(TriggerMatcher.matches(t(TriggerKinds.NOTIFICATION), phonePe.copy(ongoing = true)))
    }

    @Test fun otherKindsMatchTheirOwnEvents() {
        assertTrue(TriggerMatcher.matches(t(TriggerKinds.SMS, "From" to "hdfcbk", "Text" to "debited"), TriggerEvent.Sms("VM-HDFCBK", "Rs 500 debited from a/c", 1)))
        assertTrue(TriggerMatcher.matches(t(TriggerKinds.APP_OPENED, "App" to "com.whatsapp"), TriggerEvent.AppOpened("com.whatsapp", "WhatsApp", 1)))
        assertTrue(TriggerMatcher.matches(t(TriggerKinds.PHONE, "Event" to "Unlocked"), TriggerEvent.Phone(PhoneEvent.Unlocked, 1)))
        assertFalse(TriggerMatcher.matches(t(TriggerKinds.PHONE, "Event" to "Unlocked"), TriggerEvent.Phone(PhoneEvent.BatteryLow, 1)))
        assertTrue(TriggerMatcher.matches(t(TriggerKinds.SCHEDULE), TriggerEvent.Scheduled("t1", 1)))
        assertFalse(TriggerMatcher.matches(t(TriggerKinds.SCHEDULE), TriggerEvent.Scheduled("other", 1)))
    }

    @Test fun theRunGetsAmountsAndCodes() {
        val v = TriggerMatcher.value(phonePe)
        assertEquals(Num(1250.5), v.fields["Amount"])
        assertEquals(Text("Payment received"), v.fields["Title"])
        assertEquals(Text("482913"), TriggerMatcher.code("Your OTP is 482913. Do not share it."))
        assertEquals(Text("7731"), TriggerMatcher.code("7731 is your verification code"))
        assertEquals(RpaValue.Blank, TriggerMatcher.code("Hi, see you at 5"))
        assertEquals(Num(500.0), TriggerMatcher.amount("Rs. 500 debited"))
        assertEquals(Num(99.0), TriggerMatcher.amount("Paid INR 99 to Swiggy"))
    }

    @Test fun schedulesComputeTheirNextTime() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, zone) // a Tuesday
        fun next(vararg p: Pair<String, String>) = TriggerSchedule.next(t(TriggerKinds.SCHEDULE, *p), now.toInstant().toEpochMilli(), zone)?.let { ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), zone) }
        assertEquals(now.withHour(21), next("Repeat" to "Daily", "Time" to "21:00"))
        assertEquals(now.plusDays(1).withHour(9), next("Repeat" to "Daily", "Time" to "09:00"))
        assertEquals(now.plusMinutes(30), next("Repeat" to "Minutes", "Minutes" to "30"))
        // Set 25 minutes ago, every 10 minutes: the next one is 5 minutes away, however often it's re-armed.
        val setAt = now.minusMinutes(25).toInstant().toEpochMilli().toString()
        assertEquals(now.plusMinutes(5), next("Repeat" to "Minutes", "Minutes" to "10", "Anchor" to setAt))
        assertEquals(now.plusDays(2).withHour(8), next("Repeat" to "Weekly", "Time" to "08:00", "Days" to "Mon, Thu"))
        assertEquals(null, next("Repeat" to "Once", "Date" to "2026-11-30", "Time" to "09:00"))
        assertEquals(now.plusDays(24).withHour(7), next("Repeat" to "Once", "Date" to "2026-12-25", "Time" to "07:00"))
    }

    @Test fun waitForNotificationGivesTheOtp() {
        var t = 0L
        val phone = object : DevicePort {
            override fun installedApps() = emptyList<AppInfo>()
            override fun isInstalled(packageName: String) = true
            override fun appOnScreen(): String? = null
            override fun openApp(packageName: String, link: String?) = Unit
            override fun closeApp(packageName: String) = true
            override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
            override val savedValues = MemorySavedValues()
            override fun now() = t.also { t += 500 }
            override fun notificationAccessOn() = true
            override fun notificationsSince(sinceWallMs: Long) =
                if (t > 1500) listOf(whatsapp.copy(at = System.currentTimeMillis()), TriggerEvent.Notification("com.google.android.apps.messaging", "Messages", "AX-MYBANK", "Your OTP is 482913", System.currentTimeMillis())) else emptyList()
        }
        val step = RpaStep("w", "Trigger.WaitForNotification", mapOf("Text" to "OTP", "Timeout" to "30"))
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, listOf(step)))), device = phone)
        r.start(); var g = 0
        while (!r.isDone && g++ < 100) r.executeNext()
        assertEquals("run failed: ${r.lastError?.message}", RunState.Finished, r.state)
        assertEquals(Text("482913"), (r.variables["Notification"] as RpaValue.Obj).fields["Code"])
    }

    @Test fun summaries() {
        assertEquals("When PhonePe shows a notification saying 'received'", StepSummary.plain(RpaStep("x", TriggerKinds.NOTIFICATION, mapOf("App" to "com.phonepe.app", "AppName" to "PhonePe", "Text" to "received"))))
        assertEquals("Every day at '21:00'", StepSummary.plain(RpaStep("x", TriggerKinds.SCHEDULE, mapOf("Time" to "21:00"))))
    }
}
