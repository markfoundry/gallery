import GalleryCore
import XCTest

@testable import Gallery

/// The app's pieces together over a bucket in memory: setup on an Android backup, runs, the checks before them, and Stop using.
final class BackupServiceTests: XCTestCase {
    private var folder: URL!
    private let s3 = MemoryS3(bucket: "family")
    private let keychain = FakeKeychain()
    private let library = FakeLibrary()
    private let backup = AndroidBackup()
    private let address = BucketAddress(host: "s3.eu-central-003.backblazeb2.com", bucket: "family", prefix: "phone/", region: "eu-central-003")
    private var files: ProtectedFileStore!
    private var service: BackupService!
    private let clock = FixedClock()
    /// The network rule each transport was made with, in order.
    private var wifiRules: [Bool] = []
    /// 1 Dec 2026, a day the tests choose (the app never chooses one).
    private let december: Int64 = 1_796_083_200_000

    private var form: CloudForm.Checked {
        CloudForm.Checked(address: address, keyId: String(repeating: "k", count: 25), appKey: String(repeating: "a", count: 31))
    }

    override func setUpWithError() throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        files = try ProtectedFileStore(folder: folder.appendingPathComponent("cloud", isDirectory: true))
        service = BackupService(files: files, keychain: KeychainStore(items: keychain), library: library, exports: folder.appendingPathComponent("exports", isDirectory: true),
                                network: NetworkWatch(), clock: clock) { [unowned self] _, _, wifi, _ in
            wifiRules.append(wifi)
            return s3
        }
        try backup.seed(s3)
        let after = Date(timeIntervalSince1970: 1_799_000_000)  // Jan 2027, after the date rule
        library.shown = [Assets.asset("A/L0/001", [Assets.r(.photo, "IMG_0001.JPG", "public.jpeg")], added: after), Assets.photo("B/L0/001")]
        library.bytes = ["A/L0/001/1": Data(repeating: 7, count: 5000), "B/L0/001/1": Data(repeating: 8, count: 3000)]
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: folder)
    }

    private func setUpOnTheBackup(_ rule: Choices.DateRule = .addedFrom(1_796_083_200_000)) throws {
        XCTAssertEqual(try service.look(form, stop: StopSignal()), .existing)
        XCTAssertEqual(try service.adopt(form, code: backup.code, look: .existing, rule: rule, stop: StopSignal()), .ok)
    }

    /// The state the engine keeps for this place, read with the engine's own stamp.
    private func state() throws -> CloudState {
        try CloudState(store: files, stamp: CloudKeys(master: backup.master).stamp(targetId: address.targetId))
    }

    private func objects() -> [String] { s3.keys.filter { $0.hasPrefix("phone/o/") } }

    func testSetupKeepsTheSecretsInTheKeychainAndThePlaceWithItsConsentAndWritesNothing() throws {
        try setUpOnTheBackup()
        let s = try XCTUnwrap(try KeychainStore(items: keychain).load())
        XCTAssertEqual(s.target, address.targetId)
        XCTAssertEqual(s.master, backup.master)
        XCTAssertEqual(s.code, backup.code.raw)
        let c = service.choices()
        XCTAssertEqual(c.address, address)
        XCTAssertTrue(c.allowed)
        XCTAssertFalse(s3.log.contains { $0.hasPrefix("PUT") })
        XCTAssertEqual(service.recoveryCode(), backup.code.text)
    }

    func testAWrongCodeKeepsNothing() throws {
        XCTAssertEqual(try service.adopt(form, code: CloudCode(raw: [UInt8](repeating: 3, count: 16)), look: .existing, rule: .everything, stop: StopSignal()), .wrongCode)
        XCTAssertNil(try KeychainStore(items: keychain).load())
        XCTAssertNil(service.choices().address)
    }

    func testARunUploadsWhatIsAfterTheDateRuleAndTheNextFindsItUnchanged() throws {
        try setUpOnTheBackup()
        let first = try service.run(stop: StopSignal()).get()
        XCTAssertEqual(first.uploaded, 1)
        XCTAssertEqual(first.skippedByDate, 1)
        XCTAssertFalse(objects().isEmpty)
        XCTAssertEqual(service.choices().lastRun, first, "the page says the last run after the app was closed")
        let uploads = objects()
        let second = try service.run(stop: StopSignal()).get()
        XCTAssertEqual(second.uploaded, 0)
        XCTAssertEqual(second.unchanged, 1)
        XCTAssertEqual(objects(), uploads)
    }

    func testWithTheDateRuleOffEverythingGoes() throws {
        try setUpOnTheBackup()
        var c = service.choices()
        c.dateRule = .everything
        try service.save(c)
        XCTAssertEqual(try service.run(stop: StopSignal()).get().uploaded, 2)
    }

    func testHiddenPhotosAreLeftOutAndCounted() throws {
        library.hidden = [Assets.photo("H/L0/001")]
        try setUpOnTheBackup()
        XCTAssertEqual(try service.run(stop: StopSignal()).get().hiddenLeftOut, 1)
    }

    func testNoRequestIsMadeWithoutConsentForThatHostAndBucket() throws {
        try setUpOnTheBackup()
        var c = service.choices()
        c.consentBucket = "other"
        try service.save(c)
        let before = s3.log.count
        XCTAssertEqual(service.run(stop: StopSignal()), .failure(Problem(Words.ended(.notAllowed))))
        XCTAssertEqual(s3.log.count, before)
    }

    func testAKeyObjectOfAnotherBackupEndsTheRunBeforeAnyUpload() throws {
        try setUpOnTheBackup()
        s3.put("phone/k", try CloudRepo.wrapMaster(backup.code, [UInt8](repeating: 9, count: 32)))
        XCTAssertEqual(service.run(stop: StopSignal()), .failure(Problem(Words.differentBackup)))
        XCTAssertTrue(objects().isEmpty)
    }

    func testANewerFormatEndsTheRun() throws {
        try setUpOnTheBackup()
        s3.put("phone/repo.json", Array(#"{"gcb":2}"#.utf8))
        XCTAssertEqual(service.run(stop: StopSignal()), .failure(Problem(Words.newerFormat)))
    }

    func testStopEndsTheRunAsStopped() throws {
        try setUpOnTheBackup()
        let stop = StopSignal()
        stop.request()
        let r = try service.run(stop: stop).get()
        XCTAssertTrue(r.stopped)
        XCTAssertEqual(r.uploaded, 0)
        XCTAssertTrue(objects().isEmpty)
        XCTAssertEqual(service.choices().lastRun, r)
    }

    func testAnotherBucketIsRefusedWhileOneIsSaved() throws {
        try setUpOnTheBackup()
        let other = CloudForm.Checked(address: BucketAddress(host: address.host, bucket: "work", prefix: "", region: address.region), keyId: form.keyId, appKey: form.appKey)
        XCTAssertThrowsError(try service.look(other, stop: StopSignal())) {
            XCTAssertEqual($0 as? Problem, Problem(Words.Setup.anotherBucketTitle, Words.Setup.anotherBucketBody))
        }
    }

    func testSettingUpAgainOnAnotherKeyForgetsTheOldRows() throws {
        try setUpOnTheBackup()
        _ = try service.run(stop: StopSignal()).get()
        XCTAssertFalse(try Ledger(store: files).rows(address.targetId).isEmpty)
        let again = AndroidBackup(code: CloudCode(raw: [UInt8](repeating: 4, count: 16)), master: [UInt8](repeating: 5, count: 32))
        try again.seed(s3)
        XCTAssertEqual(try service.adopt(form, code: again.code, look: .existing, rule: .everything, stop: StopSignal()), .ok)
        XCTAssertTrue(try Ledger(store: files).rows(address.targetId).isEmpty)
        XCTAssertNil(try files.read(BackupService.journal))
    }

    func testSettingUpAgainOnTheSameKeyKeepsTheRows() throws {
        try setUpOnTheBackup()
        _ = try service.run(stop: StopSignal()).get()
        try setUpOnTheBackup()
        XCTAssertFalse(try Ledger(store: files).rows(address.targetId).isEmpty)
    }

    func testAFailureReadsAsTheDestinationsWordsElseNoConnection() {
        XCTAssertEqual(Problem.of(CloudFailure(.full)), Problem(Words.ended(.full)))
        XCTAssertEqual(Problem.of(NetError.unreachable), Problem(Words.ended(.noConnection)))
        XCTAssertEqual(Problem.of(NetError.consentRequired), Problem(Words.ended(.notAllowed)))
    }

    func testSetupKeepsWhatToBackUpWithThePlace() throws {
        try setUpOnTheBackup(.everything)
        XCTAssertEqual(service.choices().dateRule, .everything)
    }

    func testARunWaitsUntilWhatToBackUpIsChosen() throws {
        try setUpOnTheBackup()
        var c = service.choices()
        c.dateRule = nil
        try service.save(c)
        let before = s3.log.count
        XCTAssertEqual(service.run(stop: StopSignal()), .failure(Problem(Words.DateRule.notChosen)))
        XCTAssertEqual(s3.log.count, before, "nothing is sent")
    }

    /// Setup's few requests go over any network; a run keeps to "Only on Wi-Fi".
    func testSetupIsNotHeldToWiFiAndARunIs() throws {
        try setUpOnTheBackup()
        XCTAssertEqual(wifiRules, [false, false])
        _ = service.run(stop: StopSignal())
        XCTAssertEqual(wifiRules.last, true)
    }

    /// The review's probe: the folder emptied in the provider's page. The next run finds `k` gone, makes the check due before writing it again, and that same
    /// run sends every file again instead of believing the ledger for a week.
    func testAnEmptiedFolderIsBackedUpAgainInTheRunThatFindsItEmpty() throws {
        try setUpOnTheBackup(.everything)
        XCTAssertEqual(try service.run(stop: StopSignal()).get().uploaded, 2)
        XCTAssertGreaterThan(try state().reconciledAtMs, 0, "the stamp used here reads the engine's own state")
        s3.objects = [:]
        clock.ms += 3_600_000
        let r = try service.run(stop: StopSignal()).get()
        XCTAssertEqual(r.uploaded, 2)
        XCTAssertEqual(r.unchanged, 0)
        XCTAssertEqual(objects().count, 2)
        XCTAssertEqual(try CloudRepo.unwrapMaster(backup.code, try XCTUnwrap(s3.object("phone/k"))), backup.master)
        XCTAssertEqual(s3.object("phone/repo.json"), CloudRepo.repoJson(backup.code))
    }

    /// A kill between recording the wiped folder and writing `k` again (here, a refused write) keeps the check due for the next run.
    func testTheWipedFolderIsRecordedBeforeTheKeyObjectIsWritten() throws {
        try setUpOnTheBackup(.everything)
        _ = try service.run(stop: StopSignal()).get()
        s3.objects = [:]
        s3.fail = { $0 == "PUT phone/k" ? CloudFailure(.full) : nil }
        clock.ms += 3_600_000
        XCTAssertEqual(service.run(stop: StopSignal()), .failure(Problem(Words.ended(.full))))
        XCTAssertEqual(try state().reconciledAtMs, 0)
        s3.fail = nil
        XCTAssertEqual(try service.run(stop: StopSignal()).get().uploaded, 2)
    }

    /// Consent is asked before every request of a run: withdrawn mid-run, the next request is not sent.
    func testConsentWithdrawnDuringARunStopsTheNextRequest() throws {
        try setUpOnTheBackup(.everything)
        s3.onRequest = { [unowned self] line in
            guard line.hasPrefix("PUT phone/t/") else { return }
            var c = service.choices()
            c.consentBucket = "other"
            try? service.save(c)
        }
        let r = try service.run(stop: StopSignal()).get()
        XCTAssertEqual(r.result.ended, .notAllowed)
        XCTAssertFalse(s3.log.contains { $0.hasPrefix("PUT phone/o/") || $0.hasPrefix("POST phone/o/") }, "no object after the withdrawal")
    }

    func testStopUsingCancelsTheUploadsThisIPhoneBeganBeforeItForgetsAnything() throws {
        try setUpOnTheBackup()
        try state().addUpload("o/aa", "up9")
        var stateThere: Bool?
        s3.onRequest = { [unowned self] line in
            if line.hasPrefix("DELETE") { stateThere = (try? files.read(BackupService.state)) != nil && (try? KeychainStore(items: keychain).load()) != nil }
        }
        XCTAssertEqual(try service.forget(), .cancelled(1))
        XCTAssertTrue(s3.log.contains("DELETE phone/o/aa?uploadId"))
        XCTAssertEqual(stateThere, true)
        XCTAssertNil(try KeychainStore(items: keychain).load())
    }

    func testStopUsingWithTheBucketOutOfReachSaysTheUploadsStayAndForgetsAnyway() throws {
        try setUpOnTheBackup()
        try state().addUpload("o/aa", "up1")
        try state().addUpload("o/bb", "up2")
        s3.fail = { $0.hasPrefix("DELETE") ? NetError.unreachable : nil }
        XCTAssertEqual(try service.forget(), .remain(2))
        XCTAssertEqual(s3.log.filter { $0.hasPrefix("DELETE") }.count, 1, "one try, and the first unreachable answer ends the tries")
        XCTAssertNil(try KeychainStore(items: keychain).load())
        XCTAssertNil(try files.read(BackupService.state))
    }

    /// The other phone's cleanup aborts this iPhone's uploads after a day too: one already gone is cancelled all the same, and the tries go on.
    func testAnUploadAlreadyGoneCountsAsCancelledAndTheTriesGoOn() throws {
        try setUpOnTheBackup()
        try state().addUpload("o/aa", "gone1")
        try state().addUpload("o/bb", "gone2")
        XCTAssertEqual(try service.forget(), .cancelled(2))
        XCTAssertEqual(s3.log.filter { $0.hasPrefix("DELETE") }.count, 2)
    }

    func testAnUploadTheKeyMayNotCancelStaysAndTheNextIsTried() throws {
        try setUpOnTheBackup()
        try state().addUpload("o/aa", "up1")
        try state().addUpload("o/bb", "up2")
        s3.refused = ["DELETE phone/o/aa?uploadId"]
        XCTAssertEqual(try service.forget(), .remain(1))
        XCTAssertEqual(s3.log.filter { $0.hasPrefix("DELETE") }, ["DELETE phone/o/aa?uploadId", "DELETE phone/o/bb?uploadId"])
    }

    /// Only on Wi-Fi is a rule of backups: the few requests of Stop using go over any network, as setup's do.
    func testStopUsingIsNotHeldToWiFi() throws {
        try setUpOnTheBackup()
        try state().addUpload("o/aa", "up1")
        wifiRules = []
        _ = try service.forget()
        XCTAssertEqual(wifiRules, [false])
    }

    /// The other place's key kept with `choices.json` gone: forgetting from setup cannot reach that bucket, so it says the uploads stay.
    func testForgettingASavedKeyWithNoChoicesSaysTheUploadsStay() throws {
        try setUpOnTheBackup()
        try state().addUpload("o/aa", "up1")
        try files.remove(ChoicesStore.name)
        XCTAssertThrowsError(try service.look(CloudForm.Checked(address: BucketAddress(host: address.host, bucket: "work", prefix: "", region: address.region),
                                                                keyId: form.keyId, appKey: form.appKey), stop: StopSignal()))
        XCTAssertEqual(try service.forget(), .remain(1))
        XCTAssertNil(service.savedTarget())
    }

    func testStopUsingForgetsTheRowsTheSecretsAndThePlaceButKeepsTheRules() throws {
        try setUpOnTheBackup()
        var c = service.choices()
        c.wifiOnly = false
        try service.save(c)
        _ = try service.run(stop: StopSignal()).get()
        XCTAssertEqual(try service.forget(), .noneOpen)
        XCTAssertTrue(try Ledger(store: files).rows(address.targetId).isEmpty)
        XCTAssertNil(try files.read(BackupService.journal))
        XCTAssertNil(try files.read(BackupService.state))
        XCTAssertNil(try files.read(RoomNotes.name))
        XCTAssertNil(try KeychainStore(items: keychain).load())
        let after = service.choices()
        XCTAssertNil(after.address)
        XCTAssertNil(after.lastRun)
        XCTAssertFalse(after.wifiOnly)
        XCTAssertEqual(service.run(stop: StopSignal()), .failure(Problem(Words.ended(.notAllowed))))
    }
}
