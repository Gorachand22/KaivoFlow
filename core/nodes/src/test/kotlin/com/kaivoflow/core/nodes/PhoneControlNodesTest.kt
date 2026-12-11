package com.kaivoflow.core.nodes

import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.nodes.device.system.AlarmNode
import com.kaivoflow.core.nodes.device.system.DeviceInfoNode
import com.kaivoflow.core.nodes.device.system.DialNode
import com.kaivoflow.core.nodes.device.system.EmailDraftNode
import com.kaivoflow.core.nodes.device.system.RingerModeNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneControlNodesTest {
    private class Gateway : DeviceGateway by NoopDeviceGateway {
        val calls = mutableListOf<String>()
        override suspend fun getDeviceInfo() = mapOf("model" to "Pixel", "storageFreeGb" to 12.5)
        override suspend fun setAlarm(hour: Int, minute: Int, label: String) = true.also { calls += "alarm $hour:$minute $label" }
        override suspend fun startTimer(seconds: Int, label: String) = true.also { calls += "timer $seconds" }
        override suspend fun dial(number: String) = true.also { calls += "dial $number" }
        override suspend fun setRingerMode(mode: String): String? = if (mode == "silent") "Allow Do Not Disturb access" else null.also { calls += "ringer $mode" }
        override suspend fun composeEmail(to: List<String>, subject: String, body: String) = true.also { calls += "email ${to.joinToString()}" }
    }

    private val g = Gateway()

    @Test fun `alarm times parse the friendly ways and refuse nonsense`() {
        assertEquals(7 to 5, AlarmNode.parseTime("7:05"))
        assertEquals(19 to 30, AlarmNode.parseTime(" 19.30 "))
        assertNull(AlarmNode.parseTime("25:00"))
        assertNull(AlarmNode.parseTime("seven"))
    }

    @Test fun `alarm and timer reach the clock app and report what they set`() = runBlocking {
        val out = AlarmNode(g).execute(ctx(stepOf("device.alarm", params = mapOf("mode" to "alarm", "time" to "06:45", "label" to "Gym")), listOf(item("x" to 1))))
        assertEquals("alarm 6:45 Gym", g.calls.last())
        val item = out.port(0).single().json
        assertEquals(1, item["x"])
        assertEquals(6, (item["alarm"] as Map<*, *>)["hour"])
        AlarmNode(g).execute(ctx(stepOf("device.alarm", params = mapOf("mode" to "timer", "minutes" to 2)), emptyList()))
        assertEquals("timer 120", g.calls.last())
    }

    @Test fun `dial cleans the number and refuses an empty one`() = runBlocking {
        DialNode(g).execute(ctx(stepOf("device.dial", params = mapOf("number" to "+91 98765-43210")), emptyList()))
        assertEquals("dial +919876543210", g.calls.last())
        val err = runCatching { DialNode(g).execute(ctx(stepOf("device.dial", params = mapOf("number" to "ab")), emptyList())) }.exceptionOrNull()
        assertTrue(err is StepExecutionException)
    }

    @Test fun `ringer passes on why silent was refused`() = runBlocking {
        RingerModeNode(g).execute(ctx(stepOf("device.ringer", params = mapOf("mode" to "vibrate")), emptyList()))
        assertEquals("ringer vibrate", g.calls.last())
        val err = runCatching { RingerModeNode(g).execute(ctx(stepOf("device.ringer", params = mapOf("mode" to "silent")), emptyList())) }.exceptionOrNull()
        assertTrue(err?.message.orEmpty().contains("Do Not Disturb"))
    }

    @Test fun `email keeps only real addresses and device info lands in its field`() = runBlocking {
        EmailDraftNode(g).execute(ctx(stepOf("device.email", params = mapOf("to" to "a@b.com; nope, c@d.in", "subject" to "Hi")), emptyList()))
        assertEquals("email a@b.com, c@d.in", g.calls.last())
        val info = DeviceInfoNode(g).execute(ctx(stepOf("device.info", params = mapOf("outputField" to "phone")), emptyList()))
        assertEquals("Pixel", (info.port(0).single().json["phone"] as Map<*, *>)["model"])
    }
}
