/// What the bucket knows about one backed-up file (docs/CLOUD_BACKUP.md section 5, `CloudEntry.kt`): written in the object's metadata block and in an
/// index segment. [sha256] is nil in the block (the hash is known only after the last byte).
public struct CloudEntry: Equatable, Sendable {
    public var id: String
    public var name: String
    public var folder: String
    public var mime: String
    public var size: Int64
    public var modifiedMs: Int64
    public var takenMs: Int64
    public var width: Int32
    public var height: Int32
    public var privateFolder: Bool
    public var sha256: String?
    public var thumbnail: Bool
    public var atMs: Int64
    /// Made again from an object's own block because no segment named it: a full entry of the same id always beats it.
    public var rebuilt: Bool

    public init(
        id: String, name: String, folder: String, mime: String, size: Int64, modifiedMs: Int64, takenMs: Int64, width: Int32, height: Int32,
        privateFolder: Bool, sha256: String?, thumbnail: Bool, atMs: Int64, rebuilt: Bool = false
    ) {
        self.id = id
        self.name = name
        self.folder = folder
        self.mime = mime
        self.size = size
        self.modifiedMs = modifiedMs
        self.takenMs = takenMs
        self.width = width
        self.height = height
        self.privateFolder = privateFolder
        self.sha256 = sha256
        self.thumbnail = thumbnail
        self.atMs = atMs
        self.rebuilt = rebuilt
    }

    /// One line, in the Android app's order: `v`, `id`, `n`, `d`, `m`, `s`, `mod`, `t`, `w`, `h`, `p`, `h256` (when known), `th`, `at`, `rb` (only when true).
    public func json(withHash: Bool = true) -> String {
        var f: [(String, String)] = [
            ("v", "1"), ("id", JsonWriter.string(id)), ("n", JsonWriter.string(name)), ("d", JsonWriter.string(folder)), ("m", JsonWriter.string(mime)),
            ("s", "\(size)"), ("mod", "\(modifiedMs)"), ("t", "\(takenMs)"), ("w", "\(width)"), ("h", "\(height)"), ("p", "\(privateFolder)"),
        ]
        if withHash, let sha256 { f.append(("h256", JsonWriter.string(sha256))) }
        f.append(("th", "\(thumbnail)"))
        f.append(("at", "\(atMs)"))
        if rebuilt { f.append(("rb", "true")) }
        return JsonWriter.object(f)
    }

    public static let maxBlockJson = CloudFormat.metaPlain - 2

    /// The JSON of the 2048-byte metadata block: no hash, and a long folder, then a long name, cut to fit (8 code points at a time, never half a pair).
    public func blockJson() -> [UInt8] {
        var e = self
        e.sha256 = nil
        var json = Bytes.utf8(e.json())
        if json.count > Self.maxBlockJson {
            e.folder = ""
            json = Bytes.utf8(e.json())
        }
        while json.count > Self.maxBlockJson, !e.name.isEmpty {
            e.name = String(String.UnicodeScalarView(e.name.unicodeScalars.dropLast(8)))
            json = Bytes.utf8(e.json())
        }
        return json
    }

    public enum Line: Equatable {
        case entry(CloudEntry)
        /// A line of a newer format: skipped, never guessed at, and not damage.
        case newer
        /// Not JSON, without `id`, `n` or `s`, or a field of the wrong type: damage.
        case malformed
    }

    private struct Damaged: Error {}

    public static func parseLine(_ line: String) -> Line {
        guard let o = StrictJson.object(line) else { return .malformed }
        return entry(of: o)
    }

    /// Types are looked at, never coerced: a number with a fraction or an exponent, or past 64 bits, is not a whole number.
    static func entry(of o: JSONObject) -> Line {
        do {
            let v = try whole(o, "v") ?? 1
            if v > Int64(CloudFormat.version) { return .newer }
            guard let id = try text(o, "id"), isId(id), let name = try text(o, "n"), let size = try whole(o, "s"), size >= 0 else { throw Damaged() }
            let sha: String?
            if o["h256"] == nil || o["h256"] == .null {
                sha = nil
            } else {
                // An empty hash is damage: only a missing field or a JSON null is "no hash".
                guard let h = try text(o, "h256"), !h.isEmpty else { throw Damaged() }
                sha = h
            }
            return .entry(
                CloudEntry(
                    id: id, name: name, folder: try text(o, "d") ?? "", mime: try text(o, "m") ?? "", size: size, modifiedMs: try whole(o, "mod") ?? 0,
                    takenMs: try whole(o, "t") ?? 0, width: try small(o, "w") ?? 0, height: try small(o, "h") ?? 0, privateFolder: try flag(o, "p") ?? false,
                    sha256: sha, thumbnail: try flag(o, "th") ?? false, atMs: try whole(o, "at") ?? 0, rebuilt: try flag(o, "rb") ?? false
                )
            )
        } catch {
            return .malformed
        }
    }

    private static func text(_ o: JSONObject, _ key: String) throws -> String? {
        switch o[key] {
        case nil: return nil
        case .string(let s)?: return s
        default: throw Damaged()
        }
    }

    private static func whole(_ o: JSONObject, _ key: String) throws -> Int64? {
        switch o[key] {
        case nil: return nil
        case .integer(let v)?: return v
        default: throw Damaged()
        }
    }

