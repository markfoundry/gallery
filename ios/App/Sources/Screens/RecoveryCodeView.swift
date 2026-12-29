import LocalAuthentication
import SwiftUI

/// "Show the recovery code" (docs/IOS_APP.md section 5): only after the device's own check (Face ID, Touch ID or the passcode), never copied by the app, and
/// covered again as soon as the app leaves the front (so the app switcher's picture does not show it: unconfirmed, needs the real phone).
struct RecoveryCodeView: View {
    let model: AppModel
    @State var code: String?
    @State private var note: String?
    @Environment(\.scenePhase) private var phase

    var body: some View {
        Form {
            Section { PageHeader(title: Words.RecoveryCode.title) }
            Section {
                Text(Words.RecoveryCode.note).fixedSize(horizontal: false, vertical: true)
            }
            Section {
                if let code, phase == .active {
                    CodeGroups(code: code)
                } else {
                    Button(Words.RecoveryCode.show) { Task { await reveal() } }
                        .buttonStyle(PrimaryButtonStyle())
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                        .accessibilityIdentifier("recovery-code-show-btn")
                }
                if let note { Text(note).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            }
        }
        .pageTitle(Words.RecoveryCode.title)
        .onChange(of: phase) { _, p in if p != .active { code = nil } }
        .onDisappear { code = nil }
    }

    private func reveal() async {
        let context = LAContext()
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            note = Words.RecoveryCode.needsLock
            return
        }
        do {
            guard try await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: Words.RecoveryCode.reason) else { return }
            note = nil
            code = model.recoveryCode()
        } catch {
            note = Words.RecoveryCode.failed
        }
    }
}

/// The code in its groups of four, on as few lines as fit: all on one, two groups to a line, or one, so a line never starts with a dash. Read aloud a
/// character at a time, with a pause between groups.
private struct CodeGroups: View {
    let code: String

    var body: some View {
        let groups = code.split(separator: "-").map(String.init)
        ViewThatFits(in: .horizontal) {
            lines(groups, per: groups.count)
            lines(groups, per: 2)
            lines(groups, per: 1)
        }
        .font(.title3.monospaced())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(code.map { $0 == "-" ? "," : String($0) }.joined(separator: " "))
    }

    private func lines(_ groups: [String], per n: Int) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(Array(stride(from: 0, to: groups.count, by: n)), id: \.self) { i in
                Text(groups[i..<min(i + n, groups.count)].joined(separator: "-")).fixedSize()
            }
        }
    }
}
