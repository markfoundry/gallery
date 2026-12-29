import XCTest
@testable import GalleryCore

/// The kind 5 reader (docs/WEB_SHARING.md section 3) against the Android app's share fixtures (`WebShareFixturesTest.kt` on feat/share-core).
final class ShareTests: XCTestCase {
    private func expected() throws -> [String: Any] { try Fixtures.json("share/expected.json") }

    private func link(_ tier: Int) throws -> ShareLink {
        let text = String(decoding: try Fixtures.bytes("share/link-tier\(tier).txt"), as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        return try XCTUnwrap(ShareLink.parse(text))
    }

    func testBothFixtureLinksOpenTheirManifestsToTheBytesTheAndroidAppSealed() throws {
        let x = try expected()
        for tier in [1, 2] {
            let t = x["tier\(tier)"] as! [String: Any]
            let l = try link(tier)
            XCTAssertEqual(l.tier.rawValue, tier)
            XCTAssertEqual(l.shareId, t["shareId"] as? String)
            XCTAssertEqual(l.s, Bytes.fromBase64url(t["s"] as! String))
            XCTAssertEqual(l.manifestUrl != nil, tier == 1)
            let plain = try l.openManifest(try Fixtures.bytes("share/bucket/phone/s/\(l.shareId)"))
            XCTAssertEqual(plain, Bytes.fromBase64url(t["manifest"] as! String))
            XCTAssertEqual(Crypto.sha256Hex(plain), t["manifestSha256"] as? String)
            XCTAssertEqual(ShareManifest.read(plain, tier: tier == 1 ? .service : .presigned), .damaged, "a manifest of the other tier is not read")
        }
        XCTAssertFalse("\(try link(1))".contains(x["tier1"].flatMap { ($0 as? [String: Any])?["s"] as? String } ?? "-"))
    }

    func testTheManifestNamesTheItemAndItsKeysOpenTheOriginalAndTheThumbnail() throws {
        let x = try expected()
        let item = x["item"] as! [String: Any]
        let l = try link(1)
        guard case .ok(let m) = ShareManifest.read(try l.openManifest(try Fixtures.bytes("share/bucket/phone/s/\(l.shareId)")), tier: .presigned) else { return XCTFail("not read") }
        XCTAssertEqual(m.endMs, (x["tier1"] as! [String: Any])["endMs"] as? Int64)
        let i = try XCTUnwrap(m.items.first)
        XCTAssertEqual(m.items.count, 1)
        XCTAssertEqual(i.id, item["id"] as? String)
        XCTAssertEqual(i.name, item["name"] as? String)
        XCTAssertEqual(i.mime, item["mime"] as? String)
        XCTAssertEqual(i.size, item["size"] as? Int64)
        XCTAssertEqual([i.width, i.height], [Int32(item["width"] as! Int), Int32(item["height"] as! Int)])
        XCTAssertEqual(i.takenMs, item["dt"] as? Int64)
        XCTAssertEqual(i.original, Bytes.fromBase64url(item["ko"] as! String))
        XCTAssertTrue(i.originalUrl!.hasPrefix("https://fixture.invalid/fixture-bucket/phone/o/\(i.id)?"))
        let original = try i.open(original: try Fixtures.bytes("share/bucket/phone/o/\(i.id)"))
        XCTAssertEqual(Crypto.sha256Hex(original), item["sha256"] as? String)
        XCTAssertEqual(Crypto.sha256Hex(try i.open(thumbnail: try Fixtures.bytes("share/bucket/phone/t/\(i.id)"))), item["thumbSha256"] as? String)
        // The key opens that one object and nothing else, and a cut object is refused before it is opened.
        XCTAssertThrowsError(try i.open(original: Array(try Fixtures.bytes("share/bucket/phone/o/\(i.id)").dropLast())))
        XCTAssertThrowsError(try i.open(thumbnail: try Fixtures.bytes("share/bucket/phone/o/\(i.id)")))
        XCTAssertEqual("\(i)", "Item(hidden)")
        // A link whose size is not the object's is refused before anything is opened.
        let wrongSize = Bytes.utf8("{\"sv\":1,\"c\":1,\"e\":0,\"i\":[{\"id\":\"\(i.id)\",\"n\":\"a\",\"s\":\(i.size - 1),\"k\":\"\(item["ko"] as! String)\"}]}")
        guard case .ok(let w) = ShareManifest.read(wrongSize, tier: .service) else { return XCTFail("not read") }
        XCTAssertThrowsError(try w.items[0].open(original: try Fixtures.bytes("share/bucket/phone/o/\(i.id)")))
    }

    func testALinkIsExactlyOneOfTheTwoForms() throws {
        let good = String(decoding: try Fixtures.bytes("share/link-tier2.txt"), as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        let fragment = String(good.split(separator: "#")[1])
        let p = fragment.split(separator: ".").map(String.init)
        XCTAssertNotNil(ShareLink.parse(good))
        for bad in [
            "http://viewer.invalid/#" + fragment, "https://viewer.invalid:8443/#" + fragment, "https://viewer.invalid/x#" + fragment, "https://viewer.invalid/?q=1#" + fragment,
            "https://user@viewer.invalid/#" + fragment, "https://10.0.0.1/#" + fragment, "https://localhost/#" + fragment, "https://viewer.invalid/#",
            "https://viewer.invalid/#3.\(p[1]).\(p[2])", "https://viewer.invalid/#02.\(p[1]).\(p[2])", "https://viewer.invalid/#2.\(p[1]).\(p[2]).extra",
            "https://viewer.invalid/#2.\(p[1]).\(p[2].uppercased())", "https://viewer.invalid/#2.\(p[1])=.\(p[2])", "https://viewer.invalid/#2.\(p[1].dropLast()).\(p[2])",
            "https://viewer.invalid/#1.\(p[1]).\(p[2])",
        ] {
            XCTAssertNil(ShareLink.parse(bad), bad)
        }
        // A tier 1 address that is not https, or is not of this manifest, is no link.
        for url in ["http://fixture.invalid/b/phone/s/\(p[2])", "https://fixture.invalid/b/phone/s/" + String(repeating: "a", count: 32), "https://fixture.invalid/b/phone/s/\(p[2])#x"] {
            XCTAssertNil(ShareLink.parse("https://viewer.invalid/#1.\(p[1]).\(p[2]).\(Bytes.base64url(Bytes.utf8(url)))"), url)
        }
        XCTAssertNotNil(ShareLink.parse("https://viewer.invalid/#1.\(p[1]).\(p[2]).\(Bytes.base64url(Bytes.utf8("https://fixture.invalid/b/phone/s/\(p[2])?X-Amz-Signature=0")))"))
    }

    func testAManifestIsReadStrictly() throws {
        let k = Bytes.base64url([UInt8](repeating: 7, count: 32))
        let id = String(repeating: "a", count: 64)
        func item(_ extra: String = "", id: String = id, size: String = "3", key: String? = nil) -> String { "{\"id\":\"\(id)\",\"n\":\"a.jpg\",\"s\":\(size),\"k\":\"\(key ?? k)\"\(extra)}" }
        // The same 32 bytes with the two unused bits of the last character set: Foundation reads it, the share format does not.
        let loose = String(k.dropLast()) + "d"
        XCTAssertEqual(k.last, "c")
        XCTAssertEqual(Bytes.fromBase64url(loose), [UInt8](repeating: 7, count: 32))
        func manifest(_ items: [String], head: String = "\"sv\":1,\"c\":5,\"e\":0") -> [UInt8] { Bytes.utf8("{\(head),\"i\":[\(items.joined(separator: ","))]}") }
        guard case .ok(let m) = ShareManifest.read(manifest([item()]), tier: .service) else { return XCTFail("a plain manifest") }
        XCTAssertEqual(m.items[0].mime, "")
        XCTAssertFalse(m.items[0].hasThumbnail)
        XCTAssertEqual(ShareManifest.read(manifest([item()], head: "\"sv\":2,\"c\":5,\"e\":0"), tier: .service), .newer)
        XCTAssertEqual(ShareManifest.read(Bytes.utf8("{\"sv\":2,\"anything\":true}"), tier: .service), .newer, "a newer link whatever it holds")
        let damaged: [[UInt8]] = [
            manifest([item(), item()]), manifest([]), manifest(Array(repeating: item(), count: 501)), manifest([item(id: id.uppercased())]), manifest([item(key: Bytes.base64url([1]))]),
            manifest([item(key: k + "A")]), manifest([item(key: loose)]), manifest([item(size: "-1")]), manifest([item(size: "3.0")]), manifest([item(",\"w\":2147483648")]), manifest([item(",\"tk\":5")]), manifest([item(",\"u\":{\"o\":\"https://h/b/o/\(id)\"}")]),
            manifest([item()], head: "\"sv\":1,\"c\":5"), manifest([item()], head: "\"sv\":1,\"c\":5,\"e\":-1"), manifest([item()], head: "\"sv\":0,\"c\":5,\"e\":0"),
            manifest([item()], head: "\"sv\":1.0,\"c\":5,\"e\":0"), [0xEF, 0xBB, 0xBF] + manifest([item()]), [UInt8](repeating: 0x20, count: ShareLink.maxPlain + 1),
        ]
        for (n, d) in damaged.enumerated() { XCTAssertEqual(ShareManifest.read(d, tier: .service), .damaged, "case \(n)") }
        // Tier 1: the addresses name the item's own objects, and the thumbnail's goes with its key.
        let tk = ",\"tk\":\"\(k)\""
        XCTAssertNotNil({ if case .ok = ShareManifest.read(manifest([item(tk + ",\"u\":{\"o\":\"https://h.example/b/o/\(id)?x=1\",\"th\":\"https://h.example/b/t/\(id)\"}")]), tier: .presigned) { return 1 } else { return nil } }())
        for u in ["{\"o\":\"https://h.example/b/o/\(id)\"}", "{\"o\":\"https://h.example/b/o/x\",\"th\":\"https://h.example/b/t/\(id)\"}", "{\"o\":\"http://h.example/b/o/\(id)\",\"th\":\"https://h.example/b/t/\(id)\"}",
                  "{\"o\":\"https://:x@h.example/b/o/\(id)\",\"th\":\"https://h.example/b/t/\(id)\"}", "{\"o\":\"https://h.example/b/o/\(id)#f\",\"th\":\"https://h.example/b/t/\(id)\"}"] {
            XCTAssertEqual(ShareManifest.read(manifest([item(tk + ",\"u\":\(u)")]), tier: .presigned), .damaged, u)
        }
    }
}
