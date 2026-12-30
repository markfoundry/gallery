import XCTest
@testable import GalleryCore

/// The engine on a bucket with tombstones (spec/CLOUD_DELETE.md sections 3.6, 4 and 5.3 to 5.4): a held or due id is not planned, not lost, not adopted and
/// not found again; its row moves to the removed rows; an edited file is backed up; a format 2 run reads the index before it uploads, or uploads nothing.
final class EngineDeleteTests: XCTestCase {
    private let master: [UInt8] = (0..<32).map { UInt8(truncatingIfNeeded: $0 * 7 + 1) }
    private let world = World()
    private lazy var store = MemoryStore(world)
    private lazy var bucket = FakeBucket(world)
    private let source = FakeSource()
    private let clock = FakeClock()
    private let day: Int64 = 24 * 3600 * 1000
    private var week: Int64 { 8 * day }
    private let target = CloudKeys.targetId(host: "s3.example.invalid", bucket: "b", prefix: "phone/")
    private var stamp: String { CloudKeys(master: master).stamp(targetId: target) }

    private func engine(marker: Int32 = 1, bucketNow: Int64? = nil) throws -> BackupEngine {
        let e = try BackupEngine(keys: CloudKeys(master: master), bucket: bucket, source: source, store: store, clock: clock, stop: StopSignal(), host: "s3.example.invalid",
                                 bucketName: "b", prefix: "phone/", marker: marker, writerClock: { bucketNow })
        e.partSize = { _ in 1 << 20 }
        return e
    }

    private func id(_ item: PhotoItem) -> String {
        Bytes.hex(CloudKeys(master: master).id(sourceKey: item.key, size: Int64(source.data[item.key]!.count), modifiedMs: item.modifiedMs))
    }

    /// Another phone's segment numbered [seq], holding [lines].
    private func putSegment(seq: Int, _ lines: [String]) throws {
        let name = [UInt8](repeating: 0xEE, count: 15) + [UInt8(seq)]
        let plain = Bytes.utf8((["{\"seg\":1,\"seq\":\(seq),\"replaces\":[]}"] + lines).joined(separator: "\n"))
        bucket.objects["x/" + Bytes.hex(name)] = try CloudSeal.seal(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(name), plain: plain)
    }

    private func tombstone(_ id: String, at: Int64, pa: Int64) -> String { "{\"v\":2,\"k\":\"del\",\"id\":\"\(id)\",\"at\":\(at),\"pa\":\(pa)}" }

    /// Deleted after the run that uploaded it, held for 30 days.
    private func hold(_ item: PhotoItem, seq: Int = 2) throws -> Int64 {
        let at = clock.now + 1000
        try putSegment(seq: seq, [tombstone(id(item), at: at, pa: at + 30 * day)])
        return at
    }

    private func read() throws -> IndexRead {
        try IndexRead.read(bucket.objects.keys.filter { $0.hasPrefix("x/") }.sorted().map { k in IndexRead.Listed(name: String(k.dropFirst(2))) { self.bucket.objects[k] } }, master: master)
    }

    private func ledger() throws -> Ledger { try Ledger(store: store) }

    private func sent() -> [String] { world.log.filter { $0.hasPrefix("PUT o/") || $0.hasPrefix("PUT t/") || $0.hasPrefix("CREATE") } }

    private func at(_ line: String) -> Int? { world.log.firstIndex(of: line) }

    // MARK: the plan

