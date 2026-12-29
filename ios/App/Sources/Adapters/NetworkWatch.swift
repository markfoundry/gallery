import Foundation
import Network

/// Whether the network is unmetered right now (`NWPath.isExpensive` false: usually Wi-Fi), for the one thing URLSession's rule cannot cover: an iCloud download
/// PhotoKit makes for an export. Unknown counts as metered.
final class NetworkWatch: @unchecked Sendable {
    private let monitor = NWPathMonitor()
    private let lock = NSLock()
    private var unmetered = false

    init() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            lock.withLock { unmetered = path.status == .satisfied && !path.isExpensive }
        }
        monitor.start(queue: DispatchQueue(label: "com.markfoundry.gallery.network"))
    }

    deinit { monitor.cancel() }

    var isUnmetered: Bool { lock.withLock { unmetered } }
}
