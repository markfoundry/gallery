import XCTest
@testable import GalleryCore

/// The journal, the index writer, the state file and the ledger (spec/FORMAT.md section 5, the app's docs/CLOUD_BACKUP.md section 8, docs/IOS_APP.md section 4.7), ported from the
/// Kotlin `CloudIndexTest` where it has the case.
final class JournalTests: XCTestCase {
    private let keys = CloudKeys(master: (0..<32).map { UInt8(truncatingIfNeeded: $0 * 5 + 3) })
    private let stamp = String(repeating: "5", count: 32)
    private var store = MemoryStore()

    private func e(_ n: Int, name: String? = nil) -> CloudEntry {
        CloudEntry(id: String(format: "%064x", n), name: name ?? "IMG_\(n).jpg", folder: "iPhone/", mime: "image/jpeg", size: 10, modifiedMs: 0, takenMs: 1, width: 1, height: 1,
                   privateFolder: false, sha256: String(repeating: "ab", count: 32), thumbnail: true, atMs: 5)
    }

    private func journal(_ s: String? = nil, keys k: CloudKeys? = nil) -> CloudJournal { CloudJournal(store: store, keys: k ?? keys, stamp: s ?? stamp) }

    private var file: [UInt8] {
        get { store.files["cloud-index.journal"] ?? [] }
        set { store.files["cloud-index.journal"] = newValue }
    }

    // MARK: the journal

    func testEntriesAreSealedInTheJournalAndComeBackAfterARestart() throws {
        try journal().append(e(1))
        try journal().append(e(2))
        XCTAssertEqual(try journal().load(), [e(1), e(2)])
        XCTAssertNil(String(decoding: file, as: UTF8.self).range(of: "IMG_"), "the file holds nothing readable")
        XCTAssertEqual(Int(Bytes.readU32(file, at: 0)), 12 + Bytes.utf8(e(1).json()).count + 16, "a length, then nonce, sealed entry and tag")
    }

    func testARecordCutShortByAKillIsIgnoredAndTheRestAreKept() throws {
        try journal().append(e(1))
        try journal().append(e(2))
        file.removeLast(5)
        XCTAssertEqual(try journal().load(), [e(1)])
    }

    func testRecordsWrittenAfterACutOneAreReadAndOnlyTheCutOneIsLost() throws {
        try journal().append(e(1))
        try journal().append(e(2))
        file.removeLast(7)
        try journal().append(e(3))
        XCTAssertEqual(try journal().load(), [e(1), e(3)])
    }

    func testBytesThatAreNoRecordAreSkippedWhateverLengthTheyClaim() throws {
        try journal().append(e(1))
        file += [0, 0, 0x10, 0] + [UInt8](repeating: 7, count: 40) + [0xFF, 0xFF, 0xFF, 0xFF, 1, 2] + [0, 0, 0, 0]
        try journal().append(e(2))
        file += [0, 0, 0]
        XCTAssertEqual(try journal().load(), [e(1), e(2)])
    }

    func testAChangedJournalByteLeavesThatRecordOutAndTheOnesAfterItAreStillRead() throws {
        try journal().append(e(1))
        let second = file.count
        try journal().append(e(2))
        try journal().append(e(3))
        file[second + 30] ^= 1
        XCTAssertEqual(try journal().load(), [e(1), e(3)])
    }

    func testRecordsWrittenForAnotherPlaceOrKeyAreNotReadAndTheOnesAroundThemAre() throws {
        try journal().append(e(1))
        try journal(String(repeating: "6", count: 32)).append(e(2))
        try journal(keys: CloudKeys(master: [UInt8](repeating: 9, count: 32))).append(e(3))
        try journal().append(e(4))
        XCTAssertEqual(try journal().load(), [e(1), e(4)])
        XCTAssertEqual(try journal(String(repeating: "6", count: 32)).load(), [e(2)])
    }

    func testARecordPastTheSixtyFourKibCapIsNeverTakenForOne() throws {
        try journal().append(e(1, name: String(repeating: "a", count: 70_000)))
        try journal().append(e(2))
        XCTAssertEqual(try journal().load(), [e(2)])
    }

    func testTheJournalIsReplacedWholeWhenItIsRewritten() throws {
        try journal().append(e(1))
        try journal().append(e(2))
        world().log.removeAll()
        try journal().rewrite([e(2)])
        XCTAssertEqual(store.world.log, ["REPLACE cloud-index.journal"], "put in place whole, never deleted first")
        XCTAssertEqual(try journal().load(), [e(2)])
        try journal().rewrite([])
        XCTAssertEqual(try journal().load(), [])
    }

    private func world() -> World { store.world }

    // MARK: the index writer

    private func writer(_ bucket: FakeBucket, state: CloudState? = nil) throws -> IndexWriter {
        try IndexWriter(bucket: bucket, keys: keys, journal: journal(), state: state ?? CloudState(store: store, stamp: stamp))
    }

