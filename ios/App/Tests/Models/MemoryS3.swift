import CryptoKit
import Foundation
import GalleryCore

/// A bucket in memory behind the core's `Transport`: enough of S3 (path style) for the app's setup and runs to go end to end with no network.
final class MemoryS3: Transport, @unchecked Sendable {
    private let lock = NSLock()
    let bucket: String
    var objects: [String: [UInt8]] = [:]
    private var uploads: [String: (key: String, parts: [Int: [UInt8]])] = [:]
    private(set) var requests: [String] = []
    /// Called with each request's log line before it is answered (outside the bucket's lock), and an error to throw for it instead of an answer.
    var onRequest: ((String) -> Void)?
    var fail: ((String) -> Error?)?
    /// Request lines answered 403 AccessDenied, as to a key that may not do that.
    var refused: Set<String> = []

    init(bucket: String) { self.bucket = bucket }

    func object(_ key: String) -> [UInt8]? { lock.withLock { objects[key] } }
    func put(_ key: String, _ bytes: [UInt8]) { lock.withLock { objects[key] = bytes } }
    var keys: [String] { lock.withLock { objects.keys.sorted() } }
    var log: [String] { lock.withLock { requests } }

    func send(_ r: HTTPRequest) throws -> HTTPResponse {
        let (key, q) = parts(r)
        let line = "\(r.method) \(key)\(q.keys.sorted().map { "?" + $0 }.joined())"
        onRequest?(line)
        if let e = fail?(line) {
            lock.withLock { requests.append(line) }
            throw e
        }
        return try lock.withLock {
            requests.append(line)
            if refused.contains(line) { return HTTPResponse(status: 403, headers: [], body: Array("<Error><Code>AccessDenied</Code></Error>".utf8)) }
            return try answer(r, key, q)
        }
    }

    private func parts(_ r: HTTPRequest) -> (key: String, query: [String: String]) {
        let c = URLComponents(string: r.url)!
        let q = Dictionary((c.queryItems ?? []).map { ($0.name, $0.value ?? "") }) { a, _ in a }
        let path = c.percentEncodedPath.removingPercentEncoding!
        precondition(path.hasPrefix("/" + bucket))
        return (String(path.dropFirst(bucket.count + 2)), q)
    }

    private func answer(_ r: HTTPRequest, _ key: String, _ q: [String: String]) throws -> HTTPResponse {
        switch r.method {
        case "GET" where q["list-type"] == "2":
            let prefix = q["prefix"] ?? ""
            let max = Int(q["max-keys"] ?? "1000") ?? 1000
            let found = objects.keys.filter { $0.hasPrefix(prefix) }.sorted().prefix(max)
            return xml("<ListBucketResult><IsTruncated>false</IsTruncated>" + found.map { "<Contents><Key>\($0)</Key><Size>\(objects[$0]!.count)</Size></Contents>" }.joined() + "</ListBucketResult>")
        case "GET" where q["uploads"] != nil:
            return xml("<ListMultipartUploadsResult><IsTruncated>false</IsTruncated></ListMultipartUploadsResult>")
        case "GET" where q["uploadId"] != nil:
            let n = (Int(q["part-number-marker"] ?? "0") ?? 0) + 1
            guard let part = uploads[q["uploadId"]!]?.parts[n] else { return xml("<ListPartsResult></ListPartsResult>") }
            return xml("<ListPartsResult><Part><PartNumber>\(n)</PartNumber><Size>\(part.count)</Size></Part></ListPartsResult>")
        case "GET", "HEAD":
            guard let bytes = objects[key] else { return HTTPResponse(status: 404, headers: [], body: Array("<Error><Code>NoSuchKey</Code></Error>".utf8)) }
            if let range = r.headers.first(where: { $0.0.lowercased() == "range" })?.1, range.hasPrefix("bytes=") {
                let ends = range.dropFirst(6).split(separator: "-").compactMap { Int($0) }
                let to = min(ends[1], bytes.count - 1)
                return HTTPResponse(status: 206, headers: [("Content-Range", "bytes \(ends[0])-\(to)/\(bytes.count)")], body: Array(bytes[ends[0]...to]))
            }
            return HTTPResponse(status: 200, headers: [("Content-Length", "\(bytes.count)")], body: r.method == "HEAD" ? [] : bytes)
        case "PUT" where q["uploadId"] != nil:
            let body = r.body ?? []
            uploads[q["uploadId"]!]?.parts[Int(q["partNumber"]!)!] = body
            return HTTPResponse(status: 200, headers: [("ETag", etag(body))], body: [])
        case "PUT":
            objects[key] = r.body ?? []
            return HTTPResponse(status: 200, headers: [("ETag", etag(r.body ?? []))], body: [])
        case "POST" where q["uploads"] != nil:
            let id = "up\(uploads.count + 1)"
            uploads[id] = (key, [:])
            return xml("<InitiateMultipartUploadResult><UploadId>\(id)</UploadId></InitiateMultipartUploadResult>")
        case "POST" where q["uploadId"] != nil:
            guard let u = uploads.removeValue(forKey: q["uploadId"]!) else { return HTTPResponse(status: 404, headers: [], body: Array("<Error><Code>NoSuchUpload</Code></Error>".utf8)) }
            objects[u.key] = u.parts.keys.sorted().flatMap { u.parts[$0]! }
            return xml("<CompleteMultipartUploadResult></CompleteMultipartUploadResult>")
        case "DELETE" where q["uploadId"] != nil:
            guard uploads.removeValue(forKey: q["uploadId"]!) != nil else { return HTTPResponse(status: 404, headers: [], body: Array("<Error><Code>NoSuchUpload</Code></Error>".utf8)) }
            return HTTPResponse(status: 204, headers: [], body: [])
        default:
            return HTTPResponse(status: 400, headers: [], body: Array("<Error><Code>Unexpected</Code></Error>".utf8))
        }
    }

    private func xml(_ s: String) -> HTTPResponse { HTTPResponse(status: 200, headers: [("Content-Type", "application/xml")], body: Array(("<?xml version=\"1.0\"?>" + s).utf8)) }

    private func etag(_ b: [UInt8]) -> String { "\"" + Insecure.MD5.hash(data: b).map { String(format: "%02x", $0) }.joined() + "\"" }
}
