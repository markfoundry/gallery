import XCTest
@testable import GalleryCore

/// The S3 documentation's worked examples for Signature Version 4 (header form), the Kotlin tests' own vector, and the share fixture's presigned address.
/// The example key is put together at runtime, so no key-shaped text sits in the source.
final class SigV4Tests: XCTestCase {
    private let credentials = BucketCredentials(keyId: ["AK", "IA", "IOSFODNN7", "EXAMPLE"].joined(), appKey: ["wJalrXUtnFEMI", "/K7MDENG/", "bPxRfiCY", "EXAMPLE", "KEY"].joined())
    private let date = "20130524T000000Z"
    private let host = "examplebucket.s3.amazonaws.com"

    func testGetObjectWithARangeMatchesThePublishedSignature() {
        let s = SigV4.sign(credentials, region: "us-east-1", method: "GET", path: "/test.txt", query: [], headers: [("Host", host), ("Range", "bytes=0-9")],
                           payloadSha256: SigV4.emptySha256, amzDate: date)
        XCTAssertEqual(s.signedHeaders, "host;range;x-amz-content-sha256;x-amz-date")
        XCTAssertEqual(s.signature, "f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41")
        XCTAssertEqual(s.headers.map(\.0), ["x-amz-date", "x-amz-content-sha256", "Authorization"])
        XCTAssertEqual(
            s.headers[2].1,
            "AWS4-HMAC-SHA256 Credential=\(credentials.keyId)/20130524/us-east-1/s3/aws4_request, SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, "
                + "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"
        )
    }

    func testPutObjectWithADollarInItsNameMatchesThePublishedSignature() {
        let hash = Crypto.sha256Hex(Bytes.utf8("Welcome to Amazon S3."))
        XCTAssertEqual(hash, "44ce7dd67c959e0d3524ffac1771dfbba87d2b6b4b4e99e42034a8b803f8b072")
        let headers = [("Host", host), ("Date", "Fri, 24 May 2013 00:00:00 GMT"), ("x-amz-storage-class", "REDUCED_REDUNDANCY")]
        let s = SigV4.sign(credentials, region: "us-east-1", method: "PUT", path: "/test$file.text", query: [], headers: headers, payloadSha256: hash, amzDate: date)
        XCTAssertEqual(s.signedHeaders, "date;host;x-amz-content-sha256;x-amz-date;x-amz-storage-class")
        XCTAssertEqual(s.signature, "98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd")
    }

    func testAQueryWithAValuelessNameKeepsItsEqualsSign() {
        let s = SigV4.sign(credentials, region: "us-east-1", method: "GET", path: "/", query: [("lifecycle", "")], headers: [("Host", host)], payloadSha256: SigV4.emptySha256, amzDate: date)
        XCTAssertEqual(s.signature, "fea454ca298b7da1c68078a5d1bdbfbbe0d65c699e0f91ac7a200a0136783543")
    }

    func testAListWithTwoQueryPartsIsSortedByName() {
        let s = SigV4.sign(credentials, region: "us-east-1", method: "GET", path: "/", query: [("prefix", "J"), ("max-keys", "2")], headers: [("Host", host)],
                           payloadSha256: SigV4.emptySha256, amzDate: date)
        XCTAssertEqual(s.signature, "34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7")
        XCTAssertEqual(SigV4.canonicalQuery([("prefix", "J"), ("max-keys", "2")]), "max-keys=2&prefix=J")
        XCTAssertEqual(SigV4.canonicalQuery([("a", "2"), ("a", "1"), ("B", "")]), "B=&a=1&a=2", "by bytes: upper case first, then by value")
    }

    /// The Kotlin test's own vector, computed there with Python's `hmac`: a dotted bucket, a space in the key and a slash in a query value.
    func testAPathStyleMultipartPartInAnotherRegionMatchesTheAndroidVector() {
        let s = SigV4.sign(credentials, region: "us-west-004", method: "PUT", path: "/my.bucket/o/ab c", query: [("uploadId", "a/b"), ("partNumber", "2")],
                           headers: [("Host", "s3.us-west-004.backblazeb2.com"), ("Content-Type", "application/octet-stream")], payloadSha256: Crypto.sha256Hex(Bytes.utf8("abc")),
                           amzDate: "20261227T101500Z")
        XCTAssertEqual(s.signedHeaders, "content-type;host;x-amz-content-sha256;x-amz-date")
        XCTAssertEqual(s.signature, "168b3c809931bac284ca2decbff6314b3981b31e7d880866251b00804a75f2a7")
    }

