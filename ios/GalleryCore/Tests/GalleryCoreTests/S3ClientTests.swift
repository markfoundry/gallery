import CryptoKit
import XCTest
@testable import GalleryCore

/// A transport that answers from a script and keeps every request.
final class CannedTransport: Transport {
    var sent: [HTTPRequest] = []
    var answer: (HTTPRequest, Int) throws -> HTTPResponse

    init(_ answer: @escaping (HTTPRequest, Int) throws -> HTTPResponse) { self.answer = answer }

    func send(_ request: HTTPRequest) throws -> HTTPResponse {
        sent.append(request)
        return try answer(request, sent.count)
    }

    static func ok(_ body: String = "", headers: [(String, String)] = []) -> HTTPResponse { HTTPResponse(status: 200, headers: headers, body: Bytes.utf8(body)) }

    static func error(_ status: Int, _ code: String? = nil, headers: [(String, String)] = []) -> HTTPResponse {
        HTTPResponse(status: status, headers: headers, body: Bytes.utf8(code.map { "<Error><Code>\($0)</Code><Message>m</Message></Error>" } ?? ""))
    }
}

/// The request layer (`S3Client.kt`, `BucketGateway.kt`, `CloudFailures.kt`) over canned answers: what is sent, what is read, and how failures are weighed.
final class S3ClientTests: XCTestCase {
    private let address = BucketAddress(host: "s3.us-west-004.backblazeb2.com", bucket: "my.bucket", prefix: "phone/", region: "us-west-004")
    private let clock = FakeClock()
    private let stop = StopSignal()
    private var slept: [Int64] = []
    private var allowed = true
    private let pair = BucketCredentials(keyId: "key-id", appKey: ["fake", "app", "value"].joined(separator: "-"))

    private func client(_ t: CannedTransport) -> S3Client {
        S3Client(address: address, access: { [pair] in pair }, transport: t, clock: clock, consent: { [unowned self] in allowed }, stop: stop,
                 sleep: { [unowned self] in slept.append($0); clock.now += $0 })
    }

    private func header(_ r: HTTPRequest, _ name: String) -> String? { r.headers.first { $0.0.lowercased() == name.lowercased() }?.1 }

