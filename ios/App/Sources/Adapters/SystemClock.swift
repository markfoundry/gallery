import Foundation
import GalleryCore

/// The phone's own clock, in milliseconds since 1970.
final class SystemClock: Clock {
    func nowMs() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded(.down)) }
}
