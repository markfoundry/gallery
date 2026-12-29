import XCTest
@testable import GalleryCore

/// The container's rules (docs/CLOUD_BACKUP.md section 4), ported from the Kotlin `CloudFormatTest` and `CloudStrictnessTest`.
final class ContainerTests: XCTestCase {
    private let master: [UInt8] = (0..<32).map { UInt8(truncatingIfNeeded: $0 * 5 + 3) }
    private lazy var keys = CloudKeys(master: master)
    private lazy var id = keys.id(sourceKey: "DCIM/IMG_1.jpg", size: 10, modifiedMs: 1_700_000_000_000)

    private let metaJson = Bytes.utf8("{\"v\":1,\"n\":\"IMG_1.jpg\"}")

    private func data(_ n: Int) -> [UInt8] { (0..<n).map { UInt8(truncatingIfNeeded: $0 % 253) } }

    private func sealed(_ kind: UInt8, _ plain: [UInt8], salt: [UInt8] = [UInt8](repeating: 4, count: 16), meta: Bool = true) throws -> [UInt8] {
        let fresh = CloudFormat.withSalt(master, kind: kind, id: id, salt: salt)
        let block = kind == CloudFormat.kindOriginal && meta ? try CloudFormat.sealMeta(master, id: id, header: fresh.header, json: metaJson) : nil
        return try CloudSeal.sealWith(fresh, kind: kind, id: id, metaBlock: block, plain: plain)
    }

