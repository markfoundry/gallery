import GalleryCore
import XCTest

@testable import Gallery

@MainActor
final class SetupModelTests: XCTestCase {
    private let work = FakeWork()
    private lazy var model = SetupModel(work: work, form: CloudForm(host: "s3.eu-central-003.backblazeb2.com", bucket: "family-photos", prefix: "phone",
                                                                   keyId: String(repeating: "k", count: 25), appKey: String(repeating: "a", count: 31)))
    private let code = CloudCode(raw: (0..<16).map { UInt8($0 * 11) })

    private var checked: CloudForm.Checked {
        guard case let .ok(c) = model.form.check() else { fatalError("the form is good") }
        return c
    }

    func testAProblemInTheFormIsShownAndNothingIsSent() {
        model.form.bucket = ""
        model.form.keyId = ""
        model.test()
        XCTAssertEqual(Set(model.problems.keys), [.bucket, .keyId])
        XCTAssertEqual(model.focus, .bucket)
        XCTAssertEqual(model.phase, .form)
        XCTAssertTrue(work.calls.isEmpty)
    }

    func testTheConsentComesBeforeAnyRequestAndCancelGoesBack() {
        model.test()
        XCTAssertEqual(model.phase, .consent(checked))
        XCTAssertTrue(work.calls.isEmpty)
        model.cancelConsent()
        XCTAssertEqual(model.phase, .form)
        XCTAssertTrue(work.calls.isEmpty)
    }

    func testEachLookAnswersWithItsStep() async {
        let cases: [(Result<SetupFlow.Look, Error>, SetupModel.Phase)] = [
            (.success(.partial), .code(checked, .partial)),
            (.success(.empty), .message(Problem(Words.Setup.emptyTitle, Words.Setup.emptyBody))),
            (.success(.notOurs), .message(Problem(Words.Setup.notEmptyTitle, Words.Setup.notEmptyBody))),
            (.success(.newer), .message(Problem(Words.newerFormat))),
            (.failure(CloudFailure(.wrongKey)), .message(Problem(Words.ended(.wrongKey)))),
        ]
        for (answer, phase) in cases {
            work.lookAnswer = answer
            model.test()
            await model.allow()
            XCTAssertEqual(model.phase, phase)
        }
    }

    func testTheCodeIsTypedForgivinglyAndOpensTheBackup() async {
        model.test()
        await model.allow()
        model.code = code.text.lowercased().replacingOccurrences(of: "-", with: " ")
        model.rule = .addedFrom(1_796_083_200_000)
        await model.continueWithCode()
        XCTAssertEqual(model.phase, .done)
        XCTAssertEqual(work.adoptedCode, code.raw)
        XCTAssertEqual(work.adoptedRule, .addedFrom(1_796_083_200_000), "what to back up is kept with the place")
        XCTAssertEqual(model.code, "", "the typed code is not kept")
    }

    /// No date is chosen for the user: without a choice, Continue says so and nothing is kept.
    func testWhatToBackUpMustBeChosenBeforeTheBackupIsOpened() async {
        model.test()
        await model.allow()
        model.code = code.text
        await model.continueWithCode()
        XCTAssertNil(model.rule)
        XCTAssertEqual(model.ruleProblem, Words.DateRule.choose)
        XCTAssertNil(model.codeProblem)
        XCTAssertFalse(work.calls.contains("adopt"))
        model.rule = .everything
        await model.continueWithCode()
        XCTAssertEqual(model.phase, .done)
        XCTAssertNil(model.ruleProblem)
    }

    func testAMissingKeyFileIsSaidAsSuch() async {
        model.test()
        await model.allow()
        work.adoptAnswer = .success(.keyMissing)
        model.code = code.text
        model.rule = .everything
        await model.continueWithCode()
        XCTAssertEqual(model.phase, .message(Problem(Words.Code.keyMissingTitle, Words.Code.keyMissingBody)))
    }

    /// The other place's key kept: setup offers to forget it, and says what became of its unfinished uploads.
    func testForgettingTheSavedKeyFromSetup() async {
        work.lookAnswer = .failure(Problem.anotherBucket)
        work.forgetAnswer = .remain(1)
        model.test()
        await model.allow()
        XCTAssertEqual(model.phase, .message(.anotherBucket))
        await model.forgetSaved()
        XCTAssertEqual(model.phase, .message(Problem(Words.StopUsing.doneTitle, Words.StopUsing.outcome(.remain(1)))))
        XCTAssertEqual(work.calls, ["look", "forget"])
        await model.forgetSaved()
        XCTAssertEqual(work.calls, ["look", "forget"], "only from that message")
    }

    func testAForgetWithNoRoomIsNotSaidToHaveWorked() async {
        work.lookAnswer = .failure(Problem.anotherBucket)
        work.forgetFails = true
        model.test()
        await model.allow()
        await model.forgetSaved()
        XCTAssertEqual(model.phase, .message(Problem(Words.StopUsing.title, Words.StopUsing.couldNot)))
    }

