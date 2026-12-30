import XCTest
@testable import GalleryCore

/// The cases of the Kotlin `StrictJsonTest`, and the traps of Swift's own text model (a `\r\n` is one Character, two spellings of `é` are one String).
final class StrictJsonTests: XCTestCase {
    private func valid(_ texts: String..., line: UInt = #line) {
        for t in texts { XCTAssertTrue(StrictJson.isValid(t), "[\(t)] is strict JSON", line: line) }
    }

    private func invalid(_ texts: String..., line: UInt = #line) {
        for t in texts { XCTAssertFalse(StrictJson.isValid(t), "[\(t)] is not", line: line) }
    }

    func testStrictJsonOfEveryShapeIsValid() {
        valid(
            "{}", "[]", "{\"a\":1}", " { \"a\" : [ 1 , 2 , { \"b\" : null } ] } ", "\t\r\n{\"a\":true,\"b\":false}", "0", "-0", "10", "-12", "1.5", "-0.25", "1e5", "1E+5", "1e-5", "2.5e10",
            "\"\"", "\"a\"", "\"\\\" \\\\ \\/ \\b \\f \\n \\r \\t \\u0041 \\uD83D\\uDE00\"", "true", "false", "null", "[[[]]]", "{\"a\":{\"b\":{\"c\":1}}}", "{\"a\":1,\"b\":2}", "\"é\"",
        )
    }

    func testAKeyTwiceInOneObjectIsRefusedEvenWhenSpelledWithAnEscape() {
        invalid("{\"a\":1,\"a\":2}", "{\"a\":1,\"\\u0061\":2}", "{\"a\":{\"b\":1,\"b\":2}}", "[{\"a\":1,\"a\":1}]")
        valid("{\"a\":{\"a\":1},\"b\":{\"a\":2}}", "[{\"a\":1},{\"a\":1}]")
    }

    /// Two spellings of one letter are two keys for the Kotlin reader (it compares code units); Swift's `==` would call them one.
    func testCanonicallyEquivalentKeysAreTwoKeysAsInKotlin() {
        XCTAssertEqual("\u{e9}", "e\u{301}")
        valid("{\"\u{e9}\":1,\"e\u{301}\":2}", "{\"\\u00e9\":1,\"e\\u0301\":2}")
        let o = StrictJson.object("{\"K\":1,\"\u{212A}\":2}")
        XCTAssertEqual(o?["K"], .integer(1))
        XCTAssertEqual(o?["\u{212A}"], .integer(2))
    }

    func testNumbersAreWrittenAsJsonWritesThemAndNotAsAndroidReadsThem() {
        invalid("010", "00", "-01", "0x10", "0X1F", "+1", ".5", "5.", "1.e3", "1e", "1e+", "-", "--1", "1 2", "0b1", "1_000", "NaN", "Infinity", "-Infinity", "01.5")
    }

    func testBareWordsSingleQuotesAndOtherSeparatorsAreRefused() {
        invalid(
            "abc", "{a:1}", "{\"a\":abc}", "{'a':1}", "{\"a\":'x'}", "{\"a\":1;\"b\":2}", "{\"a\"=1}", "{\"a\"=>1}", "{\"a\":1 \"b\":2}", "[1;2]", "[1 2]",
            "True", "NULL", "tru", "nul", "{\"a\":undefined}", "{\"a\"}", "{\"a\":}", "{:1}", "{1:1}", "{\"a\":1,}", "[1,]", "[,1]", "{,}", ",",
        )
    }

    func testCommentsTrailingTextAndUnfinishedTextAreRefused() {
        invalid("{} // c", "{} # c", "{/* c */}", "/* c */ {}", "{\"a\":1} x", "{}{}", "{} []", "", " ", "{", "[", "{\"a\"", "{\"a\":", "{\"a\":1", "[1", "\"abc", "{\"a\":\"b}")
    }

