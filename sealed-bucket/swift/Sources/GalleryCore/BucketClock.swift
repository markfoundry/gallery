import Darwin
import Foundation

/**
 * The bucket clock (spec/CLOUD_DELETE.md section 2.1): the `Date` of the latest response from this bucket in this process, plus the time since that response
 * on a clock that keeps counting while the device sleeps (`mach_continuous_time`; `mach_absolute_time` and `ProcessInfo.systemUptime` stop in sleep). A response
 * without a valid `Date` leaves it as it was. Nil until one has been seen: a write timed by it then writes nothing.
 */
public final class BucketClock: @unchecked Sendable {
    private let elapsedMs: () -> Int64
    private let lock = NSLock()
    private var seen: (dateMs: Int64, elapsedMs: Int64)?

    public init(elapsedMs: @escaping () -> Int64 = BucketClock.continuousMs) {
        self.elapsedMs = elapsedMs
    }

    /// A response's `Date` header, nil when it had none. Any of the three HTTP-date forms of RFC 9110 is valid.
    public func saw(date: String?) {
        let year = Int64(Calendar(identifier: .gregorian).component(.year, from: Date()))
        guard let ms = date.flatMap({ HTTPDates.httpDate($0.trimmingCharacters(in: .whitespaces), nowYear: year) }) else { return }
        let at = elapsedMs()
        lock.withLock { seen = (ms, at) }
    }

    public var nowMs: Int64? {
        let at = elapsedMs()
        return lock.withLock { seen.map { $0.dateMs &+ (at - $0.elapsedMs) } }
    }

    /// Milliseconds since an arbitrary start, counted through sleep.
    public static func continuousMs() -> Int64 {
        var base = mach_timebase_info_data_t()
        mach_timebase_info(&base)
        return Int64(mach_continuous_time() * UInt64(base.numer) / UInt64(base.denom) / 1_000_000)
    }
}
