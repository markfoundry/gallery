import SwiftUI

/// The signing page (docs/IOS_APP.md section 6): when this build stops opening, the reminder, and what to do each week.
struct SigningView: View {
    @Bindable var model: AppModel

    var body: some View {
        Form {
            Section { PageHeader(title: Words.Signing.title) }
            if let expiry = model.signingExpiry {
                Section {
                    TitledText(title: Words.Signing.endsOn(expiry), detail: Words.Signing.summary)
                    Toggle(isOn: Binding(get: { model.choices.reminderOn }, set: { on in Task { await model.setReminder(on) } })) {
                        TitledText(title: Words.Signing.reminder, detail: Words.Signing.reminderSummary)
                    }
                    .tint(Theme.accent)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("signing-reminder-toggle")
                    if model.reminderRefused { Text(Words.Signing.reminderRefused).font(.footnote).foregroundStyle(Theme.danger).fixedSize(horizontal: false, vertical: true) }
                }
            }
            Section(Words.Signing.weekly) {
                ForEach(Array(Words.Signing.steps.enumerated()), id: \.offset) { i, step in
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text("\(i + 1).").font(.body.monospacedDigit()).foregroundStyle(.secondary)
                        Text(step).fixedSize(horizontal: false, vertical: true)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        .pageTitle(Words.Signing.title)
    }
}
