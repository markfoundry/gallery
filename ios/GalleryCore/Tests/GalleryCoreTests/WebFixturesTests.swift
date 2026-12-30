import Foundation
import XCTest
@testable import GalleryCore

/// Cross-implementation proof (brief b40): (a) every object the Android code made opens here and says what `expected.json` says; (b) with the same master
/// key, salts and ids, sealing the same plaintexts here gives **the same bytes**.
final class WebFixturesTests: XCTestCase {
    private var expected: [String: Any] = [:]
    private let master = Fixtures.master
    private let code = Fixtures.code

    override func setUpWithError() throws {
        expected = try Fixtures.json("web/expected.json")
    }

    private var original: [String: Any] { expected["original"] as! [String: Any] }
    private var originalId: [UInt8] { Bytes.fromHex(original["id"] as! String)! }

    func testTheCodesAndTheCheckAreTheAndroidOnes() throws {
        XCTAssertEqual(code.text, expected["code"] as? String)
        XCTAssertEqual(CloudCode.parse(code.text), .ok(code.raw))
        let vault = expected["vaultCode"] as! String
        XCTAssertEqual(VaultCode.text(Fixtures.fixed("web-fixture vault", 16)), vault)
        XCTAssertEqual(CloudCode.parse(vault), .vaultCode)
        XCTAssertEqual(CloudRepo.check(code), expected["check"] as? String)
    }

    func testRepoJsonIsWrittenByteForByteAsAndroidWritesIt() throws {
        let onDisk = try Fixtures.bytes("web/bucket/repo.json")
        XCTAssertEqual(CloudRepo.repoJson(code), onDisk)
        XCTAssertTrue(CloudRepo.parseRepo(onDisk)!.isFor(code))
        XCTAssertFalse(CloudRepo.isNewer(onDisk))
    }

    func testTheKeyObjectOpensToTheMasterAndSealsAgainToTheSameBytes() throws {
        let k = try Fixtures.bytes("web/bucket/k")
        XCTAssertEqual(try CloudRepo.unwrapMaster(code, k), master)
        let fresh = CloudFormat.withSalt(code.raw, kind: CloudFormat.kindKey, id: CloudFormat.noId, salt: Fixtures.fixed("salt k", 16))
        XCTAssertEqual(try CloudSeal.sealWith(fresh, kind: CloudFormat.kindKey, id: CloudFormat.noId, metaBlock: nil, plain: [1] + master), k)
        XCTAssertThrowsError(try CloudRepo.unwrapMaster(CloudCode(raw: Fixtures.fixed("another code", 16)), k))
    }

