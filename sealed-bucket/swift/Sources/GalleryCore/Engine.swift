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
    /// Left out because they were deleted from the backup (spec/CLOUD_DELETE.md section 5.4): a removed row of their version, a row whose object a tombstone
    /// decides (moved to the removed rows), or a file whose own id one decides.
    public var removed = 0
    /// Not sent yet because their entry needs the bucket clock (an id with a tombstone, spec/CLOUD_DELETE.md section 2.1) and no valid `Date` has come.
    public var waitingForClock = 0
    public var stopped = false
    /// Why the destination ended the run, nil when it did not.
    public var ended: CloudWhy?
    /// Files the last weekly check found missing in the bucket and nothing has put right since, and the index damage it counted (`LossWords`).
    public var lost = 0
    public var damaged = 0
    /// Entries rebuilt this run from objects no entry named, and the strays the check counted.
    public var adopted = 0
    public var strays = Strays()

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

/**
 * One backup run to a bucket (docs/IOS_APP.md section 4.1, docs/CLOUD_BACKUP.md sections 5 and 7), one file at a time. Preflight: the uploads a killed run left
 * are aborted and its journal is uploaded. Plan: a ledger row with the item's version is believed (when the `o/` listing was read, only if the listing has its object
 * at the right length); items added before the date rule are skipped. Each file: export, the lost-ledger look, then **thumbnail, object, `HEAD` of its length,
 * journal entry, ledger row**, in that order, so a kill leaves at worst an object no entry names.
 *
 * Deleted from the backup (spec/CLOUD_DELETE.md sections 3.6 and 5.3 to 5.4): whenever the run has read the index, a file whose row or own id a tombstone
 * decides is left out (its row moved to the removed rows), and so is one with a removed row of its version. In a repository of format 2 a run with something to
 * upload **reads the index first**, and one that cannot ends as "could not reach the bucket" with nothing uploaded.
 */
public final class BackupEngine {
    public static let reconcileEveryMs: Int64 = 7 * 24 * 3600 * 1000
    public static let flushEvery = 200
    static let abortTries = 5
    static let foreignUploadAgeMs: Int64 = 24 * 3600 * 1000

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
    private let marker: Int32
    private let repair: MarkerRepair?
    private let writerClock: () -> Int64?
    var partSize: (Int64) -> Int64? = CloudParts.partSize
    var adoptAtMost = WeeklyCheck.adoptAtMost

    /// [marker] is the version of `repo.json` the caller read and accepted before the run (1 or 2), kept as the format this device has seen. With [repair]
    /// the run repairs the marker itself, after its index read and before any other write (spec/CLOUD_DELETE.md section 4). [writerClock] is the bucket clock
    /// (section 2.1, `S3Client.bucketClock`), which times the entry of a file backed up again; nil until a response carried a valid `Date`.
    public init(
        keys: CloudKeys, bucket: Bucket, source: PhotoSource, store: FileStore, clock: Clock, stop: StopSignal, host: String, bucketName: String, prefix: String,
        dateRuleMs: Int64? = nil, marker: Int32 = Int32(CloudFormat.version), repair: MarkerRepair? = nil, writerClock: @escaping () -> Int64? = { nil }
    ) throws {
        self.keys = keys
        self.bucket = bucket
        self.source = source
        self.clock = clock
        self.stop = stop
        self.dateRuleMs = dateRuleMs
        self.marker = marker
        self.repair = repair
        self.writerClock = writerClock
        target = CloudKeys.targetId(host: host, bucket: bucketName, prefix: prefix)
        let stamp = keys.stamp(targetId: target)
        ledger = try Ledger(store: store)
        state = try CloudState(store: store, stamp: stamp)
        index = try IndexWriter(bucket: bucket, keys: keys, journal: CloudJournal(store: store, keys: keys, stamp: stamp), state: state)
    }

    /// Ids the weekly check found lost, and the damage it counted: kept on the phone and said by every run until a check or a new copy puts them right.
    private var lost: Set<String> = []
    private var damaged = 0

    /// One run. A Stop and a failure of the destination end it with the counts so far ([RunResult.stopped], [RunResult.ended]); the journal is put up when it
    /// can be and the losses are kept either way.
    public func run() throws -> RunResult {
        var result = RunResult()
        lost = Set(state.lostIds)
        damaged = state.damagedSegments
        do {
            try steps(&result)
        } catch {
            guard let end = CloudErrors.endsTheRun(error) else { throw error }
            if let f = end as? CloudFailure { result.ended = f.why } else { result.stopped = true }
            _ = try? flush(nil)
        }
        result.lost = lost.count
        result.damaged = damaged
        try state.setLoss(lost.sorted(), damaged: damaged)
        return result
    }