    /// The value of [name] in the query of [url], as sent.
    private func query(_ url: String, _ name: String) -> String? {
        url.split(separator: "?").last?.split(separator: "&").map { $0.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false) }.first { $0[0] == name }.map { String($0[1]) }
    }

    // MARK: what is sent

    func testARequestIsPathStyleSignedOverTheRealHashWithOnlyTheAllowedHeaders() throws {
        let t = CannedTransport { _, _ in CannedTransport.ok(headers: [("ETag", "\"\(Bytes.hex(Insecure.MD5.hash(data: Bytes.utf8("abc"))))\"")]) }
        try client(t).put("o/ab c", Bytes.utf8("abc"), tag: "T")
        let r = t.sent[0]
        XCTAssertEqual(r.method, "PUT")
        XCTAssertEqual(r.url, "https://s3.us-west-004.backblazeb2.com/my.bucket/phone/o/ab%20c")
        XCTAssertEqual(header(r, "x-amz-content-sha256"), Crypto.sha256Hex(Bytes.utf8("abc")), "the real hash, never UNSIGNED-PAYLOAD")
        XCTAssertEqual(header(r, "x-amz-meta-gcb-m"), "T")
        XCTAssertEqual(header(r, "User-Agent"), "cloud-backup/1")
        XCTAssertEqual(Set(r.headers.map { $0.0.lowercased() }), ["content-type", "x-amz-meta-gcb-m", "x-amz-date", "x-amz-content-sha256", "authorization", "user-agent"])
        let expected = SigV4.sign(pair, region: "us-west-004", method: "PUT", path: "/my.bucket/phone/o/ab c", query: [],
                                  headers: [("Content-Type", "application/octet-stream"), ("x-amz-meta-gcb-m", "T"), ("Host", address.host)],
                                  payloadSha256: Crypto.sha256Hex(Bytes.utf8("abc")), amzDate: SigV4.amzDate(ms: clock.now))
        XCTAssertEqual(header(r, "Authorization"), expected.headers[2].1)
        XCTAssertNil(header(r, "Cookie"))
    }

    func testNoConsentMeansNoRequestAndAThreeHundredIsNeverFollowed() throws {
        allowed = false
        let t = CannedTransport { _, _ in CannedTransport.ok() }
        XCTAssertThrowsError(try client(t).head("o/a")) { XCTAssertEqual($0 as? NetError, .consentRequired) }
        XCTAssertTrue(t.sent.isEmpty)
        allowed = true
        let moved = CannedTransport { _, _ in HTTPResponse(status: 301, headers: [("Location", "https://elsewhere.invalid/")], body: []) }
        XCTAssertThrowsError(try client(moved).head("o/a")) { XCTAssertEqual(CloudErrors.classify($0) as? CloudFailure, CloudFailure(.wrongEndpoint)) }
        XCTAssertEqual(moved.sent.count, 1, "a redirect is not tried again")
    }

    // MARK: listings

    func testAListingFollowsItsContinuationTokenAndStripsThePrefix() throws {
        let t = CannedTransport { r, n in
            n == 1
                ? CannedTransport.ok("<ListBucketResult><IsTruncated>true</IsTruncated><NextContinuationToken>t&amp;1</NextContinuationToken><Contents><Key>phone/o/a&amp;b</Key><Size>12</Size></Contents></ListBucketResult>")
                : CannedTransport.ok("<ListBucketResult><IsTruncated>false</IsTruncated><Contents><Key>phone/o/c</Key><Size>3</Size></Contents><Contents><Key>other/o/d</Key><Size>1</Size></Contents></ListBucketResult>")
        }
        let all = try client(t).listAll("o/")
        XCTAssertEqual(all, [S3Object(key: "o/a&b", size: 12), S3Object(key: "o/c", size: 3)])
        XCTAssertEqual(t.sent.count, 2)
        XCTAssertEqual(query(t.sent[0].url, "list-type"), "2")
        XCTAssertEqual(query(t.sent[0].url, "prefix"), "phone%2Fo%2F")
        XCTAssertNil(query(t.sent[0].url, "continuation-token"))
        XCTAssertEqual(query(t.sent[1].url, "continuation-token"), "t%261", "the bucket's text unescaped, then encoded for the query")
    }

    func testOpenUploadsAreListedWithTheirMarkersAndStartTimes() throws {
        let t = CannedTransport { _, n in
            n == 1
                ? CannedTransport.ok("<R><IsTruncated>true</IsTruncated><NextKeyMarker>phone/o/a</NextKeyMarker><NextUploadIdMarker>u1</NextUploadIdMarker><Upload><Key>phone/o/a</Key><UploadId>u1</UploadId><Initiated>2026-12-28T10:30:00.000Z</Initiated></Upload></R>")
                : CannedTransport.ok("<R><IsTruncated>false</IsTruncated><Upload><Key>phone/o/b</Key><UploadId>u2</UploadId><Initiated>soon</Initiated></Upload></R>")
        }
        let ups = try client(t).listUploads("o/")
        XCTAssertEqual(ups, [OpenUpload(key: "o/a", uploadId: "u1", initiatedMs: 1_798_453_800_000), OpenUpload(key: "o/b", uploadId: "u2", initiatedMs: 0)])
        XCTAssertTrue(t.sent[1].url.contains("key-marker=phone%2Fo%2Fa") && t.sent[1].url.contains("upload-id-marker=u1"))
    }

    // MARK: objects

    func testAMissingObjectIsNilAndAMissingBucketIsNoBucket() throws {
        XCTAssertNil(try client(CannedTransport { _, _ in CannedTransport.error(404, "NoSuchKey") }).get("o/a"))
        XCTAssertNil(try client(CannedTransport { _, _ in CannedTransport.error(404) }).head("o/a"))
        XCTAssertThrowsError(try client(CannedTransport { _, _ in CannedTransport.error(404, "NoSuchBucket") }).get("o/a")) {
            XCTAssertEqual(CloudErrors.classify($0) as? CloudFailure, CloudFailure(.noBucket))
        }
        let head = try client(CannedTransport { _, _ in CannedTransport.ok(headers: [("content-length", "4552"), ("X-Amz-Meta-Gcb-M", "T")]) }).head("o/a")
        XCTAssertEqual(head?.length, 4552)
        XCTAssertEqual(head?.tag, "T")
    }

    func testAKeyObjectOrMarkerOverFourKibIsNotOneOfOurs() throws {
        let big = CannedTransport { _, _ in HTTPResponse(status: 200, headers: [], body: [UInt8](repeating: 1, count: 4097)) }
        XCTAssertThrowsError(try client(big).getKeyObject()) { XCTAssertEqual($0 as? CloudFailure, CloudFailure(.badRepository)) }
        XCTAssertEqual(try client(big).getMarker(), [], "a damaged marker, never a failure of the bucket")
        XCTAssertEqual(big.sent.map(\.limit), [4096, 4096])
        let ok = CannedTransport { _, _ in HTTPResponse(status: 200, headers: [], body: [7]) }
        XCTAssertEqual(try client(ok).getKeyObject(), [7])
    }

    func testARangedReadIsReadOnlyFromAPartialAnswerThatSaysTheRangeAsked() throws {
        let partial = CannedTransport { _, _ in HTTPResponse(status: 206, headers: [("Content-Range", "bytes 0-2087/5000")], body: [UInt8](repeating: 3, count: 2088)) }
        XCTAssertEqual(try client(partial).firstBytes("o/a", count: 2088, total: 5000)?.count, 2088)
        XCTAssertNil(try client(partial).firstBytes("o/a", count: 2088, total: 5001), "a head read of another length is not about this object")
        XCTAssertEqual(header(partial.sent[0], "Range"), "bytes=0-2087")
        let whole = CannedTransport { _, _ in HTTPResponse(status: 200, headers: [], body: [UInt8](repeating: 3, count: 5000)) }
        XCTAssertNil(try client(whole).firstBytes("o/a", count: 2088))
        let r = try client(whole).getRanged("o/a", from: 0, to: 9)
        XCTAssertEqual(r?.status, 200)
        XCTAssertEqual(r?.bytes, [], "nothing is read from a server that ignores Range")
        XCTAssertNil(try client(CannedTransport { _, _ in CannedTransport.error(404) }).getRanged("o/a", from: 0, to: 9).flatMap { $0.status == 404 ? nil : $0 })
    }

    // MARK: multipart

    func testAMultipartUploadIsCreatedSentAndCompletedAndA200WithAnErrorIsAnError() throws {
        var completes = 0
        let t = CannedTransport { r, _ in
            if r.method == "POST", r.url.hasSuffix("?uploads=") { return CannedTransport.ok("<R><UploadId>up&amp;1</UploadId></R>") }
            if r.method == "PUT" { return CannedTransport.ok(headers: [("ETag", "\"x-1\"")]) }
            completes += 1
            return completes == 1 ? CannedTransport.ok("<Error><Code>InternalError</Code></Error>") : CannedTransport.ok("<CompleteMultipartUploadResult/>")
        }
        let c = client(t)
        let id = try c.createUpload("o/a", tag: "T")
        XCTAssertEqual(id, "up&1")
        XCTAssertEqual(try c.uploadPart("o/a", uploadId: id, number: 1, [1, 2]), "\"x-1\"")
        XCTAssertTrue(t.sent[1].url.contains("partNumber=1") && t.sent[1].url.contains("uploadId=up%261"))
        try c.complete("o/a", uploadId: id, etags: ["\"x-1\""])
        XCTAssertEqual(completes, 2, "the 200 that carried an <Error> was asked for again")
        XCTAssertEqual(String(decoding: t.sent.last!.body!, as: UTF8.self), "<CompleteMultipartUpload><Part><PartNumber>1</PartNumber><ETag>&quot;x-1&quot;</ETag></Part></CompleteMultipartUpload>")
        XCTAssertEqual(header(t.sent.last!, "Content-Type"), "application/xml")
    }

    func testAnAbortIsOneTryWithNoWaitAndAGoneUploadIsDone() throws {
        let busy = CannedTransport { _, _ in CannedTransport.error(503) }
        XCTAssertThrowsError(try client(busy).abort("o/a", uploadId: "u"))
        XCTAssertEqual(busy.sent.count, 1)
        XCTAssertEqual(slept, [])
        XCTAssertNoThrow(try client(CannedTransport { _, _ in CannedTransport.error(404, "NoSuchUpload") }).abort("o/a", uploadId: "u"))
        XCTAssertNoThrow(try S3Bucket(client: client(CannedTransport { _, _ in CannedTransport.error(403, "AccessDenied") })).abort("o/a", uploadId: "u"), "a refusal is done")
    }

    /// A scoped key without the right to list multipart uploads backs up on Android; on the iPhone it must not end every run at the start as "refused".
    func testAKeyThatMayNotListUploadsGetsNoneAndARunGoesOn() throws {
        let t = CannedTransport { _, _ in CannedTransport.error(403, "AccessDenied") }
        XCTAssertEqual(try S3Bucket(client: client(t)).listUploads("o/"), [])
        XCTAssertEqual(t.sent.count, 1)
        let busy = CannedTransport { _, _ in CannedTransport.error(503) }
        XCTAssertThrowsError(try S3Bucket(client: client(busy)).listUploads("o/"), "a busy bucket is not a refusal")
    }

    // MARK: retries

    func testABusyBucketIsAskedAgainWithBackOffOrItsRetryAfterAndGivesUpAfterFiveTries() throws {
        let t = CannedTransport { _, n in n < 3 ? CannedTransport.error(503, "SlowDown", headers: n == 2 ? [("Retry-After", "3")] : []) : CannedTransport.ok() }
        _ = try client(t).head("o/a")
        XCTAssertEqual(t.sent.count, 3)
        XCTAssertEqual(slept.reduce(0, +), 1000 + 3000)
        slept = []
        let down = CannedTransport { _, _ in CannedTransport.error(500) }
        let c = client(down)
        XCTAssertThrowsError(try c.head("o/a")) { XCTAssertEqual(($0 as? S3Error)?.status, 500) }
        XCTAssertEqual(down.sent.count, 5)
        XCTAssertEqual(slept.reduce(0, +), (1 + 2 + 4 + 8) * 1000)
        XCTAssertEqual(c.failedInARow, 1)
        XCTAssertEqual(S3Client.backoffMs(9), 64_000, "never more than 64 seconds")
        XCTAssertNil(S3Client.retryAfterMs(CannedTransport.error(503, headers: [("Retry-After", "600")])), "a wait past 64 seconds is not taken")
    }

    func testARefusalIsNotAskedAgainAndADroppedConnectionIs() throws {
        for (status, code) in [(404, "NoSuchKey"), (403, "AccessDenied"), (400, "InvalidArgument"), (501, nil)] as [(Int, String?)] {
            let t = CannedTransport { _, _ in CannedTransport.error(status, code) }
            XCTAssertThrowsError(try client(t).put("x/a", [1]))
            XCTAssertEqual(t.sent.count, 1, "\(status)")
        }
        let flaky = CannedTransport { _, n in
            if n < 3 { throw NetError.unreachable }
            return CannedTransport.ok()
        }
        _ = try client(flaky).head("o/a")
        XCTAssertEqual(flaky.sent.count, 3)
        let dates = CannedTransport { _, _ in throw NetError.certificateDates }
        XCTAssertThrowsError(try client(dates).head("o/a")) { XCTAssertEqual(CloudErrors.classify($0) as? CloudFailure, CloudFailure(.clock)) }
        XCTAssertEqual(dates.sent.count, 1, "asking again cannot help")
    }

    func testAStopEndsAWaitAtOnce() throws {
        let t = CannedTransport { _, _ in CannedTransport.error(503) }
        let c = S3Client(address: address, access: { [pair] in pair }, transport: t, clock: clock, consent: { true }, stop: stop, sleep: { [stop] _ in stop.request() })
        XCTAssertThrowsError(try c.head("o/a")) { XCTAssertTrue($0 is Stopped) }
        XCTAssertEqual(t.sent.count, 1)
        XCTAssertEqual(c.failedInARow, 0, "a Stop is never counted against the bucket")
    }

    func testAClockThatIsOffIsPutRightByTheBucketsDateOnce() throws {
        let server = "Tue, 29 Dec 2026 11:30:00 GMT"
        let t = CannedTransport { _, n in n == 1 ? CannedTransport.error(403, "RequestTimeTooSkewed", headers: [("Date", server)]) : CannedTransport.ok() }
        _ = try client(t).head("o/a")
        XCTAssertEqual(header(t.sent[1], "x-amz-date"), "20261229T113000Z", "signed with the bucket's time")
        XCTAssertEqual(slept, [])
        // A plain 403 is blamed on the clock only when the bucket's time is more than five minutes off.
        let plain = CannedTransport { _, _ in CannedTransport.error(403, nil, headers: [("Date", "Tue, 29 Dec 2026 10:33:00 GMT")]) }
        XCTAssertThrowsError(try client(plain).head("o/a")) { XCTAssertEqual(CloudErrors.classify($0) as? CloudFailure, CloudFailure(.wrongKey)) }
        XCTAssertEqual(plain.sent.count, 1)
        let off = CannedTransport { _, _ in CannedTransport.error(403, nil, headers: [("Date", server)]) }
        XCTAssertThrowsError(try client(off).head("o/a"))
        XCTAssertEqual(off.sent.count, 2, "once more with the bucket's time, then the answer stands")
    }

    func testASecondWriteOfOneNameWaitsASecond() throws {
        let md5 = Bytes.hex(Insecure.MD5.hash(data: [1]))
        let t = CannedTransport { _, _ in CannedTransport.ok(headers: [("ETag", md5)]) }
        let c = client(t)
        try c.put("x/a", [1])
        try c.put("x/a", [1])
        XCTAssertEqual(slept.reduce(0, +), 1000)
        try c.put("x/b", [1])
        XCTAssertEqual(slept.reduce(0, +), 1000, "another name does not wait")
    }

    // MARK: the ETag check

    private func etag(_ bytes: [UInt8]) -> String { "\"\(Bytes.hex(Insecure.MD5.hash(data: bytes)))\"" }

    func testAnEtagThatIsNotTheMd5OfWhatWasSentIsAskedForAgain() throws {
        let body: [UInt8] = [1, 2, 3]
        let t = CannedTransport { r, n in
            r.method == "HEAD" ? CannedTransport.ok() : CannedTransport.ok(headers: [("ETag", n == 1 ? "\"" + String(repeating: "0", count: 32) + "\"" : self.etag(r.body ?? []))])
        }
        try client(t).put("o/a", body)
        XCTAssertEqual(t.sent.count, 2)
        // Not an MD5 (a multipart form, another provider's), or an object encrypted with a key of its own: not compared.
        for headers in [[("ETag", "\"abc-2\"")], [("ETag", "\"" + String(repeating: "0", count: 32) + "\""), ("x-amz-server-side-encryption", "aws:kms")]] {
            let other = CannedTransport { _, _ in CannedTransport.ok(headers: headers) }
            try client(other).put("o/a", body)
            XCTAssertEqual(other.sent.count, 1)
        }
    }

    func testTheSameWrongEtagTwiceAtTheRightLengthIsAProviderOfAnotherForm() throws {
        let odd = "\"" + String(repeating: "a", count: 32) + "\""
        let t = CannedTransport { r, _ in
            r.method == "HEAD" ? CannedTransport.ok(headers: [("Content-Length", "3")]) : CannedTransport.ok(headers: [("ETag", odd)])
        }
        let c = client(t)
        try c.put("o/a", [1, 2, 3])
        XCTAssertFalse(c.etagsComparable)
        XCTAssertEqual(t.sent.map(\.method), ["PUT", "PUT", "HEAD"], "the length is asked on the second answer, never the first")
        try c.put("o/b", [4, 5, 6])
        XCTAssertEqual(t.sent.count, 4, "not compared again in this run")
    }

    func testEtagsThatAreNeverTheSameTwiceEndTheRunWhenTheLengthIsRightAndFailTheFileWhenItIsNot() throws {
        for (length, expectRunEnd) in [("3", true), ("2", false)] {
            let t = CannedTransport { r, n in
                r.method == "HEAD" ? CannedTransport.ok(headers: [("Content-Length", length)]) : CannedTransport.ok(headers: [("ETag", "\"" + String(format: "%032x", n) + "\"")])
            }
            XCTAssertThrowsError(try client(t).put("o/a", [1, 2, 3])) { e in
                if expectRunEnd { XCTAssertEqual(e as? CloudFailure, CloudFailure(.unverifiableEtag)) } else { XCTAssertEqual((e as? S3Error)?.code, "ChecksumMismatch") }
            }
            XCTAssertEqual(t.sent.filter { $0.method == "PUT" }.count, 5)
        }
    }

    // MARK: classes

    func testWhatABucketSaysIsWeighedAsTheAndroidEngineDoes() {
        let cases: [(S3Error, CloudWhy?)] = [
            (S3Error(status: 403, code: "InvalidAccessKeyId"), .wrongKey), (S3Error(status: 403, code: "SignatureDoesNotMatch"), .wrongKey), (S3Error(status: 401, code: nil), .wrongKey),
            (S3Error(status: 403, code: nil), .wrongKey), (S3Error(status: 403, code: "AccessDenied", detail: "Storage cap exceeded"), .full), (S3Error(status: 507, code: nil), .full),
            (S3Error(status: 403, code: "cap_exceeded"), .full), (S3Error(status: 404, code: "NoSuchBucket"), .noBucket), (S3Error(status: 403, code: "RequestTimeTooSkewed"), .clock),
            (S3Error(status: 400, code: "AuthorizationHeaderMalformed"), .wrongEndpoint), (S3Error(status: 301, code: "PermanentRedirect"), .wrongEndpoint),
            (S3Error(status: 404, code: "NoSuchKey"), nil), (S3Error(status: 500, code: "InternalError"), nil), (S3Error(status: 403, code: "SomethingElse"), nil),
        ]
        for (e, why) in cases { XCTAssertEqual((CloudErrors.classify(e) as? CloudFailure)?.why, why, "\(e.status) \(e.code ?? "")") }
        XCTAssertEqual(CloudErrors.classify(NetError.consentRequired) as? CloudFailure, CloudFailure(.notAllowed))
        XCTAssertTrue(CloudErrors.classify(Stopped()) is Stopped)
        XCTAssertTrue(CloudErrors.isTransient(NetError.unreachable))
        XCTAssertTrue(CloudErrors.isTransient(S3Error(status: 429, code: nil)))
        XCTAssertFalse(CloudErrors.isTransient(S3Error(status: 505, code: nil)))
        XCTAssertFalse(CloudErrors.isTransient(NetError.certificateDates))
    }

    func testThreeRequestsInARowThatKeptFailingEndTheRunAsNoConnection() throws {
        let t = CannedTransport { _, _ in throw NetError.unreachable }
        let b = S3Bucket(client: client(t))
        for _ in 0..<2 { XCTAssertThrowsError(try b.head("o/a")) { XCTAssertEqual($0 as? NetError, .unreachable) } }
        XCTAssertThrowsError(try b.head("o/a")) { XCTAssertEqual($0 as? CloudFailure, CloudFailure(.noConnection)) }
        XCTAssertEqual(t.sent.count, 15)
    }

    func testTheProtocolsTimesAreReadWithoutALocale() {
        XCTAssertEqual(HTTPDates.rfc1123("Tue, 29 Dec 2026 10:30:00 GMT"), 1_798_540_200_000)
        XCTAssertEqual(HTTPDates.rfc1123("Thu, 01 Jan 1970 00:00:00 GMT"), 0)
        XCTAssertNil(HTTPDates.rfc1123("Tue, 29 Dez 2026 10:30:00 GMT"))
        XCTAssertNil(HTTPDates.rfc1123("2026-12-29"))
        XCTAssertEqual(HTTPDates.iso8601("2026-12-29T10:30:00.000Z"), 1_798_540_200_000)
        XCTAssertEqual(HTTPDates.iso8601("2000-02-29T00:00:00Z"), 951_782_400_000)
        XCTAssertNil(HTTPDates.iso8601("2026-13-29T10:30:00Z"))
    }
}
