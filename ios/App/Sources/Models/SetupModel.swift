import Foundation
import GalleryCore
import Observation

/// The setup screen's state and steps (sealed-bucket/spec/FORMAT.md section 6): the form, the consent sheet before any request, the look at the folder, the recovery code.
@MainActor @Observable
final class SetupModel {
    enum Phase: Equatable {
        case form
        case consent(CloudForm.Checked)
        case looking(CloudForm.Checked)
        case code(CloudForm.Checked, SetupFlow.Look)
        case opening(CloudForm.Checked, SetupFlow.Look)
        case message(Problem)
        case done
    }

    var form = CloudForm()
    var problems: [CloudField: String] = [:]
    var phase: Phase = .form
    var code = ""
    var codeProblem: String?
    /// What to back up, asked on the code step: nil until the user chooses (no date is chosen for them).
    var rule: Choices.DateRule?
    var ruleProblem: String?
    /// The field to scroll to and focus after Test connection found a problem.
    var focus: CloudField?
    private let work: BackupWork
    private var stop = StopSignal()

    init(work: BackupWork, form: CloudForm = CloudForm()) {
        self.work = work
        self.form = form
    }

    /// The line under Region: where an empty field gets its value.
    var regionHint: String {
        let host = try? CloudForm.host(form.host).get()
        return Words.Setup.regionHint(host.flatMap(CloudForm.regionIn))
    }

    /// Test connection: the form is checked here, and the consent sheet is shown; nothing is sent yet.
    func test() {
        switch form.check() {
        case let .problems(p):
            problems = p
            focus = CloudForm.firstProblem(p)
        case let .ok(checked):
            problems = [:]
            phase = .consent(checked)
        }
    }

    func cancelConsent() { phase = .form }

    /// "Allow and test": the first requests, a look at the folder.
    func allow() async {
        guard case let .consent(checked) = phase else { return }
        phase = .looking(checked)
        stop = StopSignal()
        let (work, stop) = (work, stop)
        let result = await Task.detached { Result { try work.look(checked, stop: stop) } }.value
        guard case .looking = phase else { return }
        switch result {
        case .success(.existing), .success(.partial):
            code = ""
            codeProblem = nil
            phase = .code(checked, try! result.get())
        case .success(.empty): phase = .message(Problem(Words.Setup.emptyTitle, Words.Setup.emptyBody))
        case .success(.notOurs): phase = .message(Problem(Words.Setup.notEmptyTitle, Words.Setup.notEmptyBody))
        case .success(.newer): phase = .message(Problem(Words.newerFormat))
        case let .failure(e): phase = e is Stopped ? .form : .message(Problem.of(e))
        }
    }

    /// Continue: the typed code, with the forgiving rules (`CloudCode.normalize`), and what to back up; then the key object.
    func continueWithCode() async {
        guard case let .code(checked, look) = phase else { return }
        let parsed = CloudCode.parse(code)
        codeProblem = Words.Code.problem(parsed)
        ruleProblem = rule == nil ? Words.DateRule.choose : nil
        guard case let .ok(raw) = parsed, let rule else { return }
        phase = .opening(checked, look)
        stop = StopSignal()
        let (work, stop) = (work, stop)
        let result = await Task.detached { () -> Result<Adopted, Error> in
            let typed = CloudCode(raw: raw)
            defer { typed.wipe() }
            return Result { try work.adopt(checked, code: typed, look: look, rule: rule, stop: stop) }
        }.value
        guard case .opening = phase else { return }
        switch result {
        case .success(.ok):
            code = ""
            phase = .done
        case .success(.wrongCode):
            codeProblem = Words.Code.notThisBackup
            phase = .code(checked, look)
        case .success(.emptyKey): phase = .message(Problem(Words.Code.emptyKeyTitle, Words.Code.emptyKeyBody))
        case .success(.keyMissing): phase = .message(Problem(Words.Code.keyMissingTitle, Words.Code.keyMissingBody))
        case let .failure(e): phase = e is Stopped ? .code(checked, look) : .message(Problem.of(e))
        }
    }

    /// "Forget the saved key", offered when another place's key and code are kept (with `choices.json` gone, Stop using is out of reach): the same steps as
    /// Stop using, after the user confirmed.
    func forgetSaved() async {
        guard case .message(.anotherBucket) = phase else { return }
        let work = work
        let result = await Task.detached { Result { try work.forget() } }.value
        switch result {
        case let .success(f): phase = .message(Problem(Words.StopUsing.doneTitle, Words.StopUsing.outcome(f)))
        case .failure: phase = .message(Problem(Words.StopUsing.title, Words.StopUsing.couldNot))
        }
    }

    /// Back ends the step that is running: its requests look at the stop, and nothing is kept.
    func back() {
        stop.request()
        switch phase {
        case let .opening(checked, look): phase = .code(checked, look)
        default: phase = .form
        }
    }
}
