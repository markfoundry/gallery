import Foundation
import XCTest
@testable import GalleryCore

/// Kind 6, a batch of user data under `u/` (`vectors/userdata`, made by the Kotlin `UserDataFixturesTest`): the container of a segment with a
/// kind byte of its own. This core lists `o/`, `t/` and `x/` only and has no reader of what a batch holds.
final class UserDataTests: XCTestCase {
    private func batches() throws -> [[String: Any]] {
        let known = try Vectors.json("userdata/expected.json")
        XCTAssertEqual(known["kind"] as? Int, 6)
        XCTAssertEqual(known["chunkLog2"] as? Int, 16)
        return known["batches"] as! [[String: Any]]
    }

    private func bytes(_ name: String) throws -> [UInt8] {
        [UInt8](try Data(contentsOf: Vectors.root.appendingPathComponent("userdata/bucket/u/\(name)")))
    }

    func testKindSixHasTheChunkSizeOfASegment() {
        XCTAssertEqual(CloudFormat.kindUserData, 6)
        XCTAssertEqual(CloudFormat.chunkSize(CloudFormat.kindUserData), CloudFormat.chunkSize(CloudFormat.kindIndex))
        XCTAssertEqual(Array(CloudFormat.header(CloudFormat.kindUserData, salt: [UInt8](repeating: 0, count: 16)).prefix(8)), [0x47, 0x43, 0x42, 1, 6, 16, 0, 0])
    }

    func testEveryBatchOfTheVectorsOpensUnderTheMasterKeyOfTheRepositoryVectors() throws {
        let all = try batches()
        XCTAssertEqual(all.count, 3)
        for b in all {
            let label = b["label"] as! String
            let name = b["name"] as! String
            let sealed = try bytes(name)
            XCTAssertEqual(sealed.count, b["objectLength"] as? Int, label)
            XCTAssertEqual(Int64(sealed.count), CloudFormat.objectLength(CloudFormat.kindUserData, Int64(b["size"] as! Int)), label)
            XCTAssertEqual(Array(sealed.prefix(8)), [0x47, 0x43, 0x42, 1, 6, 16, 0, 0], label)
            let id = try XCTUnwrap(IndexRead.segmentId(hex: name), label)
            let plain = try CloudSeal.open(Fixtures.master, kind: CloudFormat.kindUserData, id: id, bytes: sealed)
            XCTAssertEqual(plain.count, b["size"] as? Int, label)
            XCTAssertEqual(Bytes.hex(Crypto.sha256(plain)), b["sha256"] as? String, label)
        }
    }

    func testABatchOpensAsNoOtherKindAndUnderNoOtherName() throws {
        let all = try batches()
        let small = try XCTUnwrap(all.first { $0["label"] as? String == "small" })
        let other = try XCTUnwrap(all.first { $0["label"] as? String == "empty" })
        let name = small["name"] as! String
        let id = try XCTUnwrap(IndexRead.segmentId(hex: name))
        let sealed = try bytes(name)
        for kind in [CloudFormat.kindThumb, CloudFormat.kindIndex, CloudFormat.kindKey, CloudFormat.kindShare] {
            XCTAssertThrowsError(try CloudSeal.open(Fixtures.master, kind: kind, id: id, bytes: sealed), "as kind \(kind)")
        }
        let otherId = try XCTUnwrap(IndexRead.segmentId(hex: other["name"] as! String))
        XCTAssertThrowsError(try CloudSeal.open(Fixtures.master, kind: CloudFormat.kindUserData, id: otherId, bytes: sealed))
        XCTAssertThrowsError(try CloudSeal.open([UInt8](repeating: 9, count: 32), kind: CloudFormat.kindUserData, id: id, bytes: sealed))
        XCTAssertThrowsError(try CloudSeal.open(Fixtures.master, kind: CloudFormat.kindUserData, id: id, bytes: Array(sealed.dropLast())))
    }
}
