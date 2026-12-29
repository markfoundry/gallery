import GalleryCore
import os

/// The app's one way to log (the Android app's `log.Log`), and where the core's `Log` goes: a fixed message and counts, never a name, path, key, id, address or
/// an error's text.
enum AppLog {
    private static let logger = Logger(subsystem: "com.markfoundry.gallery", category: "app")

    static func info(_ message: StaticString, _ counts: Int...) {
        let text = "\(message)" + (counts.isEmpty ? "" : " " + counts.map(String.init).joined(separator: " "))
        logger.info("\(text, privacy: .public)")
    }

    /// Points the core's log here; its messages follow the same rule.
    static func takeTheCoresLog() {
        Log.sink = { logger.info("\($0, privacy: .public)") }
    }
}
