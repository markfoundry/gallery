import XCTest
@testable import GalleryCore

/// The weekly check, losses kept on the phone, the open-upload rules, a destination that ends a run, and the segment numbers of two phones
/// (spec/FORMAT.md sections 5 and 7, docs/IOS_APP.md section 4.8).
final class WeeklyCheckTests: XCTestCase {
    private let master: [UInt8] = (0..<32).map { UInt8(truncatingIfNeeded: $0 * 7 + 1) }
    private let world = World()
    private lazy var store = MemoryStore(world)
    private lazy var bucket = FakeBucket(world)
    private let source = FakeSource()
    private let clock = FakeClock()
    private let week: Int64 = 8 * 24 * 3600 * 1000
    private var stamp: String { CloudKeys(master: master).stamp(targetId: "cloud:s3.example.invalid/b/phone/") }

    private func engine(adoptAtMost: Int = 500) throws -> BackupEngine {
        let e = try BackupEngine(keys: CloudKeys(master: master), bucket: bucket, source: source, store: store, clock: clock, stop: StopSignal(), host: "s3.example.invalid",
                                 bucketName: "b", prefix: "phone/")
        e.partSize = { _ in 1 << 20 }
        e.adoptAtMost = adoptAtMost
        return e
    }

    private func id(_ item: PhotoItem) -> String {
        Bytes.hex(CloudKeys(master: master).id(sourceKey: item.key, size: Int64(source.data[item.key]!.count), modifiedMs: item.modifiedMs))
    }

    private func read() throws -> IndexRead {
        try IndexRead.read(bucket.objects.keys.filter { $0.hasPrefix("x/") }.sorted().map { k in IndexRead.Listed(name: String(k.dropFirst(2))) { self.bucket.objects[k] } }, master: master)
    }

    private func wipeIndex() { bucket.objects = bucket.objects.filter { !$0.key.hasPrefix("x/") } }

    // MARK: adopting

