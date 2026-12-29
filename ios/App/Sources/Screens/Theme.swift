import SwiftUI
import UIKit

/// Persimmon, the app's accent: #CC4A1E in light; in dark the Android app's own dark tone of it (#FFB599), since #CC4A1E on a dark row is under 4.5:1.
enum Theme {
    static let accent = Color(UIColor { $0.userInterfaceStyle == .dark ? rgb(0xFFB599) : rgb(0xCC4A1E) })
    /// Text on the accent: white on #CC4A1E (4.6:1), a dark brown on #FFB599 (9.5:1).
    static let onAccent = Color(UIColor { $0.userInterfaceStyle == .dark ? rgb(0x3D1300) : .white })
    /// Problems and the row that removes something: the system red is 3.6:1 on white, so the Android app's error tones are used (#B3193A, #FFB0C4).
    static let danger = Color(UIColor { $0.userInterfaceStyle == .dark ? rgb(0xFFB0C4) : rgb(0xB3193A) })

    private static func rgb(_ v: Int) -> UIColor {
        UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255, blue: CGFloat(v & 0xFF) / 255, alpha: 1)
    }
}

/// The one filled button of a page: full width, at least 44 points high, its label wrapping at the largest text sizes.
struct PrimaryButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .multilineTextAlignment(.center)
            .foregroundStyle(Theme.onAccent)
            .frame(maxWidth: .infinity, minHeight: 44)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(Theme.accent.opacity(enabled ? (configuration.isPressed ? 0.8 : 1) : 0.4), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

/// A title and its explanation, wrapping freely.
struct TitledText: View {
    let title: String
    let detail: String?
    /// Red for a row that removes something; the detail stays grey so it keeps its contrast.
    var titleColor: Color = .primary

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.headline).foregroundStyle(titleColor)
            if let detail { Text(detail).font(.subheadline).foregroundStyle(.secondary) }
        }
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .combine)
    }
}

/// A switch with the summary under its title.
struct SwitchRow: View {
    let title: String
    let summary: String
    @Binding var isOn: Bool

    var body: some View {
        Toggle(isOn: $isOn) { TitledText(title: title, detail: summary) }
            .tint(Theme.accent)
            .frame(minHeight: 44)
    }
}

/// At the accessibility text sizes a page's name would be cut short in the navigation bar, so there it wraps at the top of the page instead.
struct PageHeader: View {
    let title: String
    @Environment(\.dynamicTypeSize) private var size

    var body: some View {
        if size.isAccessibilitySize {
            Text(title)
                .font(.largeTitle.bold())
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets())
        }
    }
}

private struct PageTitle: ViewModifier {
    let title: String
    @Environment(\.dynamicTypeSize) private var size

    func body(content: Content) -> some View {
        content
            .navigationTitle(size.isAccessibilitySize ? "" : title)
            .navigationBarTitleDisplayMode(size.isAccessibilitySize ? .inline : .large)
    }
}

extension View {
    /// The page's name: in the bar, or wrapping in a `PageHeader` at the accessibility text sizes.
    func pageTitle(_ title: String) -> some View { modifier(PageTitle(title: title)) }
}
