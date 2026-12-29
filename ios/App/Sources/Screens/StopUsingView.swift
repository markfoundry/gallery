import SwiftUI

/// Stop using this bucket: what is removed from this iPhone, named, and that nothing in the bucket is.
struct StopUsingView: View {
    let model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var busy = false
    @State private var failed = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                PageHeader(title: Words.StopUsing.title)
                Text(Words.StopUsing.body(model.destination)).fixedSize(horizontal: false, vertical: true)
                if failed { Text(Words.StopUsing.couldNot).foregroundStyle(Theme.danger).fixedSize(horizontal: false, vertical: true) }
                Button(role: .destructive) {
                    busy = true
                    Task {
                        failed = !(await model.forget())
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
            .padding()
        }
        .pageTitle(Words.StopUsing.title)
    }
}
