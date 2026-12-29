import Foundation

/// The core's only way to log: the app points [sink] at its own log. A message names what happened and counts only: never an error's text, a name, a path, a key
/// or an id.
public enum Log {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var current: @Sendable (String) -> Void = { _ in }

    public static var sink: @Sendable (String) -> Void {
        get { lock.withLock { current } }
        set { lock.withLock { current = newValue } }
    }

    static func warn(_ message: String) { sink(message) }
}
