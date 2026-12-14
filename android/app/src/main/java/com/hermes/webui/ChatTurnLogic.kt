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
