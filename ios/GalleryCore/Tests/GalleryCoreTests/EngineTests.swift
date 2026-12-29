import XCTest
@testable import GalleryCore

/// The engine over a fake bucket, a fake photo library, a fake clock and files in memory (docs/IOS_APP.md sections 4.1 and 4.7, docs/CLOUD_BACKUP.md
/// sections 5 and 7): a run, a killed run resumed at every step, a lost ledger, a missing object, Stop, and the planner's rules.
final class EngineTests: XCTestCase {
    private let master: [UInt8] = (0..<32).map { UInt8(truncatingIfNeeded: $0 * 7 + 1) }
    private var world = World()
    private lazy var store = MemoryStore(world)
    private lazy var bucket = FakeBucket(world)
    private let source = FakeSource()
    private let clock = FakeClock()
    private let part: Int64 = 1 << 20

    private func engine(stop: StopSignal = StopSignal(), dateRule: Int64? = nil) throws -> BackupEngine {
        let e = try BackupEngine(keys: CloudKeys(master: master), bucket: bucket, source: source, store: store, clock: clock, stop: stop, host: "s3.example.invalid",
                                 bucketName: "b", prefix: "phone/", dateRuleMs: dateRule)
        e.partSize = { [part] length in length > 64 << 20 ? nil : part }
        return e
    }

    private func id(_ item: PhotoItem) -> String {
        Bytes.hex(CloudKeys(master: master).id(sourceKey: item.key, size: Int64(source.data[item.key]!.count), modifiedMs: item.modifiedMs))
    }

    /// The bucket's index and the journal's pending entries, merged as a reader would.
    private func indexed() throws -> [CloudEntry] {
        let keys = CloudKeys(master: master)
        let stamp = keys.stamp(targetId: CloudKeys.targetId(host: "s3.example.invalid", bucket: "b", prefix: "phone/"))
        let read = try IndexRead.read(bucket.objects.keys.filter { $0.hasPrefix("x/") }.sorted().map { k in IndexRead.Listed(name: String(k.dropFirst(2))) { self.bucket.objects[k] } }, master: master)
        return CloudEntry.merge(read.entries + (try CloudJournal(store: store, keys: keys, stamp: stamp).load()))
    }

    private func at(_ line: String, after: Int = 0) -> Int? { world.log[after...].firstIndex(of: line) }

