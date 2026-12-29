import SwiftUI

/// What to back up (O9), in setup and on the Back up page: everything, or items added from a day the user picks and sees. Nothing is chosen for them.
struct DateRuleChoice: View {
    @Binding var rule: Choices.DateRule?

    var body: some View {
        option(Words.DateRule.everything, Words.DateRule.everythingSummary, selected: rule == .everything, id: "date-rule-everything-btn") { rule = .everything }
        option(Words.DateRule.from, Words.DateRule.fromSummary, selected: from != nil, id: "date-rule-from-btn") {
            if from == nil { rule = .addedFrom(Self.startOfDay(Date())) }
        }
        if let from {
            DatePicker(Words.DateRule.day, selection: Binding(get: { from }, set: { rule = .addedFrom(Self.startOfDay($0)) }), in: ...Date(), displayedComponents: .date)
                .frame(minHeight: 44)
                .accessibilityIdentifier("date-rule-day-picker")
        }
    }

    private var from: Date? {
        if case let .addedFrom(ms) = rule { return Date(timeIntervalSince1970: Double(ms) / 1000) }
        return nil
    }

    /// The start of the day in the iPhone's own calendar: the day the user sees is the day the rule uses.
    static func startOfDay(_ d: Date) -> Int64 { Int64(Calendar.current.startOfDay(for: d).timeIntervalSince1970 * 1000) }

    private func option(_ title: String, _ detail: String, selected: Bool, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                TitledText(title: title, detail: detail)
                Spacer(minLength: 0)
                Image(systemName: "checkmark").foregroundStyle(Theme.accent).opacity(selected ? 1 : 0).accessibilityHidden(true)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier(id)
    }
}
