import GalleryCore
import SwiftUI

/// The app's entry point. The screens are a later stage (docs/IOS_APP.md section 9); until then it shows its name.
@main
struct GalleryApp: App {
    var body: some Scene {
        WindowGroup {
            Text(AppInfo.name)
        }
    }
}
