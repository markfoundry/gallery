import GalleryCore
import XCTest

@testable import Gallery

final class EventLog: PartEvents, @unchecked Sendable {
    private let lock = NSLock()
    private var ended: [(String, PartOutcome)] = []
    func partEnded(_ part: String, _ outcome: PartOutcome) { lock.withLock { ended.append((part, outcome)) } }
    var all: [(String, PartOutcome)] { lock.withLock { ended } }
}

/// The background session is made but no task of it is ever started here: its tasks run outside the process, where no stub can answer them.
final class PartUploadsTests: XCTestCase {
    private let host = "s3.example.invalid"
    private let credentials = BucketCredentials(keyId: String(repeating: "k", count: 10), appKey: String(repeating: "a", count: 30))
    nonisolated(unsafe) private static var parts: PartUploads?
    private static let events = EventLog()

    /// One background session per process: a second with the same identifier is not allowed.
    private var parts: PartUploads {
        if let p = Self.parts { return p }
        let p = PartUploads(host: host, bucket: "b", wifiOnly: true, events: Self.events, signer: signer(at: 1_798_502_400_000))
        Self.parts = p
        return p
    }

    private func signer(at ms: Int64) -> PartSigner { PartSigner(credentials: credentials, region: "us-west-004", nowMs: { ms }) }

    private func signedPart(atMs ms: Int64) -> URLRequest {
        let path = "/b/phone/o/" + String(repeating: "ab", count: 32)
        let query = [("partNumber", "2"), ("uploadId", "up+id/1")]
        let hash = Crypto.sha256Hex([1, 2, 3])
        let s = SigV4.sign(credentials, region: "us-west-004", method: "PUT", path: path, query: query, headers: [("Content-Type", "application/octet-stream"), ("Host", host)],
                           payloadSha256: hash, amzDate: SigV4.amzDate(ms: ms))
        var r = URLRequest(url: URL(string: "https://\(host)\(SigV4.encodePath(path))?\(SigV4.canonicalQuery(query))")!)
        r.httpMethod = "PUT"
        r.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        for (k, v) in s.headers { r.setValue(v, forHTTPHeaderField: k) }
        return r
    }

    func testTheSessionIsFixedSendsLaunchEventsIsNotDiscretionaryAndKeepsToWiFi() {
        let c = parts.session.configuration
        XCTAssertEqual(c.identifier, "com.markfoundry.gallery.parts")
        XCTAssertTrue(c.sessionSendsLaunchEvents)
        XCTAssertFalse(c.isDiscretionary)
        XCTAssertFalse(c.allowsCellularAccess)
        XCTAssertFalse(c.allowsExpensiveNetworkAccess)
        XCTAssertEqual(c.tlsMinimumSupportedProtocolVersion, .TLSv12)
        XCTAssertTrue(PartUploads.configuration(wifiOnly: false).allowsCellularAccess)
    }

    func testAPartsTaskCarriesItsNameAndADelayedStartAndOnlyForTheSavedHost() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try Data([1, 2, 3]).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let task = try XCTUnwrap(parts.task(signedPart(atMs: 1_798_502_400_000), from: file, part: "flight-1/2"))
        defer { task.cancel() }
        XCTAssertEqual(task.taskDescription, "flight-1/2")
        XCTAssertNotNil(task.earliestBeginDate)
        XCTAssertEqual(task.state, .suspended, "made, not started")
        var off = signedPart(atMs: 1_798_502_400_000)
        off.url = URL(string: "https://elsewhere.example.invalid/b/k")
        XCTAssertNil(parts.task(off, from: file, part: "x"))
    }

    func testADelayedPartIsSignedAgainWithTheTimeItStarts() throws {
        let old = signedPart(atMs: 1_798_502_400_000)
        let later: Int64 = 1_798_502_400_000 + 3 * 3600_000
        let fresh = try XCTUnwrap(signer(at: later).resign(old))
        XCTAssertEqual(fresh.value(forHTTPHeaderField: "x-amz-date"), SigV4.amzDate(ms: later))
        XCTAssertEqual(fresh.value(forHTTPHeaderField: "x-amz-content-sha256"), old.value(forHTTPHeaderField: "x-amz-content-sha256"), "the body is the same")
        XCTAssertEqual(fresh.value(forHTTPHeaderField: "Authorization"), signedPart(atMs: later).value(forHTTPHeaderField: "Authorization"),
                       "the same signature as a part signed at that time")
        XCTAssertNotEqual(fresh.value(forHTTPHeaderField: "Authorization"), old.value(forHTTPHeaderField: "Authorization"))
    }

    func testTheDelegateUsesTheNewSignatureOrCancels() throws {
        let dummy = URLSession(configuration: .ephemeral).dataTask(with: URL(string: "https://\(host)/b")!)
        let asked = expectation(description: "answered")
        parts.urlSession(parts.session, task: dummy, willBeginDelayedRequest: signedPart(atMs: 1)) { disposition, request in
            XCTAssertEqual(disposition, .useNewRequest)
            XCTAssertEqual(request?.value(forHTTPHeaderField: "x-amz-date"), SigV4.amzDate(ms: 1_798_502_400_000))
            asked.fulfill()
        }
        var unsigned = signedPart(atMs: 1)
        unsigned.setValue(nil, forHTTPHeaderField: "Authorization")
        let refused = expectation(description: "cancelled")
        parts.urlSession(parts.session, task: dummy, willBeginDelayedRequest: unsigned) { disposition, _ in
            XCTAssertEqual(disposition, .cancel)
            refused.fulfill()
        }
        wait(for: [asked, refused], timeout: 2)
    }

    func testWhatAPartsEndMeans() {
        let ok = URL(string: "https://\(host)/b/phone/o/ab?partNumber=1")!
        XCTAssertEqual(PartOutcome.of(status: 200, url: ok, etag: "\"e1\"", error: nil, host: host, bucket: "b"), .sent(etag: "\"e1\""))
        XCTAssertEqual(PartOutcome.of(status: 200, url: ok, etag: nil, error: nil, host: host, bucket: "b"), .answered(status: 200))
        XCTAssertEqual(PartOutcome.of(status: 403, url: ok, etag: nil, error: nil, host: host, bucket: "b"), .answered(status: 403))
        XCTAssertEqual(PartOutcome.of(status: nil, url: nil, etag: nil, error: URLError(.networkConnectionLost), host: host, bucket: "b"), .failed)
        for off in ["https://elsewhere.example.invalid/b/phone/o/ab", "http://\(host)/b/phone/o/ab", "https://\(host):444/b/phone/o/ab"] {
            XCTAssertEqual(PartOutcome.of(status: 200, url: URL(string: off), etag: "\"e1\"", error: nil, host: host, bucket: "b"), .offHost, off)
        }
    }

    func testAnEndGoesToTheFlightRecordsHookAndTheSystemsHandlerIsCalledOnce() {
        let dummy = URLSession(configuration: .ephemeral).dataTask(with: URL(string: "https://\(host)/b")!)
        dummy.taskDescription = "flight-9/1"
        parts.urlSession(parts.session, task: dummy, didCompleteWithError: URLError(.networkConnectionLost))
        XCTAssertEqual(Self.events.all.last?.0, "flight-9/1")
        XCTAssertEqual(Self.events.all.last?.1, .failed)
        let called = expectation(description: "the system's handler")
        parts.whenEventsAreDelivered { called.fulfill() }
        parts.urlSessionDidFinishEvents(forBackgroundURLSession: parts.session)
        parts.urlSessionDidFinishEvents(forBackgroundURLSession: parts.session)
        wait(for: [called], timeout: 2)
    }
}
