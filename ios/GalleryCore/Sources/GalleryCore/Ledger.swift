/// One file the ledger says is in a destination: its source key, the id it was uploaded under, its size and the version the planner compares.
public struct LedgerRow: Equatable, Sendable {
    public let key: String
    public let id: String
    public let size: Int64
    public let version: String

    public init(key: String, id: String, size: Int64, version: String) {
        self.key = key
        self.id = id
        self.size = size
        self.version = version
    }
}

/// A row moved out of the copied rows because its object was deleted from the backup (docs/CLOUD_DELETE.md section 5.4), and when. [again]: the user asked
/// "Back up again" for it, kept on the row so a kill does not lose it, until the new copy's entry is written.
public struct RemovedRow: Equatable, Sendable {
    public let row: LedgerRow
    public let atMs: Int64
    public let again: Bool

    public init(row: LedgerRow, atMs: Int64, again: Bool = false) {
        self.row = row
        self.atMs = atMs
        self.again = again
    }
}

/**
 * What was copied where (docs/IOS_APP.md section 4.7): one JSON line per row, appended and made durable; a later row of the same destination and key wins. A torn
 * last line (a kill mid-append) is ignored, and the next append starts on a line of its own. [compact] puts the current rows in place whole.
 *
 * **Removed rows** (docs/CLOUD_DELETE.md section 5.4, the `removed` table) are lines of their own, `{"t","k","rm":<id>,"s","v","at"}` (and `"ag":true` once
 * "Back up again" marks one), and an undo is
 * `{"t","un":<id>}`: neither has the `id` a copied row needs, so a version 1 reader passes over both and nothing already in the file is rewritten.
 * Moving a row is one line, so a kill leaves it copied or removed, never both or neither.
 */
public final class Ledger {
    private let store: FileStore
    private let name: String
    private var rows: [String: [String: LedgerRow]] = [:]
    private var gone: [String: [String: RemovedRow]] = [:]
    private var lines = 0
    private var torn = false

    public init(store: FileStore, name: String = "ledger.jsonl") throws {
        self.store = store
        self.name = name
        let bytes = try store.read(name) ?? []
        torn = !bytes.isEmpty && bytes.last != 0x0A
        for line in bytes.split(separator: 0x0A) {
            lines += 1
            guard let text = Utf8.strict(Array(line)), let o = StrictJson.object(text), case .string(let t)? = o["t"] else { continue }
            if case .string(let k)? = o["k"], case .string(let id)? = o["id"], case .integer(let s)? = o["s"], case .string(let v)? = o["v"] {
                rows[t, default: [:]][k] = LedgerRow(key: k, id: id, size: s, version: v)
            } else if case .string(let k)? = o["k"], case .string(let id)? = o["rm"], case .integer(let s)? = o["s"], case .string(let v)? = o["v"], case .integer(let at)? = o["at"] {
                move(t, RemovedRow(row: LedgerRow(key: k, id: id, size: s, version: v), atMs: at, again: o["ag"] == .bool(true)))
            } else if case .string(let id)? = o["un"] {
                _ = forgetRemoved(t, id)
            }
        }
    }

    /// The copied rows of [target]: never a removed one.
    public func rows(_ target: String) -> [String: LedgerRow] { rows[target] ?? [:] }

    /// The removed rows of [target], by source key.
    public func removed(_ target: String) -> [String: RemovedRow] { gone[target] ?? [:] }

    private static func line(_ target: String, _ r: LedgerRow) -> String {
        JsonWriter.object([("t", JsonWriter.string(target)), ("k", JsonWriter.string(r.key)), ("id", JsonWriter.string(r.id)), ("s", "\(r.size)"), ("v", JsonWriter.string(r.version))])
    }

    private static func line(_ target: String, _ r: RemovedRow) -> String {
        JsonWriter.object([
            ("t", JsonWriter.string(target)), ("k", JsonWriter.string(r.row.key)), ("rm", JsonWriter.string(r.row.id)), ("s", "\(r.row.size)"),
            ("v", JsonWriter.string(r.row.version)), ("at", "\(r.atMs)"),
        ] + (r.again ? [("ag", "true")] : []))
    }

    private func append(_ text: [String]) throws {
        try store.append(name, (torn ? [0x0A] : []) + Bytes.utf8(text.map { $0 + "\n" }.joined()))
        torn = false
        lines += text.count
    }

    public func record(_ target: String, _ r: LedgerRow) throws {
        try append([Self.line(target, r)])
        rows[target, default: [:]][r.key] = r
    }

