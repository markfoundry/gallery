import CryptoKit
import Foundation

/// Where a destination is: its endpoint host, bucket, folder prefix (empty or ending in `/`) and the region its signature names.
public struct BucketAddress: Equatable, Sendable {
    public let host: String
    public let bucket: String
    public let prefix: String
    public let region: String

    public init(host: String, bucket: String, prefix: String, region: String) {
        self.host = host
        self.bucket = bucket
        self.prefix = prefix
        self.region = region
    }

    public var targetId: String { CloudKeys.targetId(host: host, bucket: bucket, prefix: prefix) }
}

public struct S3Object: Equatable, Sendable {
    public let key: String
    public let size: Int64
}

/**
 * The S3 operations a backup needs (`S3Client.kt` and `BucketGateway.kt`), over a [Transport]. Every name is relative to the folder prefix; requests are path style
 * (`https://host/bucket/key`), signed with Signature Version 4 over the real payload hash, with only `Content-Type`, `Range` and `x-amz-meta-*` added by a caller and
 * a fixed `User-Agent`. A request that fails for a reason that can pass (a dropped connection, 408, 429, a 5xx) is tried again up to [maxTries] times, waiting
 * `Retry-After` when given, else 1, 2, 4 ... up to 64 seconds, never less than a second, in slices that look at Stop.
 */
public final class S3Client {
    static let octets = "application/octet-stream"
    static let tagHeader = "x-amz-meta-gcb-m"
    static let userAgent = "cloud-backup/1"
    static let repoFileLimit = 4096
    static let maxXml = 8 << 20
    public static let maxObject = 64 << 20
    static let checksumMismatch = "ChecksumMismatch"
    static let tooLarge = "TooLarge"
    static let skewCodes: Set = ["RequestTimeTooSkewed", "RequestExpired"]
    static let skewLimitMs: Int64 = 5 * 60_000
    static let maxWaitS: Int64 = 64
    static let sliceMs: Int64 = 200
    static let minReputMs: Int64 = 1000

    public let address: BucketAddress
    private let access: () throws -> BucketCredentials
    private let transport: Transport
    private let clock: Clock
    private let consent: () -> Bool
    private let stop: StopSignal
    private let sleep: (Int64) -> Void
    private let maxTries: Int
    private var skewMs: Int64 = 0
    /// The writer clock of format 2: this bucket's `Date`, kept from every response.
    public let bucketClock: BucketClock
    private var putAt: [String: Int64] = [:]
    private var disputed: (md5: String, etag: String)?

    /// Requests in a row that failed, after every try, for a reason that can clear up; any answer that is not one resets it.
    public private(set) var failedInARow = 0
    /// False once the provider's ETag was shown not to be an MD5 of what it stored: for the rest of this client's life ETags are not compared.
    public private(set) var etagsComparable = true

    public init(
        address: BucketAddress, access: @escaping () throws -> BucketCredentials, transport: Transport, clock: Clock, consent: @escaping () -> Bool, stop: StopSignal,
        sleep: @escaping (Int64) -> Void = { Thread.sleep(forTimeInterval: Double($0) / 1000) }, maxTries: Int = 5, bucketClock: BucketClock = BucketClock()
    ) {
        self.bucketClock = bucketClock
        self.address = address
        self.access = access
        self.transport = transport
        self.clock = clock
        self.consent = consent
        self.stop = stop
        self.sleep = sleep
        self.maxTries = maxTries
    }

    struct Call {
        var method: String
        var name: String?
        var query: [(String, String)] = []
        var headers: [(String, String)] = []
        var body: [UInt8]? = nil
        var limit = 0
    }

    /// The time a request is signed with: the phone's clock plus what a bucket's own `Date` taught it.
    var signingNowMs: Int64 { clock.nowMs() + skewMs }

    private func send(_ call: Call) throws -> HTTPResponse {
        guard consent() else { throw NetError.consentRequired }
        for (name, _) in call.headers {
            let n = name.lowercased()
            guard n == "content-type" || n == "range" || n.hasPrefix("x-amz-meta-") else { throw NetError.badHeader(name) }
        }
        let path = "/" + address.bucket + (call.name.map { "/" + address.prefix + $0 } ?? "")
        let query = SigV4.canonicalQuery(call.query)
        let url = "https://\(address.host)\(SigV4.encodePath(path))" + (query.isEmpty ? "" : "?" + query)
        let hash = call.body.map { Crypto.sha256Hex($0) } ?? SigV4.emptySha256
        let signed = SigV4.sign(try access(), region: address.region, method: call.method, path: path, query: call.query, headers: call.headers + [("Host", address.host)],
                                payloadSha256: hash, amzDate: SigV4.amzDate(ms: signingNowMs))
        let r = try transport.send(HTTPRequest(method: call.method, url: url, headers: call.headers + signed.headers + [("User-Agent", Self.userAgent)], body: call.body,
                                               limit: max(call.limit, 4096)))
        bucketClock.saw(date: r.header("Date"))
        if (300...399).contains(r.status) { throw NetError.redirect(r.status) }
        return r
    }

