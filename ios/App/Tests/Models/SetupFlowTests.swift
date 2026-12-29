import GalleryCore
import XCTest

@testable import Gallery

final class FixedClock: Clock, @unchecked Sendable {
    var ms: Int64 = 1_798_502_400_000
    func nowMs() -> Int64 { ms }
}

/// A backup as the Android app leaves it in a folder: `k` wrapping its master key under its code, and `repo.json`.
struct AndroidBackup {
    var code = CloudCode(raw: (0..<16).map { UInt8(200 &- $0 * 7) })
    var master: [UInt8] = (0..<32).map { UInt8(($0 * 13 + 5) & 0xFF) }

    func seed(_ s3: MemoryS3, prefix: String = "phone/", marker: Bool = true) throws {
        s3.put(prefix + "k", try CloudRepo.wrapMaster(code, master))
        if marker { s3.put(prefix + "repo.json", CloudRepo.repoJson(code)) }
    }
}

final class SetupFlowTests: XCTestCase {
    private let s3 = MemoryS3(bucket: "b")
    private let backup = AndroidBackup()

    private var client: S3Client {
        let credentials = BucketCredentials(keyId: String(repeating: "k", count: 10), appKey: String(repeating: "a", count: 30))
        return S3Client(address: BucketAddress(host: "s3.example.invalid", bucket: "b", prefix: "phone/", region: "auto"), access: { credentials }, transport: s3,
                        clock: FixedClock(), consent: { true }, stop: StopSignal(), sleep: { _ in }, maxTries: 1)
    }

    func testAnAndroidBackupIsExistingAndItsCodeOpensItWritingNothing() throws {
        try backup.seed(s3)
        XCTAssertEqual(try SetupFlow.look(client), .existing)
        let before = s3.keys.map { s3.object($0)! }
        XCTAssertEqual(try SetupFlow.open(client, code: backup.code, look: .existing), .ok(master: backup.master))
        XCTAssertEqual(s3.keys.map { s3.object($0)! }, before)
        XCTAssertFalse(s3.log.contains { $0.hasPrefix("PUT") })
    }

    func testAMarkerWithNoKeyObjectIsSaidAsSuch() throws {
        s3.put("phone/repo.json", CloudRepo.repoJson(backup.code))
        XCTAssertEqual(try SetupFlow.look(client), .existing)
        XCTAssertEqual(try SetupFlow.open(client, code: backup.code, look: .existing), .keyMissing, "not a wrong code: no code can be checked")
    }

    func testAnotherCodeDoesNotOpenIt() throws {
        try backup.seed(s3)
        XCTAssertEqual(try SetupFlow.open(client, code: CloudCode(raw: [UInt8](repeating: 1, count: 16)), look: .existing), .wrongCode)
    }

    func testAKeyOfZerosCannotBeUsed() throws {
        s3.put("phone/k", try CloudRepo.wrapMaster(backup.code, [UInt8](repeating: 0, count: 32)))
        s3.put("phone/repo.json", CloudRepo.repoJson(backup.code))
        XCTAssertEqual(try SetupFlow.open(client, code: backup.code, look: .existing), .emptyKey)
    }

    func testAFolderWithAKeyAndNoMarkerIsPartialAndGetsItsMarkerOnceTheCodeOpensIt() throws {
        try backup.seed(s3, marker: false)
        XCTAssertEqual(try SetupFlow.look(client), .partial)
        XCTAssertEqual(try SetupFlow.open(client, code: backup.code, look: .partial), .ok(master: backup.master))
        XCTAssertEqual(s3.object("phone/repo.json"), CloudRepo.repoJson(backup.code))
    }

    func testAFolderMadeInAProvidersPageIsStillEmpty() throws {
        XCTAssertEqual(try SetupFlow.look(client), .empty)
        s3.put("phone/", [])
        s3.put("phone/.bzEmpty", [])
        XCTAssertEqual(try SetupFlow.look(client), .empty)
        s3.put("phone/.bzEmpty", [1])
        XCTAssertEqual(try SetupFlow.look(client), .notOurs, "a .bzEmpty that holds bytes is a file")
    }

    func testOtherFilesAreNotOurs() throws {
        s3.put("phone/IMG_1.jpg", [1, 2])
        XCTAssertEqual(try SetupFlow.look(client), .notOurs)
    }

    func testANewerMarkerIsRefusedAndLeftAsItIs() throws {
        try backup.seed(s3)
        let newer = Array(#"{"gcb":2,"check":"x"}"#.utf8)
        s3.put("phone/repo.json", newer)
        XCTAssertEqual(try SetupFlow.look(client), .newer)
        XCTAssertEqual(try SetupFlow.beforeRun(client, code: backup.code, master: backup.master, keyGone: {}), .newer)
        XCTAssertEqual(s3.object("phone/repo.json"), newer)
    }

    func testBeforeARunTheKeyMustOpenToThisIPhonesKey() throws {
        try backup.seed(s3)
        XCTAssertEqual(try SetupFlow.beforeRun(client, code: backup.code, master: backup.master, keyGone: { XCTFail("the key object is there") }), .ok)
        XCTAssertFalse(s3.log.contains { $0.hasPrefix("PUT") }, "a sound folder is only read")
        XCTAssertEqual(try SetupFlow.beforeRun(client, code: backup.code, master: [UInt8](repeating: 9, count: 32), keyGone: {}), .different)
    }

    func testBeforeARunAKeyThatIsGoneIsWrittenAgainAndAMissingMarkerToo() throws {
        var gone = 0
        XCTAssertEqual(try SetupFlow.beforeRun(client, code: backup.code, master: backup.master, keyGone: {
            gone += 1
            XCTAssertNil(self.s3.object("phone/k"), "the wiped folder is recorded before the key object is written")
        }), .ok)
        XCTAssertEqual(gone, 1)
        XCTAssertEqual(try CloudRepo.unwrapMaster(backup.code, try XCTUnwrap(s3.object("phone/k"))), backup.master)
        XCTAssertEqual(s3.object("phone/repo.json"), CloudRepo.repoJson(backup.code))
    }

    func testBeforeARunAMarkerOfAnotherCheckIsWrittenAgain() throws {
        try backup.seed(s3)
        s3.put("phone/repo.json", Array(#"{"gcb":1,"check":"other"}"#.utf8))
        XCTAssertEqual(try SetupFlow.beforeRun(client, code: backup.code, master: backup.master, keyGone: {}), .ok)
        XCTAssertEqual(s3.object("phone/repo.json"), CloudRepo.repoJson(backup.code))
    }
}