    private func segments(_ bucket: FakeBucket) throws -> [CloudEntry.Segment] {
        var master = keys.masterCopy()
        defer { Bytes.wipe(&master) }
        return try bucket.objects.keys.filter { $0.hasPrefix("x/") }.sorted().map { k in
            CloudEntry.parseSegment(try CloudSeal.open(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(hex: String(k.dropFirst(2)))!, bytes: bucket.objects[k]!))!
        }.sorted { $0.seq < $1.seq }
    }

    func testAFlushUploadsTheJournalAsNumberedSegmentsAndEmptiesIt() throws {
        let bucket = FakeBucket(store.world)
        let w = try writer(bucket)
        try w.add(e(1))
        try w.add(e(2))
        try w.flush()
        XCTAssertEqual(try journal().load(), [])
        XCTAssertEqual(try segments(bucket).map(\.seq), [1])
        XCTAssertEqual(try segments(bucket)[0].entries, [e(1), e(2)])
        try w.add(e(3))
        try w.flush()
        XCTAssertEqual(try segments(bucket).map(\.seq), [1, 2])
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).nextSeq, 3, "the number survives a restart")
        try w.flush()
        XCTAssertEqual(try segments(bucket).count, 2, "nothing to flush writes nothing")
    }

    func testASegmentHoldsAtMost256EntriesAndAFailedUploadKeepsTheRestInTheJournal() throws {
        let bucket = FakeBucket(store.world)
        let w = try writer(bucket)
        for n in 1...300 { try w.add(e(n)) }
        var puts = 0
        bucket.failPut = { _ in puts += 1; return puts == 2 }
        XCTAssertThrowsError(try w.flush())
        XCTAssertEqual(try segments(bucket).map { $0.entries.count }, [256])
        XCTAssertEqual(try journal().load(), (257...300).map { e($0) })
        XCTAssertEqual(try CloudState(store: store, stamp: stamp).nextSeq, 2, "a failed upload spends no number")
        bucket.failPut = nil
        try writer(bucket).flush()
        XCTAssertEqual(try segments(bucket).map(\.seq), [1, 2])
        XCTAssertEqual(try journal().load(), [])
    }

    func testAPhoneWithNoStateNumbersAfterTheBucketsOwnSegments() throws {
        let bucket = FakeBucket(store.world)
        let w = try writer(bucket)
        for n in 1...3 {
            try w.add(e(n))
            try w.flush()
        }
        store.files["cloud-state.json"] = nil
        let fresh = try writer(bucket)
        try fresh.add(e(9))
        try fresh.flush()
        XCTAssertEqual(try segments(bucket).map(\.seq), [1, 2, 3, 4])
    }

    func testAFolderWhoseSegmentsWereWipedNumbersFromOneAgain() throws {
        let bucket = FakeBucket(store.world)
        let w = try writer(bucket)
        for n in 1...3 {
            try w.add(e(n))
            try w.flush()
        }
        bucket.objects = bucket.objects.filter { !$0.key.hasPrefix("x/") }
        let next = try writer(bucket)
        try next.add(e(9))
        try next.flush()
        XCTAssertEqual(try segments(bucket).map(\.seq), [1], "not 4, which would leave the gaps 1 to 3 for good")
    }

    func testEnsureIndexedAddsAnEntryOnlyWhenTheIndexLacksItAndARebuiltOneDoesNotCount() throws {
        let bucket = FakeBucket(store.world)
        let w = try writer(bucket)
        var rebuilt = e(2)
        rebuilt.rebuilt = true
        try w.add(e(1))
        try w.add(rebuilt)
        try w.flush()
        let next = try writer(bucket)
        try next.ensureIndexed(e(1))
        XCTAssertEqual(next.pendingCount, 0)
        try next.ensureIndexed(e(2))
        XCTAssertEqual(next.pendingCount, 1, "a rebuilt entry does not make the file indexed")
        try next.ensureIndexed(e(2))
        XCTAssertEqual(next.pendingCount, 1, "and once added it is")
        try next.ensureIndexed(e(3))
        XCTAssertEqual(next.pendingCount, 2)
    }

    // MARK: the state

    func testAStateFileOfAnotherPlaceOrKeyOrADamagedOneIsAFreshOne() throws {
        let s = try CloudState(store: store, stamp: stamp)
        XCTAssertFalse(s.isSeqKnown)
        try s.addUpload("o/aa", "u1")
        try s.setReconciled(77)
        XCTAssertFalse(String(decoding: store.files["cloud-state.json"]!, as: UTF8.self).contains("nextSeq"), "a number nobody worked out is not written")
        try s.setNextSeq(5)
        let back = try CloudState(store: store, stamp: stamp)
        XCTAssertEqual(back.nextSeq, 5)
        XCTAssertTrue(back.isSeqKnown)
        XCTAssertEqual(back.reconciledAtMs, 77)
        XCTAssertEqual(back.openUploads.map { "\($0.key) \($0.uploadId)" }, ["o/aa u1"])
        let other = try CloudState(store: store, stamp: String(repeating: "6", count: 32))
        XCTAssertEqual(other.nextSeq, 1)
        XCTAssertEqual(other.reconciledAtMs, 0)
        XCTAssertTrue(other.openUploads.isEmpty)
        for damaged in ["{", "", "\u{FEFF}{}", "{\"stamp\":\"\(stamp)\",\"nextSeq\":0}", "{\"stamp\":\"\(stamp)\",\"nextSeq\":1.5}"] {
            store.files["cloud-state.json"] = Bytes.utf8(damaged)
            XCTAssertFalse(try CloudState(store: store, stamp: stamp).isSeqKnown, damaged)
        }
        try back.removeUpload("o/aa", "u1")
        XCTAssertTrue(try CloudState(store: store, stamp: stamp).openUploads.isEmpty)
    }

    /// A folder found wiped (`CloudState.kt`): the check is due now, the number is worked out again, and what the last check counted of the old segments goes;
    /// the uploads this phone began stay, to be aborted.
    func testAWipedFolderMakesTheCheckDueAndRestartsTheNumbersAsKotlinDoes() throws {
        let s = try CloudState(store: store, stamp: stamp)
        try s.addUpload("o/aa", "u1")
        try s.setReconciled(77, nextSeq: 9, lost: ["x"], damaged: 3, done: false, adoptedUpTo: "ab")
        try s.folderWiped()
        let back = try CloudState(store: store, stamp: stamp)
        XCTAssertEqual(back.reconciledAtMs, 0)
        XCTAssertEqual(back.nextSeq, 1)
        XCTAssertFalse(back.isSeqKnown)
        XCTAssertEqual(back.damagedSegments, 0)
        XCTAssertEqual(back.adoptedUpTo, "")
        XCTAssertEqual(back.lostIds, ["x"], "what is missing is said until a check puts it right")
        XCTAssertEqual(back.openUploads.map(\.uploadId), ["u1"])
    }

    // MARK: the ledger

    private let target = "cloud:h/b/p/"

    private func row(_ k: String, v: String = "1") -> LedgerRow { LedgerRow(key: k, id: String(repeating: "c", count: 64), size: 10, version: v) }

    func testLedgerRowsSurviveARestartAndALaterRowOfAKeyWins() throws {
        try Ledger(store: store).record(target, row("a"))
        try Ledger(store: store).record(target, row("b"))
        try Ledger(store: store).record(target, row("a", v: "2"))
        try Ledger(store: store).record("cloud:h/b/q/", row("a"))
        let l = try Ledger(store: store)
        XCTAssertEqual(l.rows(target), ["a": row("a", v: "2"), "b": row("b")])
        XCTAssertEqual(l.rows("cloud:h/b/q/").count, 1)
    }

    func testATornLastLineIsIgnoredAndTheNextRowStartsOnALineOfItsOwn() throws {
        try Ledger(store: store).record(target, row("a"))
        try Ledger(store: store).record(target, row("b"))
        store.files["ledger.jsonl"]!.removeLast(9)
        let l = try Ledger(store: store)
        XCTAssertEqual(Set(l.rows(target).keys), ["a"])
        try l.record(target, row("c"))
        XCTAssertEqual(Set(try Ledger(store: store).rows(target).keys), ["a", "c"])
    }

    func testALineThatIsNotARowIsSkipped() throws {
        store.files["ledger.jsonl"] = Bytes.utf8("not json\n{\"t\":\"\(target)\",\"k\":\"a\",\"id\":\"x\",\"s\":\"10\",\"v\":\"1\"}\n") + [0xFF, 0x0A]
        try Ledger(store: store).record(target, row("b"))
        XCTAssertEqual(Set(try Ledger(store: store).rows(target).keys), ["b"])
    }

    func testClearingADestinationKeepsTheOthersAndCompactionKeepsEveryRow() throws {
        let l = try Ledger(store: store)
        for n in 0..<150 { try l.record(target, row("k\(n % 3)", v: "\(n)")) }
        try l.record("cloud:other/", row("z"))
        try l.compactIfLong()
        XCTAssertEqual(String(decoding: store.files["ledger.jsonl"]!, as: UTF8.self).split(separator: "\n").count, 4)
        XCTAssertEqual(try Ledger(store: store).rows(target)["k2"], row("k2", v: "149"))
        try l.clear(target)
        let back = try Ledger(store: store)
        XCTAssertTrue(back.rows(target).isEmpty)
        XCTAssertEqual(back.rows("cloud:other/").count, 1)
    }
}