    func testAnObjectNoEntryNamesIsAdoptedFromItsOwnBlockAsARebuiltEntry() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        wipeIndex()
        source.list.removeAll { $0 == b }
        clock.now += week
        let r = try engine().run()
        XCTAssertEqual(r.adopted, 2)
        let entries = try read().entries
        XCTAssertEqual(Set(entries.map(\.id)), [id(a), id(b)])
        XCTAssertTrue(entries.allSatisfy { $0.rebuilt && $0.sha256 == nil && $0.folder == "iPhone/" })
        XCTAssertEqual(entries.first { $0.id == id(b) }?.name, b.name)
        XCTAssertEqual(try engine().run().adopted, 0, "the check is not due again for a week")
    }

    /// Adopted, then found again in the same run by the lost-ledger look: its full entry is still written (a rebuilt one does not make it indexed).
    func testAFileAdoptedAndFoundAgainInOneRunGetsItsFullEntry() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        wipeIndex()
        store.files["ledger.jsonl"] = nil
        clock.now += week
        let r = try engine().run()
        XCTAssertEqual(r.adopted, 1)
        XCTAssertEqual(r.alreadyThere, 1)
        XCTAssertTrue(try read().entries.contains { $0.id == id(a) && !$0.rebuilt && $0.name == a.name })
    }

    /// An object whose own block opens but which is not the length that block's size implies is not adopted (it is cut or has bytes added).
    func testAnObjectNotTheLengthItsBlockStatesIsNotAdopted() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        wipeIndex()
        bucket.objects["o/" + id(a)]!.append(0)
        clock.now += week
        let r = try engine().run()
        XCTAssertEqual(r.adopted, 0)
        XCTAssertEqual(r.uploaded, 1, "the listing does not back the row, so the file is sent again")
    }

    func testAtMostSoManyAreAdoptedEachRunAndTheNextRunGoesOnAfterTheLastOneLookedAt() throws {
        for n in 1...3 { source.add("iPhone/IMG_\(n).jpg#\(n)", size: 1000 + n) }
        _ = try engine().run()
        wipeIndex()
        // First in the bucket's order, and never adoptable: looked at once, and the next run goes on after it.
        let junk = String(repeating: "0", count: 64)
        bucket.objects["o/" + junk] = [UInt8](repeating: 9, count: 3000)
        clock.now += week
        world.log.removeAll()
        XCTAssertEqual(try engine(adoptAtMost: 1).run().adopted, 0)
        var ranged = world.log.filter { $0.hasPrefix("RANGE o/") }.map { String($0.dropFirst(8)) }
        XCTAssertEqual(ranged, [junk])
        let ids = source.list.map(id).sorted()
        for expected in ids {
            world.log.removeAll()
            XCTAssertEqual(try engine(adoptAtMost: 1).run().adopted, 1)
            ranged += world.log.filter { $0.hasPrefix("RANGE o/") }.map { String($0.dropFirst(8)) }
            XCTAssertEqual(ranged.last, expected)
        }
        XCTAssertEqual(ranged, [junk] + ids, "each object is read once")
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).adoptedUpTo, "")
        world.log.removeAll()
        XCTAssertEqual(try engine(adoptAtMost: 1).run().adopted, 0)
        XCTAssertNil(world.log.first { $0.hasPrefix("LIST o/") }, "done: the check waits a week")
        XCTAssertEqual(Set(try read().entries.map(\.id)), Set(ids))
    }

    func testAnObjectNotOursOrOfAnotherLengthIsLeftAloneAndStraysAreCountedNeverFetched() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        wipeIndex()
        let junk = String(repeating: "0", count: 64)
        let liar = id(a)
        bucket.objects["o/" + junk] = [UInt8](repeating: 9, count: 3000)
        // Its own object, but the head read's total is not the length the listing gave: not about this object.
        bucket.lieTotal = ["o/" + liar]
        bucket.objects["o/" + String(repeating: "A", count: 64)] = [1]
        bucket.objects["o/.bzEmpty"] = []
        bucket.objects["t/readme.txt"] = [1]
        bucket.objects["x/NOTASEGMENT"] = [1]
        clock.now += week
        world.log.removeAll()
        let r = try engine().run()
        XCTAssertEqual(r.adopted, 0)
        XCTAssertEqual(r.strays, Strays(segments: 1, objects: 2, thumbnails: 1))
        XCTAssertEqual(Set(world.log.filter { $0.hasPrefix("RANGE") || $0.hasPrefix("GET o/") || $0.hasPrefix("GET t/") }), ["RANGE o/" + junk, "RANGE o/" + liar])
        XCTAssertNil(world.log.first { $0.contains("bzEmpty") || $0.contains("readme") || $0.contains("NOTASEGMENT") || $0.contains("AAAA") })
    }

    // MARK: losses

    func testALossIsKeptOnThePhoneAndSaidByEveryRunUntilItIsPutRight() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        _ = try engine().run()
        bucket.objects["o/" + id(a)] = nil
        source.list.removeAll { $0 == a }
        clock.now += week
        let found = try engine().run()
        XCTAssertEqual(found.lost, 1)
        XCTAssertEqual(LossWords.of(lost: found.lost, damaged: found.damaged, appName: "An app")?.title, "1 file in the bucket is missing or unreadable")
        XCTAssertEqual(try engine().run().lost, 1, "said again by a run that does not check")
        source.list.insert(a, at: 0)
        let back = try engine().run()
        XCTAssertEqual(back.missing, 1)
        XCTAssertEqual(back.uploaded, 1)
        XCTAssertEqual(back.lost, 0, "a new copy puts it right")
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).lostIds, [])
    }

    func testASegmentThatDoesNotOpenIsDamageSaidByEveryRun() throws {
        source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        _ = try engine().run()
        let seg = bucket.objects.keys.first { $0.hasPrefix("x/") }!
        bucket.objects[seg]![40] ^= 1
        clock.now += week
        let r = try engine().run()
        XCTAssertEqual(r.damaged, 1)
        XCTAssertEqual(r.adopted, 1, "its object is rebuilt from its own block")
        XCTAssertEqual(try engine().run().damaged, 1)
    }

    func testTheLossWordsSayOnlyWhatIsTrue() {
        XCTAssertNil(LossWords.of(lost: 0, damaged: 0, appName: "An app"))
        XCTAssertEqual(LossWords.of(lost: 2, damaged: 0, appName: "An app")?.title, "2 files in the bucket are missing or unreadable")
        XCTAssertTrue(LossWords.of(lost: 2, damaged: 0, appName: "An app")!.body.hasPrefix("One that is still on this iPhone is copied again by the next backup"))
        let list = LossWords.of(lost: 0, damaged: 1, appName: "An app")!
        XCTAssertEqual(list.title, "The bucket's list of files is incomplete (1 part of it cannot be read)")
        XCTAssertTrue(list.body.contains("An app puts what the list lacks back into it"), "the name the host gives")
        XCTAssertTrue(LossWords.of(lost: 3, damaged: 2, appName: "An app")!.body.contains("The bucket's list of files is incomplete (2 parts of it cannot be read). The files themselves"))
        for w in [LossWords.of(lost: 3, damaged: 2, appName: "An app")!] { XCTAssertFalse((w.title + w.body).contains("\u{2014}")) }
    }

    // MARK: open uploads and a destination that ends the run

    func testAnOldUploadOfAnyoneIsAbortedAndOneOfOursThatWillNotAbortIsForgottenAfterFiveTries() throws {
        bucket.uploads["old"] = ("o/" + String(repeating: "a", count: 64), [:])
        bucket.initiated["old"] = clock.now - 25 * 3600 * 1000
        bucket.uploads["new"] = ("o/" + String(repeating: "b", count: 64), [:])
        bucket.initiated["new"] = clock.now - 3600 * 1000
        // No start time in the listing: its age is unknown, so it is never taken for an old one.
        bucket.uploads["undated"] = ("o/" + String(repeating: "c", count: 64), [:])
        try CloudState(store: store, stamp: stamp).addUpload("o/mine", "u9")
        bucket.fail = { $0 == "ABORT o/mine" ? S3Error(status: 503, code: nil) : nil }
        for n in 1...5 {
            _ = try engine().run()
            XCTAssertEqual(try CloudState(store: store, stamp: stamp).openUploads.isEmpty, n == 5, "after \(n) tries")
        }
        XCTAssertEqual(Set(bucket.uploads.keys), ["new", "undated"], "an upload begun an hour ago, or at an unknown time, may be another phone's, going on")
    }

    func testADestinationThatFailsEndsTheRunWithItsCountsAndTheJournalPutUp() throws {
        let a = source.add("iPhone/IMG_1.jpg#aa", size: 5000)
        let b = source.add("iPhone/IMG_2.jpg#bb", size: 6000)
        bucket.fail = { [unowned self] in $0 == "PUT o/" + id(b) ? CloudFailure(.full) : nil }
        let r = try engine().run()
        XCTAssertEqual(r.ended, .full)
        XCTAssertEqual(r.uploaded, 1)
        XCTAssertEqual(try read().entries.map(\.id), [id(a)], "the finished file's entry is in a segment")
        // The first requests of a run (here, putting up a journal a kill left) that fail for any reason but a Stop or a refusal end it as "could not reach".
        let journal = CloudJournal(store: store, keys: CloudKeys(master: master), stamp: stamp)
        try journal.append(e(9))
        bucket.fail = { $0 == "LIST x/" ? NetError.unreachable : nil }
        XCTAssertEqual(try engine().run().ended, .noConnection)
        XCTAssertEqual(try journal.load(), [e(9)], "kept for the next run")
    }

    // MARK: two phones

    private func writer(_ phone: MemoryStore) throws -> IndexWriter {
        let keys = CloudKeys(master: master)
        return try IndexWriter(bucket: bucket, keys: keys, journal: CloudJournal(store: phone, keys: keys, stamp: stamp), state: CloudState(store: phone, stamp: stamp))
    }

    private func e(_ n: Int) -> CloudEntry {
        CloudEntry(id: String(format: "%064x", n), name: "IMG_\(n).jpg", folder: "iPhone/", mime: "image/jpeg", size: 10, modifiedMs: 0, takenMs: 1, width: 1, height: 1,
                   privateFolder: false, sha256: nil, thumbnail: false, atMs: 1)
    }

    func testTwoIPhonesTakingTurnsNeverWriteOneNumberTwice() throws {
        let phoneA = try writer(MemoryStore(world))
        let phoneB = try writer(MemoryStore(world))
        for n in 1...4 {
            let w = n % 2 == 1 ? phoneA : phoneB
            try w.add(e(n))
            try w.flush()
        }
        let r = try read()
        XCTAssertEqual(r.maxSeq, 4)
        XCTAssertEqual(r.duplicateSeqs, 0)
        XCTAssertEqual(r.gaps, [])
        XCTAssertEqual(r.entries.count, 4)
    }

    /// What is left without a format change: a segment the other phone writes between this phone's listing and its write gets the same number.
    func testASegmentWrittenBetweenTheListingAndTheWriteStillSharesANumber() throws {
        let phoneA = try writer(MemoryStore(world))
        let phoneB = try writer(MemoryStore(world))
        try phoneA.add(e(1))
        try phoneB.add(e(2))
        var raced = false
        bucket.fail = { what in
            if what.hasPrefix("PUT x/"), !raced {
                raced = true
                try? phoneB.flush()
            }
            return nil
        }
        try phoneA.flush()
        let r = try read()
        XCTAssertEqual(r.duplicateSeqs, 1)
        XCTAssertEqual(r.entries.count, 2, "both are read: nothing is lost")
    }

    func testTheStateKeepsWhatTheCheckFound() throws {
        let s = try CloudState(store: store, stamp: stamp)
        try s.setReconciled(5, nextSeq: 7, lost: ["a"], damaged: 2, done: false, adoptedUpTo: "c")
        let back = try CloudState(store: store, stamp: stamp)
        XCTAssertEqual(back.reconciledAtMs, 0, "not done: not marked")
        XCTAssertEqual(back.adoptedUpTo, "c")
        XCTAssertEqual(back.nextSeq, 7)
        XCTAssertEqual(back.lostIds, ["a"])
        XCTAssertEqual(back.damagedSegments, 2)
        try back.setReconciled(9, done: true)
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).reconciledAtMs, 9)
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).adoptedUpTo, "")
    }
}
