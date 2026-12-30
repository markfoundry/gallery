/**
 * What a bucket destination keeps on the phone besides the ledger (`cloud-state.json`, `CloudState.kt`; nothing in it is secret): the multipart uploads this
 * phone began and has not finished, when the index was last checked against the objects, the number the next index segment gets, and the highest marker
 * version seen. A file written for another place or key (another stamp), or a damaged one, is a fresh one.
 */
public final class CloudState {
    private let store: FileStore
    private let name: String
    private let stamp: String
    private var uploads: [String] = []
    private var reconciled: Int64 = 0
    private var seq: Int32 = 1
    private var seqKnown = false
    private var lost: [String] = []
    private var damaged = 0
    private var adoptFrom = ""
    private var seenFormat = Int32(CloudFormat.version)

    public init(store: FileStore, name: String = "cloud-state.json", stamp: String) throws {
        self.store = store
        self.name = name
        self.stamp = stamp
        guard let bytes = try store.read(name), let text = Utf8.strict(bytes), let o = StrictJson.object(text), o["stamp"] == .string(stamp) else { return }
        if case .array(let a)? = o["uploads"] { uploads = a.compactMap { if case .string(let s) = $0 { return s } else { return nil } } }
        if case .integer(let r)? = o["reconciledAt"] { reconciled = r }
        if case .integer(let n)? = o["nextSeq"], let s = Int32(exactly: n), s >= 1 {
            seq = s
            seqKnown = true
        }
        if case .array(let a)? = o["lost"] { lost = a.compactMap { if case .string(let s) = $0 { return s } else { return nil } } }
        if case .integer(let d)? = o["damaged"], let n = Int(exactly: d), n >= 0 { damaged = n }
        if case .string(let f)? = o["adoptFrom"] { adoptFrom = f }
        if case .integer(let f)? = o["format"], let v = Int32(exactly: f), v > seenFormat { seenFormat = v }
    }

    private func save() throws {
        // The number is written only once it is known: a file that says 1 for a number nobody worked out would be believed after a restart.
        var f: [(String, String)] = [("stamp", JsonWriter.string(stamp)), ("uploads", "[" + uploads.map(JsonWriter.string).joined(separator: ",") + "]"), ("reconciledAt", "\(reconciled)")]
        if seqKnown { f.append(("nextSeq", "\(seq)")) }
        f += [("lost", "[" + lost.map(JsonWriter.string).joined(separator: ",") + "]"), ("damaged", "\(damaged)"), ("adoptFrom", JsonWriter.string(adoptFrom))]
        // Written only above 1, so a version 1 repository's file keeps its bytes.
        if seenFormat > Int32(CloudFormat.version) { f.append(("format", "\(seenFormat)")) }
        try store.replace(name, Bytes.utf8(JsonWriter.object(f)))
    }

    /// The highest marker version this device has seen for the repository (spec/CLOUD_DELETE.md section 4): what a repair of the marker writes at least.
    public var format: Int32 { seenFormat }

    /// Raises [format] to [version]; never lowers it.
    public func sawFormat(_ version: Int32) throws {
        guard version > seenFormat else { return }
        seenFormat = version
        try save()
    }

    public var nextSeq: Int32 { seq }
    /// Worth using only once the bucket's own segments were looked at (a phone that lost this file would start at 1 while the bucket is at 80).
    public var isSeqKnown: Bool { seqKnown }
    public var reconciledAtMs: Int64 { reconciled }

    public func setNextSeq(_ n: Int32) throws {
        seq = max(seq, n)
        seqKnown = true
        try save()
    }

    /// The bucket's segments are gone: the number is worked out again from what it holds now.
    public func restartSequence() throws {
        seq = 1
        seqKnown = false
        try save()
    }

    /**
     * The key object was found gone, so the folder was wiped or replaced (`BucketBackupTarget.checkKeyObject`, which calls `clearReconciled` and
     * `restartSequence` of `CloudState.kt` before it writes `k` again): the check of the index against the bucket is due now, the next segment is numbered from
     * what the bucket holds, and what the last check counted and where it stopped go with the old folder. The uploads this phone began stay, to be aborted.
     */
    public func folderWiped() throws {
        reconciled = 0
        seq = 1
        seqKnown = false
        damaged = 0
        adoptFrom = ""
        try save()
    }

    /**
     * Records a check of the index against the bucket's objects: the next segment number it learned, what it found lost and damaged. A check that left objects
     * to adopt is **not marked done** and keeps the last object it looked at, so the next one goes on from there.
     */
    public func setReconciled(_ atMs: Int64, nextSeq: Int32? = nil, lost newLost: [String]? = nil, damaged newDamaged: Int? = nil, done: Bool = true, adoptedUpTo: String = "") throws {
        if done { reconciled = atMs }
        adoptFrom = done ? "" : adoptedUpTo
        if let nextSeq {
            seq = max(seq, nextSeq)
            seqKnown = true
        }
        if let newLost { lost = newLost }
        if let newDamaged { damaged = newDamaged }
        try save()
    }

    /// What the last check found missing and not put right since (ids), kept until a later check or a new copy says otherwise.
    public var lostIds: [String] { lost }
    /// Index segments the last check could not read, numbers no segment carries, and damaged lines.
    public var damagedSegments: Int { damaged }
    /// The object the last unfinished check stopped at; empty: from the start.
    public var adoptedUpTo: String { adoptFrom }

    public func setLoss(_ ids: [String], damaged d: Int) throws {
        guard ids != lost || d != damaged else { return }
        lost = ids
        damaged = d
        try save()
    }

    /// The uploads this phone began and has not finished, as object name and upload id. An entry is `name id`, and `name id tries` after a failed abort.
    public var openUploads: [(key: String, uploadId: String)] {
        uploads.compactMap { u in
            let p = u.split(separator: " ")
            return p.count >= 2 ? (String(p[0]), String(p[1])) : nil
        }
    }

    private func isUpload(_ entry: String, _ key: String, _ uploadId: String) -> Bool {
        let p = entry.split(separator: " ")
        return p.count >= 2 && p[0] == key && p[1] == uploadId
    }

    /// An abort of this upload failed in a way that may pass: counts it and answers how many have failed, so a caller can give up on one nothing will abort.
    public func abortFailed(_ key: String, _ uploadId: String) throws -> Int {
        guard let i = uploads.firstIndex(where: { isUpload($0, key, uploadId) }) else { return 0 }
        let tries = (uploads[i].split(separator: " ").dropFirst(2).first.flatMap { Int($0) } ?? 0) + 1
        uploads[i] = "\(key) \(uploadId) \(tries)"
        try save()
        return tries
    }

    public func addUpload(_ key: String, _ uploadId: String) throws {
        uploads.append("\(key) \(uploadId)")
        try save()
    }

    public func removeUpload(_ key: String, _ uploadId: String) throws {
        let before = uploads.count
        uploads.removeAll { isUpload($0, key, uploadId) }
        if uploads.count != before { try save() }
    }
}
