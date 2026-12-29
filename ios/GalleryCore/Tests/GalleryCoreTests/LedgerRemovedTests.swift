import XCTest
@testable import GalleryCore

/// The ledger's removed rows (docs/CLOUD_DELETE.md section 5.4, `removed` in a file of JSON lines): moved in one line, never returned as copied, kept by
/// compaction and a restart, emptied by `clear`, and passed over by the version 1 reader.
final class LedgerRemovedTests: XCTestCase {
    private let world = World()
    private lazy var store = MemoryStore(world)
    private let target = "cloud:h/b/p/"

    private func id(_ c: Character) -> String { String(repeating: c, count: 64) }
    private func row(_ k: String, _ c: Character, v: String = "1") -> LedgerRow { LedgerRow(key: k, id: id(c), size: 10, version: v) }

    /// The shipped reader's rule for a row: string `t`, `k`, `id` and `v`, an integer `s`.
    private func versionOneRows(_ bytes: [UInt8]) -> [String] {
        bytes.split(separator: 0x0A).compactMap { line in
            guard let o = StrictJson.object(String(decoding: line, as: UTF8.self)), case .string? = o["t"], case .string(let k)? = o["k"], case .string? = o["id"],
                case .integer? = o["s"], case .string? = o["v"]
            else { return nil }
            return k
        }
    }

    func testMarkRemovedMovesTheRowsOfThoseObjectsAndTheCopiedRowsNeverShowThem() throws {
        let l = try Ledger(store: store)
        for r in [row("a", "a"), row("b", "b"), row("c", "c")] { try l.record(target, r) }
        try l.record("cloud:other/", row("a", "a"))
        world.log.removeAll()
        XCTAssertEqual(try l.markRemoved(target, deletedAt: [id("a"): 77, id("c"): 77, id("f"): 77]), 2)
        XCTAssertEqual(world.log, ["APPEND ledger.jsonl"], "one append for the move")
        for ledger in [l, try Ledger(store: store)] {
            XCTAssertEqual(ledger.rows(target), ["b": row("b", "b")])
            XCTAssertEqual(ledger.removed(target), ["a": RemovedRow(row: row("a", "a"), atMs: 77), "c": RemovedRow(row: row("c", "c"), atMs: 77)])
            XCTAssertEqual(ledger.rows("cloud:other/").count, 1, "another destination is not touched")
        }
        XCTAssertEqual(try l.markRemoved(target, deletedAt: [id("a"): 99]), 0, "a second time moves nothing")
        XCTAssertEqual(try Ledger(store: store).removed(target)["a"]?.atMs, 77)
    }

    func testAMoveKilledMidAppendLeavesTheRowCopied() throws {
        try Ledger(store: store).record(target, row("a", "a"))
        world.killAt = world.ops + 1
        XCTAssertThrowsError(try Ledger(store: store).markRemoved(target, deletedAt: [id("a"): 5]))
        world.killAt = nil
        let back = try Ledger(store: store)
        XCTAssertEqual(back.rows(target), ["a": row("a", "a")])
        XCTAssertTrue(back.removed(target).isEmpty)
        XCTAssertEqual(try back.markRemoved(target, deletedAt: [id("a"): 6]), 1, "run again, it moves")
        XCTAssertEqual(try Ledger(store: store).removed(target)["a"]?.atMs, 6)
    }

    func testUnremoveForgetsTheRemovedRowsOfAnObjectAndALaterCopyOfTheKeyStays() throws {
        let l = try Ledger(store: store)
        try l.record(target, row("a", "a"))
        try l.markRemoved(target, deletedAt: [id("a"): 5])
        // An edited file under the same key has a new id: its copy is recorded and stays beside the removed row.
        try l.record(target, row("a", "e", v: "2"))
        XCTAssertEqual(try Ledger(store: store).rows(target), ["a": row("a", "e", v: "2")])
        XCTAssertEqual(try Ledger(store: store).removed(target).count, 1)
        XCTAssertEqual(try l.unremove(target, id: id("e")), 0, "not removed: nothing written")
        XCTAssertEqual(try l.unremove(target, id: id("a")), 1)
        let back = try Ledger(store: store)
        XCTAssertTrue(back.removed(target).isEmpty)
        XCTAssertEqual(back.rows(target), ["a": row("a", "e", v: "2")])
    }

