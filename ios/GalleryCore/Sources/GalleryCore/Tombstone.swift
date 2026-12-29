/// A format 2 index line that says an id was deleted from the backup, when, and when its objects may be erased (docs/CLOUD_DELETE.md section 3.1):
/// `{"v":2,"k":"del","id":<64 hex>,"at":<ms>,"pa":<ms>}`. It carries no name, folder, size or hash.
public struct Tombstone: Equatable, Sendable {
    /// The only kind format 2 defines.
    public static let kind = "del"

    public let id: String
    public let atMs: Int64
    /// "Purge after": the objects may be erased once a purger's clock reaches it.
    public let purgeAfterMs: Int64

    public init(id: String, atMs: Int64, purgeAfterMs: Int64) {
        self.id = id
        self.atMs = atMs
        self.purgeAfterMs = purgeAfterMs
    }

    /// Section 3.4: held while `pa` is after [now]; a `pa` equal to [now] is due.
    public func isHeld(at now: Int64) -> Bool { purgeAfterMs > now }

    /// Rule 7 of section 3.2 for a `v` 2 line of kind `del`: nil when a field is missing, of the wrong type or out of range, which makes the line damage.
    static func of(_ o: JSONObject) -> Tombstone? {
        guard case .string(let id)? = o["id"], CloudEntry.isId(id), case .integer(let at)? = o["at"], at >= 0, case .integer(let pa)? = o["pa"], pa >= at else { return nil }
        return Tombstone(id: id, atMs: at, purgeAfterMs: pa)
    }

    /**
     * Section 3.3, steps 2 to 4: for each id with a tombstone, the winning one (the greatest `at`, then the larger `pa`) when it is later than **every** entry of
     * the id, rebuilt ones included. A tie with an entry goes to the entry, so that id is not here and stays live.
     */
    static func deciding(entries: [CloudEntry], tombstones: [Tombstone]) -> [String: Tombstone] {
        var latest: [String: Int64] = [:]
        for e in entries { latest[e.id] = max(latest[e.id] ?? e.atMs, e.atMs) }
        var winners: [String: Tombstone] = [:]
        for t in tombstones {
            if let w = winners[t.id], w.atMs > t.atMs || (w.atMs == t.atMs && w.purgeAfterMs >= t.purgeAfterMs) { continue }
            winners[t.id] = t
        }
        return winners.filter { id, t in latest[id].map { t.atMs > $0 } ?? true }
    }
}
