package com.kaivoflow.core.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalRelayTest {

    private val sampleExternalRequest = ApprovalRequest(
        toolName = "send_http_request",
        risk = ToolRisk.ExternalEffect,
        description = "Sends webhook to external API",
        target = "https://api.example.com",
        arguments = mapOf("method" to "POST", "url" to "https://api.example.com/webhook"),
        requiresTypedConfirmation = false,
    )

    private val sampleDestructiveRequest = ApprovalRequest(
        toolName = "delete_flow_step",
        risk = ToolRisk.Destructive,
        description = "Permanently deletes step",
        target = "step_node_42",
        arguments = mapOf("stepId" to "step_node_42"),
        requiresTypedConfirmation = true,
    )

    @Test
    fun approvalRelayBlocksWhenNoPresentersAttached() = runBlocking {
        val relay = ApprovalRelay()
        val decision = relay.approve(sampleExternalRequest)
        assertTrue(decision is ApprovalDecision.Denied)
        assertEquals("no screen is open to confirm send_http_request", (decision as ApprovalDecision.Denied).reason)
    }

    @Test
    fun approvalRelayPushesPendingRequestAndCompletesOnApprove() = runBlocking {
        val relay = ApprovalRelay()
        val detach = relay.attach(inline = true)

        val deferredDecision = async {
            relay.approve(sampleExternalRequest)
        }

        // Wait briefly for the coroutine to reach approve and suspend
        while (relay.pending.value == null) {
            delay(10)
        }
        assertEquals("send_http_request", relay.pending.value?.toolName)

        relay.respond(approved = true)
        val decision = deferredDecision.await()
        assertTrue(decision is ApprovalDecision.Approved)
        assertNull(relay.pending.value)
        detach()
    }

    @Test
    fun approvalRelaySupportsSessionLevelApproval() = runBlocking {
        val relay = ApprovalRelay()
        val detach = relay.attach(inline = true)

        val deferredFirst = async {
            relay.approve(sampleExternalRequest)
        }
        while (relay.pending.value == null) {
            delay(10)
        }
        relay.respond(approved = true, rememberForSession = true)
        assertTrue(deferredFirst.await() is ApprovalDecision.Approved)

        // Second call for the same tool should approve IMMEDIATELY without setting pending!
        val secondDecision = relay.approve(sampleExternalRequest)
        assertTrue(secondDecision is ApprovalDecision.Approved)
        assertNull(relay.pending.value)

        // Clear session approvals resets it
        relay.clearSessionApprovals()
        val deferredThird = async {
            relay.approve(sampleExternalRequest)
        }
        while (relay.pending.value == null) {
            delay(10)
        }
        assertNotNull(relay.pending.value) // Suspended again!
        relay.respond(approved = true)
        assertTrue(deferredThird.await() is ApprovalDecision.Approved)

        detach()
    }

    @Test
    fun approvalRelayDoesNotBypassDestructiveToolsEvenIfSessionRemembered() = runBlocking {
        val relay = ApprovalRelay()
        val detach = relay.attach(inline = true)

        // Attempting to remember destructive tool
        val deferredFirst = async {
            relay.approve(sampleDestructiveRequest)
        }
        while (relay.pending.value == null) {
            delay(10)
        }
        relay.respond(approved = true, rememberForSession = true)
        assertTrue(deferredFirst.await() is ApprovalDecision.Approved)

        // Destructive tools MUST ALWAYS suspend and ask for confirmation
        val deferredSecond = async {
            relay.approve(sampleDestructiveRequest)
        }
        while (relay.pending.value == null) {
            delay(10)
        }
        assertNotNull(relay.pending.value)
        assertEquals("delete_flow_step", relay.pending.value?.toolName)
        relay.respond(approved = true)
        assertTrue(deferredSecond.await() is ApprovalDecision.Approved)

        detach()
    }

    @Test
    fun approvalRelayCarriesFeedbackWhenDenied() = runBlocking {
        val relay = ApprovalRelay()
        val detach = relay.attach(inline = true)

        val deferred = async {
            relay.approve(sampleExternalRequest)
        }
        while (relay.pending.value == null) {
            delay(10)
        }
        relay.respond(
            approved = false,
            reason = "User declined",
            feedback = "Do not post data to example.com, use test.com instead",
        )

        val decision = deferred.await()
        assertTrue(decision is ApprovalDecision.Denied)
        val denied = decision as ApprovalDecision.Denied
        assertEquals("User declined", denied.reason)
        assertEquals("Do not post data to example.com, use test.com instead", denied.feedback)

        detach()
    }
}
