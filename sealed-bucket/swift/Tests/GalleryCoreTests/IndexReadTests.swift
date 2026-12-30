import XCTest
@testable import GalleryCore

/// Reading the bucket's index segments (docs/CLOUD_BACKUP.md section 5), ported from the Kotlin `CloudIndexTest` and `CloudStrictnessTest`.
final class IndexReadTests: XCTestCase {
    private let master: [UInt8] = (0..<32).map { UInt8(truncatingIfNeeded: $0 * 5 + 3) }
    /// The listing: names after `x/` in order, and the bytes each holds.
    private var objects: [(String, [UInt8])] = []
    private var fetched: [String] = []

    private func e(_ n: Int) -> CloudEntry {
        CloudEntry(id: String(format: "%064x", n), name: "IMG_\(n).jpg", folder: "DCIM/", mime: "image/jpeg", size: 10, modifiedMs: 1, takenMs: 1, width: 1, height: 1,
                   privateFolder: false, sha256: nil, thumbnail: true, atMs: 1)
    }

    private func name(_ n: Int) -> String { String(format: "%032x", n) }

    private func put(_ name: String, _ plain: [UInt8]) throws {
        let sealed = try CloudSeal.seal(master, kind: CloudFormat.kindIndex, id: try XCTUnwrap(IndexRead.segmentId(hex: name)), plain: plain)
        objects.removeAll { $0.0 == name }
        objects.append((name, sealed))
    }

    private func put(seq: Int32, _ entries: [CloudEntry], replaces: [Int32] = [], at: String? = nil) throws {
        try put(at ?? name(Int(seq)), CloudEntry.segment(seq: seq, entries: entries, replaces: replaces))
    }

    private func read() throws -> IndexRead {
        try IndexRead.read(objects.map { o in IndexRead.Listed(name: o.0) { [unowned self] in fetched.append(o.0); return o.1 } }, master: master)
    }

    private func ids(_ r: IndexRead) -> [Int] { r.entries.map { Int($0.id, radix: 16)! }.sorted() }