    func testTheSignatureDependsOnEveryPartOfTheRequest() {
        func sig(region: String = "us-east-1", method: String = "GET", path: String = "/b/k", host h: String? = nil, hash: String = SigV4.emptySha256, at: String? = nil,
                 who: BucketCredentials? = nil) -> String {
            SigV4.sign(who ?? credentials, region: region, method: method, path: path, query: [], headers: [("Host", h ?? host)], payloadSha256: hash, amzDate: at ?? date).signature
        }
        let base = sig()
        let others = [
            "region": sig(region: "eu-west-1"), "method": sig(method: "HEAD"), "path": sig(path: "/b/k2"), "host": sig(host: "other.example"),
            "payload": sig(hash: Crypto.sha256Hex([1])), "time": sig(at: "20130524T000001Z"),
            "key": sig(who: BucketCredentials(keyId: credentials.keyId, appKey: credentials.appKey + "x")),
        ]
        for (what, s) in others { XCTAssertNotEqual(s, base, "\(what) is signed") }
        XCTAssertEqual(sig(who: BucketCredentials(keyId: "other", appKey: credentials.appKey)), base, "the key id is named, not signed")
    }

    func testTheEncodingKeepsOnlyUnreservedCharactersAndTheSlashOfAPath() {
        XCTAssertEqual(SigV4.encodePath("/a b/c$d/\u{20AC}"), "/a%20b/c%24d/%E2%82%AC")
        XCTAssertEqual(SigV4.encodePath("A-Za-z0-9._~"), "A-Za-z0-9._~")
        XCTAssertEqual(SigV4.encodeQueryPart("a/b+c*="), "a%2Fb%2Bc%2A%3D")
        XCTAssertEqual(SigV4.encodePath("%"), "%25")
        XCTAssertEqual(SigV4.encodePath("e\u{301}"), "e%CC%81", "no normalisation: the bytes as they are")
    }

    func testTheSignedHeaderValuesAreTrimmedSpacesCollapsedAndNamesLowerCased() {
        func sig(_ headers: [(String, String)]) -> String {
            SigV4.sign(credentials, region: "us-east-1", method: "GET", path: "/", query: [], headers: headers, payloadSha256: SigV4.emptySha256, amzDate: date).signature
        }
        XCTAssertEqual(sig([("Host", host), ("x-amz-meta-a", "  a   b ")]), sig([("Host", host), ("x-amz-meta-a", "a b")]))
        XCTAssertEqual(sig([("HOST", host), ("X-Amz-Meta-A", "a")]), sig([("host", host), ("x-amz-meta-a", "a")]))
        XCTAssertEqual(sig([("Host", "other"), ("host", host)]), sig([("host", host)]), "of two with one name the later wins")
    }

    func testTheCredentialsNeverPrintTheirKey() {
        var dumped = ""
        dump(credentials, to: &dumped)
        for shown in [credentials.description, "\(credentials)", String(reflecting: credentials), dumped] {
            XCTAssertFalse(shown.contains("wJal"), shown)
            XCTAssertFalse(shown.contains(credentials.keyId), shown)
        }
        XCTAssertTrue(credentials.description.contains("hidden"))
    }

    func testTheAmzDateIsUtcInTheSpecsSpelling() {
        XCTAssertEqual(SigV4.amzDate(ms: 0), "19700101T000000Z")
        XCTAssertEqual(SigV4.amzDate(ms: 1_798_540_200_000), "20261229T103000Z")
        XCTAssertEqual(SigV4.amzDate(ms: 1_369_353_600_000), "20130524T000000Z")
        XCTAssertEqual(SigV4.amzDate(ms: 951_782_399_999), "20000228T235959Z")
        XCTAssertEqual(SigV4.amzDate(ms: 951_782_400_000), "20000229T000000Z", "a leap day of a year divisible by 400")
        XCTAssertEqual(SigV4.amzDate(ms: 4_107_542_400_000), "21000301T000000Z", "2100 is no leap year")
        XCTAssertEqual(SigV4.amzDate(ms: -1), "19691231T235959Z")
    }

    /// The share fixture's tier-1 link carries a presigned address made by the Android app's `SigV4.presign`: the same inputs give the same address here.
    func testAPresignedAddressMatchesTheAndroidAppsShareFixture() throws {
        let expected = try Fixtures.json("share/expected.json")
        let bucket = expected["bucket"] as! [String: Any]
        let signing = expected["signing"] as! [String: Any]
        let tier1 = expected["tier1"] as! [String: Any]
        let link = tier1["link"] as! String
        let fragment = link.split(separator: "#", maxSplits: 1)[1].split(separator: ".")
        let url = String(decoding: try XCTUnwrap(Bytes.fromBase64url(String(fragment[3]))), as: UTF8.self)
        let expires = try XCTUnwrap(url.split(separator: "&").first { $0.hasPrefix("X-Amz-Expires=") }.flatMap { Int64($0.dropFirst("X-Amz-Expires=".count)) })
        let host = bucket["host"] as! String
        let path = "/\(bucket["bucket"] as! String)/\(bucket["prefix"] as! String)s/\(tier1["shareId"] as! String)"
        let made = SigV4.presign(BucketCredentials(keyId: signing["id"] as! String, appKey: signing["value"] as! String), region: bucket["region"] as! String, host: host,
                                 path: path, amzDate: signing["amzDate"] as! String, expiresSeconds: expires)
        XCTAssertEqual(made.url, url)
        XCTAssertEqual(SigV4.amzDate(ms: (signing["atMs"] as! NSNumber).int64Value), signing["amzDate"] as! String)
    }

