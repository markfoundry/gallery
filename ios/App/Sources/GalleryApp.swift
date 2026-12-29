import GalleryCore
import SwiftUI
import UIKit

/// The app's entry point: the live pieces put together once. Nothing here asks the user anything at launch (photos and notifications are asked on a button).
@main
struct GalleryApp: App {
    @State private var live = Live.make()

    var body: some Scene {
        WindowGroup {
            Group {
                #if DEBUG
                if let sample = Samples.screenFromLaunchArguments() {
                    sample
                } else {
                    root
                }
                #else
                root
                #endif
            }
            .tint(Theme.accent)
        }
    }

    @ViewBuilder private var root: some View {
        if let live {
            RootView(app: live.app) { SetupModel(work: live.work, form: $0) }
                .task { await live.launched() }
        } else {
            Text(Words.filesFailed).padding()
        }
    }
}

/// The live app: the service over the real adapters, the page's model, and the library watcher once full access is given.
@MainActor
final class Live {
    let work: BackupService
    let app: AppModel
    private var watcher: PhotoLibraryWatcher?

    private init(work: BackupService, app: AppModel) {
        self.work = work
        self.app = app
    }

    static func make() -> Live? {
        AppLog.takeTheCoresLog()
        guard let work = try? BackupService.standard(network: NetworkWatch()) else { return nil }
        let app = AppModel(work: work, access: PhotoAccess.current(), askAccess: { await PhotoAccess.request() }, reminder: SigningReminder(notifications: SystemNotifications()),
                           signingExpiry: SigningStatus.expiry()) { UIApplication.shared.isIdleTimerDisabled = $0 }
        return Live(work: work, app: app)
    }

    func launched() async {
        await app.launched()
        watchWhenAllowed()
        // Access can change while the app is away (Settings): the watcher starts once it is full.
        for await _ in NotificationCenter.default.notifications(named: UIApplication.didBecomeActiveNotification) { watchWhenAllowed() }
    }

    private func watchWhenAllowed() {
        guard watcher == nil, PhotoAccess.current() == .full else { return }
        let app = app
        watcher = PhotoLibraryWatcher { Task { @MainActor in app.libraryDidChange() } }
    }
}
