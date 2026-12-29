import SwiftUI

/// The Back up page: where the copies go, how the last run ended, Back up now and Stop, and when to back up.
struct BackupView: View {
    @Bindable var model: AppModel
    let openSettings: () -> Void
    @Environment(\.openURL) private var openURL

    /// "Skip files already backed up" stays hidden until duplicates by hash are built (`DEDUP.md`, W8).
    static let showsDuplicates = false

    var body: some View {
        Form {
            Section { PageHeader(title: Words.Backup.title) }
            Section {
                Text(model.destination).font(.subheadline).foregroundStyle(.secondary)
                status
            }
            Section {
                if model.running {
                    Button(model.stopping ? Words.Backup.stopping : Words.Backup.stop, role: .destructive) { model.stopRun() }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .disabled(model.stopping)
                        .accessibilityIdentifier("backup-stop-btn")
                } else {
                    Button(Words.Backup.now) { Task { await model.backUpNow() } }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(!model.canBackUp)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                        .accessibilityIdentifier("backup-now-btn")
                }
            } footer: {
                Text(Words.Backup.whileOpen)
            }
            Section {
                DateRuleChoice(rule: Binding(get: { model.choices.dateRule }, set: { r in model.update { $0.dateRule = r } }))
            } header: {
                Text(Words.DateRule.title)
            } footer: {
                if model.choices.dateRule == nil { Text(Words.DateRule.choose) }
            }
            Section(Words.Backup.rules) {
                SwitchRow(title: Words.Backup.wifiOnly, summary: Words.Backup.wifiOnlySummary, isOn: bind(\.wifiOnly))
                SwitchRow(title: Words.Backup.charging, summary: Words.Backup.chargingSummary, isOn: bind(\.chargingOnly))
                if Self.showsDuplicates {
                    SwitchRow(title: Words.Backup.duplicates, summary: Words.Backup.duplicatesSummary, isOn: .constant(false))
                }
            }
        }
        .pageTitle(Words.Backup.title)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button(action: openSettings) { Label(Words.Settings.title, systemImage: "gearshape") }
                    .frame(minWidth: 44, minHeight: 44)
                    .accessibilityIdentifier("backup-settings-btn")
            }
        }
    }

    @ViewBuilder private var status: some View {
        switch model.access {
        case .notAsked:
            TitledText(title: Words.Access.askTitle, detail: Words.Access.askBody)
            Button(Words.Access.askButton) { Task { await model.requestAccess() } }.frame(minHeight: 44).accessibilityIdentifier("backup-access-btn")
        case .limited:
            TitledText(title: Words.Access.limited, detail: Words.Access.limitedBody)
            settingsLink
        case .denied:
            TitledText(title: Words.Access.denied, detail: Words.Access.deniedBody)
            settingsLink
        case .full:
            if model.running {
                HStack(spacing: 12) {
                    ProgressView()
                    Text(model.stopping ? Words.Backup.stopping : Words.Backup.running).font(.headline)
                }
                .frame(minHeight: 44)
                .accessibilityElement(children: .combine)
            } else if let p = model.problem {
                TitledText(title: p.title, detail: p.body, titleColor: Theme.danger)
            } else if let w = model.lastWords, let at = model.choices.lastRun?.atMs {
                VStack(alignment: .leading, spacing: 6) {
                    Text(w.title).font(.headline).foregroundStyle(w.isProblem ? Theme.danger : .primary)
                    Text(Words.Backup.lastRun(at)).font(.subheadline).foregroundStyle(.secondary)
                    ForEach(w.lines, id: \.self) { Text($0).font(.subheadline) }
                }
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityElement(children: .combine)
            } else {
                Text(Words.Backup.never).font(.headline)
            }
            if model.libraryChanged, !model.running { Text(Words.Backup.libraryChanged).font(.subheadline) }
        }
    }

    private var settingsLink: some View {
        Button(Words.Access.openSettings) {
            if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
        }
        .frame(minHeight: 44)
        .accessibilityIdentifier("backup-open-settings-btn")
    }

    private func bind(_ key: WritableKeyPath<Choices, Bool>) -> Binding<Bool> {
        Binding(get: { model.choices[keyPath: key] }, set: { v in model.update { $0[keyPath: key] = v } })
    }
}
