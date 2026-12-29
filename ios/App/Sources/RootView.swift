import SwiftUI

/// Setup until a destination is kept, then the Back up page with Settings behind it.
struct RootView: View {
    enum Route: Hashable { case settings, change }

    let app: AppModel
    let makeSetup: (CloudForm) -> SetupModel
    @State private var path = NavigationPath()
    @State private var setup: SetupModel
    @State private var change: SetupModel?
    @Environment(\.scenePhase) private var scenePhase

    init(app: AppModel, makeSetup: @escaping (CloudForm) -> SetupModel) {
        self.app = app
        self.makeSetup = makeSetup
        _setup = State(initialValue: makeSetup(CloudForm()))
    }

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if app.hasDestination {
                    BackupView(model: app) { path.append(Route.settings) }
                } else {
                    SetupView(model: setup) { finishSetup() }
                }
            }
            .navigationDestination(for: Route.self) { route in
                switch route {
                case .settings:
                    SettingsView(model: app) {
                        change = makeSetup(currentForm)
                        path.append(Route.change)
                    }
                case .change:
                    if let change { SetupView(model: change) { finishSetup() } }
                }
            }
        }
        .onChange(of: app.hasDestination) { _, _ in path = NavigationPath() }
        .onChange(of: scenePhase) { _, p in if p == .active { app.accessChanged(PhotoAccess.current()) } }
    }

    /// "Change" starts from the place in use: new keys for it are taken, another place is refused until Stop using.
    private var currentForm: CloudForm {
        CloudForm(host: app.choices.host, region: app.choices.region, bucket: app.choices.bucket, prefix: String(app.choices.prefix.dropLast()))
    }

    private func finishSetup() {
        setup = makeSetup(CloudForm())
        change = nil
        app.reload()
        path = NavigationPath()
    }
}
