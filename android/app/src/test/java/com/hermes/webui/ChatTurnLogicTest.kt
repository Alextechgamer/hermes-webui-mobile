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

    // ---- R033: queued turns and pending uploads are bound to their chat ----

    private val a = ChatKey("http://host:8787", "sid-a")
    private val b = ChatKey("http://host:8787", "sid-b")
    private fun turn(key: ChatKey, text: String, files: List<String> = emptyList()) =
        QueuedTurn(key, text, files, "s-$text", text)

    @Test
    fun queueOnlyDrainsItemsOfTheOpenChat() {
        val q = TurnQueue()
        q.add(turn(a, "follow-up for A", listOf("/ws-a/photo.jpg")))
        // Chat B settles first: nothing of A may run there.
        assertEquals(null, q.takeNext(b))
        assertEquals(1, q.size)
        // Back in A: exactly one delivery.
        val next = q.takeNext(a)
        assertEquals("follow-up for A", next?.text)
        assertEquals(listOf("/ws-a/photo.jpg"), next?.files)
        assertEquals(null, q.takeNext(a))
        assertEquals(0, q.size)
    }

    @Test
    fun queueKeepsFifoPerChatAndLeavesOthersVisible() {
        val q = TurnQueue()
        q.add(turn(a, "a1")); q.add(turn(b, "b1")); q.add(turn(a, "a2"))
        assertEquals(listOf("a1", "a2"), q.pending(a).map { it.text })
        assertEquals("b1", q.takeNext(b)?.text)
        assertEquals(listOf("a1", "a2"), q.pending(a).map { it.text })
        val first = q.takeNext(a)!!
        q.pushFront(first) // could not start: goes back to the head
        assertEquals(listOf("a1", "a2"), q.pending(a).map { it.text })
    }

    @Test
    fun sameSessionIdOnAnotherServerIsADifferentChat() {
        val q = TurnQueue()
        q.add(turn(a, "a1"))
        assertEquals(null, q.takeNext(ChatKey("http://other:8787", a.sid)))
        assertEquals(1, q.size)
    }

    @Test
    fun itemsQueuedBeforeASessionExistedMoveToTheCreatedSession() {
        val q = TurnQueue()
        val blank = ChatKey(a.connection, "")
        q.add(turn(blank, "early"))
        q.add(turn(b, "b1"))
        q.rebind(blank, a)
        assertEquals("early", q.takeNext(a)?.text)
        assertEquals("b1", q.takeNext(b)?.text)
    }

    @Test
    fun pendingUploadsStayWithTheirChat() {
        val stash = SessionBuckets<String>()
        stash.put(a, listOf("/ws-a/one.png"))
        stash.add(a, "/ws-a/two.png") // upload that finished after switching to B
        assertEquals(emptyList<String>(), stash.take(b))
        assertEquals(listOf("/ws-a/one.png", "/ws-a/two.png"), stash.peek(a))
        assertEquals(listOf("/ws-a/one.png", "/ws-a/two.png"), stash.take(a))
        assertEquals(emptyList<String>(), stash.take(a))
        stash.put(b, emptyList())
        assertEquals(emptyList<String>(), stash.peek(b))
    }

    // ---- R161: stale opens, errors and stream callbacks are dropped ----

    @Test
    fun lateLoadOfThePreviousChatIsDropped() {
        val g = ChatGate()
        g.open(a)
        val loadA = g.beginLoad()
        g.open(b) // user opens B before A's load returns
        val loadB = g.beginLoad()
        assertTrue(g.accept(loadB))
        // A's response arrives late: must not overwrite B (title, messages, stream).
        assertEquals(false, g.accept(loadA))
        assertEquals(false, g.isCurrent(loadA.token)) // its error is dropped too
        assertEquals(b, g.token.key)
    }

    @Test
    fun olderLoadOfTheSameChatNeverOverwritesANewerOne() {
        val g = ChatGate()
        g.open(a)
        val first = g.beginLoad()
        val second = g.beginLoad()
        assertTrue(g.accept(second))
        assertEquals(false, g.accept(first))
        assertTrue(g.accept(g.beginLoad()))
    }

    @Test
    fun reopeningAChatInvalidatesWorkFromTheEarlierOpen() {
        val g = ChatGate()
        val firstA = g.open(a)
        g.open(b)
        g.open(a) // back to A: work started during the first visit is still stale
        assertEquals(false, g.isCurrent(firstA))
        assertTrue(g.isCurrent(g.token))
    }

    @Test
    fun streamCallbacksOnlyCountForTheLiveAttach() {
        val g = ChatGate()
        val t = g.open(a)
        val s1 = g.beginStream()
        assertTrue(g.isStreamCurrent(t, s1))
        val s2 = g.beginStream() // re-attach (replay) replaces the first stream
        assertEquals(false, g.isStreamCurrent(t, s1))
        assertTrue(g.isStreamCurrent(t, s2))
        g.endStream() // detach / stop: its delayed close and reconnect are ignored
        assertEquals(false, g.isStreamCurrent(t, s2))
        val s3 = g.beginStream()
        g.open(b) // switching chats also invalidates the stream
        assertEquals(false, g.isStreamCurrent(t, s3))
    }

    @Test
    fun connectionChangeWithSameSessionIdIsANewOpen() {
        val g = ChatGate()
        val t = g.open(a)
        g.open(ChatKey("http://other:8787", a.sid))
        assertEquals(false, g.isCurrent(t))
    }
}
