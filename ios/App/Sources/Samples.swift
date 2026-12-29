#if DEBUG
import GalleryCore
import SwiftUI

/**
 * Debug builds only: each screen with made-up state, for the previews and for looking at a screen on the simulator (`simctl launch <udid>
 * com.markfoundry.gallery -screen backup`). Nothing here connects or reads the library.
 */
final class SampleWork: BackupWork, @unchecked Sendable {
    private let lock = NSLock()
    private var held: Choices
    let target: String?

    init(configured: Bool = true, rule: Choices.DateRule? = .addedFrom(1_796_083_200_000)) {
        var c = Choices()
        if configured { c.use(BucketAddress(host: "s3.eu-central-003.backblazeb2.com", bucket: "family-photos", prefix: "phone/", region: "eu-central-003")) }
        c.dateRule = rule
        var r = RunResult()
        (r.uploaded, r.alreadyThere, r.unchanged, r.skippedByDate, r.notOnThisPhone, r.needsRoom, r.needsRoomLargest) = (128, 3, 2_046, 14_210, 7, 1, 4_300_000_000)
        c.lastRun = configured ? Choices.LastRun(r, atMs: Int64(Date().timeIntervalSince1970 * 1000) - 3_600_000, hiddenLeftOut: 12, burstLeftOut: 9) : nil
        held = c
        target = configured ? c.address?.targetId : nil
    }

    func choices() -> Choices { lock.withLock { held } }
    func save(_ c: Choices) throws { lock.withLock { held = c } }
    func savedTarget() -> String? { target }
    func look(_ form: CloudForm.Checked, stop: StopSignal) throws -> SetupFlow.Look { .existing }
    func adopt(_ form: CloudForm.Checked, code: CloudCode, look: SetupFlow.Look, rule: Choices.DateRule, stop: StopSignal) throws -> Adopted { .wrongCode }
    func run(stop: StopSignal) -> Result<Choices.LastRun, Problem> {
        while !stop.requested { Thread.sleep(forTimeInterval: 0.2) }
        var r = RunResult()
        r.stopped = true
        return .success(Choices.LastRun(r, atMs: 0, hiddenLeftOut: 0))
    }
    /// Made from bytes at run time: no code-shaped text is written in the tree.
    func recoveryCode() -> String? { CloudCode(raw: (0..<16).map { UInt8($0 * 17 & 0xFF) }).text }
    func forget() throws -> Forgotten { .remain(2) }
}

final class QuietNotifications: Notifications {
    func requestPermission() async -> Bool { true }
    func schedule(id: String, title: String, body: String, at: DateComponents) async throws {}
    func cancel(id: String) {}
}

@MainActor
enum Samples {
    static func app(_ work: BackupWork = SampleWork(), access: PhotoAccess = .full, signing: Bool = true) -> AppModel {
        AppModel(work: work, access: access, askAccess: { access }, reminder: SigningReminder(notifications: QuietNotifications()),
                 signingExpiry: signing ? Date().addingTimeInterval(5 * 86_400) : nil) { _ in }
    }

    static func setup(_ phase: (SetupModel) -> Void = { _ in }) -> SetupModel {
        let m = SetupModel(work: SampleWork(configured: false),
                           form: CloudForm(host: "s3.eu-central-003.backblazeb2.com", bucket: "family-photos", prefix: "phone", keyId: String(repeating: "k", count: 12),
                                           appKey: String(repeating: "a", count: 31)))
        phase(m)
        return m
    }

    /// The screen a `-screen <name>` launch argument names; with `-bottom` it opens scrolled to its end, to see what is below the fold.
    static func screenFromLaunchArguments() -> AnyView? {
        let args = CommandLine.arguments
        guard let i = args.firstIndex(of: "-screen"), i + 1 < args.count else { return nil }
        return AnyView(NavigationStack { screen(args[i + 1]) }.task { if args.contains("-bottom") { await scrollToEnd() } })
    }

    /// A form is a UIKit list underneath, which no SwiftUI anchor moves: every scroll view in the window (a sheet's too) is moved to its end a few times,
    /// since a list sizes its rows as they come into view.
    private static func scrollToEnd() async {
        func all(_ v: UIView) -> [UIScrollView] { (v as? UIScrollView).map { [$0] } ?? [] + v.subviews.flatMap(all) }
        for _ in 0..<8 {
            try? await Task.sleep(for: .milliseconds(350))
            let windows = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }
            for s in windows.flatMap(all) {
                s.setContentOffset(CGPoint(x: 0, y: max(-s.adjustedContentInset.top, s.contentSize.height - s.bounds.height + s.adjustedContentInset.bottom)), animated: false)
            }
        }
    }

    @ViewBuilder static func screen(_ name: String) -> some View {
        switch name {
        case "setup": SetupView(model: SetupModel(work: SampleWork(configured: false))) {}
        case "problems": SetupView(model: setup { $0.form.host = "http://192.168.1.4:9000"; $0.form.keyId = ""; $0.test() }) {}
        case "consent": SetupView(model: setup { $0.test() }) {}
        case "code": SetupView(model: setup { m in m.test(); if case let .consent(c) = m.phase { m.phase = .code(c, .existing); m.code = "7G2K"; m.codeProblem = Words.Code.length(4) } }) {}
        case "message": SetupView(model: setup { $0.phase = .message(Problem(Words.Setup.emptyTitle, Words.Setup.emptyBody)) }) {}
        case "another": SetupView(model: setup { $0.phase = .message(.anotherBucket) }) {}
        case "coderule": SetupView(model: setup { m in m.test(); if case let .consent(c) = m.phase { m.phase = .code(c, .existing); m.rule = .addedFrom(1_796_083_200_000) } }) {}
        case "backup": BackupView(model: app()) {}
        case "norule": BackupView(model: app(SampleWork(rule: nil))) {}
        case "running": BackupView(model: running()) {}
        case "noaccess": BackupView(model: app(access: .limited)) {}
        case "settings": SettingsView(model: app()) {}
        case "recovery": RecoveryCodeView(model: app())
        case "recoveryshown": RecoveryCodeView(model: app(), code: SampleWork().recoveryCode())
        case "stopusing": StopUsingView(model: app())
        case "stopped": StopUsingView(model: app(), outcome: .remain(2))
        case "signing": SigningView(model: app())
        case "privacy": PrivacyView()
        default: Text(name)
        }
    }

    private static func running() -> AppModel {
        let m = app()
        Task { await m.backUpNow() }
        return m
    }
}

#Preview("Setup") { NavigationStack { Samples.screen("setup") } }
#Preview("Consent") { NavigationStack { Samples.screen("consent") } }
#Preview("Recovery code step") { NavigationStack { Samples.screen("code") } }
#Preview("Back up") { NavigationStack { Samples.screen("backup") } }
#Preview("Settings") { NavigationStack { Samples.screen("settings") } }
#Preview("Show the recovery code") { NavigationStack { Samples.screen("recoveryshown") } }
#Preview("Stop using") { NavigationStack { Samples.screen("stopusing") } }
#Preview("Signing") { NavigationStack { Samples.screen("signing") } }
#Preview("Privacy") { NavigationStack { Samples.screen("privacy") } }
#endif
