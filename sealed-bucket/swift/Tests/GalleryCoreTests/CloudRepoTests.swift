import XCTest
@testable import GalleryCore

/// `repo.json`, the key object and the marker (docs/CLOUD_BACKUP.md sections 2 and 6), ported from the Kotlin `CloudFormatTest` and `CloudStrictnessTest`.
final class CloudRepoTests: XCTestCase {
    private func repo(_ text: String) -> CloudRepo.Repo? { CloudRepo.parseRepo(Bytes.utf8(text)) }

    func testARepositoryOpensWithItsCodeAndNoOtherAndTheCheckSaysWhichIsWrong() throws {
        let code = try CloudCode.generate()
        let other = try CloudCode.generate()
        let m = try CloudRepo.newMaster()
        let keyObject = try CloudRepo.wrapMaster(code, m)
        XCTAssertEqual(try CloudRepo.unwrapMaster(code, keyObject), m)
        XCTAssertThrowsError(try CloudRepo.unwrapMaster(other, keyObject))
        XCTAssertEqual(CloudRepo.check(code), CloudRepo.check(code))
        XCTAssertNotEqual(CloudRepo.check(code), CloudRepo.check(other))
        let read = try XCTUnwrap(CloudRepo.parseRepo(CloudRepo.repoJson(code)))
        XCTAssertEqual(read, CloudRepo.Repo(version: 1, check: CloudRepo.check(code)))
        XCTAssertTrue(read.isFor(code))
        XCTAssertFalse(read.isFor(other))
        XCTAssertEqual(String(decoding: CloudRepo.repoJson(code), as: UTF8.self), "{\"gcb\":1,\"check\":\"\(CloudRepo.check(code))\"}", "only the version and the check")
        // The key object is only the wrapped key: the master does not appear in it.
        XCTAssertEqual(keyObject.count, 24 + 33 + 16)
        XCTAssertNil((0...(keyObject.count - 32)).first { Array(keyObject[$0..<$0 + 32]) == m })
    }

    func testTheKeyObjectIsSealedWithTheCodesBytesUnderTheZeroIdAndHoldsOneThenTheKey() throws {
        let code = CloudCode(raw: [UInt8](repeating: 1, count: 16))
        let m = [UInt8](repeating: 7, count: 32)
        let k = try CloudRepo.wrapMaster(code, m)
        XCTAssertEqual(try CloudSeal.open(code.raw, kind: CloudFormat.kindKey, id: CloudFormat.noId, bytes: k), [1] + m)
        for plain in [[2] + m, [1] + m.dropLast(), [1] + m + [0]] {
            let wrong = try CloudSeal.seal(code.raw, kind: CloudFormat.kindKey, id: CloudFormat.noId, plain: plain)
            XCTAssertThrowsError(try CloudRepo.unwrapMaster(code, wrong)) { XCTAssertEqual(($0 as? CloudCryptoError)?.reason, "the key object is not one of ours") }
        }
        XCTAssertThrowsError(try CloudRepo.unwrapMaster(code, try CloudSeal.seal(code.raw, kind: CloudFormat.kindThumb, id: CloudFormat.noId, plain: [1] + m)))
    }

    func testAWipedLookingKeyIsNeverUsable() throws {
        XCTAssertFalse(CloudRepo.usable([UInt8](repeating: 0, count: 32)))
        XCTAssertFalse(CloudRepo.usable([UInt8](repeating: 1, count: 31)))
        XCTAssertTrue(CloudRepo.usable(try CloudRepo.newMaster()))
    }

