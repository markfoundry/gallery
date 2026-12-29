import CryptoKit

/// What a run did, in counts (the page's words are the app's).
public struct RunResult: Equatable, Sendable {
    public var uploaded = 0
    /// Found in the bucket by its id with no ledger row (a lost ledger, or a run killed after the object): recorded, not uploaded again.
    public var alreadyThere = 0
    public var unchanged = 0
    public var skippedByDate = 0
    public var notOnThisPhone = 0
    public var tooBig = 0
    /// Left for later for the free space they need, and the most any of them needs (docs/IOS_APP.md section 4.1).
    public var needsRoom = 0
    public var needsRoomLargest: Int64 = 0
    public var failed = 0
    /// Ledger rows the bucket's listing did not back (an object gone or cut): queued again.
    public var missing = 0
    public var stopped = false

    public init() {}
}

/// The part rule of docs/CLOUD_BACKUP.md section 7.
public enum CloudParts {
    public static let minPart: Int64 = 8 << 20
    public static let maxPart: Int64 = 64 << 20
    public static let maxParts: Int64 = 9000

    /// `max(8 MiB, ceil(objectLength / 9000))`, or nil past 64 MiB a part (about 604 GB): too big for a bucket.
    public static func partSize(_ objectLength: Int64) -> Int64? {
        let p = max(minPart, (objectLength + maxParts - 1) / maxParts)
        return p <= maxPart ? p : nil
    }
}

struct Stopped: Error {}

/**
 * One backup run to a bucket (docs/IOS_APP.md section 4.1, docs/CLOUD_BACKUP.md sections 5 and 7), one file at a time. Preflight: the uploads a killed run left
 * are aborted and its journal is uploaded. Plan: a ledger row with the item's version is believed (when the `o/` listing was read, only if the listing has its object
 * at the right length); items added before the date rule are skipped. Each file: export, the lost-ledger look, then **thumbnail, object, `HEAD` of its length,
 * journal entry, ledger row**, in that order, so a kill leaves at worst an object no entry names.
 */
public final class BackupEngine {
    public static let reconcileEveryMs: Int64 = 7 * 24 * 3600 * 1000
    public static let flushEvery = 200

    private let keys: CloudKeys
    private let bucket: Bucket
    private let source: PhotoSource
    private let clock: Clock
    private let stop: StopSignal
    private let target: String
    private let dateRuleMs: Int64?
    private let ledger: Ledger
    private let state: CloudState
    private let index: IndexWriter
    var partSize: (Int64) -> Int64? = CloudParts.partSize

    public init(
        keys: CloudKeys, bucket: Bucket, source: PhotoSource, store: FileStore, clock: Clock, stop: StopSignal, host: String, bucketName: String, prefix: String,
        dateRuleMs: Int64? = nil
    ) throws {
        self.keys = keys
        self.bucket = bucket
        self.source = source
        self.clock = clock
        self.stop = stop
        self.dateRuleMs = dateRuleMs
        target = CloudKeys.targetId(host: host, bucket: bucketName, prefix: prefix)
        let stamp = keys.stamp(targetId: target)
        ledger = try Ledger(store: store)
        state = try CloudState(store: store, stamp: stamp)
        index = try IndexWriter(bucket: bucket, keys: keys, journal: CloudJournal(store: store, keys: keys, stamp: stamp), state: state)
    }

    public func run() throws -> RunResult {
        var result = RunResult()
        // Without flight records (W4) an upload a kill left cannot be finished: it is aborted, and the file starts again.
        for u in state.openUploads where (try? bucket.abort(u.key, uploadId: u.uploadId)) != nil {
            try state.removeUpload(u.key, u.uploadId)
        }
        try index.flush()
        let rows = ledger.rows(target)
        let reconcile = state.reconciledAtMs == 0 || clock.nowMs() - state.reconciledAtMs >= Self.reconcileEveryMs
        // A new phone (no rows) asks one listing instead of one HEAD per file.
        let listing: [String: Int64]? = reconcile || rows.isEmpty ? Dictionary(try bucket.list("o/").map { (String($0.key.dropFirst(2)), $0.size) }) { a, _ in a } : nil
        var queue: [PhotoItem] = []
        for item in try source.items() {
            if let rule = dateRuleMs, item.addedMs < rule {
                result.skippedByDate += 1
                continue
            }
            if let row = rows[item.key], row.version == item.version {
                if let listing, listing[row.id] != CloudFormat.objectLength(CloudFormat.kindOriginal, row.size) {
                    result.missing += 1
                } else {
                    result.unchanged += 1
                    continue
                }
            }
            queue.append(item)
        }
        var done = 0
        files: for item in queue {
            if stop.requested {
                result.stopped = true
                break files
            }
            do {
                switch try backUp(item, listing: listing) {
                case .uploaded: result.uploaded += 1
                case .alreadyThere: result.alreadyThere += 1
                case .tooBig: result.tooBig += 1
                }
            } catch is Stopped {
                result.stopped = true
                break files
            } catch PhotoSourceError.notOnThisPhone {
                result.notOnThisPhone += 1
            } catch PhotoSourceError.needsRoom(let needs) {
                result.needsRoom += 1
                result.needsRoomLargest = max(result.needsRoomLargest, needs)
            } catch {
                result.failed += 1
            }
            done += 1
            if done % Self.flushEvery == 0 { try index.flush() }
        }
        try index.flush()
        if reconcile, !result.stopped { try state.setReconciled(clock.nowMs()) }
        try ledger.compactIfLong()
        return result
    }

    private enum Outcome { case uploaded, alreadyThere, tooBig }