    /// The first requests of a run: anything that fails here, but a Stop or a failure of the destination, ends the run as "could not reach the bucket".
    private func startOfRun<T>(_ body: () throws -> T) throws -> T {
        do { return try body() } catch { throw CloudErrors.endsTheRun(error) ?? CloudFailure(.noConnection) }
    }

    private func steps(_ result: inout RunResult) throws {
        let now = clock.nowMs()
        try state.sawFormat(marker)
        var view: IndexRead?
        lastRead = nil
        if let repair {
            let fresh = try startOfRun { try index.read() }
            try repairMarker(repair, fresh)
            view = fresh
            lastRead = fresh
        }
        try startOfRun {
            // Without flight records (W4) an upload a kill left cannot be finished: it is aborted, and the file starts again.
            for u in state.openUploads {
                do {
                    try bucket.abort(u.key, uploadId: u.uploadId)
                    try state.removeUpload(u.key, u.uploadId)
                } catch {
                    if let end = CloudErrors.endsTheRun(error) { throw end }
                    if try state.abortFailed(u.key, u.uploadId) >= Self.abortTries { try state.removeUpload(u.key, u.uploadId) }
                }
            }
            // Anyone's upload begun more than a day ago (an id this phone lost, another phone's): another phone's that cannot be aborted now is left for later.
            do {
                for u in try bucket.listUploads("o/") where u.initiatedMs > 0 && u.initiatedMs < now - Self.foreignUploadAgeMs { try bucket.abort(u.key, uploadId: u.uploadId) }
            } catch {
                if let end = CloudErrors.endsTheRun(error) { throw end }
            }
            try flush(nil)
        }
        let rows = ledger.rows(target)
        var listing: [String: Int64]?
        if state.reconciledAtMs == 0 || now - state.reconciledAtMs >= Self.reconcileEveryMs {
            do {
                let found = try WeeklyCheck(bucket: bucket, keys: keys, index: index, state: state, clock: clock, adoptAtMost: adoptAtMost).run()
                listing = found.objects
                view = found.read
                lost = found.lost
                damaged = found.damaged
                result.adopted = found.adopted
                result.strays = found.strays
            } catch {
                // A bucket that cannot be asked now is not checked this time; a refusal or a Stop ends the run.
                if let end = CloudErrors.endsTheRun(error) { throw end }
            }
        }
        // A new phone (no rows) asks one listing instead of one HEAD per file.
        if listing == nil, rows.isEmpty { listing = try startOfRun { Dictionary(try bucket.list("o/").map { (String($0.key.dropFirst(2)), $0.size) }) { a, _ in a } } }
        let items = try source.items()
        if let view { try settle(view, items) }
        var plan = plan(items, rows: ledger.rows(target), listing: listing)
        // Uploading blind could put a deleted photo back, under any marker (a version 1 app may have repaired one as 1 over tombstones): a weekly check that
        // could not ask the bucket does not count as a read. Only an index that cannot be fetched ends the run; damage does not.
        if view == nil, !plan.queue.isEmpty {
            let fresh = try startOfRun { try index.read() }
            try settle(fresh, items)
            view = fresh
            plan = self.plan(items, rows: ledger.rows(target), listing: listing)
        }
        if let view {
            lost.subtract(view.deleted.keys)
            if view.raisesMarker { try state.sawFormat(2) }
        }
        result.skippedByDate = plan.skippedByDate
        result.unchanged = plan.unchanged
        result.missing = plan.missing
        result.removed = plan.removed
        lastRead = view ?? lastRead
        var done = 0
        files: for item in plan.queue {
            if stop.requested {
                result.stopped = true
                break files
            }
            do {
                switch try backUp(item, listing: listing, view: view) {
                case .uploaded: result.uploaded += 1
                case .alreadyThere: result.alreadyThere += 1
                case .tooBig: result.tooBig += 1
                case .removed: result.removed += 1
                case .waitingForClock: result.waitingForClock += 1
                }
            } catch PhotoSourceError.notOnThisPhone {
                result.notOnThisPhone += 1
            } catch PhotoSourceError.needsRoom(let needs) {
                result.needsRoom += 1
                result.needsRoomLargest = max(result.needsRoomLargest, needs)
            } catch {
                guard let end = CloudErrors.endsTheRun(error) else {
                    result.failed += 1
                    continue files
                }
                if end is Stopped {
                    result.stopped = true
                    break files
                }
                throw end
            }
            done += 1
            if done % Self.flushEvery == 0 { view = try flush(items) ?? view }
        }
        try flush(items)
        try ledger.compactIfLong()
    }

