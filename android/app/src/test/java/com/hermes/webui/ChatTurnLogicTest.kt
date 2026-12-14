package com.hermes.webui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTurnLogicTest {
    // ---- R032: /api/chat/cancel result handling ----

    @Test
    fun cancelAcceptedOnlyWhenServerSaysCancelled() {
        assertEquals(CancelOutcome.Accepted, cancelOutcome(200, cancelled = true, error = null))
        assertEquals(CancelOutcome.NotActive, cancelOutcome(200, cancelled = false, error = null))
    }

    @Test
    fun cancelGatewayFailureStaysRetryable() {
        val r = cancelOutcome(502, cancelled = false, error = "Gateway stop failed")
        assertTrue(r is CancelOutcome.Failed)
        val msg = (r as CancelOutcome.Failed).message
        assertTrue(msg.contains("502"))
        assertTrue(msg.contains("Gateway stop failed"))
        assertTrue(msg.contains("retry"))
    }

    @Test
    fun cancelMissingFieldOrNoResponseIsFailure() {
        assertTrue(cancelOutcome(200, cancelled = null, error = null) is CancelOutcome.Failed)
        assertTrue(cancelOutcome(0, cancelled = null, error = "timeout") is CancelOutcome.Failed)
        assertTrue(cancelOutcome(400, cancelled = null, error = "stream_id required") is CancelOutcome.Failed)
    }
}
