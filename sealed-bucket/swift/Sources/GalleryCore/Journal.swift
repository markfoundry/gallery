/**
 * The local journal of index entries not yet in a segment (docs/CLOUD_BACKUP.md section 8, `CloudIndex.kt`): records of a 4-byte big-endian length and the
 * entry's JSON sealed under the journal key (a random nonce first, the tag last) with the authenticated data `"gcb1/journal/" || stamp`. Appended and made
 * durable one record at a time; put in place whole when it is emptied.
 */
public final class CloudJournal {
    static let maxRecord = 64 * 1024
    private let store: FileStore
    private let name: String
    private let keys: CloudKeys
    private let aad: [UInt8]

    public init(store: FileStore, name: String = "cloud-index.journal", keys: CloudKeys, stamp: String) {
        self.store = store
        self.name = name
        self.keys = keys
        self.aad = Bytes.utf8("gcb1/journal/" + stamp)
    }

    /**
     * Every record that opens, in the order written. **A position is a record only when its seal opens**; where none does the reading moves on one byte, so a
     * record cut by a kill (whose length would swallow the ones after it), a changed or foreign record and bytes that are no record are passed over, and every
     * record after them is read.
     */
    public func load() throws -> [CloudEntry] {
        guard let bytes = try store.read(name) else { return [] }
        var key = keys.journal()
        defer { Bytes.wipe(&key) }
        var out: [CloudEntry] = []
        var at = 0
        while at + 4 <= bytes.count {
            let n = Int(Bytes.readU32(bytes, at: at))
            guard (1...Self.maxRecord).contains(n), at + 4 + n <= bytes.count,
                let plain = try? Crypto.openWithNonce(key: key, sealed: bytes[(at + 4)..<(at + 4 + n)], aad: aad)
            else {
                at += 1
                continue
            }
            if let text = Utf8.strict(plain), let e = CloudEntry.fromJson(text) { out.append(e) }
            at += 4 + n
        }
        return out
    }

    private func record(_ e: CloudEntry, _ key: [UInt8]) throws -> [UInt8] {
        let blob = try Crypto.sealWithRandomNonce(key: key, plain: Bytes.utf8(e.json()), aad: aad)
        return Bytes.u32(UInt32(blob.count)) + blob
    }

    public func append(_ e: CloudEntry) throws {
        var key = keys.journal()
        defer { Bytes.wipe(&key) }
        try store.append(name, try record(e, key))
    }

    /// The journal as [entries], put in place whole (never deleted first: its entries are the only record of objects already in the bucket).
    public func rewrite(_ entries: [CloudEntry]) throws {
        var key = keys.journal()
        defer { Bytes.wipe(&key) }
        var all: [UInt8] = []
        for e in entries { all += try record(e, key) }
        try store.replace(name, all)
    }
}

/**
 * Writes the bucket's index (docs/CLOUD_BACKUP.md section 5, `CloudIndex.kt`): an entry goes to the journal after its object is complete and its length
 * checked, and [flush] uploads the journal as numbered segments of up to 256 entries, emptying it as each one is stored.
 */
public final class IndexWriter {
    public static let segmentEntries = 256
    private let bucket: Bucket
    private let keys: CloudKeys
    private let journal: CloudJournal
    private let state: CloudState
    private let random: () throws -> [UInt8]
    private var pending: [CloudEntry]
    private var known: Set<String>?
    /// The number each segment seen in this run carries (nil: it does not open or has no header), by its name under `x/`.
    private var seen: [String: Int32?] = [:]
    /// The bytes of each segment read in this run, by its name under `x/`: a segment is never written over, so a read again fetches only the new ones.
    private var fetched: [String: [UInt8]?] = [:]

    public init(bucket: Bucket, keys: CloudKeys, journal: CloudJournal, state: CloudState, random: @escaping () throws -> [UInt8] = { try Crypto.random(16) }) throws {
        self.bucket = bucket
        self.keys = keys
        self.journal = journal
        self.state = state
        self.random = random
        pending = try journal.load()
    }

