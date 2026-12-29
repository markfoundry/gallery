import SwiftUI

/// Settings (docs/IOS_APP.md section 7): the destination, the switches that are not on the Back up page, signing, the recovery code, privacy and Stop using.
struct SettingsView: View {
    @Bindable var model: AppModel
    let change: () -> Void

    var body: some View {
        Form {
            Section { PageHeader(title: Words.Settings.title) }
            Section(Words.Settings.destination) {
                Text(model.destination).fixedSize(horizontal: false, vertical: true)
                Button(Words.Settings.change, action: change).frame(minHeight: 44).accessibilityIdentifier("settings-destination-change-btn")
            }
            Section {
                SwitchRow(title: Words.Settings.keepScreenOn, summary: Words.Settings.keepScreenOnSummary, isOn: bind(\.keepScreenOn))
                SwitchRow(title: Words.Settings.iCloud, summary: Words.Settings.iCloudSummary(model.choices.lastRun?.notOnThisPhone ?? 0), isOn: bind(\.iCloudOriginals))
                SwitchRow(title: Words.Settings.hidden, summary: Words.Settings.hiddenSummary(on: model.choices.includeHidden, model.choices.lastRun?.hiddenLeftOut ?? 0),
                          isOn: bind(\.includeHidden))
            }
            Section {
                if let expiry = model.signingExpiry {
                    NavigationLink { SigningView(model: model) } label: { TitledText(title: Words.Signing.endsOn(expiry), detail: Words.Signing.summary) }
                        .accessibilityIdentifier("settings-signing-link")
                }
                NavigationLink { RecoveryCodeView(model: model) } label: { TitledText(title: Words.Settings.showCode, detail: Words.Settings.showCodeSummary) }
                    .accessibilityIdentifier("settings-recovery-code-link")
                NavigationLink { PrivacyView() } label: { Text(Words.Settings.privacy).frame(minHeight: 44) }
                    .accessibilityIdentifier("settings-privacy-link")
            }
            Section {
                NavigationLink { StopUsingView(model: model) } label: {
                    TitledText(title: Words.Settings.forget, detail: Words.Settings.forgetSummary, titleColor: Theme.danger)
                }
                .accessibilityIdentifier("settings-stop-using-link")
            }
        }
        .pageTitle(Words.Settings.title)
    }

    private func bind(_ key: WritableKeyPath<Choices, Bool>) -> Binding<Bool> {
        Binding(get: { model.choices[keyPath: key] }, set: { v in model.update { $0[keyPath: key] = v } })
    }
}