    /// The latest view of the index this run read: a tombstone not in it is new.
    private var lastRead: IndexRead?

    /**
     * Uploads the journal after reading the segments new since the last read (spec/CLOUD_DELETE.md section 5.3): an entry whose id has a new tombstone in them
     * (deleted on another device during the run; with no read yet in this run, any tombstone, as for an entry a kill left in the journal) is left out, unless
     * "Back up again" sent it, and with [items] the ledger follows that view. Nothing to upload reads nothing. Answers the view read.
     */
    @discardableResult
    private func flush(_ items: [PhotoItem]?) throws -> IndexRead? {
        guard index.pendingCount > 0 else { return nil }
        let fresh = try index.read()
        let known = lastRead?.tombstones ?? [:]
        let again = Set(ledger.removed(target).values.filter(\.again).map(\.row.id))
        try index.drop { e in
            !again.contains(e.id) && (fresh.tombstones[e.id] ?? []).contains { t in !(known[e.id] ?? []).contains { $0.atMs == t.atMs && $0.purgeAfterMs == t.purgeAfterMs } }
        }
        // Only a view the run goes on with is the base of the next "new": the flush inside one file's upload (Back up again) does not move it, so a later
        // file planned on the older view still has its entry checked against what that flush saw.
        if let items {
            lastRead = fresh
            try settle(fresh, items)
        }
        try index.flush()
        return fresh
    }

    private struct Plan {
        var queue: [PhotoItem] = []
        var skippedByDate = 0
        var unchanged = 0
        var missing = 0
        var removed = 0
    }

    /// The marker a repair after [read] writes, read back once: as in version 1 the read-back of a repair stops nothing (a caching proxy may answer the old
    /// text for a while); only the raise before a first tombstone is a gate, and that is the removal's.
    private func repairMarker(_ repair: MarkerRepair, _ read: IndexRead) throws {
        guard let bytes = Marker.toWrite(repair.found, code: repair.code, saved: state.format, raises: read.raisesMarker, writerClockMs: repair.writerClock())
        else { return }
        try startOfRun {
            try bucket.put("repo.json", bytes, tag: nil)
            if try bucket.get("repo.json") != bytes { Log.warn("BackupEngine.repairMarker: the marker read back is not what was written") }
        }
        if case .accepted(let v, _, _) = Marker(bytes) { try state.sawFormat(v) }
    }

    /**
     * The ledger follows the index (spec/CLOUD_DELETE.md section 5.3): every copied row whose object a tombstone decides moves to the removed rows with the
     * tombstone's time, whether its file is still on this phone or not, and a removed row whose object is live again with an entry later than the row (put back
     * on another device) moves back, unless an edited file under its key already has a copied row and the removed row is not the file's version (section 5.4:
     * the row that matches the file is kept).
     */
    private func settle(_ view: IndexRead, _ items: [PhotoItem]) throws {
        try ledger.markRemoved(target, deletedAt: ledger.rows(target).values.reduce(into: [:]) { m, r in if let t = view.deleted[r.id] { m[r.id] = t.atMs } })
        let copied = ledger.rows(target)
        let versions = Dictionary(items.map { ($0.key, $0.version) }) { a, _ in a }
        let live = ledger.removed(target).values.filter { r in view.deleted[r.row.id] == nil && (view.latestEntryAt[r.row.id] ?? .min) > r.atMs }
        let stale = live.filter { r in copied[r.row.key].map { $0.id != r.row.id } == true && versions[r.row.key] != r.row.version }
        try ledger.moveBack(target, ids: Set(live.map(\.row.id)).subtracting(stale.map(\.row.id)))
        for r in stale { try ledger.unremove(target, id: r.row.id) }
    }

