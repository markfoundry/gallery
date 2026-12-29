/**
 * What a bucket destination keeps on the phone besides the ledger (`cloud-state.json`, `CloudState.kt`; nothing in it is secret): the multipart uploads this
 * phone began and has not finished, when the index was last checked against the objects, and the number the next index segment gets. A file written for another
 * place or key (another stamp), or a damaged one, is a fresh one.
 */
public final class CloudState {
    private let store: FileStore
    private let name: String
    private let stamp: String
    private var uploads: [String] = []
    private var reconciled: Int64 = 0
    private var seq: Int32 = 1
    private var seqKnown = false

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
    }

    private func save() throws {
        // The number is written only once it is known: a file that says 1 for a number nobody worked out would be believed after a restart.
        var f: [(String, String)] = [("stamp", JsonWriter.string(stamp)), ("uploads", "[" + uploads.map(JsonWriter.string).joined(separator: ",") + "]"), ("reconciledAt", "\(reconciled)")]
        if seqKnown { f.append(("nextSeq", "\(seq)")) }
        try store.replace(name, Bytes.utf8(JsonWriter.object(f)))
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

    public func setReconciled(_ atMs: Int64) throws {
        reconciled = atMs
        try save()
    }

    /// The uploads this phone began and has not finished, as object name and upload id.
    public var openUploads: [(key: String, uploadId: String)] {
        uploads.compactMap { u in
            let p = u.split(separator: " ", maxSplits: 1)
            return p.count == 2 ? (String(p[0]), String(p[1])) : nil
        }
    }

    public func addUpload(_ key: String, _ uploadId: String) throws {
        uploads.append("\(key) \(uploadId)")
        try save()
    }

    public func removeUpload(_ key: String, _ uploadId: String) throws {
        let before = uploads.count
        uploads.removeAll { $0 == "\(key) \(uploadId)" }
        if uploads.count != before { try save() }
    }
}