    func testWhatRepoJsonSaysIsReadStrictly() {
        XCTAssertEqual(repo("{\"gcb\":1,\"check\":\"x\",\"extra\":2}"), CloudRepo.Repo(version: 1, check: "x"), "a field this version does not know is ignored")
        XCTAssertEqual(repo("{\"gcb\":2,\"check\":\"x\",\"new\":{\"a\":1}}"), CloudRepo.Repo(version: 2, check: "x"), "a newer version is read; the caller refuses it")
        XCTAssertEqual(repo(" { \"check\" : \"x\" , \"gcb\" : 1 } "), CloudRepo.Repo(version: 1, check: "x"))
        XCTAssertEqual(repo("{\"gcb\":2}"), CloudRepo.Repo(version: 2, check: nil))
        XCTAssertEqual(repo("{\"gcb\":7,\"check\":5}"), CloudRepo.Repo(version: 7, check: nil), "a check that is not text is no check")
        XCTAssertEqual(repo("{\"gcb\":1,\"check\":null}"), CloudRepo.Repo(version: 1, check: nil))
        XCTAssertEqual(repo("{\"gcb\":1,\"check\":[\"x\"]}"), CloudRepo.Repo(version: 1, check: nil))
        for bad in [
            "not json", "{\"check\":\"x\"}", "{\"gcb\":\"1\",\"check\":\"x\"}", "{\"gcb\":1.5}", "{\"gcb\":1.0}", "{\"gcb\":1e0}", "{\"gcb\":null}", "{\"gcb\":true}",
            "{\"gcb\":[1]}", "[1]", "{\"gcb\":010}", "{\"gcb\":0x10}", "{\"gcb\":+2}", "{\"gcb\":two}", "{\"gcb\":1,\"gcb\":1,\"check\":\"x\"}", "{gcb:1,\"check\":\"x\"}",
            "{'gcb':1}", "{\"gcb\":1,\"check\":\"x\",}", "{\"gcb\":1} // c", "\u{0}", "\u{FEFF}{\"gcb\":1}",
        ] {
            XCTAssertNil(repo(bad), bad)
        }
    }

    func testAVersionPastThirtyTwoBitsIsANewerOneAndNeverDamage() {
        for v in ["3000000000", "9223372036854775807", "99999999999999999999", "99999999999"] { XCTAssertEqual(repo("{\"gcb\":\(v)}")?.version, Int32.max, v) }
        XCTAssertNil(repo("{\"gcb\":-3000000000}"))
        XCTAssertNil(repo("{\"gcb\":-99999999999999999999}"))
    }

    func testAMarkerSaysItsVersionEvenWhenTheStrictReaderCannotParseIt() {
        func version(_ text: String) -> Int32? { CloudRepo.markerVersion(Bytes.utf8(text)) }
        XCTAssertEqual(version("{\"gcb\":99999999999999999999}"), Int32.max)
        XCTAssertEqual(version("\u{FEFF}{\"gcb\":2}"), 2)
        XCTAssertEqual(version("{\"gcb\":1,\"gcb\":1}"), 1)
        XCTAssertEqual(version("{'gcb' : '+3'}"), 3)
        XCTAssertNil(version("{'gcb' := 3}"), "the pattern's own spelling and no other")
        XCTAssertEqual(version("gcb: 4 then {\"gcb\" =>\t5}"), 5)
        XCTAssertEqual(version("{\"gcb\":00000000000000000000002}"), 2, "leading zeros do not make a number big")
        XCTAssertEqual(version("{\"gcb\":2147483648}"), Int32.max)
        XCTAssertEqual(version("{\"gcb\": \u{663}}"), nil, "only ASCII digits are digits")
        XCTAssertNil(version("garbage"), "no version said")
        XCTAssertNil(version("{\"gcb\":\"x\"}"))
        XCTAssertTrue(CloudRepo.isNewer(Bytes.utf8("{\"gcb\":2}")))
        XCTAssertTrue(CloudRepo.isNewer(Bytes.utf8("\u{FEFF}{'gcb':9,}")))
        XCTAssertFalse(CloudRepo.isNewer(Bytes.utf8("{\"gcb\":1}")))
        XCTAssertFalse(CloudRepo.isNewer(Bytes.utf8("garbage")))
        // Bytes that are not UTF-8 around the field do not hide it.
        XCTAssertTrue(CloudRepo.isNewer([0xFF, 0xFE] + Bytes.utf8("{\"gcb\":2}")))
    }

    func testAMarkerThatIsNotValidUtf8IsNoStrictMarker() {
        for b: [UInt8] in [[0xFF], [0xC0, 0x80], [0xED, 0xA0, 0x80], [0x80], [0xE2, 0x82], [0xF4, 0x90, 0x80, 0x80]] {
            XCTAssertNil(CloudRepo.parseRepo(Bytes.utf8("{\"gcb\":1,\"check\":\"x\",\"z\":\"") + b + Bytes.utf8("\"}")), "\(b)")
        }
    }
}
