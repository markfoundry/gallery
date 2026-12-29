import XCTest
@testable import GalleryCore

/// A ranged read of an original and the `Content-Range` it must come back with (docs/CLOUD_BACKUP.md sections 4 and 12), ported from the Kotlin
/// `CloudFormatTest` and `CloudStrictnessTest`.
final class RangedTests: XCTestCase {
    private let master: [UInt8] = (0..<32).map { UInt8(truncatingIfNeeded: $0 * 5 + 3) }
    private lazy var keys = CloudKeys(master: master)
    private lazy var id = keys.id(sourceKey: "DCIM/IMG_1.jpg", size: 10, modifiedMs: 1_700_000_000_000)
    private let c = CloudFormat.chunkSize(CloudFormat.kindOriginal)
    private let salt = [UInt8](repeating: 9, count: 16)

    private func entry(size: Int64) -> CloudEntry {
        CloudEntry(id: Bytes.hex(id), name: "IMG_1.jpg", folder: "DCIM/", mime: "image/jpeg", size: size, modifiedMs: 1_700_000_000_000, takenMs: 1, width: 1, height: 1,
                   privateFolder: false, sha256: nil, thumbnail: true, atMs: 1)
    }

    private func plain(_ n: Int, _ seed: Int) -> [UInt8] { (0..<n).map { UInt8(truncatingIfNeeded: $0 &* 7 &+ seed) } }

    /// An original whose metadata block says [said] bytes (the real length when nil).
    private func original(_ data: [UInt8], said: Int64? = nil) throws -> [UInt8] {
        let fresh = CloudFormat.withSalt(master, kind: CloudFormat.kindOriginal, id: id, salt: salt)
        let block = try CloudFormat.sealMeta(master, id: id, header: fresh.header, json: entry(size: said ?? Int64(data.count)).blockJson())
        return try CloudSeal.sealWith(fresh, kind: CloudFormat.kindOriginal, id: id, metaBlock: block, plain: data)
    }

    private func honest(_ object: [UInt8]) -> (Int64, Int64) -> RangedAnswer {
        { from, to in RangedAnswer(status: 206, contentRange: "bytes \(from)-\(to)/\(object.count)", bytes: Array(object[Int(from)...Int(to)])) }
    }

    private func read(_ object: [UInt8], _ a: Int64, _ b: Int64, fetch: ((Int64, Int64) throws -> RangedAnswer)? = nil) throws -> [UInt8] {
        try CloudRanged.read(keys: keys, id: id, headAndMeta: Array(object.prefix(CloudFormat.dataStart(CloudFormat.kindOriginal))), start: a, end: b, fetch: fetch ?? honest(object))
    }

    private func reason(_ block: () throws -> Any) -> String? {
        do {
            _ = try block()
            return nil
        } catch {
            return (error as? CloudCryptoError)?.reason ?? "\(type(of: error))"
        }
    }

    func testARangedReadOfAnyWindowGivesTheSameBytesAsTheWholeFile() throws {
        let data = plain(c * 2 + 12345, 5)
        let sealed = try original(data)
        let n = Int64(data.count)
        let C = Int64(c)
        for (a, b) in [(0, 0), (0, 99), (C - 10, C + 10), (C, 2 * C), (2 * C, n - 1), (0, n - 1), (n - 1, n - 1)] as [(Int64, Int64)] {
            XCTAssertEqual(try read(sealed, a, b), Array(data[Int(a)...Int(b)]), "\(a)-\(b)")
        }
        XCTAssertNotNil(reason { try self.read(sealed, 0, n) }, "a range past the end")
        XCTAssertNotNil(reason { try self.read(sealed, 5, 4) })
        XCTAssertNotNil(reason { try self.read(sealed, -1, 4) })
    }

    func testARangedReadNeverFetchesMoreThanTheChunksItNeeds() throws {
        let data = plain(c * 4, 6)
        let sealed = try original(data)
        var asked: [(Int64, Int64)] = []
        _ = try read(sealed, Int64(c) * 2 + 5, Int64(c) * 2 + 50) { from, to in
            asked.append((from, to))
            return self.honest(sealed)(from, to)
        }
        XCTAssertEqual(asked.count, 1, "one ranged request per read")
        XCTAssertEqual(asked[0].1 - asked[0].0 + 1, Int64(c + CloudFormat.tag))
        XCTAssertEqual(asked[0].0, CloudFormat.chunkStart(CloudFormat.kindOriginal, 2))
    }

