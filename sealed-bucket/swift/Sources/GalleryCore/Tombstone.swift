/// A format 2 index line that says an id was deleted from the backup, when, and when its objects may be erased (spec/CLOUD_DELETE.md section 3.1):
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
    static func deciding(latestEntryAt latest: [String: Int64], tombstones: [String: [Tombstone]]) -> [String: Tombstone] {
        tombstones.compactMapValues(winner).filter { id, t in latest[id].map { t.atMs > $0 } ?? true }
    }

    /// Section 3.3 step 2: the greatest `at`, then the larger `pa`.
    static func winner(_ ts: [Tombstone]) -> Tombstone? {
        ts.max { ($0.atMs, $0.purgeAfterMs) < ($1.atMs, $1.purgeAfterMs) }
    }
}
