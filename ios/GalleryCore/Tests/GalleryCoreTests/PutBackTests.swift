import XCTest
@testable import GalleryCore

/// A put back's checks of its objects and the purge's kept record (docs/CLOUD_DELETE.md sections 3.7 and 5.2, step 4): `vectors/lines2/putback.json` through
/// `FormatTwoWriter.check`, and the record that a later tombstone voids.
final class PutBackTests: XCTestCase {
    private struct Case: Decodable {
        let name: String
        let when: String
        let o: String
        let t: String
        let left: Bool
        let expect: [String: String]
    }

    private struct File: Decodable { let cases: [Case] }

    private func look(_ answer: String) -> FormatTwoWriter.Look { answer == "200" ? .there : answer == "404" ? .gone : .unknown }

    func testEveryCaseOfThePutBackChecks() throws {
        let all = try JSONDecoder().decode(File.self, from: Data(try Fixtures.bytes("lines2/putback.json"))).cases
        XCTAssertEqual(all.count, 15)
        for c in all {
            XCTAssertTrue(["before", "after"].contains(c.when), c.name)
            let got = FormatTwoWriter.check(afterEntry: c.when == "after", original: look(c.o), thumbnail: look(c.t), versionLeft: c.left)
            XCTAssertEqual(got.rawValue, c.expect["check"], c.name)
        }
    }

    /// The purge's record is kept under one tombstone: once a later one wins, the id is due past its day and not kept.
    func testAKeptRecordUnderAnEarlierTombstoneIsVoid() throws {
        let id = String(repeating: "a", count: 64)
        let master = Fixtures.fixed("put back master", 32)
        let entry = "{\"v\":1,\"id\":\"\(id)\",\"n\":\"a.jpg\",\"s\":10,\"at\":100}"
        let first = Tombstone(id: id, atMs: 2000, purgeAfterMs: 2500)
        let later = Tombstone(id: id, atMs: 3000, purgeAfterMs: 3000)
        let line = { (t: Tombstone) in "{\"v\":2,\"k\":\"del\",\"id\":\"\(id)\",\"at\":\(t.atMs),\"pa\":\(t.purgeAfterMs)}" }
        let plain = Bytes.utf8(["{\"seg\":1,\"seq\":1,\"replaces\":[]}", entry, line(first), line(later)].joined(separator: "\n"))
        let name = [UInt8](repeating: 0xAB, count: 16)
        let sealed = try CloudSeal.seal(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(name), plain: plain)
        let read = try IndexRead.read([IndexRead.Listed(name: Bytes.hex(name)) { sealed }], master: master)
        let w = later.purgeAfterMs + FormatTwoWriter.day
        XCTAssertEqual(FormatTwoWriter.putBack(id, in: read, writerClock: w, seen: later, kept: first), .skip(.notHeld))
        XCTAssertEqual(FormatTwoWriter.eraseNow(id, in: read, writerClock: w, seen: later, kept: first), .skip(.alreadyDue))
        guard case .entry = FormatTwoWriter.putBack(id, in: read, writerClock: w, seen: later, kept: later) else { return XCTFail("kept under the winner") }
        guard case .tombstone = FormatTwoWriter.eraseNow(id, in: read, writerClock: w, seen: later, kept: later) else { return XCTFail("kept under the winner") }
    }
}
