/// One HTTPS request to a bucket, signed and complete: the transport sends it as it is.
public struct HTTPRequest: Sendable {
    public let method: String
    public let url: String
    public let headers: [(String, String)]
    public let body: [UInt8]?
    /// The most body bytes the caller reads: a transport keeps at most `limit + 1` of an answer, so one over the limit is seen as too large without being held.
    public let limit: Int

    public init(method: String, url: String, headers: [(String, String)], body: [UInt8]?, limit: Int) {
        self.method = method
        self.url = url
        self.headers = headers
        self.body = body
        self.limit = limit
    }
}

public struct HTTPResponse: Sendable {
    public let status: Int
    public let headers: [(String, String)]
    public let body: [UInt8]

    public init(status: Int, headers: [(String, String)], body: [UInt8]) {
        self.status = status
        self.headers = headers
        self.body = body
    }

    /// The first header of [name], matched without regard to ASCII case.
    public func header(_ name: String) -> String? {
        let want = name.lowercased()
        return headers.first { $0.0.lowercased() == want }?.1
    }
}

/**
 * Sends one request and answers it **without following a redirect** (a 3xx comes back as it is). The app's adapter is the only code that opens a connection
 * (docs/IOS_APP.md section 4.6). It throws [NetError] for a connection that fails, and [Stopped] when the run's Stop cut the request off.
 */
public protocol Transport: AnyObject {
    func send(_ request: HTTPRequest) throws -> HTTPResponse
}

/// Why a request got no answer to read, as the engine weighs it (`NetError.kt`).
public enum NetError: Error, Equatable, Sendable {
    /// Offline, a timeout, a reset, a certificate that is not trusted: the same request can work later.
    case unreachable
    /// The certificate is not valid at the phone's date (not yet, or no longer): asking again cannot help until the clock or the certificate is put right.
    case certificateDates
    /// The user has not allowed (or withdrew) this host and bucket: no connection was opened.
    case consentRequired
    /// A 3xx: never followed, so the signature cannot reach another host.
    case redirect(Int)
    /// A header the caller may not add (only `Content-Type`, `Range` and `x-amz-meta-*` are).
    case badHeader(String)

    public var retryable: Bool { self == .unreachable }
}

/// A Stop the user asked for (or the system's end of a background task) cut a request or a wait off: never counted against the bucket, never tried again.
public struct Stopped: Error, Equatable, Sendable {
    public init() {}
}

/// Times of the protocol, without a locale: an HTTP `Date` (RFC 1123) and an S3 `Initiated` (ISO 8601 in UTC).
enum HTTPDates {
    private static let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]

    /// Days since 1970-01-01 of a proleptic Gregorian date (H. Hinnant's `days_from_civil`).
    static func days(_ y: Int64, _ m: Int64, _ d: Int64) -> Int64 {
        let y = m <= 2 ? y - 1 : y
        let era = (y >= 0 ? y : y - 399) / 400
        let yoe = y - era * 400
        let doy = (153 * (m > 2 ? m - 3 : m + 9) + 2) / 5 + d - 1
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    private static func ms(_ y: Int64, _ mo: Int64, _ d: Int64, _ h: Int64, _ mi: Int64, _ s: Int64) -> Int64? {
        guard (1...12).contains(mo), (1...31).contains(d), (0...23).contains(h), (0...59).contains(mi), (0...60).contains(s) else { return nil }
        return ((days(y, mo, d) * 24 + h) * 60 + mi) * 60_000 + s * 1000
    }

    /// `Tue, 29 Dec 2026 10:30:00 GMT`.
    static func rfc1123(_ text: String) -> Int64? {
        let p = text.split(separator: " ")
        guard p.count == 6, p[5] == "GMT", let d = Int64(p[1]), let mo = months.firstIndex(of: String(p[2])), let y = Int64(p[3]) else { return nil }
        let t = p[4].split(separator: ":").compactMap { Int64($0) }
        guard t.count == 3 else { return nil }
        return ms(y, Int64(mo + 1), d, t[0], t[1], t[2])
    }

    /**
     * An HTTP-date of RFC 9110 (section 5.6.7), in any of its three forms: `Tue, 29 Dec 2026 10:30:00 GMT`, the obsolete RFC 850 `Tuesday, 29-Dec-26 10:30:00 GMT`
     * (a two-digit year more than 50 years after [nowYear] is the century before) and asctime `Tue Dec 29 10:30:00 2026`.
     */
    static func httpDate(_ text: String, nowYear: Int64) -> Int64? {
        if let ms = rfc1123(text) { return ms }
        let p = text.split(separator: " ")
        let clock = { (t: Substring) -> [Int64]? in
            let n = t.split(separator: ":", omittingEmptySubsequences: false).map { $0.count == 2 ? Int64($0) : nil }
            return n.count == 3 && !n.contains(nil) ? n.map { $0! } : nil
        }
        if p.count == 4, p[0].hasSuffix(","), p[3] == "GMT", let t = clock(p[2]) {
            let dmy = p[1].split(separator: "-", omittingEmptySubsequences: false)
            guard dmy.count == 3, dmy[2].count == 2, let d = Int64(dmy[0]), let mo = months.firstIndex(of: String(dmy[1])), let yy = Int64(dmy[2]) else { return nil }
            let y = 2000 + yy > nowYear + 50 ? 1900 + yy : 2000 + yy
            return ms(y, Int64(mo + 1), d, t[0], t[1], t[2])
        }
        if p.count == 5, !p[0].hasSuffix(","), let mo = months.firstIndex(of: String(p[1])), let d = Int64(p[2]), let t = clock(p[3]), p[4].count == 4, let y = Int64(p[4]) {
            return ms(y, Int64(mo + 1), d, t[0], t[1], t[2])
        }
        return nil
    }

    /// `2026-12-29T10:30:00.000Z` (the fraction is optional and not kept).
    static func iso8601(_ text: String) -> Int64? {
        let u = Array(text.utf8)
        guard u.count >= 20, u.last == UInt8(ascii: "Z"), u[4] == UInt8(ascii: "-"), u[7] == UInt8(ascii: "-"), u[10] == UInt8(ascii: "T") else { return nil }
        func n(_ a: Int, _ b: Int) -> Int64? { Int64(String(decoding: u[a..<b], as: UTF8.self)) }
        guard let y = n(0, 4), let mo = n(5, 7), let d = n(8, 10), let h = n(11, 13), let mi = n(14, 16), let s = n(17, 19) else { return nil }
        return ms(y, mo, d, h, mi, s)
    }
}
