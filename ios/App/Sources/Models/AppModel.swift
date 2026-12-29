import Foundation
import GalleryCore
import Observation

/// The Back up page's and Settings' state (docs/IOS_APP.md sections 4.2 and 7). Runs go off the main thread; the page shows how the last one ended.
@MainActor @Observable
final class AppModel {
    private(set) var choices: Choices
    private(set) var access: PhotoAccess
    private(set) var running = false
    private(set) var stopping = false
    /// A press that ended before the run counted anything (no access, a refused bucket, the saved key unusable).
    private(set) var problem: Problem?
    /// The library changed since the page was opened or the last run ended.
    private(set) var libraryChanged = false
    private(set) var hasDestination: Bool
    let signingExpiry: Date?
    private(set) var reminderRefused = false

    private let work: BackupWork
    private let reminder: SigningReminder
    private let askAccess: @Sendable () async -> PhotoAccess
    private let keepAwake: @MainActor (Bool) -> Void
    private var stop: StopSignal?

    init(work: BackupWork, access: PhotoAccess, askAccess: @escaping @Sendable () async -> PhotoAccess, reminder: SigningReminder, signingExpiry: Date?,
         keepAwake: @escaping @MainActor (Bool) -> Void) {
        self.work = work
        self.access = access
        self.askAccess = askAccess
        self.reminder = reminder
        self.signingExpiry = signingExpiry
        self.keepAwake = keepAwake
        choices = work.choices()
        hasDestination = work.savedTarget() != nil && work.choices().allowed
    }

    var lastWords: Words.RunWords? {
        choices.lastRun.map { Words.run($0.result, hiddenLeftOut: $0.hiddenLeftOut, burstLeftOut: $0.burstLeftOut, dateRuleMs: choices.dateRuleMs) }
    }

    var destination: String { Words.Backup.destination(bucket: choices.bucket, folder: String(choices.prefix.dropLast()), host: choices.host) }

    /// After setup kept a destination.
    func reload() {
        choices = work.choices()
        hasDestination = work.savedTarget() != nil && choices.allowed
    }

    func update(_ change: (inout Choices) -> Void) {
        change(&choices)
        try? work.save(choices)
    }

    func requestAccess() async {
        access = await askAccess()
    }

    func accessChanged(_ now: PhotoAccess) { access = now }

    func libraryDidChange() {
        if !running { libraryChanged = true }
    }

    /// Back up now: only with full access and once what to back up was chosen; the screen is kept on during the run when the user asked for it.
    var canBackUp: Bool { access == .full && choices.dateRule != nil }

    func backUpNow() async {
        guard !running, canBackUp else { return }
        problem = nil
        running = true
        let stop = StopSignal()
        self.stop = stop
        if choices.keepScreenOn { keepAwake(true) }
        let work = work
        let result = await Task.detached { work.run(stop: stop) }.value
        keepAwake(false)
        running = false
        stopping = false
        self.stop = nil
        libraryChanged = false
        choices = work.choices()
        if case let .failure(p) = result { problem = p }
    }

    func stopRun() {
        guard running else { return }
        stopping = true
        stop?.request()
    }

    /// The reminder's switch: turning it on is the one time notification permission is asked.
    func setReminder(_ on: Bool) async {
        reminderRefused = false
        guard on, let expiry = signingExpiry else {
            reminder.turnOff()
            update { $0.reminderOn = false }
            return
        }
        let ok = await reminder.turnOn(expiry: expiry, now: Date())
        reminderRefused = !ok
        update { $0.reminderOn = ok }
    }

    /// At launch: the reminder set again for this build's expiry (a build installed again moves it).
    func launched() async {
        await reminder.refresh(expiry: signingExpiry, on: choices.reminderOn, now: Date())
    }

    func recoveryCode() -> String? { work.recoveryCode() }

    /// Stop using: a run that is going is stopped first; nil when the iPhone had no room to forget it. The page says the outcome, then calls [reload].
    func forget() async -> Forgotten? {
        stopRun()
        while running { try? await Task.sleep(for: .milliseconds(100)) }
        let work = work
        return await Task.detached { try? work.forget() }.value
    }
}