    /**
     * Sends [call] and answers a 2xx (or a 404 with [accept404]); anything else is thrown as [S3Error] or [NetError]. [verify] looks at a 2xx before it is
     * accepted, and an [S3Error] from it is treated **inside the same retry loop**. [urgent]: one try and no wait (an abort after a Stop).
     */
    func exec(_ call: Call, accept404: Bool = false, urgent: Bool = false, verify: ((HTTPResponse) throws -> Void)? = nil) throws -> HTTPResponse {
        var attempt = 0
        var clockFixed = false
        let tries = urgent ? 1 : maxTries
        while true {
            if !urgent, stop.requested { throw Stopped() }
            attempt += 1
            var wait: Int64
            // A provider can refuse two quick writes of one name: a second PUT of an object waits until a second has passed since the first.
            let plainPut = call.method == "PUT" && call.query.isEmpty
            if plainPut, !urgent, let at = putAt[call.name ?? ""] { try pause(at + Self.minReputMs - clock.nowMs()) }
            do {
                let r = try send(call)
                if plainPut {
                    let at = clock.nowMs()
                    putAt = putAt.filter { at - $0.value <= Self.minReputMs }
                    putAt[call.name ?? ""] = at
                }
                let ok = (200...299).contains(r.status)
                var unfit: S3Error?
                if ok, let verify {
                    do { try verify(r) } catch let e as S3Error { unfit = e }
                }
                if (ok || (accept404 && r.status == 404)), unfit == nil {
                    failedInARow = 0
                    return r
                }
                let error = unfit ?? Self.errorOf(r)
                // The phone's clock is off: the bucket's own `Date` signs from now on, and the request is made once more.
                if !clockFixed, let server = error.serverDateMs, error.status == 403,
                    Self.skewCodes.contains(error.code ?? "") || abs(server - signingNowMs) > Self.skewLimitMs
                {
                    clockFixed = true
                    skewMs = server - clock.nowMs()
                    attempt -= 1
                    continue
                }
                // A bucket that answers (even with a refusal, or a checksum that is wrong) is reachable.
                let counts = error.retryable && error.code != Self.checksumMismatch
                if !counts { failedInARow = 0 }
                if !error.retryable || attempt >= tries {
                    if counts { failedInARow += 1 }
                    throw error
                }
                wait = max(Self.minReputMs, Self.retryAfterMs(r) ?? Self.backoffMs(attempt))
            } catch let e as NetError {
                if !e.retryable || attempt >= tries {
                    if e.retryable { failedInARow += 1 }
                    throw e
                }
                wait = max(Self.minReputMs, Self.backoffMs(attempt))
            }
            try pause(wait)
        }
    }

    static func errorOf(_ r: HTTPResponse) -> S3Error {
        let text = String(decoding: r.body.prefix(4096), as: UTF8.self)
        return S3Error(status: r.status, code: tag(text, "Code") ?? tag(text, "code"), detail: tag(text, "Message") ?? "", serverDateMs: r.header("Date").flatMap { HTTPDates.rfc1123($0.trimmingCharacters(in: .whitespaces)) })
    }

    static func retryAfterMs(_ r: HTTPResponse) -> Int64? {
        guard let v = r.header("Retry-After").flatMap({ Int64($0.trimmingCharacters(in: .whitespaces)) }), (0...maxWaitS).contains(v) else { return nil }
        return v * 1000
    }

    static func backoffMs(_ attempt: Int) -> Int64 { min(Int64(1) << min(attempt - 1, 6), maxWaitS) * 1000 }

    private func pause(_ ms: Int64) throws {
        var left = ms
        while left > 0 {
            if stop.requested { throw Stopped() }
            let slice = min(left, Self.sliceMs)
            sleep(slice)
            left -= slice
        }
    }

    private static func capped(_ r: HTTPResponse, _ cap: Int) throws -> [UInt8] {
        guard r.body.count <= cap else { throw S3Error(status: 200, code: tooLarge) }
        return r.body
    }

    private static func xml(_ r: HTTPResponse) throws -> String { String(decoding: try capped(r, maxXml), as: UTF8.self) }