    func testAnObjectRoundTripsForEverySizeAroundAChunkBoundaryAndWeighsWhatTheLengthRuleSays() throws {
        let c = CloudFormat.chunkSize(CloudFormat.kindThumb)
        for n in [0, 1, c - 1, c, c + 1, 2 * c, 2 * c + 5, 3 * c - 1] {
            let object = try sealed(CloudFormat.kindThumb, data(n))
            XCTAssertEqual(Int64(object.count), CloudFormat.objectLength(CloudFormat.kindThumb, Int64(n)), "\(n)")
            XCTAssertEqual(CloudFormat.plainLength(CloudFormat.kindThumb, Int64(object.count)), Int64(n))
            XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: object), data(n), "\(n)")
        }
        let big = CloudFormat.chunkSize(CloudFormat.kindOriginal)
        for n in [0, 5, big, big + 1] {
            let object = try sealed(CloudFormat.kindOriginal, data(n))
            XCTAssertEqual(Int64(object.count), CloudFormat.objectLength(CloudFormat.kindOriginal, Int64(n)))
            XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindOriginal, id: id, bytes: object), data(n))
        }
        XCTAssertEqual(CloudFormat.objectLength(CloudFormat.kindThumb, 0), 24 + 16, "an empty file is one empty last chunk")
        XCTAssertEqual(CloudFormat.objectLength(CloudFormat.kindOriginal, 0), 24 + 2064 + 16)
    }

    func testNoContentHasALengthBetweenTwoObjectLengths() {
        let c = Int64(CloudFormat.chunkSize(CloudFormat.kindThumb))
        var lengths = Set<Int64>()
        for p in Int64(0)...(2 * c + 40) { lengths.insert(CloudFormat.objectLength(CloudFormat.kindThumb, p)) }
        for l in Int64(0)...(CloudFormat.objectLength(CloudFormat.kindThumb, 2 * c + 40)) {
            XCTAssertEqual(CloudFormat.plainLength(CloudFormat.kindThumb, l) != nil, lengths.contains(l), "\(l)")
        }
        // A full chunk followed by an empty last one is not a length any content has.
        XCTAssertNil(CloudFormat.plainLength(CloudFormat.kindThumb, 24 + c + 16 + 16))
    }

    func testAChangedByteAnywhereIsRefused() throws {
        let object = try sealed(CloudFormat.kindThumb, data(70_000))
        for at in [0, 3, 4, 5, 6, 8, 23, 24, 100, 65_536 + 24 + 15, object.count - 1] {
            var bad = object
            bad[at] ^= 1
            XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: bad), "byte \(at)")
        }
    }

    func testAStreamCutAtAChunkBoundaryOrInsideAChunkIsRefused() throws {
        let c = CloudFormat.chunkSize(CloudFormat.kindThumb)
        let object = try sealed(CloudFormat.kindThumb, data(2 * c + 100))
        for cut in [24 + c + 16, 24 + 2 * (c + 16), 24 + c + 16 + 7, object.count - 1, 24, 23, 30] {
            XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: Array(object.prefix(cut))), "cut at \(cut)")
        }
    }

    func testReorderedOrSwappedChunksAndObjectsAreRefused() throws {
        let c = CloudFormat.chunkSize(CloudFormat.kindThumb)
        let object = try sealed(CloudFormat.kindThumb, data(2 * c + 100))
        let one = Array(object[24..<24 + c + 16])
        let two = Array(object[24 + c + 16..<24 + 2 * (c + 16)])
        let swapped = Array(object[0..<24]) + two + one + Array(object[(24 + 2 * (c + 16))...])
        XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: swapped))
        // Another id, another kind, another master: nothing opens.
        XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: [UInt8](repeating: 1, count: 32), bytes: object))
        XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindIndex, id: id, bytes: object))
        XCTAssertThrowsError(try CloudSeal.open([UInt8](repeating: 9, count: 32), kind: CloudFormat.kindThumb, id: id, bytes: object))
    }

    func testAFullChunkFollowedByAnEmptyLastChunkIsNotCanonicalAndIsRefused() throws {
        let c = CloudFormat.chunkSize(CloudFormat.kindThumb)
        let fresh = CloudFormat.withSalt(master, kind: CloudFormat.kindThumb, id: id, salt: [UInt8](repeating: 4, count: 16))
        let aad = CloudFormat.aad(fresh.header, id)
        func seal(_ p: [UInt8], _ counter: Int64, _ last: Bool) throws -> [UInt8] { try Crypto.seal(key: fresh.key, nonce: CloudFormat.nonce(counter, last: last), aad: aad, plain: p) }
        XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: fresh.header + (try seal(data(c), 0, true))), data(c))
        XCTAssertThrowsError(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: fresh.header + (try seal(data(c), 0, false)) + (try seal([], 1, true))))
        XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: fresh.header + (try seal([], 0, true))), [])
        XCTAssertEqual(try CloudSeal.open(master, kind: CloudFormat.kindThumb, id: id, bytes: fresh.header + (try seal(data(c), 0, false)) + (try seal([7], 1, true))).count, c + 1)
    }

    func testTheNonceIsAnElevenByteCounterAndTheLastChunkFlag() {
        XCTAssertEqual(CloudFormat.nonce(0, last: false), [UInt8](repeating: 0, count: 12))
        XCTAssertEqual(CloudFormat.nonce(1, last: true), [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1])
        XCTAssertEqual(CloudFormat.nonce(0x0102_0304_0506_0708, last: false), [0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 0])
    }

    func testTheHeaderIsTheSpecsAndOnlyOursIsAccepted() throws {
        let h = CloudFormat.header(CloudFormat.kindOriginal, salt: [UInt8](repeating: 0xAB, count: 16))
        XCTAssertEqual(Array(h.prefix(8)), [0x47, 0x43, 0x42, 1, 1, 20, 0, 0])
        XCTAssertEqual(Array(CloudFormat.header(CloudFormat.kindIndex, salt: [UInt8](repeating: 0, count: 16)).prefix(8)), [0x47, 0x43, 0x42, 1, 3, 16, 0, 0])
        XCTAssertEqual(try CloudFormat.parseHeader(h[...], expectedKind: 1), [UInt8](repeating: 0xAB, count: 16))
        for (at, value, why) in [(0, UInt8(0x48), "not a backup object"), (3, 2, "a newer backup format"), (4, 2, "a different kind of object"), (5, 16, "a different kind of object"), (6, 1, "a different kind of object"), (7, 1, "a different kind of object")] {
            var bad = h
            bad[at] = value
            XCTAssertThrowsError(try CloudFormat.parseHeader(bad[...], expectedKind: 1)) { XCTAssertEqual(($0 as? CloudCryptoError)?.reason, why) }
        }
        XCTAssertThrowsError(try CloudFormat.parseHeader(h.prefix(23), expectedKind: 1))
    }

    func testAnOriginalAndItsThumbnailNeverShareAKeyAndEverySealGetsAFreshSalt() throws {
        let salt = [UInt8](repeating: 4, count: 16)
        XCTAssertNotEqual(CloudFormat.objectKey(master, 1, id, salt), CloudFormat.objectKey(master, 2, id, salt))
        XCTAssertNotEqual(CloudFormat.objectKey(master, 1, id, salt), CloudFormat.metaKey(master, 1, id, salt))
        let a = try CloudFormat.fresh(master, kind: 2, id: id)
        let b = try CloudFormat.fresh(master, kind: 2, id: id)
        XCTAssertNotEqual(a.header, b.header)
        XCTAssertNotEqual(a.key, b.key)
        XCTAssertNotEqual(try CloudSeal.seal(master, kind: 2, id: id, plain: [1, 2, 3]), try CloudSeal.seal(master, kind: 2, id: id, plain: [1, 2, 3]))
    }

    func testASealingStreamThatWasClosedOrCutShortNeverComesOutAsAValidObject() throws {
        let fresh = CloudFormat.withSalt(master, kind: 2, id: id, salt: [UInt8](repeating: 4, count: 16))
        var out: [UInt8] = []
        let short = SealingStream(key: fresh.key, header: fresh.header, id: id, metaBlock: nil, chunk: 65_536, expectedPlain: 10) { out += $0 }
        try short.write(data(5))
        XCTAssertThrowsError(try short.finish(), "five bytes of a promised ten")
        XCTAssertThrowsError(try short.finish(), "and never later either")
        XCTAssertThrowsError(try short.write(data(5)))
        let closed = SealingStream(key: fresh.key, header: fresh.header, id: id, metaBlock: nil, chunk: 65_536, expectedPlain: nil) { out += $0 }
        try closed.write(data(5))
        closed.close()
        XCTAssertThrowsError(try closed.finish())
        XCTAssertThrowsError(try closed.write(data(1)))
        let long = SealingStream(key: fresh.key, header: fresh.header, id: id, metaBlock: nil, chunk: 65_536, expectedPlain: 4) { out += $0 }
        try long.write(data(5))
        XCTAssertThrowsError(try long.finish())
    }

    /// The writer holds one chunk back: a stream of exactly one chunk ends with that chunk flagged last, never an empty chunk after it.
    func testTheLastChunkCarriesTheFlagAndAWriterNeverEndsWithAnEmptyChunk() throws {
        let c = CloudFormat.chunkSize(CloudFormat.kindThumb)
        let object = try sealed(CloudFormat.kindThumb, data(c))
        XCTAssertEqual(object.count, 24 + c + 16)
    }

    func testTheMetadataBlockOpensWithTheMasterKeyAndItsPaddingMustBeZero() throws {
        let fresh = CloudFormat.withSalt(master, kind: 1, id: id, salt: [UInt8](repeating: 9, count: 16))
        let json = metaJson
        let block = try CloudFormat.sealMeta(master, id: id, header: fresh.header, json: json)
        XCTAssertEqual(block.count, 2064)
        XCTAssertEqual(try CloudFormat.openMeta(master, id: id, headerAndMeta: (fresh.header + block)[...]), json)
        XCTAssertThrowsError(try CloudFormat.openMeta([UInt8](repeating: 1, count: 32), id: id, headerAndMeta: (fresh.header + block)[...]))
        let key = CloudFormat.metaKey(master, 1, id, [UInt8](repeating: 9, count: 16))
        for at in [2 + json.count, 2 + json.count + 100, 2047] {
            var plain = Bytes.u16(json.count) + json + [UInt8](repeating: 0, count: 2046 - json.count)
            plain[at] = 1
            let tainted = try Crypto.seal(key: key, nonce: [UInt8](repeating: 0, count: 12), aad: Bytes.utf8("gcb1/meta") + CloudFormat.aad(fresh.header, id), plain: plain)
            XCTAssertThrowsError(try CloudFormat.openMeta(master, id: id, headerAndMeta: (fresh.header + tainted)[...]), "padding at \(at)")
        }
        var long = Bytes.u16(2047) + [UInt8](repeating: 0x20, count: 2046)
        long = try Crypto.seal(key: key, nonce: [UInt8](repeating: 0, count: 12), aad: Bytes.utf8("gcb1/meta") + CloudFormat.aad(fresh.header, id), plain: long)
        XCTAssertThrowsError(try CloudFormat.openMeta(master, id: id, headerAndMeta: (fresh.header + long)[...]), "a length above 2046")
    }

    // MARK: keys

    func testTheIdAndTheTagAreKeyedAndMoveWithTheSizeAndTime() {
        let a = keys.id(sourceKey: "DCIM/IMG_1.jpg", size: 10, modifiedMs: 1)
        XCTAssertEqual(a, keys.id(sourceKey: "DCIM/IMG_1.jpg", size: 10, modifiedMs: 1))
        XCTAssertEqual(a.count, 32)
        XCTAssertNotEqual(a, keys.id(sourceKey: "DCIM/IMG_1.jpg", size: 11, modifiedMs: 1))
        XCTAssertNotEqual(a, keys.id(sourceKey: "DCIM/IMG_1.jpg", size: 10, modifiedMs: 2))
        XCTAssertNotEqual(a, keys.id(sourceKey: "DCIM/IMG_2.jpg", size: 10, modifiedMs: 1))
        XCTAssertNotEqual(a, CloudKeys(master: [UInt8](repeating: 1, count: 32)).id(sourceKey: "DCIM/IMG_1.jpg", size: 10, modifiedMs: 1))
        // No normalisation: two spellings of one name are two keys.
        XCTAssertNotEqual(keys.id(sourceKey: "\u{e9}", size: 1, modifiedMs: 1), keys.id(sourceKey: "e\u{301}", size: 1, modifiedMs: 1))
        let t = keys.tag(id: a, size: 10, modifiedMs: 1)
        XCTAssertEqual(t.count, 22)
        XCTAssertNotEqual(t, keys.tag(id: a, size: 10, modifiedMs: 2))
        XCTAssertEqual(keys.stamp(targetId: "cloud:h/b/p/").count, 32)
        XCTAssertNotEqual(keys.stamp(targetId: "cloud:h/b/p/"), keys.stamp(targetId: "cloud:h/b/q/"))
        XCTAssertEqual(CloudKeys.targetId(host: "s3.example.com", bucket: "b", prefix: "phone/"), "cloud:s3.example.com/b/phone/")
    }
}
