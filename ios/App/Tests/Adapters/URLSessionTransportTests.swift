import GalleryCore
import XCTest

@testable import Gallery

/// Answers every request of an ephemeral session in the test process: nothing reaches the network (and every host is under `.invalid`).
final class StubProtocol: URLProtocol, @unchecked Sendable {
    enum Reply {
        case answer(Int, [String: String], Data)
        case fail(URLError.Code)
        case redirect(String)
        case hang
    }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var replyWith: (URLRequest) -> Reply = { _ in .answer(200, [:], Data()) }
    nonisolated(unsafe) private static var requests: [URLRequest] = []

    static func reset(_ reply: @escaping (URLRequest) -> Reply) {
        lock.withLock {
            replyWith = reply
            requests = []
        }
    }

    static var seen: [URLRequest] { lock.withLock { requests } }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        var r = request
        if r.httpBody == nil, let stream = r.httpBodyStream {
            stream.open()
            var body = Data()
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable, case let n = stream.read(&buffer, maxLength: buffer.count), n > 0 { body.append(contentsOf: buffer[0..<n]) }
            stream.close()
            r.httpBody = body
        }
        let reply = Self.lock.withLock { () -> Reply in
            Self.requests.append(r)
            return Self.replyWith(r)
        }
        let url = request.url!
        switch reply {
        case let .answer(status, headers, body):
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: headers)!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: body)
            client?.urlProtocolDidFinishLoading(self)
        case let .fail(code):
            client?.urlProtocol(self, didFailWithError: URLError(code))
        case let .redirect(to):
            let response = HTTPURLResponse(url: url, statusCode: 301, httpVersion: "HTTP/1.1", headerFields: ["Location": to])!
            client?.urlProtocol(self, wasRedirectedTo: URLRequest(url: URL(string: to)!), redirectResponse: response)
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocolDidFinishLoading(self)
        case .hang:
            break
        }
    }
}

final class URLSessionTransportTests: XCTestCase {
    private let host = "s3.example.invalid"
    private let stop = StopSignal()
    private var transport: URLSessionTransport!

    override func setUp() {
        transport = URLSessionTransport(host: host, bucket: "b", wifiOnly: true, stop: stop, protocolClasses: [StubProtocol.self])
    }

    override func tearDown() {
        transport.close()
    }

    private func request(_ method: String = "GET", _ url: String? = nil, body: [UInt8]? = nil, limit: Int = 4096) -> HTTPRequest {
        HTTPRequest(method: method, url: url ?? "https://\(host)/b/phone/repo.json", headers: [("Authorization", "AWS4-HMAC-SHA256 test"), ("x-amz-date", "20261229T000000Z")],
                    body: body, limit: limit)
    }

    func testARequestIsSentAsItIsAndItsAnswerComesBack() throws {
        StubProtocol.reset { _ in .answer(200, ["ETag": "\"abc\""], Data("hello".utf8)) }
        let r = try transport.send(request("PUT", body: [1, 2, 3]))
        XCTAssertEqual(r.status, 200)
        XCTAssertEqual(r.body, Array("hello".utf8))
        XCTAssertEqual(r.header("etag"), "\"abc\"")
        let sent = try XCTUnwrap(StubProtocol.seen.first)
        XCTAssertEqual(sent.httpMethod, "PUT")
        XCTAssertEqual(sent.httpBody, Data([1, 2, 3]))
        XCTAssertEqual(sent.value(forHTTPHeaderField: "Authorization"), "AWS4-HMAC-SHA256 test")
        XCTAssertEqual(sent.value(forHTTPHeaderField: "x-amz-date"), "20261229T000000Z")
    }

    func testARedirectIsNotFollowedAndComesBackAsItIs() throws {
        StubProtocol.reset { r in r.url?.host == "s3.example.invalid" ? .redirect("https://elsewhere.example.invalid/b/phone/repo.json") : .answer(200, [:], Data()) }
        let r = try transport.send(request())
        XCTAssertEqual(r.status, 301)
        XCTAssertEqual(StubProtocol.seen.compactMap { $0.url?.host }, ["s3.example.invalid"], "nothing was sent to the other host")
    }

    func testOnlyTheSavedHostOverHttpsIsEverAsked() {
        StubProtocol.reset { _ in .answer(200, [:], Data()) }
        for url in [
            "http://s3.example.invalid/b/k", "https://other.example.invalid/b/k", "https://s3.example.invalid:8443/b/k", "https://user@s3.example.invalid/b/k",
            "https://s3.example.invalid.evil.invalid/b/k", "https://s3.example.invalid/other/k", "https://s3.example.invalid/bb/k",
        ] {
            XCTAssertThrowsError(try transport.send(request("GET", url)), url) { XCTAssertEqual($0 as? NetError, .consentRequired) }
        }
        XCTAssertTrue(StubProtocol.seen.isEmpty)
        XCTAssertTrue(HostGuard.allows(URL(string: "https://S3.example.invalid:443/b")!, host: host, bucket: "b"))
    }

    func testAtMostOneByteOverTheLimitIsKept() throws {
        StubProtocol.reset { _ in .answer(200, [:], Data(count: 10_000)) }
        XCTAssertEqual(try transport.send(request(limit: 100)).body.count, 101)
        XCTAssertEqual(try transport.send(request(limit: 20_000)).body.count, 10_000)
    }

    func testFailuresAreTheCoresClasses() {
        for (code, want) in [(URLError.Code.notConnectedToInternet, NetError.unreachable), (.timedOut, .unreachable), (.serverCertificateUntrusted, .unreachable),
                             (.serverCertificateHasBadDate, .certificateDates), (.serverCertificateNotYetValid, .certificateDates)] {
            StubProtocol.reset { _ in .fail(code) }
            XCTAssertThrowsError(try transport.send(request()), "\(code)") { XCTAssertEqual($0 as? NetError, want, "\(code)") }
        }
    }

    func testAStopCutsAWaitingRequestOff() {
        StubProtocol.reset { _ in .hang }
        let stop = stop
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.3) { stop.request() }
        let started = Date()
        XCTAssertThrowsError(try transport.send(request())) { XCTAssertTrue($0 is Stopped, "\($0)") }
        XCTAssertLessThan(Date().timeIntervalSince(started), 5)
        XCTAssertThrowsError(try transport.send(request())) { XCTAssertTrue($0 is Stopped) }
    }

    func testNoCookieIsKeptOrSent() throws {
        StubProtocol.reset { _ in .answer(200, ["Set-Cookie": "id=1; Path=/"], Data()) }
        _ = try transport.send(request())
        _ = try transport.send(request())
        XCTAssertNil(StubProtocol.seen.last?.value(forHTTPHeaderField: "Cookie"))
    }

    func testTheSessionIsEphemeralTls12AndKeepsToWiFiWhenAsked() {
        let c = transport.session.configuration
        XCTAssertEqual(c.tlsMinimumSupportedProtocolVersion, .TLSv12)
        XCTAssertFalse(c.allowsCellularAccess)
        XCTAssertFalse(c.allowsExpensiveNetworkAccess)
        XCTAssertNil(c.httpCookieStorage)
        XCTAssertNil(c.urlCache)
        let any = URLSessionTransport(host: host, bucket: "b", wifiOnly: false, stop: stop)
        XCTAssertTrue(any.session.configuration.allowsCellularAccess)
        any.close()
    }
}