    // MARK: listings

    public struct Page {
        public let objects: [S3Object]
        public let next: String?
    }

    /// One page of `ListObjectsV2` under [name] (`o/`), keys relative to the prefix.
    public func list(_ name: String, maxKeys: Int = 1000, after: String? = nil) throws -> Page {
        var query = [("list-type", "2"), ("max-keys", "\(maxKeys)"), ("prefix", address.prefix + name)]
        if let after { query.append(("continuation-token", after)) }
        var text = ""
        _ = try exec(Call(method: "GET", name: nil, query: query, limit: Self.maxXml)) { text = try Self.xml($0) }
        let objects = Self.all(text, "Contents").compactMap { c -> S3Object? in
            guard let k = Self.tag(c, "Key").map(Self.unescape), k.hasPrefix(address.prefix) else { return nil }
            return S3Object(key: String(k.dropFirst(address.prefix.count)), size: Self.tag(c, "Size").flatMap { Int64($0) } ?? 0)
        }
        let truncated = Self.tag(text, "IsTruncated") == "true"
        return Page(objects: objects, next: truncated ? Self.tag(text, "NextContinuationToken").map(Self.unescape) : nil)
    }

    public func listAll(_ name: String) throws -> [S3Object] {
        var out: [S3Object] = []
        var after: String?
        repeat {
            let page = try list(name, after: after)
            out += page.objects
            after = page.next
        } while after != nil
        return out
    }

    /// The multipart uploads begun and not finished under [name].
    public func listUploads(_ name: String) throws -> [OpenUpload] {
        var out: [OpenUpload] = []
        var keyMarker: String?
        var idMarker: String?
        repeat {
            var query = [("uploads", ""), ("prefix", address.prefix + name)]
            if let keyMarker { query.append(("key-marker", keyMarker)) }
            if let idMarker { query.append(("upload-id-marker", idMarker)) }
            var text = ""
            _ = try exec(Call(method: "GET", name: nil, query: query, limit: Self.maxXml)) { text = try Self.xml($0) }
            for u in Self.all(text, "Upload") {
                guard let k = Self.tag(u, "Key").map(Self.unescape), k.hasPrefix(address.prefix), let id = Self.tag(u, "UploadId").map(Self.unescape) else { continue }
                out.append(OpenUpload(key: String(k.dropFirst(address.prefix.count)), uploadId: id, initiatedMs: Self.tag(u, "Initiated").flatMap(HTTPDates.iso8601) ?? 0))
            }
            let truncated = Self.tag(text, "IsTruncated") == "true"
            keyMarker = truncated ? Self.tag(text, "NextKeyMarker").map(Self.unescape) : nil
            idMarker = keyMarker == nil ? nil : Self.tag(text, "NextUploadIdMarker").map(Self.unescape)
        } while keyMarker != nil
        return out
    }

    // MARK: objects

    /// The length and our keyed tag of [name], nil when it is not there. A 404 here is the object, never the bucket.
    public func head(_ name: String) throws -> (length: Int64, tag: String?)? {
        let r = try exec(Call(method: "HEAD", name: name), accept404: true)
        if r.status == 404 { return nil }
        return (r.header("Content-Length").flatMap { Int64($0) } ?? -1, r.header(Self.tagHeader))
    }

    /// The bytes of [name], at most [limit]; nil when it is not there. A 404 that names the bucket is no bucket, not a missing object.
    public func get(_ name: String, limit: Int = maxObject) throws -> [UInt8]? {
        var bytes: [UInt8] = []
        let r = try exec(Call(method: "GET", name: name, limit: limit), accept404: true) { bytes = try Self.capped($0, limit) }
        if r.status == 404 { return try Self.missing(r) }
        return bytes
    }

    private static func missing(_ r: HTTPResponse) throws -> [UInt8]? {
        if tag(String(decoding: r.body.prefix(4096), as: UTF8.self), "Code") == "NoSuchBucket" { throw S3Error(status: 404, code: "NoSuchBucket") }
        return nil
    }

    /// `k` (about a hundred bytes): one over 4 KiB is not a key object of ours, and ends the run in its own words.
    public func getKeyObject() throws -> [UInt8]? {
        do { return try get("k", limit: Self.repoFileLimit) } catch let e as S3Error where e.code == Self.tooLarge { throw CloudFailure(.badRepository) }
    }

    /// `repo.json`: one over 4 KiB is a damaged marker (empty bytes, which parse to nothing), never a failure of the bucket.
    public func getMarker() throws -> [UInt8]? {
        do { return try get("repo.json", limit: Self.repoFileLimit) } catch let e as S3Error where e.code == Self.tooLarge { return [] }
    }

