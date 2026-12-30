import SwiftUI

/// Setup (sealed-bucket/spec/FORMAT.md section 6): the form, the consent sheet naming the exact host and bucket, then the recovery code of the backup that is there.
struct SetupView: View {
    @Bindable var model: SetupModel
    let onDone: () -> Void
    @FocusState private var focused: CloudField?
    @State private var showKey = false
    @State private var confirmForget = false

    var body: some View {
        Group {
            switch model.phase {
            case .form, .consent: form
            case let .looking(checked): working(Words.Setup.testing, checked)
            case let .code(checked, _): codeStep(checked, busy: false)
            case let .opening(checked, _): codeStep(checked, busy: true)
            case let .message(p): message(p)
            case .done: Color.clear.onAppear(perform: onDone)
            }
        }
        .pageTitle(Words.Setup.title)
        .sheet(isPresented: consentShown) { consent }
    }

    private var consentShown: Binding<Bool> {
        Binding(get: { if case .consent = model.phase { return true } else { return false } }, set: { if !$0, case .consent = model.phase { model.cancelConsent() } })
    }

    private var form: some View {
        Form {
            Section { PageHeader(title: Words.Setup.title) }
            Section {
                Text(Words.Setup.intro)
                Text(Words.Setup.joins).foregroundStyle(.secondary)
            }
            Section {
                field(.host, Words.Setup.endpoint, $model.form.host, hint: Words.Setup.endpointHint, keyboard: .URL)
                field(.region, Words.Setup.region, $model.form.region, hint: "", under: model.regionHint)
                field(.bucket, Words.Setup.bucket, $model.form.bucket, hint: "")
                field(.prefix, Words.Setup.folder, $model.form.prefix, hint: Words.Setup.folderHint)
            }
            Section {
                field(.keyId, Words.Setup.keyId, $model.form.keyId, hint: "")
                VStack(alignment: .leading, spacing: 4) {
                    Text(Words.Setup.appKey).font(.subheadline).foregroundStyle(.secondary)
                    HStack {
                        Group {
                            if showKey {
                                TextField(Words.Setup.appKey, text: $model.form.appKey, prompt: Text(""))
                            } else {
                                SecureField(Words.Setup.appKey, text: $model.form.appKey, prompt: Text(""))
                            }
                        }
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($focused, equals: .appKey)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("setup-app-key-field")
                        Button(showKey ? Words.Setup.hide : Words.Setup.show) { showKey.toggle() }
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityIdentifier("setup-app-key-show-btn")
                    }
                    problem(.appKey)
                }
            }
            Section {
                Button(Words.Setup.test) { model.test() }
                    .buttonStyle(PrimaryButtonStyle())
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                    .accessibilityIdentifier("setup-test-btn")
            }
        }
        .onChange(of: model.focus) { _, f in focused = f }
    }

    private func field(_ f: CloudField, _ label: String, _ text: Binding<String>, hint: String, under: String? = nil, keyboard: UIKeyboardType = .asciiCapable) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.subheadline).foregroundStyle(.secondary)
            TextField(label, text: text, prompt: Text(hint))
                .keyboardType(keyboard)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($focused, equals: f)
                .frame(minHeight: 44)
                .accessibilityIdentifier("setup-\(f)-field")
            if let under { Text(under).font(.footnote).foregroundStyle(.secondary) }
            problem(f)
        }
    }

    @ViewBuilder private func problem(_ f: CloudField) -> some View {
        if let p = model.problems[f] {
            Label(p, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(Theme.danger).fixedSize(horizontal: false, vertical: true)
        }
    }

    private var consent: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if case let .consent(c) = model.phase {
                        Text(Words.Consent.title).font(.title2.bold())
                        Text(Words.Consent.body(host: c.address.host, bucket: c.address.bucket))
                    }
                    Button(Words.Consent.allow) { Task { await model.allow() } }
                        .buttonStyle(PrimaryButtonStyle())
                        .accessibilityIdentifier("setup-consent-allow-btn")
                    Button(Words.Consent.cancel, role: .cancel) { model.cancelConsent() }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .accessibilityIdentifier("setup-consent-cancel-btn")
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding()
            }
        }
        .presentationDetents([.large])
    }

    private func working(_ words: String, _ c: CloudForm.Checked) -> some View {
        VStack(spacing: 16) {
            ProgressView()
            Text(words).font(.headline)
            Text(Words.Backup.destination(bucket: c.address.bucket, folder: String(c.address.prefix.dropLast()), host: c.address.host)).foregroundStyle(.secondary)
            Button(Words.Consent.cancel) { model.back() }.frame(minHeight: 44).accessibilityIdentifier("setup-looking-cancel-btn")
        }
        .multilineTextAlignment(.center)
        .padding()
    }

    private func codeStep(_ c: CloudForm.Checked, busy: Bool) -> some View {
        Form {
            Section { PageHeader(title: Words.Setup.title) }
            Section {
                TitledText(title: Words.Setup.existingTitle, detail: Words.Setup.existingIntro)
                Text(Words.Backup.destination(bucket: c.address.bucket, folder: String(c.address.prefix.dropLast()), host: c.address.host)).font(.subheadline)
            }
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text(Words.Setup.codeField).font(.subheadline).foregroundStyle(.secondary)
                    TextField(Words.Setup.codeField, text: $model.code, axis: .vertical)
                        .font(.body.monospaced())
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .textContentType(.oneTimeCode)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("setup-code-field")
                    if let p = model.codeProblem {
                        Label(p, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(Theme.danger).fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            Section {
                DateRuleChoice(rule: $model.rule)
            } header: {
                Text(Words.DateRule.title)
            } footer: {
                if let p = model.ruleProblem {
                    Label(p, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(Theme.danger).fixedSize(horizontal: false, vertical: true)
                }
            }
            Section {
                if busy {
                    HStack { ProgressView(); Text(Words.Setup.testing) }.frame(minHeight: 44)
                } else {
                    Button(Words.Setup.continueButton) { Task { await model.continueWithCode() } }
                        .buttonStyle(PrimaryButtonStyle())
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                        .accessibilityIdentifier("setup-code-continue-btn")
                }
                Button(Words.Consent.cancel) { model.back() }.frame(minHeight: 44).accessibilityIdentifier("setup-code-cancel-btn")
            }
        }
    }

    private func message(_ p: Problem) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                PageHeader(title: Words.Setup.title)
                Text(p.title).font(.title2.bold())
                Text(p.body)
                Button(Words.Setup.back) { model.back() }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("setup-message-back-btn")
                if p == .anotherBucket {
                    Button(Words.Setup.forgetSaved, role: .destructive) { confirmForget = true }
                        .font(.headline)
                        .foregroundStyle(Theme.danger)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .accessibilityIdentifier("setup-forget-saved-btn")
                        .confirmationDialog(Words.Setup.forgetSavedConfirm, isPresented: $confirmForget, titleVisibility: .visible) {
                            Button(Words.Setup.forgetSaved, role: .destructive) { Task { await model.forgetSaved() } }
                            Button(Words.StopUsing.cancel, role: .cancel) {}
                        } message: {
                            Text(Words.Setup.forgetSavedBody)
                        }
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            .padding()
        }
    }
}