    func testAnotherPhonesTombstoneMovesTheRowToTheRemovedRowsAndNothingIsSentAgain() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        let deletedAt = try hold(a)
        clock.now += week
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual([r.removed, r.unchanged, r.uploaded, r.missing, r.alreadyThere], [1, 1, 0, 0, 0])
        XCTAssertTrue(sent().isEmpty)
        XCTAssertEqual(Set(try ledger().rows(target).keys), [b.key])
        XCTAssertEqual(try ledger().removed(target)[a.key], RemovedRow(row: LedgerRow(key: a.key, id: id(a), size: 5000, version: "1"), atMs: deletedAt))
        // Without the index read again, the removed row keeps it out.
        world.log.removeAll()
        let next = try engine().run()
        XCTAssertEqual([next.removed, next.unchanged, next.uploaded], [1, 1, 0])
        XCTAssertTrue(sent().isEmpty)
    }

    /// The ledger follows the bucket for files no longer on this phone and files the date rule skips too.
    func testEveryRowWhoseObjectATombstoneDecidesMovesThoughItsFileIsNotPlanned() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000, added: 1_600_000_000_000)
        _ = try engine().run()
        let at = clock.now + 1000
        try putSegment(seq: 2, [tombstone(id(a), at: at, pa: at + 30 * day), tombstone(id(b), at: at, pa: at)])
        source.list.removeAll { $0 == a }
        clock.now += week
        let e = try BackupEngine(keys: CloudKeys(master: master), bucket: bucket, source: source, store: store, clock: clock, stop: StopSignal(), host: "s3.example.invalid",
                                 bucketName: "b", prefix: "phone/", dateRuleMs: 1_650_000_000_000)
        let r = try e.run()
        XCTAssertEqual([r.skippedByDate, r.removed, r.uploaded], [1, 0, 0], "neither is planned, so neither is counted as left out")
        XCTAssertTrue(try ledger().rows(target).isEmpty)
        XCTAssertEqual(Set(try ledger().removed(target).keys), [a.key, b.key])
    }

    func testAnErasedObjectOfADueIdIsNoLossAndIsNotSentAgain() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let at = clock.now + 1000
        try putSegment(seq: 2, [tombstone(id(a), at: at, pa: at)])
        bucket.objects["o/" + id(a)] = nil
        bucket.objects["t/" + id(a)] = nil
        clock.now += week
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual([r.missing, r.lost, r.uploaded, r.removed], [0, 0, 0, 1])
        XCTAssertTrue(sent().isEmpty)
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).lostIds, [])
    }

    /// The check itself, whose findings it keeps in the state before the engine looks at them.
    func testTheWeeklyCheckCallsNoDeletedIdLost() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        let at = clock.now + 1000
        try putSegment(seq: 2, [tombstone(id(a), at: at, pa: at)])
        bucket.objects["o/" + id(a)] = nil
        bucket.objects["o/" + id(b)] = nil
        let keys = CloudKeys(master: master)
        let state = try CloudState(store: store, stamp: stamp)
        let index = try IndexWriter(bucket: bucket, keys: keys, journal: CloudJournal(store: store, keys: keys, stamp: stamp), state: state)
        let found = try WeeklyCheck(bucket: bucket, keys: keys, index: index, state: state, clock: clock).run()
        XCTAssertEqual(found.lost, [id(b)], "the live one is lost, the due one is not")
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).lostIds, [id(b)])
    }

    func testALossTheLastCheckFoundIsNoLossOnceATombstoneDecidesIt() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        bucket.objects["o/" + id(a)] = nil
        source.list.removeAll()
        clock.now += week
        XCTAssertEqual(try engine().run().lost, 1, "gone from the bucket and from the phone")
        _ = try hold(a)
        source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        let r = try engine(marker: 2).run()
        XCTAssertEqual(r.lost, 0)
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).lostIds, [])
    }

    /// A new phone (no ledger, no state) holding a held item's file, whose object and block are still in the bucket: the target answers `Removed`, so it is not
    /// found again, gets no entry and no copied row, and the removed row written for it keeps it out of the next run without an export.
    func testAFileWhoseOwnIdIsHeldIsAnsweredRemovedAndGetsARemovedRow() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let deletedAt = try hold(a)
        store.files = [:]
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual([r.removed, r.alreadyThere, r.uploaded, r.adopted], [1, 0, 0, 0])
        XCTAssertTrue(sent().isEmpty)
        XCTAssertNil(world.log.first { $0.hasPrefix("PUT x/") }, "no entry written for it")
        XCTAssertTrue(try ledger().rows(target).isEmpty)
        XCTAssertEqual(try ledger().removed(target)[a.key], RemovedRow(row: LedgerRow(key: a.key, id: id(a), size: 5000, version: "1"), atMs: deletedAt))
        XCTAssertEqual(try read().held(at: clock.now).map(\.id), [id(a)], "still held")
        source.notLocal = [a.key]
        let next = try engine().run()
        XCTAssertEqual([next.removed, next.notOnThisPhone], [1, 0], "left out by its removed row, not exported")
    }

    /// A put back on another device: the removed row goes back to the copied rows at this phone's next read, so the file is believed again, not left out.
    func testARemovedRowWhoseIdIsLiveAgainWithALaterEntryGoesBackToCopied() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let deletedAt = try hold(a)
        clock.now += week
        XCTAssertEqual(try engine().run().removed, 1)
        let entry = try XCTUnwrap(try read().shown(id(a)))
        var back = entry
        back.atMs = deletedAt + 1
        try putSegment(seq: 3, [back.json()])
        clock.now += week
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual([r.removed, r.unchanged, r.uploaded], [0, 1, 0])
        XCTAssertTrue(sent().isEmpty)
        XCTAssertEqual(try ledger().rows(target)[a.key]?.id, id(a))
        XCTAssertTrue(try ledger().removed(target).isEmpty)
    }

    func testARemovedRowOfTheFilesVersionKeepsItOutAndAnEditedFileIsBackedUp() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        _ = try hold(a)
        clock.now += week
        XCTAssertEqual(try engine().run().removed, 1)
        let edited = PhotoItem(key: a.key, name: a.name, mime: a.mime, takenMs: a.takenMs, addedMs: a.addedMs, modifiedMs: 1_700_000_500_000, width: 1, height: 1, version: "2")
        source.list[0] = edited
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual([r.uploaded, r.removed], [1, 0])
        XCTAssertNotEqual(id(edited), id(a))
        XCTAssertNotNil(at("PUT o/" + id(edited)))
        XCTAssertEqual(try ledger().rows(target)[a.key]?.id, id(edited))
    }

    /// A put back on another device beside an edited file under the same key: the edited file's copied row is the one kept.
    func testARowGoingBackBesideAnEditedFilesCopiedRowKeepsTheRowThatMatchesTheFile() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let deletedAt = try hold(a)
        clock.now += week
        XCTAssertEqual(try engine().run().removed, 1)
        let edited = PhotoItem(key: a.key, name: a.name, mime: a.mime, takenMs: a.takenMs, addedMs: a.addedMs, modifiedMs: 1_700_000_500_000, width: 1, height: 1, version: "2")
        source.list[0] = edited
        XCTAssertEqual(try engine().run().uploaded, 1)
        var back = try XCTUnwrap(try read().shown(id(a)))
        back.atMs = deletedAt + 1
        try putSegment(seq: 9, [back.json()])
        clock.now += week
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual([r.unchanged, r.uploaded, r.removed], [1, 0, 0])
        XCTAssertEqual(try ledger().rows(target)[a.key]?.id, id(edited))
        XCTAssertTrue(try ledger().removed(target).isEmpty, "the old version's row is not kept beside it")
    }

    /// "Back up again" on a due item whose object is erased: the marked file is sent as a new copy, its entry later than the tombstone by the bucket clock and its
    /// segment sent at once, and the mark goes with the removed row. With no bucket clock yet nothing is sent and the mark stays.
    func testBackUpAgainSendsADueItemAnewLaterThanItsTombstoneAndOnlyWithABucketClock() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let deletedAt = clock.now + 1000
        try putSegment(seq: 2, [tombstone(id(a), at: deletedAt, pa: deletedAt)])
        bucket.objects["o/" + id(a)] = nil
        clock.now += week
        XCTAssertEqual(try engine().run().removed, 1)
        XCTAssertTrue(try ledger().markAgain(target, key: a.key))
        XCTAssertTrue(try ledger().removed(target)[a.key]!.again, "kept on the row")
        world.log.removeAll()
        let none = try engine().run()
        XCTAssertEqual([none.uploaded, none.removed, none.waitingForClock], [0, 0, 1])
        XCTAssertTrue(sent().isEmpty, "no valid Date: nothing written")
        XCTAssertTrue(try ledger().removed(target)[a.key]!.again)
        source.thumbs[a.key] = nil
        world.log.removeAll()
        let r = try engine(bucketNow: deletedAt - 50).run()
        XCTAssertEqual([r.uploaded, r.removed], [1, 0])
        XCTAssertLessThan(try XCTUnwrap(at("PUT t/" + id(a))), try XCTUnwrap(at("PUT o/" + id(a))), "the thumbnail first, an empty one when the file has none")
        XCTAssertLessThan(try XCTUnwrap(at("PUT o/" + id(a))), try XCTUnwrap(world.log.firstIndex { $0.hasPrefix("PUT x/") }))
        XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: Bytes.fromHex(id(a))!, bytes: try XCTUnwrap(bucket.objects["t/" + id(a)])), [])
        let view = try read()
        XCTAssertEqual(view.live.map(\.id), [id(a)], "live again")
        XCTAssertEqual(view.shown(id(a))?.atMs, deletedAt + 1, "after the tombstone, though the bucket clock is earlier")
        XCTAssertEqual(view.shown(id(a))?.thumbnail, false, "readers follow th: the empty thumbnail is never read")
        XCTAssertTrue(try ledger().removed(target).isEmpty)
        XCTAssertEqual(try ledger().rows(target)[a.key]?.id, id(a))
    }

    /// An object only a tombstone names (its entries' segment is gone) is not adopted, and its file gone from the phone is no loss.
    func testAnIdOnlyATombstoneNamesIsNeverAdopted() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        bucket.objects = bucket.objects.filter { !$0.key.hasPrefix("x/") }
        let at = clock.now + 1000
        try putSegment(seq: 1, [tombstone(id(a), at: at, pa: at + 30 * day)])
        source.list.removeAll()
        clock.now += week
        let r = try engine().run()
        XCTAssertEqual([r.adopted, r.lost], [0, 0])
        XCTAssertEqual(r.strays, Strays())
        XCTAssertTrue(try read().entries.isEmpty, "no entry rebuilt for it")
    }

    // MARK: the mandatory read

    func testAFormat2RunReadsTheIndexBeforeItUploadsAndOneThatCannotUploadsNothing() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine(marker: 2).run()
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        bucket.fail = { $0 == "LIST x/" ? S3Error(status: 500, code: "InternalError") : nil }
        world.log.removeAll()
        let r = try engine(marker: 2).run()
        XCTAssertEqual(r.ended, .noConnection)
        XCTAssertEqual(r.uploaded, 0)
        XCTAssertTrue(sent().isEmpty)
        bucket.fail = nil
        world.log.removeAll()
        XCTAssertEqual(try engine(marker: 2).run().uploaded, 1)
        XCTAssertLessThan(try XCTUnwrap(at("LIST x/")), try XCTUnwrap(at("PUT t/" + id(b))))
    }

    /// Another device deletes an item while this run sends it again (a loss repair): the new segments are read before the journal goes up, so the run's
    /// later entry does not undo the deletion; the other file's entry goes up as usual.
    func testADeleteOnAnotherDeviceDuringTheRunIsReadBeforeTheSegmentGoesUp() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        let first = try XCTUnwrap(try read().shown(id(a))).atMs
        bucket.objects["o/" + id(a)] = nil
        clock.now += week
        bucket.fail = { [unowned self] line in
            if line == "PUT o/" + id(a), bucket.objects.keys.filter({ $0.hasPrefix("x/") }).count == 1 {
                try? putSegment(seq: 2, [tombstone(id(a), at: first + 1, pa: first + 30 * day)])
            }
            return nil
        }
        let r = try engine().run()
        XCTAssertEqual(r.uploaded, 2, "both objects were sent")
        let view = try read()
        XCTAssertEqual(view.held(at: clock.now).map(\.id), [id(a)], "still deleted: its new entry was left out")
        XCTAssertEqual(view.live.map(\.id), [id(b)])
        XCTAssertEqual(try ledger().removed(target)[a.key]?.row.id, id(a), "and its row follows")
        XCTAssertEqual(try ledger().rows(target)[b.key]?.id, id(b))
    }

    /// Put back on another device, then lost: the file sent again gets an entry later than every tombstone, by the bucket clock; with none yet it waits, and a
    /// file whose id has no tombstone goes on with the phone's time.
    func testAnUploadForAnIdWithATombstoneTakesTheBucketClockOrWaits() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let deletedAt = clock.now + 1000
        try putSegment(seq: 2, [tombstone(id(a), at: deletedAt, pa: deletedAt + 30 * day)])
        var back = try XCTUnwrap(try read().shown(id(a)))
        back.atMs = deletedAt + 1
        try putSegment(seq: 3, [back.json()])
        bucket.objects["o/" + id(a)] = nil
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        clock.now += week
        let none = try engine().run()
        XCTAssertEqual([none.uploaded, none.waitingForClock], [1, 1], "the one with no tombstone goes on")
        XCTAssertEqual(try read().shown(id(b))?.atMs, clock.now)
        clock.now += week
        XCTAssertEqual(try engine(bucketNow: 5).run().uploaded, 1)
        XCTAssertEqual(try read().shown(id(a))?.atMs, deletedAt + 1, "max(W, greatest tombstone at + 1), not the phone's time")
        XCTAssertNotNil(bucket.objects["o/" + id(a)])
    }

    /// The rule is a new tombstone in the new segments, not a tombstone that decides: one that an older entry still beats drops the run's entry too.
    func testANewTombstoneThatDecidesNothingStillDropsTheRunsEntry() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let first = try XCTUnwrap(try read().shown(id(a))).atMs
        bucket.objects["o/" + id(a)] = nil
        clock.now += week
        bucket.fail = { [unowned self] line in
            if line == "PUT o/" + id(a), bucket.objects.keys.filter({ $0.hasPrefix("x/") }).count == 1 {
                try? putSegment(seq: 2, [tombstone(id(a), at: first - 1, pa: first - 1)])
            }
            return nil
        }
        XCTAssertEqual(try engine().run().uploaded, 1)
        let view = try read()
        XCTAssertEqual(view.live.map(\.id), [id(a)], "the older entry still wins")
        XCTAssertEqual(view.shown(id(a))?.atMs, first, "the run's own entry was left out")
    }

    /// The segment a Back up again sends at once carries the run's other entries too: they get the same read of the new segments first.
    func testTheSegmentBackUpAgainSendsAtOnceIsReadBeforeToo() throws {
        let y = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let x = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        let firstY = try XCTUnwrap(try read().shown(id(y))).atMs
        let deletedAt = clock.now + 1000
        try putSegment(seq: 2, [tombstone(id(x), at: deletedAt, pa: deletedAt)])
        bucket.objects["o/" + id(x)] = nil
        clock.now += week
        XCTAssertEqual(try engine().run().removed, 1)
        XCTAssertTrue(try ledger().markAgain(target, key: x.key))
        bucket.objects["o/" + id(y)] = nil
        clock.now += week
        bucket.fail = { [unowned self] line in
            if line == "PUT o/" + id(x), !bucket.objects.keys.contains("x/" + Bytes.hex([UInt8](repeating: 0xEE, count: 15) + [3])) {
                try? putSegment(seq: 3, [tombstone(id(y), at: firstY + 1, pa: firstY + 30 * day)])
            }
            return nil
        }
        let r = try engine(bucketNow: deletedAt).run()
        XCTAssertEqual(r.uploaded, 2, "the lost one and the one backed up again")
        let view = try read()
        XCTAssertEqual(view.held(at: clock.now).map(\.id), [id(y)], "deleted on another device during the run, and its new entry left out")
        XCTAssertEqual(view.live.map(\.id), [id(x)])
    }

    /// A tombstone the Back up again flush reads for a file later in the queue is still new to the end's read: that file's entry is left out.
    func testATombstoneTheBackUpAgainFlushReadsStillDropsALaterFilesEntry() throws {
        let x = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let z = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        let firstZ = try XCTUnwrap(try read().shown(id(z))).atMs
        let deletedAt = clock.now + 1000
        try putSegment(seq: 2, [tombstone(id(x), at: deletedAt, pa: deletedAt)])
        bucket.objects["o/" + id(x)] = nil
        clock.now += week
        XCTAssertEqual(try engine().run().removed, 1)
        XCTAssertTrue(try ledger().markAgain(target, key: x.key))
        bucket.objects["o/" + id(z)] = nil
        clock.now += week
        bucket.fail = { [unowned self] line in
            if line == "PUT o/" + id(x), !bucket.objects.keys.contains("x/" + Bytes.hex([UInt8](repeating: 0xEE, count: 15) + [3])) {
                try? putSegment(seq: 3, [tombstone(id(z), at: firstZ + 1, pa: firstZ + 30 * day)])
            }
            return nil
        }
        let r = try engine(bucketNow: deletedAt).run()
        XCTAssertEqual(r.uploaded, 2)
        let view = try read()
        XCTAssertNotNil(view.deleted[id(z)], "the later file's entry did not undo the delete")
        XCTAssertEqual(view.live.map(\.id), [id(x)])
        XCTAssertEqual(try ledger().removed(target)[z.key]?.row.id, id(z))
    }

    func testAReadAgainFetchesOnlyTheNewSegments() throws {
        try putSegment(seq: 1, [])
        let keys = CloudKeys(master: master)
        let state = try CloudState(store: store, stamp: stamp)
        let index = try IndexWriter(bucket: bucket, keys: keys, journal: CloudJournal(store: store, keys: keys, stamp: stamp), state: state)
        _ = try index.read()
        try putSegment(seq: 2, [tombstone(String(repeating: "c", count: 64), at: 5, pa: 5)])
        world.log.removeAll()
        XCTAssertEqual(try index.read().deleted.count, 1)
        XCTAssertEqual(world.log.filter { $0.hasPrefix("GET x/") }.count, 1)
    }

    func testAWeeklyCheckThatCouldNotAskTheBucketIsNoReadOfTheIndex() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine(marker: 2).run()
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        clock.now += week
        bucket.fail = { $0 == "LIST o/" ? S3Error(status: 500, code: nil) : nil }
        world.log.removeAll()
        XCTAssertEqual(try engine(marker: 2).run().uploaded, 1)
        XCTAssertLessThan(try XCTUnwrap(at("LIST x/")), try XCTUnwrap(at("PUT t/" + id(b))), "read before the upload")
        bucket.fail = { $0 == "LIST o/" || $0 == "LIST x/" ? S3Error(status: 500, code: nil) : nil }
        source.add("iPhone/IMG_3.jpg#cc", size: 7000)
        world.log.removeAll()
        let r = try engine(marker: 2).run()
        XCTAssertEqual(r.ended, .noConnection)
        XCTAssertTrue(sent().isEmpty)
    }

    func testARunUnderAMarkerOf1ReadsTheIndexBeforeItUploadsAndARunWithNothingToSendReadsNone() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        world.log.removeAll()
        XCTAssertEqual(try engine().run().uploaded, 1)
        XCTAssertLessThan(try XCTUnwrap(at("LIST x/")), try XCTUnwrap(at("PUT t/" + id(b))), "a marker of 1 may have been repaired over tombstones")
        world.log.removeAll()
        XCTAssertEqual(try engine(marker: 2).run().unchanged, 2)
        XCTAssertNil(at("LIST x/"))
    }

    // MARK: the format seen

    func testTheMarkerAndAVersion2LineAreKeptAsTheFormatSeenAndAFormat2RunThenReadsFirst() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).format, 1)
        try putSegment(seq: 2, ["{\"v\":2,\"k\":\"move\"}"])
        clock.now += week
        _ = try engine().run()
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).format, 2, "a v 2 line under a marker of 1")
        let code = CloudCode(raw: Fixtures.fixed("engine delete code", 16))
        XCTAssertEqual(
            Marker.toWrite(CloudRepo.repoJson(code), code: code, saved: try CloudState(store: store, stamp: stamp).format, raises: false, writerClockMs: 5),
            CloudRepo.repoJson(code, version: 2, raisedAt: 5), "the next run's repair raises it from the saved format"
        )
        source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        bucket.fail = { $0 == "LIST x/" ? S3Error(status: 500, code: nil) : nil }
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual(r.ended, .noConnection, "an index that cannot be fetched uploads nothing")
        XCTAssertTrue(sent().isEmpty)
    }

    func testTheMarkerPassedIsKeptAsTheFormatSeen() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine(marker: 2).run()
        _ = try engine(marker: 1).run()
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).format, 2, "never lowered")
    }

    // MARK: the marker repair after the index read

    private let code = CloudCode(raw: Fixtures.fixed("engine delete code", 16))

    private func engine(repairing found: [UInt8]?) throws -> BackupEngine {
        let e = try BackupEngine(keys: CloudKeys(master: master), bucket: bucket, source: source, store: store, clock: clock, stop: StopSignal(), host: "s3.example.invalid",
                                 bucketName: "b", prefix: "phone/", repair: MarkerRepair(found: found, code: code, writerClock: { 4242 }))
        e.partSize = { _ in 1 << 20 }
        return e
    }

    func testARepairWaitsForTheIndexReadAndWritesTheMarkerBeforeAnyOtherWrite() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        bucket.objects["repo.json"] = CloudRepo.repoJson(code)
        // Another phone's line of v 2, and a journal entry of this phone's still to be uploaded.
        try putSegment(seq: 2, ["{\"v\":2,\"k\":\"move\"}"])
        let keys = CloudKeys(master: master)
        try CloudJournal(store: store, keys: keys, stamp: stamp).append(try XCTUnwrap(try read().shown(id(a))))
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        world.log.removeAll()
        XCTAssertEqual(try engine(repairing: bucket.objects["repo.json"]).run().uploaded, 1)
        XCTAssertEqual(bucket.objects["repo.json"], CloudRepo.repoJson(code, version: 2, raisedAt: 4242))
        let marker = try XCTUnwrap(at("PUT repo.json"))
        XCTAssertLessThan(try XCTUnwrap(at("LIST x/")), marker, "the index is read first")
        let writes = world.log.enumerated().filter { $0.element.hasPrefix("PUT ") && $0.element != "PUT repo.json" }.map(\.offset)
        XCTAssertFalse(writes.isEmpty)
        XCTAssertTrue(writes.allSatisfy { $0 > marker }, "no other write before it")
        XCTAssertNotNil(at("PUT o/" + id(b)))
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).format, 2)
    }

    func testARepairWritesNothingOverARightMarkerOrANewerOneAndMendsAMissingOne() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        for found in [CloudRepo.repoJson(code), Bytes.utf8("{\"gcb\":3}")] {
            bucket.objects["repo.json"] = found
            world.log.removeAll()
            _ = try engine(repairing: found).run()
            XCTAssertNil(at("PUT repo.json"), String(decoding: found, as: UTF8.self))
            XCTAssertEqual(bucket.objects["repo.json"], found)
        }
        bucket.objects["repo.json"] = nil
        _ = try engine(repairing: nil).run()
        XCTAssertEqual(bucket.objects["repo.json"], CloudRepo.repoJson(code), "missing, nothing seen above 1: 1")
    }
}
