import Foundation
import GalleryCore

/// Where a bucket's requests may go (`BucketPolicy.kt`): https, exactly the saved host, port 443, no user, a path in the saved bucket.
enum HostGuard {
    static func allows(_ url: URL, host: String, bucket: String) -> Bool {
        guard let c = URLComponents(url: url, resolvingAgainstBaseURL: false), c.scheme == "https", c.host?.lowercased() == host, c.port == nil || c.port == 443,
            c.user == nil, c.password == nil, c.fragment == nil
        else { return false }
        return c.percentEncodedPath == "/" + bucket || c.percentEncodedPath.hasPrefix("/" + bucket + "/")
    }
}

/// The settings both sessions share: TLS 1.2 or later, no cookies, no cache, and the Wi-Fi rule (`NSURLSession.h`).
enum SessionRules {
    static func apply(_ c: URLSessionConfiguration, wifiOnly: Bool) {
        c.tlsMinimumSupportedProtocolVersion = .TLSv12
        c.httpCookieAcceptPolicy = .never
        c.httpShouldSetCookies = false
        c.httpCookieStorage = nil
        c.urlCache = nil
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.allowsCellularAccess = !wifiOnly
        c.allowsExpensiveNetworkAccess = !wifiOnly
    }

    /// A URLSession error as the core weighs it. [stopped]: the run's Stop cancelled the task.
    static func netError(_ error: Error, stopped: Bool) -> Error {
        let e = error as NSError
        if e.domain == NSURLErrorDomain, e.code == NSURLErrorCancelled, stopped { return Stopped() }
        if e.domain == NSURLErrorDomain, [NSURLErrorServerCertificateHasBadDate, NSURLErrorServerCertificateNotYetValid].contains(e.code) { return NetError.certificateDates }
        return NetError.unreachable
    }

    /// One serial queue for every delegate callback.
    static func serialQueue() -> OperationQueue {
        let q = OperationQueue()
        q.maxConcurrentOperationCount = 1
        return q
    }
}

/**
 * The core's `Transport` over an ephemeral URLSession (docs/IOS_APP.md sections 4.2 and 4.6): every request that is not a part body sent from a part file
 * (listings, `HEAD`, ranged reads, `k`, `repo.json`, segments, thumbnails, Create, Complete, Abort, and the parts themselves until W4's part files exist). A
 * redirect is never followed (the delegate refuses it, so the 3xx comes back and the core ends the run), a request off the saved host is never sent, and at most
 * `limit + 1` bytes of an answer are kept. It blocks the calling thread (the engine's, never the main one) and looks at Stop while it waits.
 */
final class URLSessionTransport: NSObject, Transport, URLSessionDataDelegate, @unchecked Sendable {
    static let timeout: TimeInterval = 60
    private let host: String
    private let bucket: String
    private let stop: StopSignal
    private let lock = NSLock()
    private var pending: [Int: Pending] = [:]
    private(set) var session: URLSession!

    init(host: String, bucket: String, wifiOnly: Bool, stop: StopSignal, queue: OperationQueue = SessionRules.serialQueue(), protocolClasses: [AnyClass]? = nil) {
        self.host = host
        self.bucket = bucket
        self.stop = stop
        super.init()
        let c = URLSessionConfiguration.ephemeral
        SessionRules.apply(c, wifiOnly: wifiOnly)
        c.timeoutIntervalForRequest = Self.timeout
        c.waitsForConnectivity = false
        if let protocolClasses { c.protocolClasses = protocolClasses }
        session = URLSession(configuration: c, delegate: self, delegateQueue: queue)
    }

    func close() { session.invalidateAndCancel() }

    func send(_ request: HTTPRequest) throws -> HTTPResponse {
        if stop.requested { throw Stopped() }
        guard let url = URL(string: request.url), HostGuard.allows(url, host: host, bucket: bucket) else { throw NetError.consentRequired }
        var r = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: Self.timeout)
        r.httpMethod = request.method
        for (name, value) in request.headers { r.setValue(value, forHTTPHeaderField: name) }
        r.httpBody = request.body.map { Data($0) }
        let task = session.dataTask(with: r)
        let p = Pending(cap: request.limit + 1)
        lock.withLock { pending[task.taskIdentifier] = p }
        defer { _ = lock.withLock { pending.removeValue(forKey: task.taskIdentifier) } }
        task.resume()
        while p.done.wait(timeout: .now() + .milliseconds(200)) == .timedOut {
            if stop.requested { task.cancel() }
        }
        let (response, body, cut, error) = lock.withLock { (p.response, p.body, p.cut, p.error) }
        if let error, !cut { throw SessionRules.netError(error, stopped: stop.requested) }
        guard let response else { throw NetError.unreachable }
        let headers = response.allHeaderFields.compactMap { k, v in (k as? String).map { ($0, "\(v)") } }
        return HTTPResponse(status: response.statusCode, headers: headers, body: [UInt8](body))
    }

    private func of(_ task: URLSessionTask) -> Pending? { lock.withLock { pending[task.taskIdentifier] } }

    func urlSession(
        _ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse, completionHandler: @escaping @Sendable (URLSession.ResponseDisposition) -> Void
    ) {
        if let p = of(dataTask) { lock.withLock { p.response = response as? HTTPURLResponse } }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let p = of(dataTask) else { return }
        let full = lock.withLock { () -> Bool in
            p.body.append(data.prefix(max(0, p.cap - p.body.count)))
            if p.body.count >= p.cap { p.cut = true }
            return p.cut
        }
        // One byte over the limit is all the core needs to see an answer as too large: the rest is not read.
        if full { dataTask.cancel() }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let p = of(task) else { return }
        lock.withLock { p.error = error }
        p.done.signal()
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

/// One request in flight: what the delegate queue has seen of it, read by the waiting thread under the transport's lock.
private final class Pending {
    let cap: Int
    let done = DispatchSemaphore(value: 0)
    var response: HTTPURLResponse?
    var body = Data()
    var cut = false
    var error: Error?

    init(cap: Int) { self.cap = cap }
}
