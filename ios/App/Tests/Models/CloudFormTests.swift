import GalleryCore
import XCTest

@testable import Gallery

final class CloudFormTests: XCTestCase {
    private func form(host: String = "s3.eu-central-003.backblazeb2.com", region: String = "", bucket: String = "family-photos", prefix: String = "phone",
                      keyId: String = String(repeating: "k", count: 25), appKey: String = String(repeating: "a", count: 31)) -> CloudForm {
        CloudForm(host: host, region: region, bucket: bucket, prefix: prefix, keyId: keyId, appKey: appKey)
    }

    private func problems(_ f: CloudForm) -> [CloudField: String] {
        guard case let .problems(p) = f.check() else { return [:] }
        return p
    }

    func testAGoodFormGivesTheAddressWithTheRegionFromTheHost() {
        guard case let .ok(c) = form(host: " https://S3.EU-Central-003.backblazeb2.com/ ", prefix: "/phone/", keyId: " " + String(repeating: "k", count: 25) + "\n").check() else {
            return XCTFail("refused")
        }
        XCTAssertEqual(c.address, BucketAddress(host: "s3.eu-central-003.backblazeb2.com", bucket: "family-photos", prefix: "phone/", region: "eu-central-003"))
        XCTAssertEqual(c.keyId, String(repeating: "k", count: 25), "spaces round a pasted key are dropped")
    }

    func testTheRegionComesFromTheHostElseTheDefault() {
        XCTAssertEqual(CloudForm.regionIn("s3.us-west-2.amazonaws.com"), "us-west-2")
        XCTAssertEqual(CloudForm.regionIn("s3-eu-west-1.amazonaws.com"), "eu-west-1")
        XCTAssertEqual(CloudForm.regionIn("abc.r2.cloudflarestorage.com"), "auto")
        XCTAssertNil(CloudForm.regionIn("minio.example.org"))
        guard case let .ok(c) = form(host: "minio.example.org").check() else { return XCTFail("refused") }
        XCTAssertEqual(c.address.region, CloudForm.defaultRegion)
    }

    func testOnlyABareSecureHostNameIsTaken() {
        XCTAssertEqual(CloudForm.host(""), .failure(.empty))
        XCTAssertEqual(CloudForm.host("http://s3.example.com"), .failure(.notHttps))
        for t in ["s3.example.com:9000", "s3.example.com/bucket", "user@s3.example.com", "s3.example.com?x"] {
            XCTAssertEqual(CloudForm.host(t), .failure(.hasPortPathOrUser), t)
        }
        XCTAssertEqual(CloudForm.host("192.168.1.10"), .failure(.anAddress))
        for t in ["localhost", "a.localhost", "exämple.com", "-a.example.com", "example"] {
            XCTAssertEqual(CloudForm.host(t), .failure(.notAName), t)
        }
    }

    func testBucketAndFolderRules() {
        XCTAssertNil(CloudForm.bucket("ab"))
        XCTAssertNil(CloudForm.bucket("Family"))
        XCTAssertNil(CloudForm.bucket("10.0.0.1"))
        XCTAssertNil(CloudForm.bucket("a..b"))
        XCTAssertEqual(CloudForm.bucket("my.bucket-1"), "my.bucket-1")
        XCTAssertEqual(CloudForm.prefix(""), "")
        XCTAssertEqual(CloudForm.prefix("a/b"), "a/b/")
        XCTAssertNil(CloudForm.prefix("a/../b"))
        XCTAssertNil(CloudForm.prefix("a\\b"))
        XCTAssertNil(CloudForm.prefix(String(repeating: "x", count: 101)))
    }

    func testAFolderPartNamedLikeTheBackupsOwnNamesIsRefused() {
        XCTAssertNotNil(problems(form(prefix: "phone/o"))[.prefix])
        XCTAssertNotNil(problems(form(prefix: "repo.json"))[.prefix])
        XCTAssertNil(problems(form(prefix: "photos/old"))[.prefix])
    }

    func testEveryProblemIsNamedAndTheFirstFromTheTopIsScrolledTo() {
        let p = problems(form(host: "", region: "EU!", bucket: "", keyId: "", appKey: "a b"))
        XCTAssertEqual(Set(p.keys), [.host, .region, .bucket, .keyId, .appKey])
        XCTAssertEqual(CloudForm.firstProblem(p), .host)
        XCTAssertEqual(p[.appKey], "The application key cannot have a space or a line break in it")
        XCTAssertFalse(p.values.contains { $0.contains("a b") }, "a message never repeats what was typed")
    }

