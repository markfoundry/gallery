/**
 * What reading the bucket's index found: the merged entries, the ids a tombstone decides, and what is wrong with it (docs/CLOUD_BACKUP.md section 5, `IndexRead`
 * in `CloudIndex.kt`; docs/CLOUD_DELETE.md sections 3.3 to 3.5). Whether an id is live does not depend on the clock; whether a deleted one is held or due does.
 */
public struct IndexRead: Equatable {
    /// One per id named by an entry, merged as version 1 merges them, deleted ids included: [live] leaves those out. For a deleted id this is the entry shown
    /// (what the held list shows and a put back writes again).
    public let entries: [CloudEntry]
    /// The ids a tombstone decides, each with its winning tombstone: never live, whatever the clock.
    public let deleted: [String: Tombstone]
    /// Every tombstone read, by id, winning or not (a writer looks at them all: docs/CLOUD_DELETE.md section 3.7).
    public let tombstones: [String: [Tombstone]]
    /// `G` of section 3.3: the greatest `at` of every entry of the id, rebuilt ones included.
    public let latestEntryAt: [String: Int64]
    /// A line read has a `v` that is an integer of 2 or more: a repair writes a marker of 2 (section 4).
    public let raisesMarker: Bool
    /// Damaged tombstones (part of [badLines]) and newer lines (not damage): both pause a purge (section 3.5).
    public let damagedTombstones: Int
    public let newer: Int
    /// Segments listed in the bucket.
    public let segments: Int
    /// Segments that did not open, did not parse or were not valid UTF-8.
    public let unreadable: Int
    /// Numbers from 1 to the highest seen that no segment carries, minus those another segment replaces.
    public let gaps: [Int32]
    public let maxSeq: Int32
    /// Segments that carry a number another one carries too: a warning, both are read.
    public let duplicateSeqs: Int
    /// Objects under `x/` whose name is not 32 lower-case hex characters: counted, never fetched.
    public let strays: Int
    /// Lines of the segments that were read that are neither entries, tombstones nor of a newer format (each is damage, on top of the unreadable segments).
    public let badLines: Int

    init(
        entries: [CloudEntry], segments: Int, unreadable: Int, gaps: [Int32], maxSeq: Int32, duplicateSeqs: Int, strays: Int, badLines: Int,
        tombstones: [String: [Tombstone]] = [:], latestEntryAt: [String: Int64] = [:], raisesMarker: Bool = false, damagedTombstones: Int = 0, newer: Int = 0
    ) {
        self.entries = entries
        self.deleted = Tombstone.deciding(latestEntryAt: latestEntryAt, tombstones: tombstones)
        self.tombstones = tombstones
        self.latestEntryAt = latestEntryAt
        self.raisesMarker = raisesMarker
        self.damagedTombstones = damagedTombstones
        self.newer = newer
        self.segments = segments
        self.unreadable = unreadable
        self.gaps = gaps
        self.maxSeq = maxSeq
        self.duplicateSeqs = duplicateSeqs
        self.strays = strays
        self.badLines = badLines
    }

    /// The entries of the ids no tombstone decides: the library.
    public var live: [CloudEntry] { entries.filter { deleted[$0.id] == nil } }

    /// The entry shown for [id] (section 3.3 step 1, with its merged hash), nil when no entry names it.
    public func shown(_ id: String) -> CloudEntry? { entries.first { $0.id == id } }

    /// Deleted ids whose purge time is after [now], by id.
    public func held(at now: Int64) -> [Tombstone] { deleted.values.filter { $0.isHeld(at: now) }.sorted { $0.id < $1.id } }

    /// Deleted ids whose purge time has come at [now], by id: their objects may be erased.
    public func due(at now: Int64) -> [Tombstone] { deleted.values.filter { !$0.isHeld(at: now) }.sorted { $0.id < $1.id } }

    /// The 32 bytes a segment binds in its key and authentication: the 16 bytes of its name, then 16 zero bytes.
    public static func segmentId(_ name: [UInt8]) -> [UInt8] {
        precondition(name.count == 16)
        return name + [UInt8](repeating: 0, count: 16)
    }

    /// [segmentId] of a name in hex (`x/<32 hex>` without `x/`), or nil when it is not one.
    public static func segmentId(hex: String) -> [UInt8]? {
        guard let b = Bytes.fromHex(hex), b.count == 16 else { return nil }
        return segmentId(b)
    }

    /// One object listed under `x/`: its name after `x/`, and a way to get its bytes (nil when it is not there any more).
    public struct Listed {
        public let name: String
        public let fetch: () throws -> [UInt8]?

        public init(name: String, fetch: @escaping () throws -> [UInt8]?) {
            self.name = name
            self.fetch = fetch
        }
    }

    /// Reads [listed] (in the provider's order) with [master]. A stray is never fetched; a segment another one replaces is not read for its entries.
    public static func read(_ listed: [Listed], master: [UInt8]) throws -> IndexRead {
        var segments: [CloudEntry.Segment] = []
        var unreadable = 0
        var strays = 0
        for o in listed {
            guard let id = segmentId(hex: o.name) else {
                strays += 1
                continue
            }
            guard let bytes = try o.fetch(), let plain = try? CloudSeal.open(master, kind: CloudFormat.kindIndex, id: id, bytes: bytes),
                let seg = CloudEntry.parseSegment(plain)
            else {
                unreadable += 1
                continue
            }
            segments.append(seg)
        }
        let seqs = segments.map(\.seq)
        let replaced = Set(segments.flatMap { s in s.replaces.filter { $0 != s.seq } })
        let max = seqs.max() ?? 0
        let present = Set(seqs)
        let gaps = max < 1 ? [] : (1...max).filter { !present.contains($0) && !replaced.contains($0) }
        let kept = segments.filter { !replaced.contains($0.seq) }
        let entries = kept.flatMap(\.entries)
        return IndexRead(
            entries: CloudEntry.merge(entries), segments: listed.count, unreadable: unreadable, gaps: gaps, maxSeq: max, duplicateSeqs: seqs.count - present.count,
            strays: strays, badLines: kept.reduce(0) { $0 + $1.malformed }, tombstones: Dictionary(grouping: kept.flatMap(\.tombstones), by: \.id),
            latestEntryAt: entries.reduce(into: [:]) { m, e in m[e.id] = Swift.max(m[e.id] ?? e.atMs, e.atMs) }, raisesMarker: kept.contains { $0.markerRaising > 0 },
            damagedTombstones: kept.reduce(0) { $0 + $1.damagedTombstones }, newer: kept.reduce(0) { $0 + $1.newer }
        )
    }
}
