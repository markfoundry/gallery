import Foundation
import GalleryCore
import UserNotifications

/// When this build stops opening (docs/IOS_APP.md section 6): the expiry of the provisioning profile Xcode embeds. Nil with no profile (the simulator, a store build).
enum SigningStatus {
    static func expiry(bundle: Bundle = .main) -> Date? {
        guard let url = bundle.url(forResource: "embedded", withExtension: "mobileprovision"), let data = try? Data(contentsOf: url) else { return nil }
        return SigningProfile.expiry([UInt8](data))
    }
}

/// The notification calls the reminder makes, so it is tested without the system's centre.
@MainActor
protocol Notifications: AnyObject {
    /// Asks the system for permission (it asks the user once); true when notifications may be shown.
    func requestPermission() async -> Bool
    func schedule(id: String, title: String, body: String, at: DateComponents) async throws
    func cancel(id: String)
}

@MainActor
final class SystemNotifications: Notifications {
    private var center: UNUserNotificationCenter { .current() }

    func requestPermission() async -> Bool { (try? await center.requestAuthorization(options: [.alert, .sound])) ?? false }

    func schedule(id: String, title: String, body: String, at: DateComponents) async throws {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        try await center.add(UNNotificationRequest(identifier: id, content: content, trigger: UNCalendarNotificationTrigger(dateMatching: at, repeats: false)))
    }

    func cancel(id: String) { center.removePendingNotificationRequests(withIdentifiers: [id]) }
}

/**
 * The reminder at 10:00 two days before signing ends, or at the next 10:00 before the end when less time is left. It is off until the user turns it on, and that
 * is the only time permission is asked; while it is on it is set again at every launch, since a build installed again moves the date.
 */
@MainActor
final class SigningReminder {
    static let id = "signing-ends"
    private let notifications: Notifications
    private let calendar: Calendar

    init(notifications: Notifications, calendar: Calendar = .current) {
        self.notifications = notifications
        self.calendar = calendar
    }

    /// Asks for permission and sets the reminder; false when permission was refused (the switch then stays off).
    func turnOn(expiry: Date, now: Date) async -> Bool {
        guard await notifications.requestPermission() else { return false }
        await set(expiry: expiry, now: now)
        return true
    }

    func turnOff() { notifications.cancel(id: Self.id) }

    /// At launch: the reminder for this build's expiry when it is on, none when it is off or the build has no profile.
    func refresh(expiry: Date?, on: Bool, now: Date) async {
        guard on, let expiry else { return turnOff() }
        await set(expiry: expiry, now: now)
    }

    private func set(expiry: Date, now: Date) async {
        notifications.cancel(id: Self.id)
        guard let when = time(expiry: expiry, now: now) else { return }
        let at = calendar.dateComponents([.year, .month, .day, .hour, .minute], from: when)
        try? await notifications.schedule(id: Self.id, title: Words.Signing.reminderTitle, body: Words.Signing.reminderBody(expiry, calendar: calendar), at: at)
    }

    /// Two days before at 10:00; past that, the next 10:00 that is still before the end; none when there is no such 10:00.
    func time(expiry: Date, now: Date) -> Date? {
        if let when = SigningProfile.reminder(expiry: expiry, calendar: calendar), when > now { return when }
        guard let today = calendar.date(bySettingHour: 10, minute: 0, second: 0, of: now) else { return nil }
        let next = today > now ? today : calendar.date(byAdding: .day, value: 1, to: today)
        return next.flatMap { $0 < expiry ? $0 : nil }
    }
}