    /**
     * Which files go, once the ledger is settled: a removed row of the item's version leaves it out **before** the row's object is looked for (an erased object
     * is no loss); a row with the item's version is believed unless the object is lost or the listing does not back it. Swift's change test is the version,
     * where Android's is the size and modified time.
     */
    private func plan(_ items: [PhotoItem], rows: [String: LedgerRow], listing: [String: Int64]?) -> Plan {
        let removed = ledger.removed(target)
        var p = Plan()
        for item in items {
            if let rule = dateRuleMs, item.addedMs < rule {
                p.skippedByDate += 1
                continue
            }
            if let r = removed[item.key], r.row.version == item.version, !r.again {
                p.removed += 1
                continue
            }
            if let row = rows[item.key], row.version == item.version {
                if lost.contains(row.id) || (listing.map { $0[row.id] != CloudFormat.objectLength(CloudFormat.kindOriginal, row.size) } ?? false) {
                    p.missing += 1
                } else {
                    p.unchanged += 1
                    continue
                }
            }
            p.queue.append(item)
        }
        return p
    }

    private enum Outcome { case uploaded, alreadyThere, tooBig, removed, waitingForClock }

    private func backUp(_ item: PhotoItem, listing: [String: Int64]?, view: IndexRead?) throws -> Outcome {
        let file = try source.export(item)
        defer { file.close() }
        let id = keys.id(sourceKey: item.key, size: file.size, modifiedMs: item.modifiedMs)
        let hexId = Bytes.hex(id)
        // The target's third answer, `Removed` (spec/CLOUD_DELETE.md section 3.6): a file whose own id a tombstone decides (no row: a new phone, a lost
        // ledger) is never sent again nor found again by the look below; its removed row keeps it out of the next plans without an export. "Back up again"
        // lets a marked one past, as a new copy.
        var again = false
        if let view, let t = view.deleted[hexId] {
            guard let r = ledger.removed(target)[item.key], r.again, r.row.id == hexId else {
                try ledger.recordRemoved(target, RemovedRow(row: LedgerRow(key: item.key, id: hexId, size: file.size, version: item.version), atMs: t.atMs))
                return .removed
            }
            again = true
        }
        // An entry for an id with any tombstone (backed up again, or put back and sent again) is later than every one of them, by the bucket clock (section 3.7);
        // with no valid `Date` yet it waits. Any other entry keeps version 1's phone time.
        var at = clock.nowMs()
        if let view, view.tombstones[hexId] != nil {
            guard let w = writerClock(), let later = FormatTwoWriter.entryAt(hexId, in: view, writerClock: w, phone: at) else { return .waitingForClock }
            at = later
        }
        var entry = CloudEntry(
            id: hexId, name: item.name, folder: "iPhone/", mime: item.mime, size: file.size, modifiedMs: item.modifiedMs, takenMs: item.takenMs, width: item.width,
            height: item.height, privateFolder: item.privateFolder, sha256: nil, thumbnail: false, atMs: at
        )
        let row = LedgerRow(key: item.key, id: hexId, size: file.size, version: item.version)
        if !again, try alreadyHas(id, size: file.size, modifiedMs: item.modifiedMs, listing: listing) {
            // Found again: recorded, and indexed only when the index lacks it (with no hash: the file is not read again).
            try index.ensureIndexed(entry)
            try ledger.record(target, row)
            lost.remove(hexId)
            return .alreadyThere
        }
        let length = CloudFormat.objectLength(CloudFormat.kindOriginal, file.size)
        guard let part = partSize(length) else { return .tooBig }
        var master = keys.masterCopy()
        defer { Bytes.wipe(&master) }
        // The thumbnail first; a file backed up again always writes one, empty when it has none, as a put back does, so the purge's checks of `t/` see it.
        if let thumb = source.thumbnail(item) {
            try bucket.put("t/" + hexId, try CloudSeal.seal(master, kind: CloudFormat.kindThumb, id: id, plain: thumb), tag: nil)
            entry.thumbnail = true
        } else if again {
            try bucket.put("t/" + hexId, try CloudSeal.seal(master, kind: CloudFormat.kindThumb, id: id, plain: []), tag: nil)
        }
        entry.sha256 = try putObject(file, entry: entry, id: id, master: master, length: length, part: part)
        guard try bucket.head("o/" + hexId) == length else { throw CloudCryptoError("the stored object is not the length that was sent") }
        try index.add(entry)
        if again {
            // Its segment goes at once, as a removal's does, after the same read of the new segments; the mark goes once the entry is written.
            try flush(nil)
            try ledger.unremove(target, id: hexId)
        }
        try ledger.record(target, row)
        lost.remove(hexId)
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
        guard have == length, let e = try OwnBlock.entry(bucket, keys, id: id, total: length) else { return false }
        return e.size == size && e.modifiedMs == modifiedMs
    }
}
