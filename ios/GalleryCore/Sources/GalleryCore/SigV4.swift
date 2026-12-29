/// The key id and application key of a bucket. Never printed: its description and its mirror say nothing (`dump` shows no field).
public struct BucketCredentials: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public let keyId: String
    let appKey: String

    public init(keyId: String, appKey: String) {
        self.keyId = keyId
        self.appKey = appKey
    }

    public var description: String { "BucketCredentials(hidden)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: [:]) }
}

/**
 * AWS Signature Version 4 for S3 (`SigV4.kt`): the header form for every request, and the query form (a presigned address) for a share link. A pure function of
 * the request and the time, so it does not depend on how a bucket is addressed; path style and the payload hash are the caller's.
 */
public enum SigV4 {
    static let algorithm = "AWS4-HMAC-SHA256"
    public static let emptySha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    public static let unsignedPayload = "UNSIGNED-PAYLOAD"
    /// A presigned address lives at most 7 days.
    public static let maxExpiresSeconds: Int64 = 7 * 24 * 3600

    /// The headers to add (`x-amz-date`, `x-amz-content-sha256`, `Authorization`), with the signed names and the signature for the tests.
    public struct Signed {
        public let headers: [(String, String)]
        public let signedHeaders: String
        public let signature: String
    }

    /**
     * Signs a request. [headers] are the ones sent besides the three this adds: `host` is required, names are signed in lower case, and of two with one name
     * the later wins. [path] is the raw path starting with `/`, [query] the raw pairs, [amzDate] `yyyyMMddTHHmmssZ`.
     */
    public static func sign(
        _ credentials: BucketCredentials, region: String, method: String, path: String, query: [(String, String)], headers: [(String, String)], payloadSha256: String,
        amzDate: String, service: String = "s3"
    ) -> Signed {
        var all: [String: String] = [:]
        for (k, v) in headers { all[asciiLower(k)] = v }
        precondition(all["host"] != nil, "host is signed")
        all["x-amz-date"] = amzDate
        all["x-amz-content-sha256"] = payloadSha256
        let names = all.keys.sorted { $0.utf8.lexicographicallyPrecedes($1.utf8) }
        let signedHeaders = names.joined(separator: ";")
        var canonical = "\(method)\n\(encodePath(path))\n\(canonicalQuery(query))\n"
        for n in names { canonical += "\(n):\(trimAll(all[n]!))\n" }
        canonical += "\n\(signedHeaders)\n\(payloadSha256)"
        let sig = signature(credentials, amzDate: amzDate, region: region, service: service, canonical: canonical)
        let auth = "\(algorithm) Credential=\(credentials.keyId)/\(scope(amzDate, region, service)), SignedHeaders=\(signedHeaders), Signature=\(sig)"
        return Signed(headers: [("x-amz-date", amzDate), ("x-amz-content-sha256", payloadSha256), ("Authorization", auth)], signedHeaders: signedHeaders, signature: sig)
    }

    /// A presigned `GET` address of [path] on [host], signed for `host` only with an unsigned payload. The address carries exactly the query that was signed.
    public static func presign(_ credentials: BucketCredentials, region: String, host: String, path: String, amzDate: String, expiresSeconds: Int64, method: String = "GET")
        -> (url: String, signature: String)
    {
        precondition((1...maxExpiresSeconds).contains(expiresSeconds), "a presigned address lives 1 second to 7 days")
        precondition(path.hasPrefix("/"), "a path starts with /")
        let query = canonicalQuery([
            ("X-Amz-Algorithm", algorithm), ("X-Amz-Credential", "\(credentials.keyId)/\(scope(amzDate, region, "s3"))"), ("X-Amz-Date", amzDate),
            ("X-Amz-Expires", "\(expiresSeconds)"), ("X-Amz-SignedHeaders", "host"),
        ])
        let canonical = "\(method)\n\(encodePath(path))\n\(query)\nhost:\(trimAll(host))\n\nhost\n\(unsignedPayload)"
        let sig = signature(credentials, amzDate: amzDate, region: region, service: "s3", canonical: canonical)
        return ("https://\(host)\(encodePath(path))?\(query)&X-Amz-Signature=\(sig)", sig)
    }

    /// The path as it is sent and signed: every byte but `A-Za-z0-9-._~` and `/` is `%XX`.
    public static func encodePath(_ path: String) -> String { encode(path, keepSlash: true) }

