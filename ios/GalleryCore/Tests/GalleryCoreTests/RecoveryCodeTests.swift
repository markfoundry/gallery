import XCTest
@testable import GalleryCore

/// The cases of the Kotlin `CloudCodeTest`.
final class RecoveryCodeTests: XCTestCase {
    private func ok(_ text: String, line: UInt = #line) -> [UInt8]? {
        if case .ok(let s) = CloudCode.parse(text) { return s }
        XCTFail("[\(text)] is not a code", line: line)
        return nil
    }

    func testACodeRoundTripsThroughItsTextAndForgivesCaseDashesSpacesAndLookAlikes() throws {
        let code = try CloudCode.generate()
        XCTAssertEqual(code.groups.count, 8)
        XCTAssertEqual(code.text.count, 39)
        XCTAssertEqual(ok(code.text), code.raw)
        XCTAssertEqual(ok(code.text.lowercased().replacingOccurrences(of: "-", with: " ")), code.raw)
        XCTAssertEqual(ok(code.text.replacingOccurrences(of: "0", with: "O").replacingOccurrences(of: "1", with: "I")), code.raw)
    }

    func testAPasteWithWindowsLineEndsIsTheSameCodeAndNoLetterIsUpperCasedByTheLanguage() throws {
        let code = try CloudCode.generate()
        let g = code.groups
        let lines = stride(from: 0, to: 8, by: 2).map { "\(g[$0])-\(g[$0 + 1])" }.joined(separator: "\r\n")
        XCTAssertEqual(ok(lines), code.raw)
        XCTAssertEqual(ok("\r" + code.text + "\r"), code.raw)
        XCTAssertTrue(code.matchesLastFour("\r\n\(code.lastFour.lowercased())\r\n"))
        for c: Unicode.Scalar in ["\u{131}", "\u{17F}", "\u{FB01}", "\u{FB00}", "\u{DF}"] {
            XCTAssertEqual(CloudCode.normalize(String(c)), String(c))
            let typed = String(c) + String(code.text.dropFirst())
            XCTAssertEqual(CloudCode.parse(typed), .badCharacter(c))
        }
        XCTAssertEqual(CloudCode.normalize("a-b o\tl"), "AB01")
    }

    func testAWipedCodeIsZerosAndACopyOfItIsUntouched() throws {
        let code = try CloudCode.generate()
        let copy = code.copy()
        let text = code.text
        code.wipe()
        XCTAssertTrue(code.raw.allSatisfy { $0 == 0 })
        XCTAssertEqual(copy.text, text)
    }

    func testAMistypedCodeIsABadChecksumAndAShortOneIsToldItsLength() throws {
        let code = try CloudCode.generate()
        var chars = Array(code.text.replacingOccurrences(of: "-", with: ""))
        chars[3] = chars[3] == "A" ? "B" : "A"
        XCTAssertEqual(CloudCode.parse(String(chars)), .badChecksum)
        XCTAssertEqual(CloudCode.parse("ABCDE"), .wrongLength(5))
        XCTAssertEqual(CloudCode.parse("!" + code.text), .badCharacter("!"))
        XCTAssertEqual(CloudCode.parse("U" + code.text.dropFirst()), .badCharacter("U"))
    }

    func testAVaultCodeTypedHereIsToldApartAndACloudCodeIsNeverAVaultCode() throws {
        let raw = try Crypto.random(16)
        XCTAssertEqual(CloudCode.parse(VaultCode.text(raw)), .vaultCode)
        XCTAssertEqual(CloudCode.parse(VaultCode.text(raw).lowercased()), .vaultCode)
        XCTAssertFalse(VaultCode.isValid(try CloudCode.generate().text))
        // The Vault's own typing does not drop a return, as on Android: such a paste is a mistyped code, not "your Vault code".
        XCTAssertEqual(CloudCode.parse(VaultCode.text(raw) + "\r\n"), .badChecksum)
    }

    func testTheLastFourAreTheConfirmationAndAreCheckedForgivingly() throws {
        let code = try CloudCode.generate()
        XCTAssertEqual(code.lastFour.count, 4)
        XCTAssertTrue(code.matchesLastFour(code.lastFour.lowercased()))
        let l = Array(code.lastFour)
        XCTAssertTrue(code.matchesLastFour(" \(l[0])\(l[1])-\(l[2])\(l[3])"))
        XCTAssertFalse(code.matchesLastFour(code.groups[0]))
        XCTAssertFalse(code.matchesLastFour(""))
    }

    func testTwoCodesAreNeverTheSameAndTheCodeNeverPrintsItself() throws {
        let a = try CloudCode.generate()
        XCTAssertNotEqual(a.text, try CloudCode.generate().text)
        XCTAssertEqual("\(a)", "CloudCode(hidden)")
        XCTAssertFalse(String(describing: a).contains(a.groups[0]))
    }

    /// The shared vectors (`vectors/code`, made by the Android app's parsers): the same texts written, and the same verdict for every typing.
    func testTheSharedCodeVectorsAreWrittenReadAndRefusedAsOnAndroid() throws {
        let v = try Vectors.json("code/codes.json")
        XCTAssertEqual(v["alphabet"] as? String, "0123456789ABCDEFGHJKMNPQRSTVWXYZ")
        for c in v["codes"] as! [[String: String]] {
            let raw = try XCTUnwrap(Bytes.fromHex(c["raw"]!))
            XCTAssertEqual(CloudCode(raw: raw).text, c["text"])
            XCTAssertEqual(VaultCode.text(raw), c["vault"])
            XCTAssertEqual(CloudCode.parse(c["text"]!), .ok(raw))
            XCTAssertEqual(CloudCode.parse(c["vault"]!), .vaultCode)
        }
        for t in v["typed"] as! [[String: String]] {
            XCTAssertEqual(CloudCode.parse(t["text"]!), .ok(try XCTUnwrap(Bytes.fromHex(t["raw"]!))), t["text"]!.debugDescription)
        }
        for r in v["refused"] as! [[String: Any]] {
            let want: CloudCode.Parsed
            switch r["why"] as! String {
            case "checksum": want = .badChecksum
            case "length": want = .wrongLength(r["count"] as! Int)
            case "character": want = .badCharacter((r["char"] as! String).unicodeScalars.first!)
            case "vault": want = .vaultCode
            default: return XCTFail("unknown verdict \(r["why"]!)")
            }
            XCTAssertEqual(CloudCode.parse(r["text"] as! String), want, (r["text"] as! String).debugDescription)
        }
    }

    /// The spec's bit order: `raw || check` as one bit string, most significant bit first. Sixteen zero bytes start with 25 zeros (125 bits / 5).
    func testTheTextIsTheBitsMostSignificantFirst() {
        let code = CloudCode(raw: [UInt8](repeating: 0, count: 16))
        XCTAssertTrue(code.text.hasPrefix("0000-0000-0000-0000-0000-0000-0"))
        XCTAssertEqual(CloudCode.decode(Array(CloudCode.encode(Array(0..<20)).utf8)), Array(0..<20))
    }
}
