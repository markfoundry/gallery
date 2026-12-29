import SwiftUI

/// The privacy statement (`PRIVACY.md`, the cloud backup parts that are true on the iPhone).
struct PrivacyView: View {
    var body: some View {
        Form {
            Section { PageHeader(title: Words.Privacy.title) }
            Section { ForEach(Words.Privacy.short, id: \.self) { Text($0).fixedSize(horizontal: false, vertical: true) } }
            Section(Words.Privacy.sentTitle) { Text(Words.Privacy.sent).fixedSize(horizontal: false, vertical: true) }
            Section(Words.Privacy.connectsTitle) { Text(Words.Privacy.connects).fixedSize(horizontal: false, vertical: true) }
            Section(Words.Privacy.keptTitle) { Text(Words.Privacy.kept).fixedSize(horizontal: false, vertical: true) }
            Section(Words.Privacy.photosTitle) { Text(Words.Privacy.photos).fixedSize(horizontal: false, vertical: true) }
        }
        .pageTitle(Words.Privacy.title)
    }
}