    /// The removed row takes the copied row's place only when it is that row (the same id): a later copy of an edited file under the key stays.
    private func move(_ target: String, _ r: RemovedRow) {
        if rows[target]?[r.row.key]?.id == r.row.id { rows[target]![r.row.key] = nil }
        gone[target, default: [:]][r.row.key] = r
    }

    private func forgetRemoved(_ target: String, _ id: String) -> Int {
        let keys = (gone[target] ?? [:]).filter { $0.value.row.id == id }.keys
        for k in keys { gone[target]![k] = nil }
        return keys.count
    }

    /// Moves every copied row of [target] whose object is a key of [deletedAt] into the removed rows, with its time, in one append. Answers how many moved.
    @discardableResult
    public func markRemoved(_ target: String, deletedAt: [String: Int64]) throws -> Int {
        let moved = (rows[target] ?? [:]).values.compactMap { r in deletedAt[r.id].map { RemovedRow(row: r, atMs: $0) } }.sorted { $0.row.key < $1.row.key }
        guard !moved.isEmpty else { return 0 }
        try append(moved.map { Self.line(target, $0) })
        for r in moved { move(target, r) }
        return moved.count
    }

    /// A removed row for a file that had no copied row (docs/CLOUD_DELETE.md section 3.6: the target answered `Removed` for its own id).
    public func recordRemoved(_ target: String, _ r: RemovedRow) throws {
        try append([Self.line(target, r)])
        move(target, r)
    }

    /// Moves the removed rows of [target] whose object is one of [ids] back to the copied rows, in one append (put back on another device). Answers how many.
    @discardableResult
    public func moveBack(_ target: String, ids: Set<String>) throws -> Int {
        let back = (gone[target] ?? [:]).values.filter { ids.contains($0.row.id) }.sorted { $0.row.key < $1.row.key }
        guard !back.isEmpty else { return 0 }
        // The copy first: a kill after it leaves both, and the removed row keeps the file out until the next read moves it again.
        try append(back.flatMap { [Self.line(target, $0.row), JsonWriter.object([("t", JsonWriter.string(target)), ("un", JsonWriter.string($0.row.id))])] })
        for r in back {
            rows[target, default: [:]][r.row.key] = r.row
            _ = forgetRemoved(target, r.row.id)
        }
        return back.count
    }

    /// "Back up again" on a due or erased item: its removed row of [key] is marked, one line, so the planner lets that one file past `Removed`. Answers
    /// whether a row was marked.
    @discardableResult
    public func markAgain(_ target: String, key: String) throws -> Bool {
        guard let r = gone[target]?[key], !r.again else { return false }
        let marked = RemovedRow(row: r.row, atMs: r.atMs, again: true)
        try append([Self.line(target, marked)])
        gone[target]![key] = marked
        return true
    }

    /// A put back, and the end of "Back up again" once its entry is written: the removed rows of [target] whose object is [id] are forgotten, so the file is planned as usual. Answers how many.
    @discardableResult
    public func unremove(_ target: String, id: String) throws -> Int {
        guard (gone[target] ?? [:]).values.contains(where: { $0.row.id == id }) else { return 0 }
        try append([JsonWriter.object([("t", JsonWriter.string(target)), ("un", JsonWriter.string(id))])])
        return forgetRemoved(target, id)
    }

    /// Forgets every row of [target], removed ones too (a new repository, another master key, Stop using).
    public func clear(_ target: String) throws {
        rows[target] = nil
        gone[target] = nil
        try compact()
    }

    /// Writes the rows whole when the file holds many more lines than rows.
    public func compactIfLong() throws {
        let kept = rows.values.reduce(0) { $0 + $1.count } + gone.values.reduce(0) { $0 + $1.count }
        if lines > 2 * kept + 100 { try compact() }
    }

    /// Removed rows first, so a copied row of the same key and id read after one stays, as it is in memory.
    func compact() throws {
        let removedLines = gone.keys.sorted().flatMap { t in gone[t]!.keys.sorted().map { Self.line(t, gone[t]![$0]!) + "\n" } }
        let copiedLines = rows.keys.sorted().flatMap { t in rows[t]!.keys.sorted().map { Self.line(t, rows[t]![$0]!) + "\n" } }
        try store.replace(name, Bytes.utf8((removedLines + copiedLines).joined()))
        lines = removedLines.count + copiedLines.count
        torn = false
    }
}