    func testAServerThatIgnoresTheRangeOrAnswersAnotherOneIsAnErrorNotSomethingToRead() throws {
        let sealed = try original(plain(c * 2 + 10, 12))
        let n = sealed.count
        let answers: [(String, (Int64, Int64) -> RangedAnswer)] = [
            ("a 200", { _, _ in RangedAnswer(status: 200, contentRange: nil, bytes: sealed) }),
            ("a 200 with the right header", { f, t in RangedAnswer(status: 200, contentRange: "bytes \(f)-\(t)/\(n)", bytes: self.honest(sealed)(f, t).bytes) }),
            ("another range", { f, t in RangedAnswer(status: 206, contentRange: "bytes \(f + 1)-\(t + 1)/\(n)", bytes: self.honest(sealed)(f, t).bytes) }),
            ("no Content-Range", { f, t in RangedAnswer(status: 206, contentRange: nil, bytes: self.honest(sealed)(f, t).bytes) }),
            ("another total", { f, t in RangedAnswer(status: 206, contentRange: "bytes \(f)-\(t)/\(n + 1)", bytes: self.honest(sealed)(f, t).bytes) }),
            ("cut short", { f, t in RangedAnswer(status: 206, contentRange: "bytes \(f)-\(t)/\(n)", bytes: Array(self.honest(sealed)(f, t).bytes.prefix(10))) }),
            ("one byte too many", { f, t in RangedAnswer(status: 206, contentRange: "bytes \(f)-\(t)/\(n)", bytes: self.honest(sealed)(f, t).bytes + [0]) }),
        ]
        for (what, answer) in answers { XCTAssertNotNil(reason { try self.read(sealed, 5, 50, fetch: answer) }, what) }
    }

    func testEquivalentSpellingsOfAContentRangeAreAcceptedAndNothingThatIsNotTheRangeAsked() throws {
        let data = plain(c * 2 + 10, 14)
        let sealed = try original(data)
        let n = sealed.count
        func with(_ h: @escaping (Int64, Int64) -> String) throws -> [UInt8] {
            try read(sealed, 5, 50) { f, t in RangedAnswer(status: 206, contentRange: h(f, t), bytes: self.honest(sealed)(f, t).bytes) }
        }
        for ok: (Int64, Int64) -> String in [{ "Bytes \($0)-\($1)/\(n)" }, { "BYTES  \($0)-\($1)/\(n)" }, { "  bytes \($0)-\($1)/\(n)  " }] {
            XCTAssertEqual(try with(ok), Array(data[5...50]))
        }
        let bad: [(String, (Int64, Int64) -> String)] = [
            ("an unknown total", { "bytes \($0)-\($1)/*" }), ("a wrong end", { "bytes \($0)-\($1 - 1)/\(n)" }), ("a wrong start", { "bytes \($0 + 1)-\($1)/\(n)" }),
            ("a wrong total", { "bytes \($0)-\($1)/\(n - 1)" }), ("an equals sign", { "bytes=\($0)-\($1)/\(n)" }), ("another unit", { "items \($0)-\($1)/\(n)" }),
            ("trailing text", { "bytes \($0)-\($1)/\(n)x" }), ("a list of ranges", { "bytes \($0)-\($1)/\(n), bytes 0-1/\(n)" }),
        ]
        for (what, h) in bad { XCTAssertNotNil(reason { try with(h) }, what) }
    }

    func testTheLengthOfARangedReadComesFromTheAuthenticatedMetadataNotFromTheServer() throws {
        let data = plain(c + 100, 13)
        // Metadata that says a bigger file than the object holds: the last chunk is then asked for as a middle one and does not open.
        let lying = try original(data, said: Int64(data.count + c))
        let claimed = CloudFormat.objectLength(CloudFormat.kindOriginal, Int64(data.count + c))
        XCTAssertNotNil(reason {
            try self.read(lying, Int64(c) + 10, Int64(c) + 20) { f, t in
                RangedAnswer(status: 206, contentRange: "bytes \(f)-\(t)/\(claimed)", bytes: Array(lying[Int(f)..<min(lying.count, Int(t) + 1)]))
            }
        })
        XCTAssertEqual(try read(try original(data), Int64(c) + 10, Int64(c) + 20), Array(data[(c + 10)...(c + 20)]))
        // A block of another id, or a head cut short, is refused before any request.
        var asked = 0
        let count: (Int64, Int64) -> RangedAnswer = { _, _ in
            asked += 1
            return RangedAnswer(status: 206, contentRange: nil, bytes: [])
        }
        let good = try original(data)
        XCTAssertNotNil(reason { try CloudRanged.read(keys: self.keys, id: [UInt8](repeating: 3, count: 32), headAndMeta: Array(good.prefix(2088)), start: 0, end: 1, fetch: count) })
        XCTAssertNotNil(reason { try CloudRanged.read(keys: self.keys, id: self.id, headAndMeta: Array(good.prefix(2087)), start: 0, end: 1, fetch: count) })
        XCTAssertEqual(asked, 0)
    }

