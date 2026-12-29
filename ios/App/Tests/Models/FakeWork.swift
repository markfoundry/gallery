import Foundation
import GalleryCore

@testable import Gallery

/// The backup behind the screens' models, with answers set by a test. A step can be held until Stop is pressed.
final class FakeWork: BackupWork, @unchecked Sendable {
    private let lock = NSLock()
    private var saved = Choices()
    private var target: String?
    var lookAnswer: Result<SetupFlow.Look, Error> = .success(.existing)
    var adoptAnswer: Result<SetupFlow.Opened, Error> = .success(.ok(master: [UInt8](repeating: 1, count: 32)))
    var runAnswer: Result<Choices.LastRun, Problem> = .success(Choices.LastRun(RunResult(), atMs: 1, hiddenLeftOut: 0))
    var holdUntilStopped = false
    private(set) var calls: [String] = []
    private(set) var adoptedCode: [UInt8]?
    private(set) var started = false

    init(configured: Bool = false) {
        if configured {
            saved.use(BucketAddress(host: "s3.example.com", bucket: "b", prefix: "p/", region: "auto"))
            target = "t"
        }
    }

    private func note(_ call: String) { lock.withLock { calls.append(call) } }

    private func hold(_ stop: StopSignal) {
        lock.withLock { started = true }
        while holdUntilStopped && !stop.requested { usleep(2000) }
    }

    func choices() -> Choices { lock.withLock { saved } }

    func save(_ c: Choices) throws { lock.withLock { saved = c } }

    func savedTarget() -> String? { lock.withLock { target } }

    func look(_ form: CloudForm.Checked, stop: StopSignal) throws -> SetupFlow.Look {
        note("look")
        hold(stop)
        return try lookAnswer.get()
    }

    func adopt(_ form: CloudForm.Checked, code: CloudCode, look: SetupFlow.Look, stop: StopSignal) throws -> SetupFlow.Opened {
        note("adopt")
        lock.withLock { adoptedCode = code.raw }
        hold(stop)
        return try adoptAnswer.get()
    }

    func run(stop: StopSignal) -> Result<Choices.LastRun, Problem> {
        note("run")
        hold(stop)
        if stop.requested {
            var r = RunResult()
            r.stopped = true
            return .success(Choices.LastRun(r, atMs: 2, hiddenLeftOut: 0))
        }
        if case let .success(last) = runAnswer { lock.withLock { saved.lastRun = last } }
        return runAnswer
    }

    func recoveryCode() -> String? { nil }

    func forget() throws {
        note("forget")
        lock.withLock {
            target = nil
            saved.forgetDestination()
        }
    }

    /// Waits off the main actor until a held step has begun.
    func waitUntilStarted() async {
        while !lock.withLock({ started }) { try? await Task.sleep(for: .milliseconds(2)) }
    }
}