    public static func encodeQueryPart(_ s: String) -> String { encode(s, keepSlash: false) }

    /// `name=value` pairs, each part encoded, sorted by name and then value; a name with no value keeps its `=`.
    public static func canonicalQuery(_ query: [(String, String)]) -> String {
        query.map { (encodeQueryPart($0.0), encodeQueryPart($0.1)) }
            .sorted { $0.0 != $1.0 ? $0.0.utf8.lexicographicallyPrecedes($1.0.utf8) : $0.1.utf8.lexicographicallyPrecedes($1.1.utf8) }
            .map { "\($0.0)=\($0.1)" }
            .joined(separator: "&")
    }

    /// `yyyyMMddTHHmmssZ` in UTC for a time in milliseconds since 1970.
    public static func amzDate(ms: Int64) -> String {
        let seconds = ms >= 0 ? ms / 1000 : (ms - 999) / 1000
        let days = seconds >= 0 ? seconds / 86400 : (seconds - 86399) / 86400
        let s = seconds - days * 86400
        // Days to a civil date (proleptic Gregorian), after H. Hinnant's `civil_from_days`.
        let z = days + 719_468
        let era = (z >= 0 ? z : z - 146_096) / 146_097
        let doe = z - era * 146_097
        let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        let mp = (5 * doy + 2) / 153
        let d = doy - (153 * mp + 2) / 5 + 1
        let m = mp < 10 ? mp + 3 : mp - 9
        let y = yoe + era * 400 + (m <= 2 ? 1 : 0)
        func two(_ v: Int64) -> String { v < 10 ? "0\(v)" : "\(v)" }
        return "\(y)\(two(m))\(two(d))T\(two(s / 3600))\(two(s / 60 % 60))\(two(s % 60))Z"
    }

    private static func scope(_ amzDate: String, _ region: String, _ service: String) -> String {
        let u = Array(amzDate.utf8)
        precondition(u.count == 16 && u[8] == UInt8(ascii: "T") && u[15] == UInt8(ascii: "Z"), "bad date")
        return "\(amzDate.prefix(8))/\(region)/\(service)/aws4_request"
    }

    /// The hex signature of a canonical request; the signing keys are wiped after.
    private static func signature(_ credentials: BucketCredentials, amzDate: String, region: String, service: String, canonical: String) -> String {
        let toSign = "\(algorithm)\n\(amzDate)\n\(scope(amzDate, region, service))\n\(Crypto.sha256Hex(Bytes.utf8(canonical)))"
        var seed = Bytes.utf8("AWS4" + credentials.appKey)
        var key = Crypto.hmac(seed, Bytes.utf8(String(amzDate.prefix(8))))
        Bytes.wipe(&seed)
        for part in [region, service, "aws4_request"] {
            var next = Crypto.hmac(key, Bytes.utf8(part))
            swap(&key, &next)
            Bytes.wipe(&next)
        }
        defer { Bytes.wipe(&key) }
        return Bytes.hex(Crypto.hmac(key, Bytes.utf8(toSign)))
    }

    private static func encode(_ s: String, keepSlash: Bool) -> String {
        let hex = Array("0123456789ABCDEF".utf8)
        var out: [UInt8] = []
        for c in s.utf8 {
            let plain = (0x41...0x5A).contains(c) || (0x61...0x7A).contains(c) || (0x30...0x39).contains(c) || c == 0x2D || c == 0x2E || c == 0x5F || c == 0x7E
                || (keepSlash && c == 0x2F)
            if plain { out.append(c) } else { out += [0x25, hex[Int(c >> 4)], hex[Int(c & 15)]] }
        }
        return String(decoding: out, as: UTF8.self)
    }

    private static func asciiLower(_ s: String) -> String {
        String(decoding: s.utf8.map { (0x41...0x5A).contains($0) ? $0 + 32 : $0 }, as: UTF8.self)
    }

    /// Spaces and tabs off both ends, and every run of spaces inside made one.
    private static func trimAll(_ v: String) -> String {
        var u = Array(v.utf8)[...]
        while let f = u.first, f == 0x20 || f == 0x09 { u = u.dropFirst() }
        while let l = u.last, l == 0x20 || l == 0x09 { u = u.dropLast() }
        var out: [UInt8] = []
        for c in u where !(c == 0x20 && out.last == 0x20) { out.append(c) }
        return String(decoding: out, as: UTF8.self)
    }
}