    private static func small(_ o: JSONObject, _ key: String) throws -> Int32? {
        guard let v = try whole(o, key) else { return nil }
        guard let s = Int32(exactly: v) else { throw Damaged() }
        return s
    }

    private static func flag(_ o: JSONObject, _ key: String) throws -> Bool? {
        switch o[key] {
        case nil: return nil
        case .bool(let b)?: return b
        default: throw Damaged()
        }
    }

    /// 64 lower-case hex characters.
    static func isId(_ text: String) -> Bool { text.utf8.count == 64 && Bytes.fromHex(text) != nil }

    /// The entry of [line], or nil for a newer line and a damaged one.
    public static func fromJson(_ line: String) -> CloudEntry? {
        if case .entry(let e) = parseLine(line) { return e }
        return nil
    }

    /**
     * The lines of [text] that hold something, worked out on its UTF-8 bytes: split on `\n` and nowhere else (a Swift Character would take `\r\n` as one),
     * and a line is blank only when it holds nothing but ASCII space, tab and `\r`. Each piece of valid UTF-8 cut at `\n` is valid UTF-8.
     */
    static func nonBlankLines(_ text: [UInt8]) -> [String] {
        text.split(separator: 0x0A, omittingEmptySubsequences: false)
            .filter { line in line.contains { $0 != 0x20 && $0 != 0x09 && $0 != 0x0D } }
            .map { String(decoding: $0, as: UTF8.self) }
    }

    /// Entries as a plaintext of one JSON line each, separated by one `\n` with none after the last.
    public static func lines(_ entries: [CloudEntry]) -> [UInt8] { Bytes.utf8(entries.map { $0.json() }.joined(separator: "\n")) }

    /// The entries of a list of lines; a text that is not valid UTF-8 holds none.
    public static func parseLines(_ plain: [UInt8]) -> [CloudEntry] {
        guard Utf8.isValid(plain) else { return [] }
        return nonBlankLines(plain).compactMap(fromJson)
    }

    /// A segment's plaintext: the first line `{"seg":1,"seq":N,"replaces":[...]}`, then the entries.
    public static func segment(seq: Int32, entries: [CloudEntry], replaces: [Int32] = []) -> [UInt8] {
        let head = JsonWriter.object([("seg", "1"), ("seq", "\(seq)"), ("replaces", "[" + replaces.map { "\($0)" }.joined(separator: ",") + "]")])
        return Bytes.utf8(head + "\n") + lines(entries)
    }

    /// A segment as read: its number, the numbers it replaces, its entries, and how many of its lines were damage (the good ones are kept).
    public struct Segment: Equatable {
        public let seq: Int32
        public let replaces: [Int32]
        public let entries: [CloudEntry]
        public let malformed: Int
    }

    /// A segment's plaintext, or nil when it is **unreadable**: not valid UTF-8, or no first non-blank line that is the header.
    public static func parseSegment(_ plain: [UInt8]) -> Segment? {
        guard Utf8.isValid(plain) else { return nil }
        let lines = nonBlankLines(plain)
        guard let first = lines.first, let head = StrictJson.object(first), let (seq, replaces) = header(head) else { return nil }
        let parsed = lines.dropFirst().map(parseLine)
        return Segment(
            seq: seq, replaces: replaces, entries: parsed.compactMap { if case .entry(let e) = $0 { return e } else { return nil } },
            malformed: parsed.filter { $0 == .malformed }.count
        )
    }

    /// `seg` the integer 1, `seq` an integer of 1 to 2,147,483,647, `replaces` (when there) an array of such integers.
    static func header(_ head: JSONObject) -> (Int32, [Int32])? {
        guard head["seg"] == .integer(1), case .integer(let s)? = head["seq"], let seq = sequenceNumber(s) else { return nil }
        switch head["replaces"] {
        case nil: return (seq, [])
        case .array(let a)?:
            var out: [Int32] = []
            for v in a {
                guard case .integer(let n) = v, let r = sequenceNumber(n) else { return nil }
                out.append(r)
            }
            return (seq, out)
        default: return nil
        }
    }

    private static func sequenceNumber(_ v: Int64) -> Int32? { v >= 1 && v <= Int64(Int32.max) ? Int32(v) : nil }

    /**
     * The entries of several segments as a reader sees them: one per id, in the order ids first appear. The latest `at` wins, **a tie goes to the entry listed
     * first**, an entry without `rb` beats a rebuilt one whatever the times, and the hash of the latest write that has one is kept.
     */
    public static func merge(_ all: [CloudEntry]) -> [CloudEntry] {
        var order: [String] = []
        var byId: [String: [CloudEntry]] = [:]
        for e in all {
            if byId[e.id] == nil { order.append(e.id) }
            byId[e.id, default: []].append(e)
        }
        return order.map { id in
            let same = byId[id]!
            let full = same.filter { !$0.rebuilt }
            let pool = full.isEmpty ? same : full
            var latest = pool[0]
            for e in pool.dropFirst() where e.atMs > latest.atMs { latest = e }
            if latest.sha256 == nil {
                // Stable: among equal times the one listed first.
                latest.sha256 = same.enumerated().sorted { ($0.element.atMs, -$0.offset) > ($1.element.atMs, -$1.offset) }.lazy.compactMap { $0.element.sha256 }.first
            }
            return latest
        }
    }
}