    func testAMetadataBlockWhoseJsonIsNotValidUtf8OrForAnotherObjectIsRefused() throws {
        let fresh = CloudFormat.withSalt(master, kind: CloudFormat.kindOriginal, id: id, salt: salt)
        func readWith(_ json: [UInt8]) -> String? {
            reason {
                let block = try CloudFormat.sealMeta(self.master, id: self.id, header: fresh.header, json: json)
                return try CloudRanged.read(keys: self.keys, id: self.id, headAndMeta: fresh.header + block, start: 0, end: 0) { _, _ in RangedAnswer(status: 206, contentRange: "bytes 0-0/1", bytes: [0]) }
            }
        }
        let json = entry(size: 10).blockJson()
        let at = json.firstIndex(of: UInt8(ascii: "I"))!
        var broken = json
        broken[at] = 0xFF
        XCTAssertEqual(readWith(json), "the server did not answer the range that was asked", "the good block is read as far as the answer")
        XCTAssertEqual(readWith(broken), "the metadata block is not readable")
        var other = entry(size: 10)
        other.id = String(repeating: "a", count: 64)
        XCTAssertEqual(readWith(other.blockJson()), "the metadata is for another object")
    }

    // MARK: Content-Range

    func testAContentRangeIsAcceptedInTheSpellingsTheSpecNames() {
        XCTAssertTrue(ContentRange.isExactly("bytes 0-2087/5000", from: 0, to: 2087, total: 5000))
        XCTAssertTrue(ContentRange.isExactly("  Bytes   0-2087/5000 ", from: 0, to: 2087, total: 5000), "the unit in any case, spaces around the value")
        for bad in ["bytes 0-2087/*", "bytes 0-2088/5000", "bytes 1-2087/5000", "bytes 0-2087/5001", "items 0-2087/5000", "bytes=0-2087/5000", "bytes 0-2087", "bytes -1-5/10",
                    "bytes 0 - 2087/5000", "", "bytes", "bytes0-2087/5000", "bytes 0-2087/99999999999999999999"] {
            XCTAssertFalse(ContentRange.isExactly(bad, from: 0, to: 2087, total: 5000), "[\(bad)]")
        }
        XCTAssertFalse(ContentRange.isExactly(nil, from: 0, to: 2087, total: 5000))
    }

    func testAContentRangeNumberHasNoLeadingZerosAndOnlyAsciiSpacesAreTrimmed() {
        for bad in ["bytes 00-2087/5000", "bytes 0-02087/5000", "bytes 0-2087/05000", "bytes 0-2087/005000", "bytes 000-2087/5000"] {
            XCTAssertFalse(ContentRange.isExactly(bad, from: 0, to: 2087, total: 5000), "[\(bad)]")
        }
        for bad in ["\u{a0}bytes 0-2087/5000", "bytes 0-2087/5000\u{a0}", "\u{3000}bytes 0-2087/5000", "bytes 0-2087/5000\u{c}", "bytes\u{a0}0-2087/5000",
                    "bytes 0-2087/\u{665}\u{660}\u{660}\u{660}", "\tbytes 0-2087/5000", "bytes\t0-2087/5000", "b\u{131}tes 0-2087/5000"] {
            let shown = "\(bad.unicodeScalars.map { String($0.value, radix: 16) })"
            XCTAssertFalse(ContentRange.isExactly(bad, from: 0, to: 2087, total: 5000), shown)
            XCTAssertFalse(ContentRange.starts(bad, count: 2088, total: nil), shown + " as a head read")
        }
        XCTAssertTrue(ContentRange.starts("bytes 0-2087/5000", count: 2088, total: nil))
        XCTAssertFalse(ContentRange.starts("bytes 0-2087/5000", count: 2088, total: 5001), "a head read of another length than the object's is no read of it")
        XCTAssertTrue(ContentRange.starts("bytes 0-2087/5000", count: 2088, total: 5000))
        XCTAssertFalse(ContentRange.starts("bytes 0-2087/05000", count: 2088, total: 5000))
        XCTAssertFalse(ContentRange.starts("bytes 1-2088/5000", count: 2088, total: nil))
    }
}