    /// Every entry names an `o/<id>` of exactly the length its size implies, and that object opens to the file's bytes.
    private func assertEntriesHaveTheirObjects(_ file: StaticString = #filePath, _ line: UInt = #line) throws {
        for e in try indexed() {
            let object = try XCTUnwrap(bucket.objects["o/" + e.id], "entry \(e.name) without its object", file: file, line: line)
            XCTAssertEqual(Int64(object.count), CloudFormat.objectLength(CloudFormat.kindOriginal, e.size), file: file, line: line)
            let item = source.list.first { id($0) == e.id }!
            XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindOriginal, id: Bytes.fromHex(e.id)!, bytes: object), source.data[item.key], file: file, line: line)
        }
    }

    // MARK: a run

    func testARunUploadsEachFileInTheCommitOrderAndEveryPieceOpens() throws {
        let small = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let big = source.add("iPhone/IMG_2.mov#bb", size: 3 * (1 << 20) + 77, thumb: false)
        let result = try engine().run()
        XCTAssertEqual(result.uploaded, 2)
        for item in [small, big] {
            let o = "o/" + id(item)
            let object = try XCTUnwrap(at(item == small ? "PUT \(o)" : "COMPLETE \(o)"))
            let head = try XCTUnwrap(at("HEAD \(o)", after: object))
            let entry = try XCTUnwrap(at("APPEND cloud-index.journal", after: head))
            XCTAssertNotNil(at("APPEND ledger.jsonl", after: entry), "the ledger row follows the entry")
            if item == small { XCTAssertLessThan(try XCTUnwrap(at("PUT t/" + id(item))), object, "the thumbnail goes first") }
        }
        XCTAssertEqual(world.log.filter { $0.hasPrefix("PART o/" + id(big)) }.count, 4, "three full parts of 1 MiB and the rest")
        XCTAssertNil(at("PUT t/" + id(big)), "no thumbnail, none sent")
        try assertEntriesHaveTheirObjects()
        let entries = try indexed()
        XCTAssertEqual(entries.map(\.folder), ["iPhone/", "iPhone/"])
        XCTAssertEqual(entries.first { $0.id == id(small) }?.sha256, Crypto.sha256Hex(source.data[small.key]!))
        XCTAssertEqual(entries.first { $0.id == id(big) }?.thumbnail, false)
        XCTAssertEqual(Set(bucket.tags.keys), ["o/" + id(small), "o/" + id(big)], "the keyed tag is on o/ objects only")
        let thumb = try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: Bytes.fromHex(id(small))!, bytes: bucket.objects["t/" + id(small)]!)
        XCTAssertEqual(thumb, source.thumbs[small.key])
        // The metadata block holds the entry without its hash.
        let block = try CloudFormat.openMeta(master, id: Bytes.fromHex(id(small))!, headerAndMeta: bucket.objects["o/" + id(small)]![...])
        var noHash = entries.first { $0.id == id(small) }!
        noHash.sha256 = nil
        XCTAssertEqual(CloudEntry.fromJson(String(decoding: block, as: UTF8.self)), noHash)
        XCTAssertTrue(bucket.uploads.isEmpty)
        XCTAssertTrue(try CloudState(store: store, stamp: CloudKeys(master: master).stamp(targetId: "cloud:s3.example.invalid/b/phone/")).openUploads.isEmpty)
    }

    /// A private item's entry says so, in the index and in its object's own block, so the readers blur it.
    func testAPrivateItemsEntryIsMarkedPrivate() throws {
        let plain = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let hidden = PhotoItem(key: "iPhone/IMG_2.jpg#bb", name: "IMG_2.jpg", mime: "image/jpeg", takenMs: 1, addedMs: 1_700_000_000_000, modifiedMs: 0, width: 1, height: 1,
                               version: "1", privateFolder: true)
        source.list.append(hidden)
        source.data[hidden.key] = [UInt8](repeating: 3, count: 4000)
        _ = try engine().run()
        let entries = try indexed()
        XCTAssertEqual(entries.first { $0.id == id(plain) }?.privateFolder, false)
        XCTAssertEqual(entries.first { $0.id == id(hidden) }?.privateFolder, true)
        let block = try CloudFormat.openMeta(master, id: Bytes.fromHex(id(hidden))!, headerAndMeta: bucket.objects["o/" + id(hidden)]![...])
        XCTAssertEqual(CloudEntry.fromJson(String(decoding: block, as: UTF8.self))?.privateFolder, true)
    }

    func testASecondRunUploadsNothingAndAFavouriteIsNoChange() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        world.log.removeAll()
        let again = try engine().run()
        XCTAssertEqual(again.unchanged, 2)
        XCTAssertEqual(again.uploaded, 0)
        XCTAssertTrue(world.log.filter { $0.hasPrefix("PUT o/") || $0.hasPrefix("PUT t/") || $0.hasPrefix("CREATE") }.isEmpty)
    }

    func testAnEditIsANewVersionUploadedUnderANewIdAndTheDateRuleSkipsOlderItems() throws {
        let render = source.add("iPhone/IMG_1 (edited).jpg#cc", size: 5000, mod: 1_700_000_000_000, version: "edit-1")
        source.add("iPhone/IMG_0.jpg#dd", size: 700, added: 1_600_000_000_000)
        let first = try engine(dateRule: 1_650_000_000_000).run()
        XCTAssertEqual(first.uploaded, 1)
        XCTAssertEqual(first.skippedByDate, 1)
        XCTAssertNil(bucket.objects.keys.first { $0.hasPrefix("o/") && $0 != "o/" + id(render) })
        let edited = PhotoItem(key: render.key, name: render.name, mime: render.mime, takenMs: render.takenMs, addedMs: render.addedMs, modifiedMs: 1_700_000_500_000, width: 1,
                               height: 1, version: "edit-2")
        source.list[0] = edited
        let second = try engine(dateRule: 1_650_000_000_000).run()
        XCTAssertEqual(second.uploaded, 1)
        XCTAssertNotEqual(id(edited), id(render))
        XCTAssertNotNil(bucket.objects["o/" + id(edited)])
        XCTAssertNotNil(bucket.objects["o/" + id(render)], "nothing is removed in version 1")
        XCTAssertEqual(try engine().run().skippedByDate, 0, "with no date rule nothing is skipped")
    }

    func testAnICloudOnlyItemIsCountedAndAFileTooBigForABucketIsRefused() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let cloud = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        source.notLocal = [cloud.key]
        let e = try engine()
        e.partSize = { _ in nil }
        let r = try e.run()
        XCTAssertEqual(r.notOnThisPhone, 1)
        XCTAssertEqual(r.tooBig, 1)
        XCTAssertTrue(bucket.objects.keys.filter { $0.hasPrefix("o/") || $0.hasPrefix("t/") }.isEmpty)
    }

    func testAFileWithoutRoomIsLeftForLaterAndTheRunGoesOn() throws {
        let big = source.add("iPhone/IMG_1.mov#aa", size: 5000)
        let other = source.add("iPhone/IMG_2.mov#bb", size: 5000)
        source.add("iPhone/IMG_3.jpg#cc", size: 4000)
        source.noRoom = [big.key: 3 << 30, other.key: 1 << 30]
        let r = try engine().run()
        XCTAssertEqual(r.needsRoom, 2)
        XCTAssertEqual(r.needsRoomLargest, 3 << 30)
        XCTAssertEqual(r.failed, 0)
        XCTAssertEqual(r.uploaded, 1)
        source.noRoom = [:]
        XCTAssertEqual(try engine().run().uploaded, 2, "left for later, so the next run sends them")
    }

    func testThePartRuleOfTheSpec() {
        XCTAssertEqual(CloudParts.partSize(0), 8 << 20)
        XCTAssertEqual(CloudParts.partSize(9000 * (8 << 20)), 8 << 20)
        XCTAssertEqual(CloudParts.partSize(9000 * (8 << 20) + 1), (8 << 20) + 1)
        XCTAssertEqual(CloudParts.partSize(9000 * (64 << 20)), 64 << 20, "about 604 GB is the largest object")
        XCTAssertNil(CloudParts.partSize(9000 * (64 << 20) + 1))
        XCTAssertEqual(Int64(9000) * (64 << 20), 603_979_776_000)
    }

    // MARK: a killed run

    /// A kill at every step of a two-file run (one multipart), then a run from what the kill left: no entry without its object, every file in the ledger, and no
    /// object completed twice.
    func testAKilledRunResumesAtEveryStep() throws {
        let probe = try runs(killAt: nil)
        XCTAssertGreaterThan(probe, 20)
        for n in 1...probe { _ = try runs(killAt: n) }
    }

    /// Runs once with a kill at [killAt], then again with none; answers the number of operations of the first run.
    private func runs(killAt: Int?) throws -> Int {
        world = World()
        store = MemoryStore(world)
        bucket = FakeBucket(world)
        source.list.removeAll()
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.mov#bb", size: 2 * (1 << 20) + 9)
        world.killAt = killAt
        _ = try? engine().run()
        let ops = world.ops
        world.killAt = nil
        let after = try engine().run()
        let what = "killed at \(killAt.map(String.init) ?? "none")"
        XCTAssertEqual(after.failed, 0, what)
        try assertEntriesHaveTheirObjects()
        XCTAssertEqual(Set(try indexed().map(\.id)), [id(a), id(b)], what)
        XCTAssertEqual(try engine().run().unchanged, 2, what)
        for item in [a, b] {
            let o = "o/" + id(item)
            XCTAssertEqual(world.log.filter { $0 == "PUT \(o)" || $0 == "COMPLETE \(o)" }.count, 1, "\(what): \(item.key) stored once")
        }
        // A kill between CreateMultipartUpload and keeping its id leaves an id nobody knows, with no part in it (a part is sent only once the id is kept).
        XCTAssertTrue(bucket.uploads.values.allSatisfy { $0.parts.isEmpty }, "\(what): no upload with parts left open")
        return ops
    }

    // MARK: a lost ledger

    func testALostLedgerIsAnsweredByTheBucketAndNothingIsUploadedAgain() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        store.files["ledger.jsonl"] = nil
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual(r.alreadyThere, 2)
        XCTAssertEqual(r.uploaded, 0)
        XCTAssertTrue(world.log.filter { $0.hasPrefix("PUT o/") || $0.hasPrefix("PUT t/") || $0.hasPrefix("CREATE") }.isEmpty)
        XCTAssertEqual(world.log.filter { $0 == "LIST o/" }.count, 1, "a phone with no rows asks one listing, not one HEAD per file")
        XCTAssertEqual(try engine().run().unchanged, 2, "recorded again")
    }

    func testWithOtherRowsKeptTheLostOneIsLookedForWithOneHeadAndItsOwnBlock() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        let target = CloudKeys.targetId(host: "s3.example.invalid", bucket: "b", prefix: "phone/")
        let ledger = try Ledger(store: store)
        let kept = ledger.rows(target)[a.key]!
        try ledger.clear(target)
        try ledger.record(target, kept)
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual(r.alreadyThere, 1)
        XCTAssertEqual(r.unchanged, 1)
        XCTAssertNotNil(at("HEAD o/" + id(b)))
        XCTAssertNotNil(at("RANGE o/" + id(b)))
        XCTAssertNil(at("LIST o/"), "the check is not due")
    }

    func testAnObjectOfTheRightLengthWhoseBlockIsNotThisFilesIsUploadedAgain() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let mine = Bytes.fromHex(id(a))!
        let other = CloudKeys(master: master).id(sourceKey: "someone else", size: 5000, modifiedMs: 0)
        // Same length each time: sealed for another id (it does not open as this file's), and sealed for this id with a block that names another time.
        for (sealedFor, mod) in [(other, Int64(0)), (mine, Int64(5))] {
            store.files["ledger.jsonl"] = nil
            var fresh = try CloudFormat.fresh(master, kind: CloudFormat.kindOriginal, id: sealedFor)
            defer { fresh.wipe() }
            var e = try indexed()[0]
            e.id = Bytes.hex(sealedFor)
            e.modifiedMs = mod
            let block = try CloudFormat.sealMeta(master, id: sealedFor, header: fresh.header, json: e.blockJson())
            bucket.objects["o/" + id(a)] = try CloudSeal.sealWith(fresh, kind: CloudFormat.kindOriginal, id: sealedFor, metaBlock: block, plain: source.data[a.key]!)
            world.log.removeAll()
            let r = try engine().run()
            XCTAssertEqual(r.uploaded, 1, "mod \(mod)")
            XCTAssertNotNil(at("PUT o/" + id(a)))
            try assertEntriesHaveTheirObjects()
        }
    }

    /// An entry is written only once its object has the right length: a store that kept less gets no entry and no row, and the next run sends it again.
    func testAnObjectStoredAtAnotherLengthGetsNoEntryAndNoRow() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        bucket.shortHead = ["o/" + id(a)]
        let r = try engine().run()
        XCTAssertEqual(r.failed, 1)
        XCTAssertEqual(r.uploaded, 0)
        XCTAssertTrue(try indexed().isEmpty)
        XCTAssertTrue(try Ledger(store: store).rows(CloudKeys.targetId(host: "s3.example.invalid", bucket: "b", prefix: "phone/")).isEmpty)
        bucket.shortHead = []
        XCTAssertEqual(try engine().run().alreadyThere, 1, "the next run finds the object by its own block and records it")
        try assertEntriesHaveTheirObjects()
    }

    // MARK: a missing object

    func testAMissingOrCutObjectIsQueuedAgainWhenTheCheckIsDueAndTheLedgerIsBelievedOtherwise() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        bucket.objects["o/" + id(a)] = nil
        bucket.objects["o/" + id(b)]!.removeLast()
        clock.now += 24 * 3600 * 1000
        XCTAssertEqual(try engine().run().unchanged, 2, "a day later the ledger is believed")
        clock.now += 7 * 24 * 3600 * 1000
        let due = try engine().run()
        XCTAssertEqual(due.missing, 2)
        XCTAssertEqual(due.uploaded, 2)
        try assertEntriesHaveTheirObjects()
        XCTAssertEqual(try engine().run().unchanged, 2)
    }

    // MARK: Stop

    func testAStopMidFileLeavesNoEntryForItAndTheNextRunFinishesWithoutSendingTheFirstAgain() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.mov#bb", size: 3 * (1 << 20) + 5)
        let stop = StopSignal()
        source.onRead[b.key] = { at in if at >= 2 << 20 { stop.request() } }
        let r = try engine(stop: stop).run()
        XCTAssertTrue(r.stopped)
        XCTAssertEqual(r.uploaded, 1)
        XCTAssertNotNil(at("ABORT o/" + id(b)), "the unfinished upload is aborted")
        XCTAssertNil(bucket.objects["o/" + id(b)])
        XCTAssertTrue(bucket.uploads.isEmpty)
        XCTAssertEqual(try indexed().map(\.id), [id(a)], "no entry for the file that was stopped")
        world.log.removeAll()
        source.onRead = [:]
        let next = try engine().run()
        XCTAssertEqual(next.uploaded, 1)
        XCTAssertEqual(next.unchanged, 1)
        XCTAssertNil(world.log.first { $0.hasSuffix(id(a)) && ($0.hasPrefix("PUT") || $0.hasPrefix("CREATE")) })
        try assertEntriesHaveTheirObjects()
    }

    func testAStopBeforeTheRunReachesAFileUploadsNothing() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let stop = StopSignal()
        stop.request()
        let r = try engine(stop: stop).run()
        XCTAssertTrue(r.stopped)
        XCTAssertEqual(r.uploaded, 0)
        XCTAssertTrue(bucket.objects.isEmpty)
    }
}
