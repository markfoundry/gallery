import SwiftUI

/// Stop using this bucket: what is removed from this iPhone, named, and that nothing in the bucket is.
struct StopUsingView: View {
    let model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var busy = false
    @State private var failed = false
    @State var outcome: Forgotten?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if let outcome { done(outcome) } else { ask }
            }
            .padding()
        }
        .pageTitle(outcome == nil ? Words.StopUsing.title : Words.StopUsing.doneTitle)
        // Left by Back instead of Done: the pages behind must not keep (and save again) the place just forgotten.
        .onDisappear { if outcome != nil { model.reload() } }
    }

    /// The words of what was done, read before the app goes back to setup.
    @ViewBuilder private func done(_ f: Forgotten) -> some View {
        PageHeader(title: Words.StopUsing.doneTitle)
        Text(Words.StopUsing.outcome(f)).fixedSize(horizontal: false, vertical: true)
        Button(Words.StopUsing.done) { model.reload() }
            .buttonStyle(PrimaryButtonStyle())
            .accessibilityIdentifier("stop-using-done-btn")
    }

    @ViewBuilder private var ask: some View {
        PageHeader(title: Words.StopUsing.title)
        Text(Words.StopUsing.body(model.destination)).fixedSize(horizontal: false, vertical: true)
        if failed { Text(Words.StopUsing.couldNot).foregroundStyle(Theme.danger).fixedSize(horizontal: false, vertical: true) }
        Button(role: .destructive) {
            busy = true
            Task {
                outcome = await model.forget()
                failed = outcome == nil
                busy = false
            }
        } label: {
            Text(Words.StopUsing.confirm).font(.headline).frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
        .tint(Theme.danger)
        .disabled(busy)
        .accessibilityIdentifier("stop-using-confirm-btn")
        Button(Words.StopUsing.cancel) { dismiss() }
            .frame(maxWidth: .infinity, minHeight: 44)
            .accessibilityIdentifier("stop-using-cancel-btn")
    }
}