    func testCompactionKeepsRemovedRowsAndClearEmptiesThem() throws {
        let l = try Ledger(store: store)
        for n in 0..<150 { try l.record(target, row("k\(n % 3)", "b", v: "\(n)")) }
        try l.record(target, row("gone", "a"))
        try l.markRemoved(target, deletedAt: [id("a"): 5])
        try l.record(target, row("gone", "a"))
        try l.compactIfLong()
        XCTAssertEqual(String(decoding: store.files["ledger.jsonl"]!, as: UTF8.self).split(separator: "\n").count, 5)
        let back = try Ledger(store: store)
        XCTAssertEqual(back.removed(target)["gone"]?.row, row("gone", "a"))
        XCTAssertEqual(back.rows(target)["gone"], row("gone", "a"), "as in memory: a copy recorded after the move is read after it")
        XCTAssertEqual(back.rows(target)["k2"], row("k2", "b", v: "149"))
        try l.clear(target)
        XCTAssertTrue(try Ledger(store: store).removed(target).isEmpty)
        XCTAssertTrue(try Ledger(store: store).rows(target).isEmpty)
    }

    /// An upgrade reads the shipped file as it was; a downgrade leaves the new lines unused.
    func testTheShippedReaderPassesOverTheNewLinesAndTheNewReaderReadsTheShippedFile() throws {
        let l = try Ledger(store: store)
        try l.record(target, row("a", "a"))
        try l.record(target, row("b", "b"))
        let shipped = store.files["ledger.jsonl"]!
        XCTAssertEqual(try Ledger(store: store).rows(target), ["a": row("a", "a"), "b": row("b", "b")])
        try l.markRemoved(target, deletedAt: [id("a"): 5])
        try l.unremove(target, id: id("a"))
        let now = store.files["ledger.jsonl"]!
        XCTAssertEqual(Array(now.prefix(shipped.count)), shipped, "nothing already there is rewritten")
        XCTAssertEqual(versionOneRows(now), ["a", "b"], "the two new lines are not rows to the shipped reader")
    }

    func testARemovedRowWithNoCopyAndAMoveBackSurviveARestart() throws {
        let l = try Ledger(store: store)
        try l.recordRemoved(target, RemovedRow(row: row("a", "a"), atMs: 4))
        try l.record(target, row("b", "b"))
        try l.markRemoved(target, deletedAt: [id("b"): 5])
        XCTAssertEqual(try Ledger(store: store).removed(target).count, 2)
        world.log.removeAll()
        XCTAssertEqual(try l.moveBack(target, ids: [id("a"), id("b")]), 2)
        XCTAssertEqual(world.log, ["APPEND ledger.jsonl"], "one append")
        let back = try Ledger(store: store)
        XCTAssertEqual(back.rows(target), ["a": row("a", "a"), "b": row("b", "b")])
        XCTAssertTrue(back.removed(target).isEmpty)
        XCTAssertEqual(try l.moveBack(target, ids: [id("a")]), 0)
    }

    func testTheAgainMarkIsDurableSurvivesCompactionAndGoesWithTheRow() throws {
        let store = MemoryStore(World())
        let l = try Ledger(store: store)
        let a = LedgerRow(key: "iPhone/a#1", id: String(repeating: "a", count: 64), size: 5, version: "1")
        try l.record("t1", a)
        try l.markRemoved("t1", deletedAt: [a.id: 77])
        XCTAssertFalse(try l.markAgain("t1", key: "iPhone/none"))
        XCTAssertTrue(try l.markAgain("t1", key: a.key))
        XCTAssertFalse(try l.markAgain("t1", key: a.key), "marked once")
        XCTAssertTrue(String(decoding: try XCTUnwrap(try store.read("ledger.jsonl")), as: UTF8.self).contains("\"ag\":1"), "an integer, as the table's column")
        XCTAssertEqual(try Ledger(store: store).removed("t1")[a.key], RemovedRow(row: a, atMs: 77, again: true))
        try l.compact()
        XCTAssertEqual(try Ledger(store: store).removed("t1")[a.key]?.again, true)
        XCTAssertEqual(try l.unremove("t1", id: a.id), 1)
        XCTAssertTrue(try Ledger(store: store).removed("t1").isEmpty)
    }
}