    func testStringsRefuseBadEscapesAndRawControlCharacters() {
        invalid("\"\\q\"", "\"\\u12\"", "\"\\u12G4\"", "\"\\", "\"a\tb\"", "\"a\nb\"", "\"\u{0}\"", "\"\\x41\"", "\"\\'\"", "\"\\0\"")
    }

    /// A byte order mark is a character before the `{`: not JSON.
    func testAByteOrderMarkOrAnyOtherSpaceBeforeTheValueIsRefused() {
        invalid("\u{feff}{}", "\u{a0}{}", "\u{3000}{}", "{}\u{a0}", "\u{2028}{}")
    }

    /// The JSON quote followed by a combining mark is one Swift Character: the reader works on code units, so it still sees the quote.
    func testAQuoteFollowedByACombiningMarkStillEndsTheString() {
        let o = StrictJson.object("{\"a\":\"x\"\u{301}}")
        XCTAssertNil(o)
        XCTAssertEqual(StrictJson.object("{\"a\":\"x\u{301}\"}")?["a"], .string("x\u{301}"))
    }

    func testNestingDeeperThanTheLimitIsRefused() {
        XCTAssertEqual(StrictJson.maxDepth, 16)
        valid(String(repeating: "[", count: 16) + String(repeating: "]", count: 16), String(repeating: "{\"a\":", count: 16) + "1" + String(repeating: "}", count: 16))
        invalid(
            String(repeating: "[", count: 17) + String(repeating: "]", count: 17), String(repeating: "{\"a\":", count: 17) + "1" + String(repeating: "}", count: 17),
            String(repeating: "[", count: 18) + String(repeating: "]", count: 18),
        )
        valid(String(repeating: "[", count: 16) + "1" + String(repeating: "]", count: 16), "[[[[[[[[[[[[[[[{}]]]]]]]]]]]]]]]")
        invalid("[[[[[[[[[[[[[[[[{}]]]]]]]]]]]]]]]]", String(repeating: "[", count: 100_000))
    }

    /// Types come from the text: `5` is an integer, `5.0`, `5e0` and a number past 64 bits are not.
    func testNumbersKeepTheirKind() {
        let o = StrictJson.object("{\"a\":5,\"b\":5.0,\"c\":5e0,\"d\":-0,\"e\":9223372036854775807,\"f\":9223372036854775808,\"g\":-9223372036854775809}")
        XCTAssertEqual(o?["a"], .integer(5))
        XCTAssertEqual(o?["b"], .fraction)
        XCTAssertEqual(o?["c"], .fraction)
        XCTAssertEqual(o?["d"], .integer(0))
        XCTAssertEqual(o?["e"], .integer(Int64.max))
        XCTAssertEqual(o?["f"], .bigInteger(negative: false))
        XCTAssertEqual(o?["g"], .bigInteger(negative: true))
    }

    func testEscapesResolveAndAPairMakesOneCharacter() {
        XCTAssertEqual(StrictJson.parse("\"\\uD83D\\uDE00\\u0041\\/\""), .string("\u{1F600}A/"))
    }

    /// Kotlin holds a lone surrogate in a string; Swift cannot, so the text is refused (the one known difference, docs/IOS_APP.md section 2).
    func testALoneSurrogateEscapeIsRefused() {
        invalid("\"\\uD800\"", "{\"\\uDC00\":1}", "\"\\uDE00\\uD83D\"")
    }

    func testStrictUtf8RefusesEveryBadSequenceAndKeepsAByteOrderMark() {
        for bad: [UInt8] in [[0x80], [0xC0, 0x80], [0xED, 0xA0, 0x80], [0xF4, 0x90, 0x80, 0x80], [0xE2, 0x82], [0xFF], [0x61, 0xC3]] {
            XCTAssertNil(Utf8.strict(bad), "\(bad)")
        }
        XCTAssertEqual(Utf8.strict([0xEF, 0xBB, 0xBF, 0x7B, 0x7D]), "\u{feff}{}")
        XCTAssertEqual(Utf8.strict(Array("é😀".utf8)), "é😀")
        XCTAssertEqual(Utf8.strict([UInt8]()), "")
    }
}