    func testASegmentIsBoundToItsOwnNameAndOpensUnderNoOther() throws {
        let name16 = Bytes.fromHex("00112233445566778899aabbccddeeff")!
        XCTAssertEqual(IndexRead.segmentId(name16), name16 + [UInt8](repeating: 0, count: 16))
        XCTAssertEqual(IndexRead.segmentId(hex: "00112233445566778899aabbccddeeff"), IndexRead.segmentId(name16))
        let sealed = try CloudSeal.seal(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(name16), plain: [1])
        XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(name16), bytes: sealed), [1])
        XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(hex: "ffeeddccbbaa99887766554433221100")!, bytes: sealed))
        for bad in ["00112233445566778899AABBCCDDEEFF", "ABCDEF" + String(repeating: "0", count: 26), "g" + String(repeating: "0", count: 31), String(repeating: "0", count: 30),
                    String(repeating: "0", count: 34), "", ".bzEmpty"] {
            XCTAssertNil(IndexRead.segmentId(hex: bad), bad)
        }
    }

    func testSegmentsSwappedOrCopiedToAnotherNameDoNotOpenAndAreCounted() throws {
        try put(seq: 1, [e(1)])
        try put(seq: 2, [e(2)])
        XCTAssertEqual(ids(try read()), [1, 2])
        let a = objects[0].1
        let b = objects[1].1
        objects[0].1 = b
        objects[1].1 = a
        let swapped = try read()
        XCTAssertEqual(swapped.unreadable, 2, "neither opens under the name it is at")
        XCTAssertEqual(swapped.entries, [])
        objects[0].1 = a
        objects[1].1 = b
        objects.append((String(repeating: "ab", count: 16), a))
        let copied = try read()
        XCTAssertEqual(copied.unreadable, 1)
        XCTAssertEqual(ids(copied), [1, 2])
        XCTAssertEqual(copied.segments, 3)
        objects.append((String(repeating: "0", count: 32), [UInt8](repeating: 0, count: 100)))
        XCTAssertEqual(try read().unreadable, 2, "bytes that are no segment are skipped")
    }

    func testAStrayNameIsCountedApartAndNeverFetched() throws {
        try put(seq: 1, [e(1)])
        let upper = "ABCDEF" + String(repeating: "0", count: 26)
        objects.append((upper, [UInt8](repeating: 0, count: 80)))
        objects.append((".bzEmpty", []))
        objects.append(("readme.txt", objects[0].1))
        let r = try read()
        XCTAssertEqual(r.unreadable, 0, "a warning, not damage")
        XCTAssertEqual(r.strays, 3)
        XCTAssertEqual(fetched, [name(1)], "the name is looked at before any read")
        XCTAssertEqual(ids(r), [1])
    }

    func testASegmentThatIsGoneBetweenTheListingAndTheReadIsUnreadable() throws {
        let r = try IndexRead.read([IndexRead.Listed(name: name(1)) { nil }], master: master)
        XCTAssertEqual(r.unreadable, 1)
        XCTAssertEqual(r.gaps, [])
        XCTAssertEqual(r.maxSeq, 0)
    }

    func testASegmentWithNoHeaderLeavesAGapAndIsCountedNotReadAsEntriesWithNoNumber() throws {
        try put(seq: 1, [e(1)])
        try put(name(2), CloudEntry.lines([e(2)]))
        try put(seq: 3, [e(3)])
        let r = try read()
        XCTAssertEqual(ids(r), [1, 3])
        XCTAssertEqual(r.unreadable, 1)
        XCTAssertEqual(r.gaps, [2], "the number 2 is nowhere")
        // A segment that opens but is not valid UTF-8 is unreadable too.
        try put(name(2), Bytes.utf8("{\"seg\":1,\"seq\":2}\n") + [0xFF])
        XCTAssertEqual(try read().unreadable, 1)
    }

    func testAGapIsANumberNoSegmentCarriesUnlessAnotherSegmentSaysItStandsInForIt() throws {
        try put(seq: 1, [e(1)])
        try put(seq: 3, [e(3)])
        let gap = try read()
        XCTAssertEqual(gap.gaps, [2])
        XCTAssertEqual(gap.maxSeq, 3)
        try put(seq: 4, [e(4)], replaces: [2])
        let covered = try read()
        XCTAssertEqual(covered.gaps, [])
        XCTAssertEqual(covered.maxSeq, 4)
        XCTAssertEqual(covered.unreadable, 0)
        XCTAssertEqual(ids(covered), [1, 3, 4])
        XCTAssertEqual(try IndexRead.read([], master: master), IndexRead(entries: [], segments: 0, unreadable: 0, gaps: [], maxSeq: 0, duplicateSeqs: 0, strays: 0, badLines: 0))
    }

    func testASegmentWhoseNumberAnotherSegmentReplacesIsNotReadAndItsNumberIsNotAGap() throws {
        try put(seq: 1, [e(1), e(2)])
        try put(seq: 2, [e(3)])
        try put(seq: 3, [e(9)], replaces: [1, 2])
        let r = try read()
        XCTAssertEqual(ids(r), [9])
        XCTAssertEqual(r.gaps, [])
        XCTAssertEqual(r.maxSeq, 3)
        objects.removeAll { $0.0 != name(3) }
        let alone = try read()
        XCTAssertEqual(alone.gaps, [], "the numbers a segment replaces need not be there at all")
        XCTAssertEqual(ids(alone), [9])
    }

    func testASegmentThatListsItsOwnNumberAsReplacedStillStands() throws {
        try put(seq: 1, [e(1)], replaces: [1])
        XCTAssertEqual(ids(try read()), [1])
    }

    func testTwoSegmentsWithOneNumberAreBothReadAndTheDuplicateIsCounted() throws {
        try put(seq: 1, [e(1)])
        try put(seq: 1, [e(2)], at: name(2))
        let r = try read()
        XCTAssertEqual(ids(r), [1, 2])
        XCTAssertEqual(r.duplicateSeqs, 1)
        XCTAssertEqual(r.gaps, [])
        try put(seq: 2, [e(3)], at: name(3))
        XCTAssertEqual(try read().duplicateSeqs, 1)
    }

    func testALineThatIsNotAnEntryIsDamageCountedByItsLinesAndOneOfANewerFormatIsNot() throws {
        try put(name(1), CloudEntry.segment(seq: 1, entries: [e(1)]) + Bytes.utf8("\n{\"v\":3,\"id\":\"future\",\"n\":\"x\",\"s\":1}"))
        let newerOnly = try read()
        XCTAssertEqual(newerOnly.unreadable, 0)
        XCTAssertEqual(newerOnly.badLines, 0, "a line of a newer format is skipped on purpose")
        XCTAssertEqual(newerOnly.entries.count, 1)
        try put(name(2), CloudEntry.segment(seq: 2, entries: [e(2)]) + Bytes.utf8("\nthis is not json\n{\"id\":\"no-name-and-size\"}"))
        let damaged = try read()
        XCTAssertEqual(damaged.unreadable, 0, "a segment that opens is not an unreadable one")
        XCTAssertEqual(damaged.badLines, 2, "a segment with two lost entries has lost two")
        XCTAssertEqual(damaged.entries.count, 2)
        // The damaged lines of a replaced segment are not counted: it is not read.
        try put(seq: 3, [e(3)], replaces: [2])
        XCTAssertEqual(try read().badLines, 0)
    }

    func testEntriesOfAllSegmentsAreMergedLatestWriteWins() throws {
        var newer = e(1)
        newer.atMs = 5
        newer.name = "renamed.jpg"
        try put(seq: 1, [e(1), e(2)])
        try put(seq: 2, [newer])
        let r = try read()
        XCTAssertEqual(r.entries.map(\.name), ["renamed.jpg", "IMG_2.jpg"])
    }
}