    /// Writes [bytes] as [name]; [tag] goes in `x-amz-meta-gcb-m`.
    public func put(_ name: String, _ bytes: [UInt8], tag: String? = nil) throws {
        var headers = [("Content-Type", Self.octets)]
        if let tag { headers.append((Self.tagHeader, tag)) }
        let length = { [unowned self] in try self.head(name)?.length }
        do {
            _ = try exec(Call(method: "PUT", name: name, headers: headers, body: bytes)) { try self.checkEtag($0, bytes, stored: length) }
        } catch let e as S3Error {
            throw try whenEveryTryFailedItsEtag(e, Int64(bytes.count), stored: length)
        }
    }

    /// The first [count] bytes of [name], or nil when it is not there, shorter, or the answer is not a 206 whose `Content-Range` says bytes 0 to count - 1
    /// (and, with [total], of an object of that length). Nothing is read from a 200: a server that ignores `Range` sends the whole object.
    public func firstBytes(_ name: String, count: Int, total: Int64? = nil) throws -> [UInt8]? {
        var first: [UInt8] = []
        let r = try exec(Call(method: "GET", name: name, headers: [("Range", "bytes=0-\(count - 1)")], limit: count), accept404: true) { r in
            if r.status == 206 { first = try Self.capped(r, count) }
        }
        if r.status == 404 { return try Self.missing(r) }
        guard r.status == 206, ContentRange.starts(r.header("Content-Range"), count: count, total: total), first.count == count else { return nil }
        return first
    }

    /// One ranged read of `[from, to]`: the status, the `Content-Range` and the bytes (none from an answer that is not a 206); nil when it is not there.
    public func getRanged(_ name: String, from: Int64, to: Int64) throws -> RangedAnswer? {
        let want = Int(to - from + 1)
        var bytes: [UInt8] = []
        let r = try exec(Call(method: "GET", name: name, headers: [("Range", "bytes=\(from)-\(to)")], limit: want), accept404: true) { r in
            if r.status == 206 { bytes = try Self.capped(r, want) }
        }
        if r.status == 404 { return try Self.missing(r).map { RangedAnswer(status: 404, contentRange: nil, bytes: $0) } }
        return RangedAnswer(status: r.status, contentRange: r.header("Content-Range"), bytes: r.status == 206 ? bytes : [])
    }

    // MARK: multipart

    public func createUpload(_ name: String, tag: String?) throws -> String {
        var headers = [("Content-Type", Self.octets)]
        if let tag { headers.append((Self.tagHeader, tag)) }
        var text = ""
        let r = try exec(Call(method: "POST", name: name, query: [("uploads", "")], headers: headers, limit: Self.maxXml)) { text = try Self.xml($0) }
        guard let id = Self.tag(text, "UploadId").map(Self.unescape) else { throw S3Error(status: r.status, code: "NoUploadId") }
        return id
    }

    /// Uploads one part with its real SHA-256; answers its ETag.
    public func uploadPart(_ name: String, uploadId: String, number: Int, _ bytes: [UInt8]) throws -> String {
        let length = { [unowned self] in try self.partLength(name, uploadId: uploadId, number: number) }
        do {
            let r = try exec(Call(method: "PUT", name: name, query: [("partNumber", "\(number)"), ("uploadId", uploadId)], headers: [("Content-Type", Self.octets)], body: bytes)) {
                try self.checkEtag($0, bytes, stored: length)
            }
            guard let etag = r.header("ETag") else { throw S3Error(status: r.status, code: "NoETag") }
            return etag
        } catch let e as S3Error {
            throw try whenEveryTryFailedItsEtag(e, Int64(bytes.count), stored: length)
        }
    }

    private func partLength(_ name: String, uploadId: String, number: Int) throws -> Int64? {
        var text = ""
        _ = try exec(Call(method: "GET", name: name, query: [("uploadId", uploadId), ("part-number-marker", "\(number - 1)"), ("max-parts", "1")], limit: Self.maxXml)) {
            text = try Self.xml($0)
        }
        guard let part = Self.all(text, "Part").first, Self.tag(part, "PartNumber").flatMap({ Int($0) }) == number else { return nil }
        return Self.tag(part, "Size").flatMap { Int64($0) }
    }

