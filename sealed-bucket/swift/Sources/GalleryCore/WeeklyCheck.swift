/// Objects under `x/`, `o/` and `t/` whose names are not the ones the format makes: a warning, counted and left alone, never fetched.
public struct Strays: Equatable, Sendable {
    public var segments = 0
    public var objects = 0
    public var thumbnails = 0

    public init(segments: Int = 0, objects: Int = 0, thumbnails: Int = 0) {
        self.segments = segments
        self.objects = objects
        self.thumbnails = thumbnails
    }
}

/// What an original's own metadata block says, read with **one** ranged read of its first 2088 bytes.
enum OwnBlock {
    /// Nil when it is not there, the answer is not a 206 that says bytes 0 to 2087 of an object of [total] bytes (a head read of another length is not about
    /// this object), or the block does not open with this id.
    static func entry(_ bucket: Bucket, _ keys: CloudKeys, id: [UInt8], total: Int64) throws -> CloudEntry? {
        let count = CloudFormat.dataStart(CloudFormat.kindOriginal)
        guard let a = try bucket.rangedGet("o/" + Bytes.hex(id), from: 0, to: Int64(count) - 1), a.status == 206,
            ContentRange.starts(a.contentRange, count: count, total: total), a.bytes.count == count
        else { return nil }
        var master = keys.masterCopy()
        defer { Bytes.wipe(&master) }
        guard let json = try? CloudFormat.openMeta(master, id: id, headerAndMeta: a.bytes[...]), let text = Utf8.strict(json), let e = CloudEntry.fromJson(text),
            e.id == Bytes.hex(id)
        else { return nil }
        return e
    }
}

/**
 * The weekly check (spec/FORMAT.md section 5, "Reconcile"; `BucketBackupTarget.reconcile`): the index is read and set beside the `o/` listing. A live entry
 * whose object is missing or not the length it implies is **lost**; an object no entry names gets its entry **rebuilt** from its own block, at most
 * [adoptAtMost] per run, in the bucket's order after the last one an unfinished check looked at; strays are counted. Its findings are kept in the state.
 * **An id a tombstone decides** (held or due, spec/CLOUD_DELETE.md section 3.6) is neither lost, however its object is, nor ever adopted.
 */
struct WeeklyCheck {
    static let adoptAtMost = 500

    struct Found {
        let objects: [String: Int64]
        let read: IndexRead
        let lost: Set<String>
        let damaged: Int
        let adopted: Int
        let strays: Strays
    }

    let bucket: Bucket
    let keys: CloudKeys
    let index: IndexWriter
    let state: CloudState
    let clock: Clock
    var adoptAtMost = Self.adoptAtMost

    private static func isObjectName(_ name: String) -> Bool { CloudEntry.isId(name) }

    func run() throws -> Found {
        let objects = Dictionary(try bucket.list("o/").map { (String($0.key.dropFirst(2)), $0.size) }) { a, _ in a }
        let read = try index.read()
        let strays = Strays(
            segments: read.strays, objects: objects.keys.filter { !Self.isObjectName($0) }.count,
            thumbnails: try bucket.list("t/").filter { !Self.isObjectName(String($0.key.dropFirst(2))) }.count
        )
        if strays != Strays() || read.duplicateSeqs > 0 {
            Log.warn("WeeklyCheck.run: segments sharing a number=\(read.duplicateSeqs), strays under x/=\(strays.segments), o/=\(strays.objects), t/=\(strays.thumbnails)")
        }
        let named = Set(read.entries.map(\.id)).union(read.deleted.keys)
        let lost = Set(read.live.filter { objects[$0.id] != CloudFormat.objectLength(CloudFormat.kindOriginal, $0.size) }.map(\.id))
        // Only a full entry counts as indexed: a file found again this run writes its full entry over a rebuilt one.
        index.seed(read.entries.filter { !$0.rebuilt }.map(\.id))
        let from = state.adoptedUpTo
        let todo = objects.keys.filter { !named.contains($0) && Self.isObjectName($0) && $0 > from }.sorted()
        let batch = todo.prefix(adoptAtMost)
        var adopted = 0
        for hex in batch {
            if try adopt(hex, objects[hex]!) { adopted += 1 }
        }
        // A segment that does not open also leaves a gap, so the larger of the two is the damage, not their sum.
        let damaged = max(read.unreadable, read.gaps.count) + read.badLines
        try state.setReconciled(clock.nowMs(), nextSeq: read.maxSeq + 1, lost: lost.sorted(), damaged: damaged, done: todo.count <= adoptAtMost, adoptedUpTo: batch.last ?? "")
        return Found(objects: objects, read: read, lost: lost, damaged: damaged, adopted: adopted, strays: strays)
    }

    /// An object no entry names: its block says what it is; one of someone else's, one that does not open, or one not the length its block says is left alone.
    private func adopt(_ hex: String, _ length: Int64) throws -> Bool {
        guard let id = Bytes.fromHex(hex), length >= Int64(CloudFormat.dataStart(CloudFormat.kindOriginal)),
            var e = try OwnBlock.entry(bucket, keys, id: id, total: length), CloudFormat.objectLength(CloudFormat.kindOriginal, e.size) == length
        else { return false }
        // The block's own time and the mark: a full entry of this id beats it whatever the times.
        e.rebuilt = true
        try index.add(e)
        return true
    }
}

/// What every run says about a loss the weekly check found and nothing has put right since (`BackupStatus.lossWords`): a title and its words, nil when none.
/// [appName] is the host app's name, which the words use: the package does not know it.
public enum LossWords {
    public static func of(lost: Int, damaged: Int, appName: String) -> (title: String, body: String)? {
        let gone = lost > 0 ? "\(lost) \(lost == 1 ? "file" : "files") in the bucket \(lost == 1 ? "is" : "are") missing or unreadable" : nil
        let goneBody = "One that is still on this iPhone is copied again by the next backup, one that is not stays missing. Check the bucket in your provider's account: it may still hold older versions of what is missing."
        let list = damaged > 0 ? "The bucket's list of files is incomplete (\(damaged) \(damaged == 1 ? "part of it" : "parts of it") cannot be read)" : nil
        let listBody = "The files themselves are not affected: \(appName) puts what the list lacks back into it from the files' own records, up to 500 each time you back up, until every file is back in it. This note stays, because the missing part cannot be replaced."
        switch (gone, list) {
        case let (g?, l?): return (g, "\(goneBody) \(l). \(listBody)")
        case let (g?, nil): return (g, goneBody)
        case let (nil, l?): return (l, listBody)
        default: return nil
        }
    }
}
