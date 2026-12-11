package com.kaivoflow.core.engine.alwayson

import com.kaivoflow.core.engine.EngineNeed
import com.kaivoflow.core.engine.SparkTypes
import com.kaivoflow.core.model.StepNode
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneEventSparksTest {
    private fun spark(type: String, vararg params: Pair<String, Any?>) = StepNode("s", type, "S", params = persistentMapOf(*params))

    @Test fun `every phone event spark is a trigger with a sample its own matcher accepts`() {
        PhoneEventSparks.all.forEach { def ->
            assertTrue(def.id, def.spec.isTrigger)
            val step = spark(def.id)
            val sample = def.sample(step, 1L)
            assertTrue("${def.id} rejects its own sample", PhoneEventSparks.matches(step, def.id, sample))
        }
    }

    @Test fun `event filters and any`() {
        val power = spark(PhoneEventSparks.POWER, "event" to "disconnected")
        assertFalse(PhoneEventSparks.matches(power, PhoneEventSparks.POWER, mapOf("event" to "connected")))
        assertTrue(PhoneEventSparks.matches(power, PhoneEventSparks.POWER, mapOf("event" to "disconnected")))
        val any = spark(PhoneEventSparks.SCREEN, "event" to "any")
        assertTrue(PhoneEventSparks.matches(any, PhoneEventSparks.SCREEN, mapOf("event" to "off")))
        // Missing fields never start a Flow.
        assertFalse(PhoneEventSparks.matches(any, PhoneEventSparks.SCREEN, emptyMap()))
    }

    @Test fun `calls filter by number, apps by package, shake by force`() {
        val missed = spark(PhoneEventSparks.CALL, "event" to "missed", "numberContains" to "98765")
        assertTrue(PhoneEventSparks.matches(missed, PhoneEventSparks.CALL, mapOf("event" to "missed", "number" to "+919876543210")))
        assertFalse(PhoneEventSparks.matches(missed, PhoneEventSparks.CALL, mapOf("event" to "missed", "number" to "+911111111111")))
        val app = spark(PhoneEventSparks.APP_LAUNCH, "event" to "opened", "packageNames" to "com.whatsapp, com.instagram.android")
        assertTrue(PhoneEventSparks.matches(app, PhoneEventSparks.APP_LAUNCH, mapOf("event" to "opened", "packageName" to "com.instagram.android")))
        assertFalse(PhoneEventSparks.matches(app, PhoneEventSparks.APP_LAUNCH, mapOf("event" to "opened", "packageName" to "com.google.chrome")))
        val strong = spark(PhoneEventSparks.SHAKE, "sensitivity" to "low")
        assertFalse(PhoneEventSparks.matches(strong, PhoneEventSparks.SHAKE, mapOf("force" to 2.6)))
        assertTrue(PhoneEventSparks.matches(strong, PhoneEventSparks.SHAKE, mapOf("force" to 3.4)))
    }

    @Test fun `phone events need the engine except nfc, and a disabled spark never matches`() {
        assertEquals(EngineNeed.Required, SparkTypes.need(PhoneEventSparks.SCREEN))
        assertEquals(EngineNeed.Required, SparkTypes.need(PhoneEventSparks.APP_LAUNCH))
        assertEquals(EngineNeed.None, SparkTypes.need(PhoneEventSparks.NFC))
        val off = spark(PhoneEventSparks.NFC).copy(disabled = true)
        assertFalse(PhoneEventSparks.matches(off, PhoneEventSparks.NFC, mapOf("tagId" to "01")))
    }
}