    public var pendingCount: Int { pending.count }

    public func add(_ e: CloudEntry) throws {
        try journal.append(e)
        pending.append(e)
        // A rebuilt entry does not make the file "indexed": the full entry of a file found again is still wanted.
        if !e.rebuilt { known?.insert(e.id) }
    }

    /// The ids a reader of the bucket already found as full entries (the weekly check read them): [ensureIndexed] need not read the segments again.
    public func seed(_ ids: [String]) {
        known = Set(ids).union(pending.filter { !$0.rebuilt }.map(\.id)).union(known ?? [])
    }

    /// Adds [e] unless the bucket's index (or the journal) has its id already, as a full entry. Reads the segments once.
    public func ensureIndexed(_ e: CloudEntry) throws {
        if known == nil {
            known = Set((try read().entries + pending).filter { !$0.rebuilt }.map(\.id))
        }
        if !known!.contains(e.id) { try add(e) }
    }

    public func read() throws -> IndexRead {
        var master = keys.masterCopy()
        defer { Bytes.wipe(&master) }
        let listed = try bucket.list("x/").map { o in
            IndexRead.Listed(name: String(o.key.dropFirst(2))) { [self] in
                if let known = fetched[o.key] { return known }
                let bytes = try bucket.get(o.key)
                fetched[o.key] = .some(bytes)
                return bytes
            }
        }
        return try IndexRead.read(listed, master: master)
    }

    /// Takes the entries [leave] picks out of the journal before they are uploaded.
    public func drop(where leave: (CloudEntry) -> Bool) throws {
        let kept = pending.filter { !leave($0) }
        guard kept.count < pending.count else { return }
        pending = kept
        try journal.rewrite(pending)
    }

    /**
     * The number the next segment gets, read again **just before it is written** (docs/IOS_APP.md section 4.8): the bucket's segments are listed and each one this
     * run has not seen is read for its number, so another phone's segments written since are counted. The number is the higher of this phone's next one and the
     * bucket's highest plus one. A folder with no segment at all numbers from 1 (its segments were wiped: this phone's old numbers would leave gaps for good).
     */
    private func numberToWrite() throws -> Int32 {
        let listed = try bucket.list("x/")
        if listed.isEmpty {
            if state.nextSeq > 1 { try state.restartSequence() }
            return 1
        }
        var master = keys.masterCopy()
        defer { Bytes.wipe(&master) }
        for o in listed where seen[o.key] == nil {
            let name = String(o.key.dropFirst(2))
            guard let id = IndexRead.segmentId(hex: name) else { continue }
            let seq = try bucket.get(o.key).flatMap { try? CloudSeal.open(master, kind: CloudFormat.kindIndex, id: id, bytes: $0) }.flatMap(CloudEntry.parseSegment)?.seq
            seen[o.key] = .some(seq)
        }
        let highest = seen.values.compactMap { $0 }.max() ?? 0
        return max(state.isSeqKnown ? state.nextSeq : 1, highest + 1)
    }

    /// Uploads the journal as segments; a failure leaves the rest in the journal for the next time, and throws.
    public func flush() throws {
        while !pending.isEmpty {
            let batch = Array(pending.prefix(Self.segmentEntries))
            let seq = try numberToWrite()
            let name = try random()
            var master = keys.masterCopy()
            let sealed = try { defer { Bytes.wipe(&master) }; return try CloudSeal.seal(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(name), plain: CloudEntry.segment(seq: seq, entries: batch)) }()
            try bucket.put("x/" + Bytes.hex(name), sealed, tag: nil)
            seen["x/" + Bytes.hex(name)] = .some(seq)
            // The number is spent only once the segment is stored: a failed upload leaves no gap.
            try state.setNextSeq(seq + 1)
            pending.removeFirst(batch.count)
            try journal.rewrite(pending)
        }
    }
}
