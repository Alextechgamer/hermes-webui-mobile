import Foundation

// Pure chat-turn logic shared by AppStore. No UIKit / networking so it stays
// easy to test. Android mirror: android/.../ChatTurnLogic.kt.

/// Result of `GET /api/chat/cancel?stream_id=` (hermes-webui api/routes.py):
/// - 200 `{ok:true, cancelled:true}`  → the server is cancelling; the stream ends with a terminal `cancel` event.
/// - 200 `{ok:true, cancelled:false}` → no active stream left to settle.
/// - 4xx/5xx (e.g. 502 `{ok:false, error:"Gateway stop failed"}`) → the run may still be going.
enum CancelOutcome: Equatable {
    case accepted
    case notActive
    case failed(String)
}

/// Maps the cancel route's HTTP status and JSON fields to an outcome. `status` 0 means no response.
func cancelOutcome(status: Int, cancelled: Bool?, error: String?) -> CancelOutcome {
    let detail = (error ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    if (200..<300).contains(status) {
        switch cancelled {
        case .some(true): return .accepted
        case .some(false): return .notActive
        case .none: return .failed("Stop failed: unexpected reply from the server. Tap Stop to retry.")
        }
    }
    if status <= 0 {
        return .failed("Stop failed: \(detail.isEmpty ? "could not reach the server" : detail). Tap Stop to retry.")
    }
    return .failed("Stop failed (HTTP \(status)\(detail.isEmpty ? "" : ": \(detail)")). Tap Stop to retry.")
}
