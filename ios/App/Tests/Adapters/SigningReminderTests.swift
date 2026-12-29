import XCTest

@testable import Gallery

@MainActor
final class FakeNotifications: Notifications {
    var allow = true
    var asked = 0
    var scheduled: [String: (title: String, body: String, at: DateComponents)] = [:]

    func requestPermission() async -> Bool {
        asked += 1
        return allow
    }

    func schedule(id: String, title: String, body: String, at: DateComponents) async throws { scheduled[id] = (title, body, at) }

    func cancel(id: String) { scheduled[id] = nil }
}

@MainActor
final class SigningReminderTests: XCTestCase {
    private let notes = FakeNotifications()
    private let utc: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }()
    private let expiry = Date(timeIntervalSince1970: 1_799_150_400)  // 5 Jan 2027 12:00 UTC
    private let now = Date(timeIntervalSince1970: 1_798_632_000)  // 30 Dec 2026

    private var reminder: SigningReminder { SigningReminder(notifications: notes, calendar: utc) }

    func testTurningItOnAsksOnceAndSetsTenOClockTwoDaysBefore() async {
        let on = await reminder.turnOn(expiry: expiry, now: now)
        XCTAssertTrue(on)
        XCTAssertEqual(notes.asked, 1)
        let s = notes.scheduled[SigningReminder.id]
        XCTAssertEqual(s?.at, DateComponents(year: 2027, month: 1, day: 3, hour: 10, minute: 0))
        XCTAssertEqual(s?.title, "Signing ends in two days")
        XCTAssertEqual(s?.body, "Signing ends on 5 Jan 2027. Install \(Words.name) again from the Mac before then.")
    }

    func testARefusalSetsNothing() async {
        notes.allow = false
        let on = await reminder.turnOn(expiry: expiry, now: now)
        XCTAssertFalse(on)
        XCTAssertTrue(notes.scheduled.isEmpty)
    }

    func testALaunchNeverAsksAndFollowsTheSwitch() async {
        await reminder.refresh(expiry: expiry, on: true, now: now)
        XCTAssertNotNil(notes.scheduled[SigningReminder.id])
        await reminder.refresh(expiry: expiry, on: false, now: now)
        XCTAssertNil(notes.scheduled[SigningReminder.id])
        await reminder.refresh(expiry: nil, on: true, now: now)
        XCTAssertNil(notes.scheduled[SigningReminder.id], "a build with no profile has no reminder")
        XCTAssertEqual(notes.asked, 0, "permission is asked only when the user turns the reminder on")
    }

    func testAReminderInThePastIsNotSet() async {
        await reminder.refresh(expiry: expiry, on: true, now: Date(timeIntervalSince1970: 1_799_000_000))
        XCTAssertNil(notes.scheduled[SigningReminder.id])
    }
}