    private func backUp(_ item: PhotoItem, listing: [String: Int64]?) throws -> Outcome {
        let file = try source.export(item)
        defer { file.close() }
        let id = keys.id(sourceKey: item.key, size: file.size, modifiedMs: item.modifiedMs)
        let hexId = Bytes.hex(id)
        var entry = CloudEntry(
            id: hexId, name: item.name, folder: "iPhone/", mime: item.mime, size: file.size, modifiedMs: item.modifiedMs, takenMs: item.takenMs, width: item.width,
            height: item.height, privateFolder: false, sha256: nil, thumbnail: false, atMs: clock.nowMs()
        )
        let row = LedgerRow(key: item.key, id: hexId, size: file.size, version: item.version)
        if try alreadyHas(id, size: file.size, modifiedMs: item.modifiedMs, listing: listing) {
            // Found again: recorded, and indexed only when the index lacks it (with no hash: the file is not read again).
            try index.ensureIndexed(entry)
            try ledger.record(target, row)
            return .alreadyThere
        }
        let length = CloudFormat.objectLength(CloudFormat.kindOriginal, file.size)
        guard let part = partSize(length) else { return .tooBig }
        var master = keys.masterCopy()
        defer { Bytes.wipe(&master) }
        if let thumb = source.thumbnail(item) {
            try bucket.put("t/" + hexId, try CloudSeal.seal(master, kind: CloudFormat.kindThumb, id: id, plain: thumb), tag: nil)
            entry.thumbnail = true
        }
        entry.sha256 = try putObject(file, entry: entry, id: id, master: master, length: length, part: part)
        guard try bucket.head("o/" + hexId) == length else { throw CloudCryptoError("the stored object is not the length that was sent") }
        try index.add(entry)
        try ledger.record(target, row)
        return .uploaded
    }

    /// Seals [file] into the object, one `PUT` when it fits one part, else a multipart upload whose id is kept until it is finished. Answers the plaintext's hash.
    private func putObject(_ file: ExportedFile, entry: CloudEntry, id: [UInt8], master: [UInt8], length: Int64, part: Int64) throws -> String {
        let key = "o/" + entry.id
        let tag = keys.tag(id: id, size: entry.size, modifiedMs: entry.modifiedMs)
        var fresh = try CloudFormat.fresh(master, kind: CloudFormat.kindOriginal, id: id)
        defer { fresh.wipe() }
        let block = try CloudFormat.sealMeta(master, id: id, header: fresh.header, json: entry.blockJson())
        var buffer: [UInt8] = []
        var uploadId: String?
        var etags: [String] = []
        // One part, sent only once more data follows it (the last one is sent at the end): a Stop is looked at before each.
        let send = { [bucket, state, stop] () throws in
            if stop.requested { throw Stopped() }
            if uploadId == nil {
                let u = try bucket.createMultipart(key, tag: tag)
                uploadId = u
                try state.addUpload(key, u)
            }
            etags.append(try bucket.uploadPart(key, uploadId: uploadId!, number: etags.count + 1, buffer))
            buffer.removeAll(keepingCapacity: true)
        }
        let stream = SealingStream(key: fresh.key, header: fresh.header, id: id, metaBlock: block, chunk: CloudFormat.chunkSize(CloudFormat.kindOriginal), expectedPlain: entry.size) {
            buffer += $0
            while Int64(buffer.count) > part {
                let rest = Array(buffer[Int(part)...])
                buffer.removeLast(rest.count)
                try send()
                buffer = rest
            }
        }
        var hasher = SHA256()
        do {
            while true {
                let piece = try file.read(max: 1 << 20)
                if piece.isEmpty { break }
                hasher.update(data: piece)
                try stream.write(piece)
            }
            try stream.finish()
            if let u = uploadId {
                try send()
                try bucket.complete(key, uploadId: u, etags: etags)
                try state.removeUpload(key, u)
            } else {
                try bucket.put(key, buffer, tag: tag)
            }
        } catch {
            stream.close()
            // Discard: an upload that will not be finished is aborted now; one whose abort fails stays in the state for the next preflight.
            if let u = uploadId, (try? bucket.abort(key, uploadId: u)) != nil { try? state.removeUpload(key, u) }
            throw error
        }
        return Bytes.hex(hasher.finalize())
    }

    /**
     * The lost-ledger look (docs/CLOUD_BACKUP.md section 7): an `o/<id>` of the length the file implies is the copy only if its own metadata block opens and names
     * this id, size and modified time. The listing answers when it was read; otherwise one `HEAD`.
     */
    private func alreadyHas(_ id: [UInt8], size: Int64, modifiedMs: Int64, listing: [String: Int64]?) throws -> Bool {
        let key = "o/" + Bytes.hex(id)
        let length = CloudFormat.objectLength(CloudFormat.kindOriginal, size)
        let have = try listing.map { $0[Bytes.hex(id)] } ?? bucket.head(key)
        guard have == length else { return false }
        let headLength = Int64(CloudFormat.dataStart(CloudFormat.kindOriginal))
        guard let answer = try bucket.rangedGet(key, from: 0, to: headLength - 1), answer.status == 206,
            ContentRange.starts(answer.contentRange, count: Int(headLength), total: length), answer.bytes.count == Int(headLength)
        else { return false }
        var master = keys.masterCopy()
        defer { Bytes.wipe(&master) }
        guard let json = try? CloudFormat.openMeta(master, id: id, headerAndMeta: answer.bytes[...]), let text = Utf8.strict(json), let e = CloudEntry.fromJson(text) else {
            return false
        }
        return e.id == Bytes.hex(id) && e.size == size && e.modifiedMs == modifiedMs
    }
}