    func testACodeThatIsNotOneIsAnsweredWithoutARequest() async {
        model.test()
        await model.allow()
        model.code = "ABCD"
        await model.continueWithCode()
        XCTAssertEqual(model.codeProblem, Words.Code.length(4))
        XCTAssertFalse(work.calls.contains("adopt"))
    }

    func testAWrongCodeStaysOnTheCodeAndAnEmptyKeyIsExplained() async {
        model.test()
        await model.allow()
        work.adoptAnswer = .success(.wrongCode)
        model.code = code.text
        model.rule = .everything
        await model.continueWithCode()
        XCTAssertEqual(model.phase, .code(checked, .existing))
        XCTAssertEqual(model.codeProblem, Words.Code.notThisBackup)
        work.adoptAnswer = .success(.emptyKey)
        await model.continueWithCode()
        XCTAssertEqual(model.phase, .message(Problem(Words.Code.emptyKeyTitle, Words.Code.emptyKeyBody)))
    }

    func testBackStopsTheLookAndItsAnswerIsDropped() async {
        work.holdUntilStopped = true
        model.test()
        let allowing = Task { await model.allow() }
        await work.waitUntilStarted()
        model.back()
        await allowing.value
        XCTAssertEqual(model.phase, .form)
    }
}

@MainActor
final class AppModelTests: XCTestCase {
    private let work = FakeWork(configured: true)
    private let notes = FakeNotifications()
    private var awake: [Bool] = []

    private func model(access: PhotoAccess = .full, expiry: Date? = Date(timeIntervalSinceNow: 30 * 86_400)) -> AppModel {
        AppModel(work: work, access: access, askAccess: { .full }, reminder: SigningReminder(notifications: notes), signingExpiry: expiry) { [weak self] in
            self?.awake.append($0)
        }
    }

    func testABackupWaitsForWhatToBackUp() async {
        var c = work.choices()
        c.dateRule = nil
        try? work.save(c)
        let m = model()
        XCTAssertFalse(m.canBackUp)
        await m.backUpNow()
        XCTAssertFalse(work.calls.contains("run"))
    }

    func testABackupNeedsFullAccess() async {
        for access in [PhotoAccess.limited, .denied, .notAsked] {
            await model(access: access).backUpNow()
        }
        XCTAssertFalse(work.calls.contains("run"))
    }

    func testARunsCountsArePutOnThePageAndTheScreenStaysOnOnlyWhenAsked() async {
        var last = Choices.LastRun(RunResult(), atMs: 9, hiddenLeftOut: 0)
        last.uploaded = 2
        work.runAnswer = .success(last)
        let m = model()
        m.libraryDidChange()
        XCTAssertTrue(m.libraryChanged)
        await m.backUpNow()
        XCTAssertEqual(m.lastWords?.lines, ["2 files copied"])
        XCTAssertFalse(m.libraryChanged)
        XCTAssertEqual(awake, [false])
        m.update { $0.keepScreenOn = true }
        await m.backUpNow()
        XCTAssertEqual(awake, [false, true, false])
    }

    func testAPressThatIsRefusedSaysWhy() async {
        work.runAnswer = .failure(Problem(Words.savedKeyUnusable))
        let m = model()
        await m.backUpNow()
        XCTAssertEqual(m.problem, Problem(Words.savedKeyUnusable))
    }

    func testStopEndsTheRun() async {
        work.holdUntilStopped = true
        let m = model()
        let run = Task { await m.backUpNow() }
        await work.waitUntilStarted()
        XCTAssertTrue(m.running)
        m.stopRun()
        XCTAssertTrue(m.stopping)
        await run.value
        XCTAssertFalse(m.running)
        XCTAssertFalse(m.stopping)
    }

    func testTheReminderAsksOnlyWhenTurnedOnAndARefusalLeavesItOff() async {
        let m = model()
        await m.launched()
        XCTAssertEqual(notes.asked, 0)
        notes.allow = false
        await m.setReminder(true)
        XCTAssertTrue(m.reminderRefused)
        XCTAssertFalse(m.choices.reminderOn)
        notes.allow = true
        await m.setReminder(true)
        XCTAssertTrue(m.choices.reminderOn)
        XCTAssertFalse(notes.scheduled.isEmpty)
        await m.setReminder(false)
        XCTAssertTrue(notes.scheduled.isEmpty)
        XCTAssertFalse(work.choices().reminderOn)
    }

    func testStopUsingStopsARunFirstThenForgets() async {
        work.holdUntilStopped = true
        let m = model()
        XCTAssertTrue(m.hasDestination)
        let run = Task { await m.backUpNow() }
        await work.waitUntilStarted()
        work.forgetAnswer = .cancelled(2)
        let outcome = await m.forget()
        await run.value
        XCTAssertEqual(outcome, .cancelled(2))
        XCTAssertEqual(work.calls, ["run", "forget"])
        XCTAssertTrue(m.hasDestination, "the page says the outcome first")
        m.reload()
        XCTAssertFalse(m.hasDestination)
    }
}
