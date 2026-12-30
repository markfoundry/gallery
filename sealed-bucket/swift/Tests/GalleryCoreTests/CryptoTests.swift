import XCTest
@testable import GalleryCore

/// Known answers: RFC 5869 and RFC 4231 test case 1, SHA-256 of "abc", and AES-256-GCM with a zero key and nonce (test cases 13 and 14 of the GCM
/// specification). Each value was also computed with Node's crypto (OpenSSL), an implementation independent of CryptoKit.
final class CryptoTests: XCTestCase {
    func testHkdfMatchesRfc5869TestCase1() {
        let okm = Crypto.hkdf(ikm: [UInt8](repeating: 0x0b, count: 22), salt: Bytes.fromHex("000102030405060708090a0b0c")!, info: Bytes.fromHex("f0f1f2f3f4f5f6f7f8f9")!, length: 42)
        XCTAssertEqual(Bytes.hex(okm), "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
    }

    func testHmacMatchesRfc4231TestCase1() {
        XCTAssertEqual(Bytes.hex(Crypto.hmac([UInt8](repeating: 0x0b, count: 20), Bytes.utf8("Hi There"))), "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7")
    }

    func testHmacOfPartsIsHmacOfTheirJoin() {
        let key = [UInt8](repeating: 7, count: 32)
        XCTAssertEqual(Crypto.hmac(key, [1, 2], [3]), Crypto.hmac(key, [1, 2, 3]))
    }

    func testSha256OfAbc() {
        XCTAssertEqual(Crypto.sha256Hex(Bytes.utf8("abc")), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    }

    /// The format writes `ciphertext || tag`: proven against the published values, not taken from CryptoKit's own description.
    func testGcmWritesCiphertextThenTag() throws {
        let key = [UInt8](repeating: 0, count: 32)
        let nonce = [UInt8](repeating: 0, count: 12)
        XCTAssertEqual(Bytes.hex(try Crypto.seal(key: key, nonce: nonce, aad: [], plain: [UInt8]())), "530f8afbc74536b9a963b4f1c4cb738b")
        XCTAssertEqual(
            Bytes.hex(try Crypto.seal(key: key, nonce: nonce, aad: [], plain: [UInt8](repeating: 0, count: 16))),
            "cea7403d4d606b6e074ec5d3baf39d18" + "d0d1c8a799996bf0265b98b5d48ab919"
        )
    }

    func testGcmWithAadMatchesNode() throws {
        let sealed = try Crypto.seal(key: Array(0..<32), nonce: Bytes.fromHex("000000000000000000000001")!, aad: Bytes.utf8("gcb1"), plain: Bytes.utf8("hello"))
        XCTAssertEqual(Bytes.hex(sealed), "7db3d3902b" + "5161236cc739ba4fd2444041fa6af27c")
        XCTAssertEqual(try Crypto.open(key: Array(0..<32), nonce: Bytes.fromHex("000000000000000000000001")!, aad: Bytes.utf8("gcb1"), sealed: sealed[...]), Bytes.utf8("hello"))
    }

    func testGcmRefusesAChangedByteAnotherAadAndAShortInput() throws {
        let key = [UInt8](repeating: 1, count: 32)
        let nonce = [UInt8](repeating: 2, count: 12)
        var sealed = try Crypto.seal(key: key, nonce: nonce, aad: [9], plain: Bytes.utf8("secret"))
        XCTAssertThrowsError(try Crypto.open(key: key, nonce: nonce, aad: [8], sealed: sealed[...]))
        sealed[0] ^= 1
        XCTAssertThrowsError(try Crypto.open(key: key, nonce: nonce, aad: [9], sealed: sealed[...]))
        XCTAssertThrowsError(try Crypto.open(key: key, nonce: nonce, aad: [9], sealed: sealed.prefix(15)))
    }

    /// The journal's layout: the nonce first, then `ciphertext || tag` (the Kotlin `Gcm.seal`), and a fresh nonce every time.
    func testARandomNonceSealPutsTheNonceFirst() throws {
        let key = [UInt8](repeating: 3, count: 32)
        let a = try Crypto.sealWithRandomNonce(key: key, plain: [1, 2, 3], aad: [4])
        let b = try Crypto.sealWithRandomNonce(key: key, plain: [1, 2, 3], aad: [4])
        XCTAssertEqual(a.count, 12 + 3 + 16)
        XCTAssertNotEqual(a, b)
        XCTAssertEqual(try Crypto.open(key: key, nonce: Array(a.prefix(12)), aad: [4], sealed: a.dropFirst(12)), [1, 2, 3])
        XCTAssertEqual(try Crypto.openWithNonce(key: key, sealed: b[...], aad: [4]), [1, 2, 3])
    }

    func testHexAndBase64urlRoundTripAndRefuseWhatIsNotTheirs() {
        XCTAssertEqual(Bytes.hex([0, 0xab, 0xff]), "00abff")
        XCTAssertEqual(Bytes.fromHex("00abff"), [0, 0xab, 0xff])
        XCTAssertNil(Bytes.fromHex("00ABFF"))
        XCTAssertNil(Bytes.fromHex("abc"))
        XCTAssertNil(Bytes.fromHex("zz"))
        XCTAssertEqual(Bytes.base64url([0xfb, 0xff]), "-_8")
        XCTAssertEqual(Bytes.fromBase64url("-_8"), [0xfb, 0xff])
        XCTAssertNil(Bytes.fromBase64url("-_8="))
        XCTAssertNil(Bytes.fromBase64url("+/8"))
        for n in 0..<40 {
            let b = (0..<n).map { UInt8(truncatingIfNeeded: $0 * 37) }
            XCTAssertEqual(Bytes.fromBase64url(Bytes.base64url(b)), b)
        }
    }

    func testBigEndianIntegers() {
        XCTAssertEqual(Bytes.u16(0x1234), [0x12, 0x34])
        XCTAssertEqual(Bytes.u32(0x0102_0304), [1, 2, 3, 4])
        XCTAssertEqual(Bytes.u64(1), [0, 0, 0, 0, 0, 0, 0, 1])
        XCTAssertEqual(Bytes.u64(-1), [UInt8](repeating: 0xff, count: 8))
        XCTAssertEqual(Bytes.readU32([9, 1, 2, 3, 4], at: 1), 0x0102_0304)
    }
}
