/// What a bucket said when it did not say 2xx: its status and S3 error code (and message), and its `Date` when it gave one. Nothing of it is logged.
public struct S3Error: Error, Equatable, Sendable {
    public let status: Int
    public let code: String?
    public let detail: String
    public let serverDateMs: Int64?

    public init(status: Int, code: String?, detail: String = "", serverDateMs: Int64? = nil) {
        self.status = status
        self.code = code
        self.detail = detail
        self.serverDateMs = serverDateMs
    }

    /// Trying the same request again later can help.
    public var retryable: Bool { status == 408 || status == 429 || ((500...599).contains(status) && status != 501 && status != 505) }

    /// A refusal of the request itself (4xx, not a time-out or a rate limit): the id is gone, or this key may not do it.
    public var refused: Bool { (400...499).contains(status) && status != 408 && status != 429 }
}

/// Why a bucket destination cannot be used, as the page words it (`CloudWhy`, `CloudFailures.kt`).
public enum CloudWhy: String, Sendable {
    case wrongKey, noBucket, noConnection, notAllowed, full, wrongEndpoint, clock, badRepository, unverifiableEtag
}

/// The run ends, and the page names why.
public struct CloudFailure: Error, Equatable, Sendable {
    public let why: CloudWhy

    public init(_ why: CloudWhy) { self.why = why }
}

/// Turns what a bucket or the network said into the engine's failure classes (`CloudErrors`, `CloudFailures.kt`). Pure, so every mapping is tested.
public enum CloudErrors {
    static let keyCodes: Set = ["InvalidAccessKeyId", "SignatureDoesNotMatch", "AccessDenied", "InvalidToken", "ExpiredToken", "InvalidSecurity", "Unauthorized", "unauthorized", "bad_auth_token"]
    static let endpointCodes: Set = ["AuthorizationHeaderMalformed", "PermanentRedirect", "InvalidRegionName", "IllegalLocationConstraintException", "AuthorizationQueryParametersError"]
    static let fullCodes: Set = ["QuotaExceeded", "StorageLimitExceeded", "UsageCapExceeded", "cap_exceeded", "InsufficientStorage", "MaxStorageExceeded"]

    /// [e] as the engine weighs it: a [CloudFailure] that ends the run, a [Stopped], or [e] itself (this one file failed).
    public static func classify(_ e: Error) -> Error {
        switch e {
        case is Stopped, is CloudFailure: return e
        case let s as S3Error: return fromS3(s)
        case NetError.consentRequired: return CloudFailure(.notAllowed)
        case NetError.certificateDates: return CloudFailure(.clock)
        case NetError.redirect, NetError.badHeader: return CloudFailure(.wrongEndpoint)
        default: return e
        }
    }

    private static func fromS3(_ e: S3Error) -> Error {
        let code = e.code ?? ""
        if e.status == 507 || fullCodes.contains(code) || (e.status == 403 && looksFull(e.detail)) { return CloudFailure(.full) }
        if e.status == 404 && code == "NoSuchBucket" { return CloudFailure(.noBucket) }
        if code == "RequestTimeTooSkewed" || code == "RequestExpired" { return CloudFailure(.clock) }
        if endpointCodes.contains(code) || (300...399).contains(e.status) { return CloudFailure(.wrongEndpoint) }
        if e.status == 401 || (e.status == 403 && (e.code == nil || keyCodes.contains(code))) { return CloudFailure(.wrongKey) }
        return e
    }

    private static func looksFull(_ detail: String) -> Bool {
        let d = detail.lowercased()
        return ["cap exceeded", "usage cap", "quota", "storage limit", "not enough space"].contains { d.contains($0) }
    }

    /// A failure a server or the network could clear up by itself: it counts toward "this bucket cannot be reached".
    public static func isTransient(_ e: Error) -> Bool {
        if let n = e as? NetError { return n.retryable }
        if let s = e as? S3Error { return s.retryable }
        return false
    }

    /// Whether [e] ends the run whatever is being done: a Stop, or a failure of the destination.
    static func endsTheRun(_ e: Error) -> Error? {
        let c = classify(e)
        return c is CloudFailure || c is Stopped ? c : nil
    }
}