    /// Completes the upload. A 200 whose body is an `<Error>` is an error, asked for again like any other.
    public func complete(_ name: String, uploadId: String, etags: [String]) throws {
        let parts = etags.enumerated().map { "<Part><PartNumber>\($0.offset + 1)</PartNumber><ETag>\($0.element.replacingOccurrences(of: "\"", with: "&quot;"))</ETag></Part>" }
        let body = Bytes.utf8("<CompleteMultipartUpload>" + parts.joined() + "</CompleteMultipartUpload>")
        _ = try exec(Call(method: "POST", name: name, query: [("uploadId", uploadId)], headers: [("Content-Type", "application/xml")], body: body, limit: Self.maxXml)) { r in
            let text = try Self.xml(r)
            if text.contains("<Error>") { throw S3Error(status: 500, code: Self.tag(text, "Code") ?? "CompleteFailed", detail: Self.tag(text, "Message") ?? "") }
        }
    }

    /// Aborts an upload, once and without waiting (it is asked after a Stop too). One that is gone already (404) is done.
    public func abort(_ name: String, uploadId: String) throws {
        _ = try exec(Call(method: "DELETE", name: name, query: [("uploadId", uploadId)]), accept404: true, urgent: true)
    }

    // MARK: the ETag check

    /**
     * An ETag that is a plain MD5 (32 hex characters, no server-side encryption of another kind) must be the MD5 of what was sent. The first one that is not is an
     * error, asked for again; only when the same bytes come back with the same ETag a second time **and** the provider holds them at the right length ([stored],
     * asked on that second answer only) is the provider's ETag taken to be of another form, and ETags are not compared again for the rest of the run.
     */
    private func checkEtag(_ r: HTTPResponse, _ bytes: [UInt8], stored: () throws -> Int64?) throws {
        guard etagsComparable else { return }
        let sse = r.header("x-amz-server-side-encryption")
        if let sse, sse.lowercased() != "aes256" { return }
        if r.headers.contains(where: { $0.0.lowercased().hasPrefix("x-amz-server-side-encryption-customer") }) || r.header("x-amz-server-side-encryption-aws-kms-key-id") != nil { return }
        guard let raw = r.header("ETag") else { return }
        let etag = raw.trimmingCharacters(in: CharacterSet(charactersIn: "\" ")).lowercased()
        guard etag.utf8.count == 32, etag.utf8.allSatisfy({ (0x30...0x39).contains($0) || (0x61...0x66).contains($0) }) else { return }
        let md5 = Bytes.hex(Insecure.MD5.hash(data: bytes))
        if etag == md5 { return }
        let again = disputed.map { $0.md5 == md5 && $0.etag == etag } ?? false
        disputed = (md5, etag)
        if again, try stored() == Int64(bytes.count) {
            etagsComparable = false
            disputed = nil
            Log.warn("S3Client.checkEtag: the same bytes came back twice with the same ETag, not their MD5, at the right length: ETags are not compared in this run")
            return
        }
        throw S3Error(status: 500, code: Self.checksumMismatch)
    }

    /// Every try's ETag was not the MD5 and never the same twice: when the provider holds the right length, its ETag cannot tell a damaged copy from a good one,
    /// and the run ends ([CloudWhy.unverifiableEtag]) instead of failing every file the same way. A wrong length is this file's damaged write.
    private func whenEveryTryFailedItsEtag(_ e: S3Error, _ length: Int64, stored: () throws -> Int64?) throws -> Error {
        guard e.code == Self.checksumMismatch else { return e }
        let have: Int64?
        do { have = try stored() } catch {
            if let end = CloudErrors.endsTheRun(error) { throw end }
            have = nil
        }
        return have == length ? CloudFailure(.unverifiableEtag) : e
    }

    // MARK: text

    static func tag(_ xml: String, _ name: String) -> String? { all(xml, name).first }

    static func all(_ xml: String, _ name: String) -> [String] {
        var out: [String] = []
        var rest = xml[...]
        while let open = rest.range(of: "<\(name)>"), let close = rest[open.upperBound...].range(of: "</\(name)>") {
            out.append(String(rest[open.upperBound..<close.lowerBound]))
            rest = rest[close.upperBound...]
        }
        return out
    }

    static func unescape(_ s: String) -> String {
        s.replacingOccurrences(of: "&lt;", with: "<").replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&apos;", with: "'").replacingOccurrences(of: "&amp;", with: "&")
    }
}

/// A multipart upload begun and not finished: its object name (relative to the prefix), its id and when it was begun (0: not said).
public struct OpenUpload: Equatable, Sendable {
    public let key: String
    public let uploadId: String
    public let initiatedMs: Int64

    public init(key: String, uploadId: String, initiatedMs: Int64) {
        self.key = key
        self.uploadId = uploadId
        self.initiatedMs = initiatedMs
    }
}
