import Foundation
import GalleryCore

/// What a part's upload came to, read from its task's end (docs/IOS_APP.md sections 4.3 and 4.6).
enum PartOutcome: Equatable, Sendable {
    case sent(etag: String)
    /// The bucket answered but not with a 2xx and an ETag: the core's failure classes decide what it means.
    case answered(status: Int)
    /// The answer came from another host, scheme or port (a background session follows redirects without asking): not recorded, and the run ends as "the
    /// endpoint is wrong". The bytes that went are ciphertext.
    case offHost
    case failed

    static func of(status: Int?, url: URL?, etag: String?, error: Error?, host: String, bucket: String) -> PartOutcome {
        if let url, !HostGuard.allows(url, host: host, bucket: bucket) { return .offHost }
        guard error == nil, let status else { return .failed }
        if (200...299).contains(status), let etag, !etag.isEmpty { return .sent(etag: etag) }
        return .answered(status: status)
    }
}

/// The flight record's hook (W4): a part's end, by the opaque name its task carries (no file name, no key).
protocol PartEvents: AnyObject, Sendable {
    func partEnded(_ part: String, _ outcome: PartOutcome)
}

/**
 * Signs a part's request again just before the system starts it (`willBeginDelayedRequest`, docs/IOS_APP.md section 4.5), so a task that waited is not refused for
 * its time: the same method, path, query, signed headers and body hash, with the current time. [nowMs] is the clock the core signs with.
 */
struct PartSigner: Sendable {
    let credentials: BucketCredentials
    let region: String
    let nowMs: @Sendable () -> Int64

    func resign(_ request: URLRequest) -> URLRequest? {
        guard let url = request.url, let c = URLComponents(url: url, resolvingAgainstBaseURL: false), let host = c.host, let method = request.httpMethod,
            let hash = request.value(forHTTPHeaderField: "x-amz-content-sha256"), let auth = request.value(forHTTPHeaderField: "Authorization"),
            let signedPart = auth.components(separatedBy: "SignedHeaders=").last?.components(separatedBy: ",").first
        else { return nil }
        let own: Set = ["host", "x-amz-date", "x-amz-content-sha256"]
        let names = signedPart.split(separator: ";").map(String.init).filter { !own.contains($0) }
        var headers = [("Host", host)]
        for n in names {
            guard let v = request.value(forHTTPHeaderField: n) else { return nil }
            headers.append((n, v))
        }
        let query = (c.queryItems ?? []).map { ($0.name, $0.value ?? "") }
        let signed = SigV4.sign(credentials, region: region, method: method, path: c.path, query: query, headers: headers, payloadSha256: hash, amzDate: SigV4.amzDate(ms: nowMs()))
        var out = request
        for (k, v) in signed.headers { out.setValue(v, forHTTPHeaderField: k) }
        return out
    }
}

/**
 * The background session for part bodies sent from part files (docs/IOS_APP.md sections 4.2 to 4.6): a fixed identifier, so a relaunch makes the same session
 * again; `sessionSendsLaunchEvents`; not discretionary (a part is expected to start at once, so its signature is fresh); every task given an
 * `earliestBeginDate` so the system asks `willBeginDelayedRequest` and the part is signed again then. Its callbacks arrive on one serial queue and go to
 * [PartEvents]. **Nothing calls `upload` yet**: the part files and flight records it needs are W4's.
 */
final class PartUploads: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    static let identifier = "com.markfoundry.gallery.parts"
    private let host: String
    private let bucket: String
    private weak var events: PartEvents?
    private let signer: PartSigner?
    private let lock = NSLock()
    private var finishedEvents: (() -> Void)?
    private(set) var session: URLSession!

    static func configuration(wifiOnly: Bool) -> URLSessionConfiguration {
        let c = URLSessionConfiguration.background(withIdentifier: identifier)
        SessionRules.apply(c, wifiOnly: wifiOnly)
        c.sessionSendsLaunchEvents = true
        c.isDiscretionary = false
        return c
    }

    init(host: String, bucket: String, wifiOnly: Bool, events: PartEvents?, signer: PartSigner?, queue: OperationQueue = SessionRules.serialQueue()) {
        self.host = host
        self.bucket = bucket
        self.events = events
        self.signer = signer
        super.init()
        session = URLSession(configuration: Self.configuration(wifiOnly: wifiOnly), delegate: self, delegateQueue: queue)
    }

    /// The task for one part, not started: [request] is signed, [file] holds exactly the body its hash names, [part] is the flight record's name for it.
    func task(_ request: URLRequest, from file: URL, part: String) -> URLSessionUploadTask? {
        guard let url = request.url, HostGuard.allows(url, host: host, bucket: bucket) else { return nil }
        let task = session.uploadTask(with: request, fromFile: file)
        task.taskDescription = part
        task.earliestBeginDate = Date()
        return task
    }

    func upload(_ request: URLRequest, from file: URL, part: String) -> Bool {
        guard let t = task(request, from: file, part: part) else { return false }
        t.resume()
        return true
    }

    /// The handler `application(_:handleEventsForBackgroundURLSession:completionHandler:)` gave, called once every event of the relaunch is delivered.
    func whenEventsAreDelivered(_ handler: @escaping () -> Void) { lock.withLock { finishedEvents = handler } }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, willBeginDelayedRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLSession.DelayedRequestDisposition, URLRequest?) -> Void
    ) {
        guard let fresh = signer?.resign(request) else { return completionHandler(.cancel, nil) }
        completionHandler(.useNewRequest, fresh)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let response = task.response as? HTTPURLResponse
        let outcome = PartOutcome.of(
            status: response?.statusCode, url: response?.url, etag: response?.value(forHTTPHeaderField: "ETag"), error: error, host: host, bucket: bucket
        )
        AppLog.info("PartUploads: a part ended")
        events?.partEnded(task.taskDescription ?? "", outcome)
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        let handler = lock.withLock { () -> (() -> Void)? in
            defer { finishedEvents = nil }
            return finishedEvents
        }
        guard let handler else { return }
        DispatchQueue.main.async { handler() }
    }
}
