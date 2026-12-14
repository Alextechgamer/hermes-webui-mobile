package com.hermes.webui

// Pure chat-turn logic shared by AppVm. Kept free of Android, OkHttp and
// kotlinx-serialization types so it can be unit-tested on the plain JVM.
// iOS mirror: ios/HermesWebUI/Sources/ChatTurnLogic.swift.

/**
 * Result of `GET /api/chat/cancel?stream_id=` (hermes-webui api/routes.py):
 * - 200 `{ok:true, cancelled:true}`  → the server is cancelling; the stream ends with a terminal `cancel` event.
 * - 200 `{ok:true, cancelled:false}` → no active stream left to settle.
 * - 4xx/5xx (e.g. 502 `{ok:false, error:"Gateway stop failed"}`) → the run may still be going.
 */
sealed class CancelOutcome {
    object Accepted : CancelOutcome()
    object NotActive : CancelOutcome()
    data class Failed(val message: String) : CancelOutcome()
}

/** Maps the cancel route's HTTP status and JSON fields to an outcome. [httpCode] 0 means no response. */
fun cancelOutcome(httpCode: Int, cancelled: Boolean?, error: String?): CancelOutcome {
    val detail = error?.trim().orEmpty()
    return when {
        httpCode in 200..299 && cancelled == true -> CancelOutcome.Accepted
        httpCode in 200..299 && cancelled == false -> CancelOutcome.NotActive
        httpCode in 200..299 -> CancelOutcome.Failed("Stop failed: unexpected reply from the server. Tap Stop to retry.")
        httpCode <= 0 -> CancelOutcome.Failed(
            "Stop failed: ${detail.ifBlank { "could not reach the server" }}. Tap Stop to retry.",
        )
        else -> CancelOutcome.Failed(
            "Stop failed (HTTP $httpCode${if (detail.isNotBlank()) ": $detail" else ""}). Tap Stop to retry.",
        )
    }
}

/** A chat on a specific server. Queued turns and pending uploads only ever run where they were made. */
data class ChatKey(val connection: String, val sid: String) {
    /** Stable string form, stored on steer bubbles so they stay in their own chat. */
    val tag: String get() = "$connection\n$sid"
}

/** A message queued while a turn was busy (failed steer, or attachments for the next turn). */
data class QueuedTurn(
    val key: ChatKey,
    val text: String,
    val files: List<String>,
    /** Id of the STEER bubble that shows this item in its own chat. */
    val bubbleId: String,
    val shown: String,
)

/** FIFO of queued turns across chats; draining only ever takes items for the given chat. */
class TurnQueue {
    private val items = ArrayList<QueuedTurn>()

    val size: Int get() = items.size

    fun add(item: QueuedTurn) { items.add(item) }

    /** Put an item back at the head (it was taken but could not start). */
    fun pushFront(item: QueuedTurn) { items.add(0, item) }

    /** Removes and returns the oldest item queued for [key], leaving other chats' items alone. */
    fun takeNext(key: ChatKey): QueuedTurn? {
        val i = items.indexOfFirst { it.key == key }
        return if (i < 0) null else items.removeAt(i)
    }

    /** Items still waiting for [key], oldest first. */
    fun pending(key: ChatKey): List<QueuedTurn> = items.filter { it.key == key }

    /** Items queued before a session id existed belong to the session that was then created. */
    fun rebind(from: ChatKey, to: ChatKey) {
        for (i in items.indices) if (items[i].key == from) items[i] = items[i].copy(key = to)
    }
}

/** Pending uploads parked per chat while another chat is open (the composer shows only the current chat's). */
class SessionBuckets<T> {
    private val map = LinkedHashMap<ChatKey, MutableList<T>>()

    fun put(key: ChatKey, items: List<T>) {
        if (items.isEmpty()) map.remove(key) else map[key] = items.toMutableList()
    }

    fun add(key: ChatKey, item: T) { map.getOrPut(key) { mutableListOf() }.add(item) }

    fun take(key: ChatKey): List<T> = map.remove(key) ?: emptyList()

    fun peek(key: ChatKey): List<T> = map[key]?.toList() ?: emptyList()
}

/** One opening of a chat on a connection. Work started under an older token is stale. */
data class ChatToken(val gen: Long, val key: ChatKey)

/** A session load started under [token]; [seq] orders loads so an older one never overwrites a newer one. */
data class LoadTicket(val token: ChatToken, val seq: Long)

/**
 * Guards async chat work against chat switches. Every chat (or connection) change
 * calls [open]; loads, errors and stream callbacks carry the token they started
 * with and are dropped when it is no longer current.
 */
class ChatGate {
    var token: ChatToken = ChatToken(0, ChatKey("", ""))
        private set
    /** Bumped whenever the chat stream is (re)attached or detached. */
    var stream: Long = 0
        private set
    private var lastSeq = 0L
    private var appliedSeq = 0L

    fun open(key: ChatKey): ChatToken {
        token = ChatToken(token.gen + 1, key)
        stream++
        return token
    }

    fun isCurrent(t: ChatToken): Boolean = t == token

    fun beginLoad(): LoadTicket = LoadTicket(token, ++lastSeq)

    /** True (and recorded) when this load may be applied: same chat still open and no newer load applied. */
    fun accept(t: LoadTicket): Boolean {
        if (t.token != token || t.seq < appliedSeq) return false
        appliedSeq = t.seq
        return true
    }

    fun beginStream(): Long = ++stream

    fun endStream() { stream++ }

    fun isStreamCurrent(t: ChatToken, s: Long): Boolean = t == token && s == stream
}
