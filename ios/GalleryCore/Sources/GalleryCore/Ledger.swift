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

/**
 * What was copied where (docs/IOS_APP.md section 4.7): one JSON line per row, appended and made durable; a later row of the same destination and key wins. A torn
 * last line (a kill mid-append) is ignored, and the next append starts on a line of its own. [compact] puts the current rows in place whole.
 */
public final class Ledger {
    private let store: FileStore
    private let name: String
    private var rows: [String: [String: LedgerRow]] = [:]
    private var lines = 0
    private var torn = false

    public init(store: FileStore, name: String = "ledger.jsonl") throws {
        self.store = store
        self.name = name
        let bytes = try store.read(name) ?? []
        torn = !bytes.isEmpty && bytes.last != 0x0A
        for line in bytes.split(separator: 0x0A) {
            lines += 1
            guard let text = Utf8.strict(Array(line)), let o = StrictJson.object(text), case .string(let t)? = o["t"], case .string(let k)? = o["k"],
                case .string(let id)? = o["id"], case .integer(let s)? = o["s"], case .string(let v)? = o["v"]
            else { continue }
            rows[t, default: [:]][k] = LedgerRow(key: k, id: id, size: s, version: v)
        }
    }

    public func rows(_ target: String) -> [String: LedgerRow] { rows[target] ?? [:] }

    private static func line(_ target: String, _ r: LedgerRow) -> String {
        JsonWriter.object([("t", JsonWriter.string(target)), ("k", JsonWriter.string(r.key)), ("id", JsonWriter.string(r.id)), ("s", "\(r.size)"), ("v", JsonWriter.string(r.version))])
    }

    public func record(_ target: String, _ r: LedgerRow) throws {
        try store.append(name, (torn ? [0x0A] : []) + Bytes.utf8(Self.line(target, r) + "\n"))
        torn = false
        lines += 1
        rows[target, default: [:]][r.key] = r
    }

    /// Forgets every row of [target] (a new repository, another master key, Stop using).
    public func clear(_ target: String) throws {
        rows[target] = nil
        try compact()
    }

    /// Writes the rows whole when the file holds many more lines than rows.
    public func compactIfLong() throws {
        let kept = rows.values.reduce(0) { $0 + $1.count }
        if lines > 2 * kept + 100 { try compact() }
    }

    func compact() throws {
        let all = rows.keys.sorted().flatMap { t in rows[t]!.keys.sorted().map { Self.line(t, rows[t]![$0]!) + "\n" } }
        try store.replace(name, Bytes.utf8(all.joined()))
        lines = all.count
        torn = false
    }
}
