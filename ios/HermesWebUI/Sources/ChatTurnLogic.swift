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

/// A chat on a specific server. Queued turns and pending uploads only ever run where they were made.
struct ChatKey: Hashable {
    var connection: String
    var sid: String
    /// Stable string form, stored on steer bubbles so they stay in their own chat.
    var tag: String { connection + "\n" + sid }
}

/// A message queued while a turn was busy (failed steer, or attachments for the next turn).
struct QueuedTurn: Equatable {
    var key: ChatKey
    var text: String
    var files: [String]
    /// Id of the STEER bubble that shows this item in its own chat.
    var bubbleId: String
    var shown: String
}

/// FIFO of queued turns across chats; draining only ever takes items for the given chat.
struct TurnQueue {
    private(set) var items: [QueuedTurn] = []

    var count: Int { items.count }

    mutating func add(_ item: QueuedTurn) { items.append(item) }

    /// Put an item back at the head (it was taken but could not start).
    mutating func pushFront(_ item: QueuedTurn) { items.insert(item, at: 0) }

    /// Removes and returns the oldest item queued for `key`, leaving other chats' items alone.
    mutating func takeNext(_ key: ChatKey) -> QueuedTurn? {
        guard let i = items.firstIndex(where: { $0.key == key }) else { return nil }
        return items.remove(at: i)
    }

    /// Items still waiting for `key`, oldest first.
    func pending(_ key: ChatKey) -> [QueuedTurn] { items.filter { $0.key == key } }

    /// Items queued before a session id existed belong to the session that was then created.
    mutating func rebind(from: ChatKey, to: ChatKey) {
        for i in items.indices where items[i].key == from { items[i].key = to }
    }
}

/// Pending uploads parked per chat while another chat is open (the composer shows only the current chat's).
struct SessionBuckets<T> {
    private var map: [ChatKey: [T]] = [:]

    mutating func put(_ key: ChatKey, _ items: [T]) { map[key] = items.isEmpty ? nil : items }

    mutating func add(_ key: ChatKey, _ item: T) { map[key, default: []].append(item) }

    mutating func take(_ key: ChatKey) -> [T] { map.removeValue(forKey: key) ?? [] }

    func peek(_ key: ChatKey) -> [T] { map[key] ?? [] }
}

/// One opening of a chat on a connection. Work started under an older token is stale.
struct ChatToken: Equatable {
    var gen: Int
    var key: ChatKey
}

/// A session load started under `token`; `seq` orders loads so an older one never overwrites a newer one.
struct LoadTicket: Equatable {
    var token: ChatToken
    var seq: Int
}

/// Guards async chat work against chat switches. Every chat (or connection) change
/// calls `open`; loads, errors and stream callbacks carry the token they started
/// with and are dropped when it is no longer current.
struct ChatGate {
    private(set) var token = ChatToken(gen: 0, key: ChatKey(connection: "", sid: ""))
    /// Bumped whenever the chat stream is (re)attached or detached.
    private(set) var stream = 0
    private var lastSeq = 0
    private var appliedSeq = 0

    @discardableResult
    mutating func open(_ key: ChatKey) -> ChatToken {
        token = ChatToken(gen: token.gen + 1, key: key)
        stream += 1
        return token
    }

    func isCurrent(_ t: ChatToken) -> Bool { t == token }

    mutating func beginLoad() -> LoadTicket {
        lastSeq += 1
        return LoadTicket(token: token, seq: lastSeq)
    }

    /// True (and recorded) when this load may be applied: same chat still open and no newer load applied.
    mutating func accept(_ t: LoadTicket) -> Bool {
        guard t.token == token, t.seq >= appliedSeq else { return false }
        appliedSeq = t.seq
        return true
    }

    mutating func beginStream() -> Int {
        stream += 1
        return stream
    }

    mutating func endStream() { stream += 1 }

    func isStreamCurrent(_ t: ChatToken, _ s: Int) -> Bool { t == token && s == stream }
}