    func testNeitherTheFormNorItsResultPrintsTheKey() {
        let f = form()
        guard case let .ok(c) = f.check() else { return XCTFail("refused") }
        var dumped = ""
        dump(c, to: &dumped)
        dump(f, to: &dumped)
        for text in ["\(f)", "\(c)", String(reflecting: c), dumped] {
            XCTAssertFalse(text.contains(f.appKey) || text.contains(f.keyId), text)
        }
    }
}

final class ChoicesTests: XCTestCase {
    private let address = BucketAddress(host: "s3.example.com", bucket: "b", prefix: "p/", region: "auto")

    func testConsentIsForExactlyTheHostAndBucketInUse() {
        var c = Choices()
        XCTAssertFalse(c.allowed)
        c.use(address)
        XCTAssertTrue(c.allowed)
        c.host = "s3.other.com"
        XCTAssertFalse(c.allowed)
    }

    func testForgettingKeepsTheRules() {
        var c = Choices()
        c.use(address)
        c.wifiOnly = false
        c.dateRule = .everything
        c.lastRun = Choices.LastRun(RunResult(), atMs: 1, hiddenLeftOut: 0)
        c.forgetDestination()
        XCTAssertNil(c.address)
        XCTAssertNil(c.lastRun)
        XCTAssertFalse(c.allowed)
        XCTAssertFalse(c.wifiOnly)
        XCTAssertEqual(c.dateRule, .everything)
    }

    /// No date rule is chosen for the user (O9): a new install has none, and a run waits for one.
    func testTheDefaultsAreTheSafeOnesAndNoDateIsChosen() {
        let c = Choices()
        XCTAssertNil(c.dateRule)
        XCTAssertNil(c.dateRuleMs)
        XCTAssertTrue(c.wifiOnly)
        XCTAssertFalse(c.includeHidden)
        XCTAssertFalse(c.iCloudOriginals)
        XCTAssertFalse(c.reminderOn)
    }

    private func store() throws -> (ProtectedFileStore, URL) {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        return (try ProtectedFileStore(folder: folder), folder)
    }

    /// Every field set away from its default comes back: a field the decoder forgot would reset at every launch.
    func testEveryChoiceSurvivesTheFile() throws {
        let (files, folder) = try store()
        defer { try? FileManager.default.removeItem(at: folder) }
        var c = Choices()
        c.use(address)
        c.dateRule = .addedFrom(1_796_083_200_000)
        (c.wifiOnly, c.chargingOnly, c.keepScreenOn, c.iCloudOriginals, c.includeHidden, c.reminderOn) = (false, false, true, true, true, true)
        var r = RunResult()
        (r.uploaded, r.alreadyThere, r.unchanged, r.skippedByDate, r.notOnThisPhone) = (1, 2, 3, 4, 5)
        (r.needsRoom, r.needsRoomLargest, r.tooBig, r.failed, r.lost, r.damaged) = (6, 7, 8, 9, 10, 11)
        r.stopped = true
        r.ended = .full
        c.lastRun = Choices.LastRun(r, atMs: 12, hiddenLeftOut: 13, burstLeftOut: 14)
        try ChoicesStore(store: files).save(c)
        XCTAssertEqual(ChoicesStore(store: files).load(), c)
        XCTAssertEqual(c.lastRun?.result, r)
    }

    /// A file written by another version (a field it lacks, one this version does not know) keeps every choice it has: an update never drops the destination.
    func testAFileOfAnotherVersionKeepsWhatItHas() throws {
        let (files, folder) = try store()
        defer { try? FileManager.default.removeItem(at: folder) }
        let old = #"{"host":"s3.example.com","region":"auto","bucket":"b","prefix":"p/","consentHost":"s3.example.com","consentBucket":"b","dateRuleOn":true,"dateRuleMs":1,"wifiOnly":false,"later":42,"lastRun":{"atMs":5,"uploaded":3}}"#
        try files.replace(ChoicesStore.name, Array(old.utf8))
        let c = ChoicesStore(store: files).load()
        XCTAssertEqual(c.address, address)
        XCTAssertTrue(c.allowed)
        XCTAssertFalse(c.wifiOnly)
        XCTAssertTrue(c.chargingOnly, "a field the file lacks takes its default")
        XCTAssertNil(c.dateRule, "an old date rule the user never saw is not kept: setup asks")
        XCTAssertEqual(c.lastRun?.uploaded, 3)
        XCTAssertEqual(c.lastRun?.burstLeftOut, 0)
        try files.replace(ChoicesStore.name, [0x7B])
        XCTAssertEqual(ChoicesStore(store: files).load(), Choices(), "a file that is not JSON at all is nothing chosen")
    }
}