    func testTheThumbnailOpensAndSealsAgainToTheSameBytes() throws {
        let thumb = try Fixtures.bytes("web/bucket/t/" + (original["id"] as! String))
        let plain = try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: originalId, bytes: thumb)
        let t = expected["thumbnail"] as! [String: Any]
        XCTAssertEqual(plain.count, t["size"] as? Int)
        XCTAssertEqual(Crypto.sha256Hex(plain), t["sha256"] as? String)
        let fresh = CloudFormat.withSalt(master, kind: CloudFormat.kindThumb, id: originalId, salt: Fixtures.fixed("salt t", 16))
        XCTAssertEqual(try CloudSeal.sealWith(fresh, kind: CloudFormat.kindThumb, id: originalId, metaBlock: nil, plain: plain), thumb)
    }

    func testTheOriginalOpensWholeAndInRangesAndSealsAgainToTheSameBytes() throws {
        let object = try Fixtures.bytes("web/bucket/o/" + (original["id"] as! String))
        XCTAssertEqual(object.count, original["objectLength"] as? Int)
        XCTAssertEqual(CloudFormat.objectLength(CloudFormat.kindOriginal, Int64(original["size"] as! Int)), Int64(object.count))
        let plain = try CloudSeal.open(master, kind: CloudFormat.kindOriginal, id: originalId, bytes: object)
        XCTAssertEqual(Crypto.sha256Hex(plain), original["sha256"] as? String)

        // The metadata block: what it says, as the Android reader says it.
        let json = try CloudFormat.openMeta(master, id: originalId, headerAndMeta: object[...])
        let block = CloudEntry.fromJson(Utf8.strict(json)!)!
        let b = original["block"] as! [String: Any]
        XCTAssertEqual(block.id, b["id"] as? String)
        XCTAssertEqual(block.name, b["name"] as? String)
        XCTAssertEqual(block.folder, b["folder"] as? String)
        XCTAssertEqual(block.mime, b["mime"] as? String)
        XCTAssertEqual(block.size, (b["size"] as! NSNumber).int64Value)
        XCTAssertEqual(block.modifiedMs, (b["modifiedMs"] as! NSNumber).int64Value)
        XCTAssertEqual(block.takenMs, (b["takenMs"] as! NSNumber).int64Value)
        XCTAssertEqual(block.atMs, (b["atMs"] as! NSNumber).int64Value)
        XCTAssertEqual(block.width, 1920)
        XCTAssertEqual(block.height, 1080)
        XCTAssertNil(block.sha256)
        XCTAssertTrue(block.thumbnail)

        // Ranges, each one ranged GET of whole chunks from an honest server.
        let keys = CloudKeys(master: master)
        let head = Array(object.prefix(CloudFormat.dataStart(CloudFormat.kindOriginal)))
        let honest = { (from: Int64, to: Int64) in RangedAnswer(status: 206, contentRange: "bytes \(from)-\(to)/\(object.count)", bytes: Array(object[Int(from)...Int(to)])) }
        for r in original["ranges"] as! [[String: Any]] {
            let got = try CloudRanged.read(keys: keys, id: originalId, headAndMeta: head, start: Int64(r["from"] as! Int), end: Int64(r["to"] as! Int), fetch: honest)
            XCTAssertEqual(Crypto.sha256Hex(got), r["sha256"] as? String)
        }

        // The same plaintext and block, sealed here with the same salt: the same bytes.
        let fresh = CloudFormat.withSalt(master, kind: CloudFormat.kindOriginal, id: originalId, salt: Fixtures.fixed("salt o", 16))
        let meta = try CloudFormat.sealMeta(master, id: originalId, header: fresh.header, json: json)
        XCTAssertEqual(try CloudSeal.sealWith(fresh, kind: CloudFormat.kindOriginal, id: originalId, metaBlock: meta, plain: plain), object)
    }

    func testTheIdIsTheAndroidId() throws {
        let c = expected["idCheck"] as! [String: Any]
        let id = CloudKeys(master: master).id(sourceKey: c["source"] as! String, size: Int64(c["size"] as! Int), modifiedMs: (c["modifiedMs"] as! NSNumber).int64Value)
        XCTAssertEqual(Bytes.hex(id), c["id"] as? String)
    }

    func testEachSegmentOpensSaysWhatAndroidSaysAndSealsAgainToTheSameBytes() throws {
        for s in expected["segments"] as! [[String: Any]] {
            let name = s["name"] as! String
            let sealed = try Fixtures.bytes("web/bucket/x/" + name)
            let id = IndexRead.segmentId(hex: name)!
            let plain = try CloudSeal.open(master, kind: CloudFormat.kindIndex, id: id, bytes: sealed)
            let seg = CloudEntry.parseSegment(plain)!
            XCTAssertEqual(Int(seg.seq), s["seq"] as? Int)
            XCTAssertEqual(seg.entries.count, s["entries"] as? Int)
            // A format 2 reader counts the lines `lines2/repo-format2.json` names as damage too: `vectors/repo` stays byte for byte.
            XCTAssertEqual(seg.malformed, (s["badLines"] as! Int) + (try formatTwo().why.filter { $0.segment == "x/" + name }.count))
            let fresh = CloudFormat.withSalt(master, kind: CloudFormat.kindIndex, id: id, salt: Fixtures.fixed("salt x/" + name, 16))
            XCTAssertEqual(try CloudSeal.sealWith(fresh, kind: CloudFormat.kindIndex, id: id, metaBlock: nil, plain: plain), sealed)
            // Moved to another name, it does not open.
            XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindIndex, id: IndexRead.segmentId(Fixtures.fixed("other", 16)), bytes: sealed))
        }
    }

    /// The whole index as a reader of the bucket sees it: the merged entries and the counts of what is wrong.
    func testTheIndexReadsAsAndroidReadsIt() throws {
        let listing = expected["listing"] as! [String]
        let listed = listing.filter { $0.hasPrefix("x/") }.map { key in
            IndexRead.Listed(name: String(key.dropFirst(2))) { try Fixtures.bytes("web/bucket/" + key) }
        }
        let read = try IndexRead.read(listed, master: master)
        let stats = expected["stats"] as! [String: Any]
        XCTAssertEqual(read.segments, stats["segments"] as? Int)
        XCTAssertEqual(read.unreadable, stats["unreadable"] as? Int)
        XCTAssertEqual(read.gaps.count, stats["gaps"] as? Int)
        XCTAssertEqual(read.gaps, [2])
        XCTAssertEqual(Int(read.maxSeq), stats["maxSeq"] as? Int)
        XCTAssertEqual(read.duplicateSeqs, stats["duplicateSeqs"] as? Int)
        XCTAssertEqual(read.strays, stats["strays"] as? Int)
        // docs/CLOUD_DELETE.md section 4.1: by format 2 rules the same bucket has the bad lines of `lines2/repo-format2.json`.
        let two = try formatTwo()
        XCTAssertEqual(read.badLines, two.badLines)
        for w in two.why { XCTAssertEqual(CloudEntry.parseLine(w.line), .malformed, w.line) }
        XCTAssertTrue(read.raisesMarker, "a line whose v is 2 is in it")
        XCTAssertTrue(read.deleted.isEmpty)

        // Every merged entry, shown or older, is the one the Android merge chose.
        var want: [[String: Any]] = []
        for e in expected["entries"] as! [[String: Any]] {
            want.append(e)
            want += e["older"] as! [[String: Any]]
        }
        XCTAssertEqual(read.entries.count, want.count)
        let byId = Dictionary(uniqueKeysWithValues: read.entries.map { ($0.id, $0) })
        for w in want {
            let got = try XCTUnwrap(byId[w["id"] as! String])
            XCTAssertEqual(got.name, w["name"] as? String)
            XCTAssertEqual(got.folder, w["folder"] as? String)
            XCTAssertEqual(got.mime, w["mime"] as? String)
            XCTAssertEqual(got.size, (w["size"] as! NSNumber).int64Value)
            XCTAssertEqual(got.modifiedMs, (w["modifiedMs"] as! NSNumber).int64Value)
            XCTAssertEqual(got.takenMs, (w["takenMs"] as! NSNumber).int64Value)
            XCTAssertEqual(got.atMs, (w["atMs"] as! NSNumber).int64Value)
            XCTAssertEqual(got.sha256, w["sha256"] as? String)
            XCTAssertEqual(got.rebuilt, w["rebuilt"] as? Bool)
            XCTAssertEqual(got.privateFolder, w["privateFolder"] as? Bool)
            XCTAssertEqual(got.thumbnail, w["thumbnail"] as? Bool)
        }
    }

    /// What the iPhone writes for the same entry is the same entry to a reader (the JVM test library orders and escapes keys its own way, the phone's
    /// parser another, so the bytes are not compared; docs/IOS_APP.md section 2).
    func testTheIphoneSpellingOfAnEntryReadsAsTheAndroidOne() throws {
        let object = try Fixtures.bytes("web/bucket/o/" + (original["id"] as! String))
        let android = CloudEntry.fromJson(Utf8.strict(try CloudFormat.openMeta(master, id: originalId, headerAndMeta: object[...]))!)!
        XCTAssertEqual(CloudEntry.fromJson(String(decoding: android.blockJson(), as: UTF8.self)), android)
        XCTAssertEqual(CloudEntry.fromJson(android.json()), android)
    }

    /// `vectors/lines2/repo-format2.json`: the values a format 2 reader takes in place of `vectors/repo/expected.json`'s.
    private func formatTwo() throws -> (badLines: Int, why: [(segment: String, line: String)]) {
        let f = try Fixtures.json("lines2/repo-format2.json")
        let why = (f["why"] as! [[String: Any]]).map { (segment: $0["segment"] as! String, line: $0["line"] as! String) }
        return ((f["stats"] as! [String: Any])["badLines"] as! Int, why)
    }
}