    /// The shared vectors (`vectors/sigv4`, made by the Android app's signer): every request gives the same signature, and every address the same bytes.
    func testEveryRequestOfTheSharedVectorsSignsAsTheAndroidAppSignsIt() throws {
        let v = try Vectors.json("sigv4/sigv4.json")
        let signers = v["signers"] as! [String: [String: [String]]]
        func who(_ c: [String: Any]) -> BucketCredentials {
            let s = signers[c["signer"] as! String]!
            return BucketCredentials(keyId: s["id"]!.joined(), appKey: s["value"]!.joined())
        }
        let pairs = { (c: [String: Any], k: String) -> [(String, String)] in (c[k] as! [[String]]).map { ($0[0], $0[1]) } }
        let header = v["header"] as! [[String: Any]]
        let presigned = v["presigned"] as! [[String: Any]]
        XCTAssertEqual([header.count, presigned.count], [9, 5])
        for c in header {
            let s = SigV4.sign(who(c), region: c["region"] as! String, method: c["method"] as! String, path: c["path"] as! String, query: pairs(c, "query"),
                               headers: pairs(c, "headers"), payloadSha256: c["payload"] as! String, amzDate: c["date"] as! String)
            XCTAssertEqual([s.signedHeaders, s.signature], [c["signedHeaders"] as! String, c["signature"] as! String], c["name"] as! String)
        }
        for c in presigned {
            let p = SigV4.presign(who(c), region: c["region"] as! String, host: c["host"] as! String, path: c["path"] as! String, amzDate: c["date"] as! String,
                                  expiresSeconds: (c["expires"] as! NSNumber).int64Value)
            let url = String(decoding: try XCTUnwrap(Bytes.fromBase64url(c["url"] as! String)), as: UTF8.self)
            XCTAssertEqual([p.signature, p.url], [c["signature"] as! String, url], c["name"] as! String)
        }
    }

    /// The documentation's presigned `GET` example (virtual-host form, 24 hours).
    func testAPresignedAddressMatchesThePublishedExample() {
        let made = SigV4.presign(credentials, region: "us-east-1", host: host, path: "/test.txt", amzDate: date, expiresSeconds: 86400)
        XCTAssertEqual(made.signature, "aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404")
        XCTAssertTrue(made.url.hasPrefix("https://\(host)/test.txt?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=\(credentials.keyId)%2F20130524%2Fus-east-1%2Fs3%2Faws4_request&"))
        XCTAssertTrue(made.url.hasSuffix("&X-Amz-Date=20130524T000000Z&X-Amz-Expires=86400&X-Amz-SignedHeaders=host&X-Amz-Signature=\(made.signature)"))
    }

    /// The Kotlin presign test's own vector (Python's `hmac` over a hand-written canonical request): path style, a dotted bucket, a folder with a space, a week.
    func testAPathStylePresignedAddressMatchesTheAndroidVector() {
        let made = SigV4.presign(credentials, region: "us-west-004", host: "s3.us-west-004.backblazeb2.com", path: "/my.bucket/my photos/s/0123456789abcdef0123456789abcdef",
                                 amzDate: "20261229T103000Z", expiresSeconds: 604_800)
        XCTAssertEqual(made.signature, "c0c3fcb1dfd8344d0e50a135e218ffdf79547d328aab8f196fc64761cc698c86")
        XCTAssertTrue(made.url.hasPrefix("https://s3.us-west-004.backblazeb2.com/my.bucket/my%20photos/s/0123456789abcdef0123456789abcdef?"))
        // In the query form the key id is part of what is signed.
        let other = SigV4.presign(BucketCredentials(keyId: credentials.keyId + "X", appKey: credentials.appKey), region: "us-west-004", host: "s3.us-west-004.backblazeb2.com",
                                  path: "/my.bucket/my photos/s/0123456789abcdef0123456789abcdef", amzDate: "20261229T103000Z", expiresSeconds: 604_800)
        XCTAssertNotEqual(other.signature, made.signature)
    }
}
