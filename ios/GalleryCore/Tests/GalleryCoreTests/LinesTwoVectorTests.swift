import Foundation
import XCTest
@testable import GalleryCore

/**
 * Every case of `vectors/lines2` (docs/CLOUD_DELETE.md sections 3.2 to 3.5, copied to `Fixtures/lines2`) through the real reader: each line of `lines.json` through
 * `CloudEntry.parseLine`, and each index of `merge.json` sealed as segments and read by `IndexRead.read`, then viewed at the case's clock.
 */
final class LinesTwoVectorTests: XCTestCase {
    private struct LineCase: Decodable {
        let name: String
        let line: String
        let verdict: String
        let id: String?
        let at: String?
        let pa: String?
        let tombstone: Bool?
    }

    private struct Shown: Decodable, Equatable {
        let id: String
        let at: String
        let n: String
        let h256: String?
    }

    private struct EntryShown: Decodable, Equatable {
        let at: String
        let n: String
        let h256: String?
    }

    private struct Gone: Decodable, Equatable {
        let id: String
        let at: String
        let pa: String
        let entry: EntryShown?
    }

    private struct Damage: Decodable, Equatable {
        let unreadable: Int
        let gaps: Int
        let badLines: Int
        let damagedTombstones: Int
        let newer: Int
    }

    private struct MergeCase: Decodable {
        let name: String
        let now: String
        let segments: [[String]?]
        let live: [Shown]
        let held: [Gone]
        let due: [Gone]
        let damage: Damage
        let purgeable: [String]
        let raisesMarker: Bool
        let holders: [String: [String]]?
    }

    private struct Cases<C: Decodable>: Decodable { let cases: [C] }

    private func cases<C: Decodable>(_ file: String, _: C.Type) throws -> [C] {
        try JSONDecoder().decode(Cases<C>.self, from: Data(try Fixtures.bytes("lines2/" + file))).cases
    }

    func testEveryLineCaseHasItsVerdict() throws {
        let all = try cases("lines.json", LineCase.self)
        XCTAssertFalse(all.isEmpty)
        for c in all {
            switch CloudEntry.parseLine(c.line) {
            case .tombstone(let t):
                XCTAssertEqual(c.verdict, "tombstone", c.name)
                XCTAssertEqual([t.id, String(t.atMs), String(t.purgeAfterMs)], [c.id, c.at, c.pa].map { $0 ?? "" }, c.name)
            case .entry(let e):
                XCTAssertEqual(c.verdict, "entry", c.name)
                XCTAssertEqual(e.id, c.id, c.name)
            case .newer: XCTAssertEqual(c.verdict, "newer", c.name)
            case .malformed: XCTAssertEqual([c.verdict, String(c.tombstone ?? false)], ["damage", "false"], c.name)
            case .damagedTombstone: XCTAssertEqual([c.verdict, String(c.tombstone ?? false)], ["damage", "true"], c.name)
            }
        }
    }

    private let master = Fixtures.fixed("lines2 master", 32)

    /// The case's segments as the bucket would list them: named in their order, each sealed, and one that does not open for a null.
    private func listed(_ segments: [[String]?]) throws -> [IndexRead.Listed] {
        try segments.enumerated().map { i, lines in
            let name = [UInt8](repeating: 0, count: 15) + [UInt8(i)]
            let bytes = try lines.map { try CloudSeal.seal(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(name), plain: Bytes.utf8($0.joined(separator: "\n"))) }
            return IndexRead.Listed(name: Bytes.hex(name)) { bytes ?? [UInt8](repeating: 7, count: 80) }
        }
    }

    func testEveryMergeCaseGivesItsViewAtItsClock() throws {
        let all = try cases("merge.json", MergeCase.self)
        XCTAssertFalse(all.isEmpty)
        for c in all {
            let now = try XCTUnwrap(Int64(c.now), c.name)
            let read = try IndexRead.read(try listed(c.segments), master: master)
            let live = read.live.sorted { $0.id < $1.id }
            XCTAssertEqual(live.map { Shown(id: $0.id, at: String($0.atMs), n: $0.name, h256: $0.sha256) }, c.live, c.name)
            let gone = { (ts: [Tombstone]) in
                ts.map { t in
                    Gone(id: t.id, at: String(t.atMs), pa: String(t.purgeAfterMs), entry: read.shown(t.id).map { EntryShown(at: String($0.atMs), n: $0.name, h256: $0.sha256) })
                }
            }
            XCTAssertEqual(gone(read.held(at: now)), c.held, c.name)
            XCTAssertEqual(gone(read.due(at: now)), c.due, c.name)
            let damage = Damage(
                unreadable: read.unreadable, gaps: read.gaps.count, badLines: read.badLines, damagedTombstones: read.damagedTombstones, newer: read.newer
            )
            XCTAssertEqual(damage, c.damage, c.name)
            XCTAssertEqual(read.raisesMarker, c.raisesMarker, c.name)
            // The index conditions of a purge (section 6.1, 2 and 3; Swift has no purge): no damage and no newer line, and due for a whole day.
            let paused = [damage.unreadable, damage.gaps, damage.badLines, damage.damagedTombstones, damage.newer].contains { $0 > 0 }
            XCTAssertEqual(paused ? [] : read.due(at: now).filter { now - $0.purgeAfterMs >= 86_400_000 }.map(\.id), c.purgeable, c.name)
            // The core has no `ContentIds` yet: a holder is a live id whose merged hash it is.
            for (hash, ids) in c.holders ?? [:] { XCTAssertEqual(live.filter { $0.sha256 == hash }.map(\.id), ids, "\(c.name): holders of \(hash.prefix(4))") }
        }
    }
}
