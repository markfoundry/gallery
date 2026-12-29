import GalleryCore
import XCTest

@testable import Gallery

final class WordsTests: XCTestCase {
    private let gb = Locale(identifier: "en_GB")
    private let utc: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }()

    private static let app = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()

    private func sources() throws -> [(name: String, text: String)] {
        let root = Self.app.appendingPathComponent("Sources")
        guard let files = FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil) else { throw XCTSkip("the sources are not readable from the simulator") }
        let swift = files.compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" }
        if swift.isEmpty { throw XCTSkip("the sources are not readable from the simulator") }
        return try swift.map { ($0.lastPathComponent, try String(contentsOf: $0, encoding: .utf8)) }
    }

    func testNoSourceHoldsADash() throws {
        for (name, text) in try sources() {
            XCTAssertFalse(text.contains("\u{2014}") || text.contains("\u{2013}"), name)
        }
    }

    func testTheWordsAreUKSpeltAndSayNothingAboutRecognisingPeople() throws {
        let words = try XCTUnwrap(try sources().first { $0.name == "Words.swift" }).text.lowercased()
        for us in ["color", "favorite", "organiz", "recogniz", "canceled", "center", "gray", "license ", "analyz", "authoriz", "realiz", "customiz", "optimiz"] {
            XCTAssertFalse(words.contains(us), us)
        }
        for people in ["recognis", "faces", "people", "person"] {
            XCTAssertFalse(words.contains(people), people)
        }
    }

    /// The name is a placeholder that is also a common word, so the check is that no source spells it as a string of its own, and the home screen shows it.
    func testTheAppsNameComesFromTheCore() throws {
        for (name, text) in try sources() {
            XCTAssertFalse(text.contains("\"\(AppInfo.name)\""), name)
        }
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String, AppInfo.name)
        XCTAssertTrue(Words.Setup.notEmptyBody.hasPrefix(AppInfo.name + " "))
    }

    func testTheConsentNamesTheExactHostAndBucketAndSaysNothingGoesBeforeIt() {
        let body = Words.Consent.body(host: "s3.eu-central-003.backblazeb2.com", bucket: "family-photos")
        XCTAssertTrue(body.contains("connect to s3.eu-central-003.backblazeb2.com and use the bucket family-photos."))
        XCTAssertTrue(body.contains("Every photo and video is encrypted on this iPhone before it leaves it."))
        XCTAssertTrue(body.contains(Words.Consent.whatGoesWithThem))
        XCTAssertTrue(body.hasSuffix("Nothing is sent or read until you allow this."))
        XCTAssertFalse(body.contains("read the copies back"), "this version does not read copies back")
    }

    /// The consent's sentence about what the provider sees is the Android app's, word for word.
    func testWhatGoesWithTheCopiesIsTheAndroidSentence() throws {
        let kt = Self.app.deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("app/src/main/kotlin/com/markfoundry/gallery/ui/backup/CloudText.kt")
        guard let text = try? String(contentsOf: kt, encoding: .utf8) else { throw XCTSkip("CloudText.kt is not readable from the simulator") }
        let start = try XCTUnwrap(text.range(of: "const val WHAT_GOES_WITH_THEM = "))
        let block = text[start.upperBound...].prefix { $0 != "\n" } + "\n" + text[start.upperBound...].split(separator: "\n", maxSplits: 2)[1]
        let parts = block.split(separator: "\"", omittingEmptySubsequences: false).enumerated().filter { $0.offset % 2 == 1 }.map(\.element)
        let android = parts.joined().replacingOccurrences(of: "${AppInfo.NAME}", with: AppInfo.name)
        XCTAssertEqual(Words.Consent.whatGoesWithThem, android)
    }

    func testARunsWordsSayEachCountThatIsNotZero() {
        var r = RunResult()
        r.uploaded = 1
        r.unchanged = 1200
        r.skippedByDate = 3
        r.notOnThisPhone = 2
        let w = Words.run(r, hiddenLeftOut: 1, burstLeftOut: 4, dateRuleMs: 1_796_083_200_000, locale: gb, calendar: utc)
        XCTAssertEqual(w, Words.RunWords(title: "Backed up", lines: [
            "1 file copied", "1,200 files backed up before", "3 items added before 1 Dec 2026 left out", "2 items are in iCloud, not on this iPhone",
            "1 hidden item is not backed up", "4 photos of bursts are not backed up: only the photo each burst shows is",
        ], isProblem: false))
    }

    func testARoomlessItemSaysHowMuchTheLargestNeeds() {
        var r = RunResult()
        r.needsRoom = 2
        r.needsRoomLargest = 1_260_000_000
        XCTAssertEqual(Words.run(r, hiddenLeftOut: 0, dateRuleMs: nil, locale: gb).lines, ["2 items need more free space on this iPhone (the largest needs 1.3 GB)"])
        r.needsRoomLargest = 0
        XCTAssertEqual(Words.run(r, hiddenLeftOut: 0, dateRuleMs: nil, locale: gb).lines, ["2 items need more free space on this iPhone"], "no size made up when none is known")
    }

    func testAnEndedRunSaysWhatWasCopiedBeforeTheReason() {
        var r = RunResult()
        r.uploaded = 4
        r.ended = .full
        let w = Words.run(r, hiddenLeftOut: 0, dateRuleMs: nil, locale: gb)
        XCTAssertTrue(w.isProblem)
        XCTAssertEqual(w.title, Words.ended(.full).title)
        XCTAssertEqual(w.lines, ["4 files were copied before it stopped. " + Words.ended(.full).body])
    }

    func testAStoppedRunAndAnEmptyOne() {
        var r = RunResult()
        XCTAssertEqual(Words.run(r, hiddenLeftOut: 0, dateRuleMs: nil).title, "Nothing new to back up")
        r.stopped = true
        XCTAssertEqual(Words.run(r, hiddenLeftOut: 0, dateRuleMs: nil).lines, ["Back up now goes on from where it stopped."])
    }

    func testSizesAreDecimal() {
        XCTAssertEqual(Words.size(999_000, locale: gb), "999.0 KB")
        XCTAssertEqual(Words.size(1_500_000, locale: gb), "1.5 MB")
        XCTAssertEqual(Words.size(2_000_000_000, locale: gb), "2.0 GB")
    }

    /// O9: nothing on any page says the older items are on the other phone unless the user chose that rule, whose own words say it.
    func testNoWordClaimsTheOtherPhoneHoldsTheOlderItems() throws {
        let words = try XCTUnwrap(try sources().first { $0.name == "Words.swift" }).text
        XCTAssertFalse(words.contains("already on your other phone"))
        XCTAssertTrue(Words.DateRule.fromSummary.contains("For when your other phone already holds the older ones"))
    }

    func testStopUsingSaysWhatBecameOfTheUnfinishedUploads() {
        XCTAssertEqual(Words.StopUsing.outcome(.cancelled(1)), "The 1 unfinished upload it had begun was cancelled in the bucket.")
        XCTAssertTrue(Words.StopUsing.outcome(.remain(2)).hasPrefix("2 unfinished uploads it had begun stay in the bucket: it could not be reached, or would not cancel them."))
        XCTAssertEqual(Words.StopUsing.outcome(.noneOpen), "This iPhone had no unfinished upload on record.", "of its own record, not of the whole bucket")
        XCTAssertFalse(Words.StopUsing.body("b on h").contains("a day later"), "no promise the app cannot keep")
    }

    func testTheLastRunSaysTodayOrItsDay() {
        let now = Date(timeIntervalSince1970: 1_799_000_000)
        XCTAssertTrue(Words.Backup.lastRun(1_799_000_000_000 - 60_000, now: now, calendar: utc, locale: gb).hasPrefix("Last backup today at "))
        XCTAssertTrue(Words.Backup.lastRun(1_799_000_000_000 - 3 * 86_400_000, now: now, calendar: utc, locale: gb).hasPrefix("Last backup on 31 Dec 2026 at "))
    }
}
