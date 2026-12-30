import XCTest
@testable import GalleryCore

/// Entries, lines and segments (docs/CLOUD_BACKUP.md section 5), ported from the Kotlin `CloudFormatTest` and `CloudStrictnessTest`.
final class CloudEntryTests: XCTestCase {
    private let hexId = Bytes.hex(CloudKeys(master: (0..<32).map { UInt8(truncatingIfNeeded: $0 * 5 + 3) }).id(sourceKey: "DCIM/IMG_1.jpg", size: 10, modifiedMs: 1_700_000_000_000))

    private func entry() -> CloudEntry {
        CloudEntry(id: hexId, name: "IMG_1.jpg", folder: "DCIM/", mime: "image/jpeg", size: 10, modifiedMs: 1_700_000_000_000, takenMs: 1_699_999_999_000,
                   width: 4000, height: 3000, privateFolder: false, sha256: nil, thumbnail: true, atMs: 1_735_300_000_000)
    }

    private func q(_ s: String) -> String { JsonWriter.string(s) }

    /// The entry's line with fields set (raw JSON values) or taken out.
    private func line(_ set: [(String, String)] = [], remove: Set<String> = []) -> String {
        var f: [(String, String)] = [
            ("v", "1"), ("id", q(hexId)), ("n", q("IMG_1.jpg")), ("d", q("DCIM/")), ("m", q("image/jpeg")), ("s", "10"), ("mod", "1700000000000"),
            ("t", "1699999999000"), ("w", "4000"), ("h", "3000"), ("p", "false"), ("th", "true"), ("at", "1735300000000"),
        ]
        for (k, v) in set {
            if let i = f.firstIndex(where: { $0.0 == k }) { f[i].1 = v } else { f.append((k, v)) }
        }
        f.removeAll { remove.contains($0.0) }
        return JsonWriter.object(f)
    }

    private func isMalformed(_ text: String) -> Bool { CloudEntry.parseLine(text) == .malformed }

    // MARK: writing

    func testAnEntryIsWrittenInTheAndroidAppsKeyOrderWithNoSpaces() {
        XCTAssertEqual(entry().json(), line())
        var e = entry()
        e.sha256 = String(repeating: "ab", count: 32)
        e.rebuilt = true
        XCTAssertEqual(
            e.json(),
            "{\"v\":1,\"id\":\"\(hexId)\",\"n\":\"IMG_1.jpg\",\"d\":\"DCIM\\/\",\"m\":\"image\\/jpeg\",\"s\":10,\"mod\":1700000000000,\"t\":1699999999000,"
                + "\"w\":4000,\"h\":3000,\"p\":false,\"h256\":\"\(e.sha256!)\",\"th\":true,\"at\":1735300000000,\"rb\":true}"
        )
        XCTAssertFalse(e.json(withHash: false).contains("h256"))
        XCTAssertEqual(CloudEntry.fromJson(e.json()), e)
    }

    func testAStringIsEscapedAsAndroidsJsonStringerDoes() {
        XCTAssertEqual(JsonWriter.string("a\"b\\c/d\te\u{8}f\n\r\u{c}g\u{1}\u{1f}h\u{2028}\u{2029} \u{7f}\u{e9}\u{1F600}"),
                       "\"a\\\"b\\\\c\\/d\\te\\bf\\n\\r\\fg\\u0001\\u001fh\\u2028\\u2029 \u{7f}\u{e9}\u{1F600}\"")
        // Whatever the escaping, the strict reader gets the same text back.
        let odd = "a\"\\/\u{0}\u{2028}\u{1F600}"
        XCTAssertEqual(StrictJson.parse(JsonWriter.string(odd)), .string(odd))
    }

    // MARK: one line

    func testALineWhoseFieldIsOfTheWrongJsonTypeIsDamageNeverCoerced() {
        for key in ["id", "n", "d", "m"] {
            for value in ["12345", "5.5", "true", "null", "[]", "{}"] { XCTAssertTrue(isMalformed(line([(key, value)])), "\(key) = \(value)") }
        }
        for key in ["s", "mod", "t", "w", "h", "at", "v"] {
            for value in ["\"123\"", "5.5", "5.0", "5e0", "1e20", "99999999999999999999", "-99999999999999999999", "true", "[5]"] {
                XCTAssertTrue(isMalformed(line([(key, value)])), "\(key) = \(value)")
            }
            if key != "v" { XCTAssertNotEqual(CloudEntry.parseLine(line([(key, "5")])), .malformed, key) }
        }
        for key in ["p", "th", "rb"] {
            for value in ["1", "0", "1.0", "\"true\"", "null"] { XCTAssertTrue(isMalformed(line([(key, value)])), "\(key) = \(value)") }
            XCTAssertNotEqual(CloudEntry.parseLine(line([(key, "true")])), .malformed)
        }
        // A width or height past 32 bits is damage; a size, a time past 32 bits is not.
        XCTAssertTrue(isMalformed(line([("w", "2147483648")])))
        XCTAssertEqual(CloudEntry.fromJson(line([("s", "3000000000")]))?.size, 3_000_000_000)
        XCTAssertTrue(isMalformed(line([("h256", "5")])))
        XCTAssertNil(CloudEntry.fromJson(line([("h256", "null")]))?.sha256)
        // A missing required field is damage; a missing optional one is its default.
        for key in ["id", "n", "s"] { XCTAssertTrue(isMalformed(line(remove: [key])), key) }
        XCTAssertTrue(isMalformed(line([("s", "-1")])))
        XCTAssertEqual(
            CloudEntry.fromJson("{\"id\":\"\(hexId)\",\"n\":\"a\",\"s\":3}"),
            CloudEntry(id: hexId, name: "a", folder: "", mime: "", size: 3, modifiedMs: 0, takenMs: 0, width: 0, height: 0, privateFolder: false, sha256: nil, thumbnail: false, atMs: 0)
        )
        // A line of a newer format is skipped whatever its fields look like.
        XCTAssertEqual(CloudEntry.parseLine("{\"v\":3,\"id\":5,\"n\":null}"), .newer)
        XCTAssertNil(CloudEntry.fromJson(line([("v", "3")])))
    }

    func testATextThatIsNotStrictJsonIsDamageInALineAndAHeader() {
        func entryText(_ s: String) -> String { "{\"id\":\"\(hexId)\",\"n\":\"a\",\"s\":\(s)}" }
        let quirks = [
            entryText("010"), entryText("0x10"), entryText("+3"), entryText(".5"), entryText("3."), entryText("00"), entryText("three"),
            "{id:\"\(hexId)\",\"n\":\"a\",\"s\":3}", "{'id':'\(hexId)','n':'a','s':3}", "{\"id\":\"\(hexId)\";\"n\":\"a\";\"s\":3}",
            "{\"id\"=>\"\(hexId)\",\"n\":\"a\",\"s\":3}", "{\"id\"=\"\(hexId)\",\"n\":\"a\",\"s\":3}", entryText("3") + " // c",
            "{\"id\":\"\(hexId)\",/* c */\"n\":\"a\",\"s\":3}", entryText("3") + " # c", "{\"id\":\"\(hexId)\",\"n\":\"a\",\"s\":3,}",
            "{\"id\":\"\(hexId)\",\"n\":\"a\",\"s\":3,\"s\":4}", "{\"id\":\"\(hexId)\",\"n\":\"a\",\"s\":3,\"\\u0073\":4}",
            "{\"id\":\"\(hexId)\",\"n\":\"a\tb\",\"s\":3}", entryText("NaN"), entryText("Infinity"), entryText("3") + " x", entryText("3") + entryText("4"), "",
            "{\"id\":\"\(hexId)\",\"n\":\"a\",\"s\":3", "{\"id\":\"\(hexId)\",\"n\":\"a,\"s\":3}", "{\"id\":\"\(hexId)\",\"n\":\"\\q\",\"s\":3}",
            "{\"id\":\"\(hexId)\",\"n\":\"\\u12\",\"s\":3}",
        ]
        for text in quirks { XCTAssertTrue(isMalformed(text), text) }
        let headers = [
            "{'seg':1,'seq':2}", "{seg:1,\"seq\":2}", "{\"seg\":1;\"seq\":2}", "{\"seg\":1,\"seq\":2,}", "{\"seg\":1,\"seq\":2} // c", "{\"seg\":1,/* c */\"seq\":2}",
            "{\"seg\":1,\"seq\":2} x", "{\"seg\":1,\"seq\":2,\"seq\":3}", "{\"seg\":1,\"seq\":2,\"replaces\":none}", "{\"seg\":1,\"seq\":2",
        ]
        for h in headers { XCTAssertNil(CloudEntry.parseSegment(Bytes.utf8(h + "\n" + entryText("3"))), h) }
        XCTAssertEqual(CloudEntry.parseSegment(Bytes.utf8("{\"seg\":1,\"seq\":2}\n" + entryText("3")))?.seq, 2)
        for n in ["010", "0x10", "+2", "two"] { XCTAssertNil(CloudEntry.parseSegment(Bytes.utf8("{\"seg\":1,\"seq\":\(n)}")), n) }
        // What is strict JSON is read as before.
        XCTAssertEqual(CloudEntry.fromJson(" \n" + entryText("3") + "\t")?.size, 3)
        XCTAssertEqual(CloudEntry.fromJson("{\"id\":\"\(hexId)\",\"n\":\"\\u0041\",\"s\":3}")?.name, "A")
        XCTAssertEqual(CloudEntry.fromJson(entryText("0"))?.size, 0)
        XCTAssertTrue(isMalformed(entryText("1e2")))
        XCTAssertTrue(isMalformed(entryText("3.0")))
    }

    func testAnIdIs64CharactersOfLowerCaseHexAndNothingElse() {
        for bad in [hexId.uppercased(), String(hexId.dropLast()), hexId + "0", "g" + hexId.dropFirst(), "", " " + hexId, String(repeating: "\u{663}", count: 64)] {
            XCTAssertTrue(isMalformed(line([("id", q(bad))])), "[\(bad)]")
        }
        XCTAssertEqual(CloudEntry.fromJson(entry().json())?.id, hexId)
    }

    func testAnEmptyHashIsDamageAndOnlyAMissingOrNullHashIsNoHash() {
        XCTAssertTrue(isMalformed(line([("h256", "\"\"")])))
        XCTAssertNil(CloudEntry.fromJson(line())?.sha256)
        XCTAssertNil(CloudEntry.fromJson(line([("h256", "null")]))?.sha256)
        XCTAssertEqual(CloudEntry.fromJson(line([("h256", q(String(repeating: "ab", count: 32)))]))?.sha256, String(repeating: "ab", count: 32))
    }

    func testAVeryLongFolderAndNameAreCutToFitTheBlockOnWholeCodePoints() {
        var long = entry()
        long.folder = String(repeating: "x", count: 3000)
        long.name = String(repeating: "\u{e9}", count: 2000) + ".jpg"
        let json = long.blockJson()
        XCTAssertLessThanOrEqual(json.count, CloudEntry.maxBlockJson)
        let back = CloudEntry.fromJson(Utf8.strict(json)!)
        XCTAssertEqual(back?.folder, "")
        XCTAssertEqual(back?.id, long.id)
        XCTAssertTrue(back!.name.hasPrefix("\u{e9}"))
        // A name of pairs (four UTF-8 bytes, two UTF-16 units each) is cut between them, never inside one.
        long.name = String(repeating: "\u{1F600}", count: 600)
        let pairs = CloudEntry.fromJson(Utf8.strict(long.blockJson())!)!.name
        XCTAssertFalse(pairs.isEmpty)
        XCTAssertTrue(pairs.unicodeScalars.allSatisfy { $0 == "\u{1F600}" })
        // A short one is kept whole, and the block never holds the hash.
        var short = entry()
        short.sha256 = String(repeating: "ab", count: 32)
        XCTAssertEqual(CloudEntry.fromJson(Utf8.strict(short.blockJson())!), entry())
    }

    // MARK: segments

    private func segment(_ header: String, _ lines: String...) -> [UInt8] { Bytes.utf8(header + "\n" + lines.joined(separator: "\n")) }

    func testASegmentCarriesItsNumberAndAFirstLineThatIsNoEntry() {
        let a = entry()
        let plain = CloudEntry.segment(seq: 7, entries: [a], replaces: [1, 2, 3])
        let first = String(decoding: plain.split(separator: 0x0A).first!, as: UTF8.self)
        XCTAssertEqual(first, "{\"seg\":1,\"seq\":7,\"replaces\":[1,2,3]}")
        XCTAssertEqual(CloudEntry.parseLine(first), .malformed, "the first line is not an entry")
        XCTAssertEqual(CloudEntry.parseSegment(plain), CloudEntry.Segment(seq: 7, replaces: [1, 2, 3], entries: [a], malformed: 0))
        XCTAssertEqual(String(decoding: CloudEntry.segment(seq: 1, entries: []), as: UTF8.self), "{\"seg\":1,\"seq\":1,\"replaces\":[]}\n")
        XCTAssertNil(CloudEntry.parseSegment(CloudEntry.lines([a])), "no header: unreadable, not entries with no number")
    }

    func testASegmentHeaderWithNumbersThatAreNotWholeIsNotRead() {
        func header(_ text: String) -> (Int32, [Int32])? { CloudEntry.header(StrictJson.object(text)!) }
        XCTAssertEqual(header("{\"seg\":1,\"seq\":2}")?.0, 2)
        XCTAssertEqual(header("{\"seg\":1,\"seq\":2,\"replaces\":[1]}")?.1, [1])
        XCTAssertEqual(header("{\"seg\":1,\"seq\":2147483647}")?.0, Int32.max)
        for bad in ["2.0", "2.5", "2e0", "\"2\"", "0", "-1", "2147483648", "99999999999999999999", "null"] { XCTAssertNil(header("{\"seg\":1,\"seq\":\(bad)}"), "seq \(bad)") }
        for bad in ["1.0", "2", "\"1\"", "true"] { XCTAssertNil(header("{\"seg\":\(bad),\"seq\":2}"), "seg \(bad)") }
        for bad in ["1.5", "1e0", "\"1\"", "0"] { XCTAssertNil(header("{\"seg\":1,\"seq\":2,\"replaces\":[\(bad)]}"), "replaces \(bad)") }
        XCTAssertNil(header("{\"seg\":1,\"seq\":2,\"replaces\":5}"))
    }

    func testASegmentWithoutAValidFirstLineIsUnreadableAndItsLinesAreNotTakenForEntries() {
        let e = entry().json()
        let bad = [
            "{\"seg\":1}", "{\"seq\":3}", "{\"seg\":2,\"seq\":3}", "{\"seg\":\"1\",\"seq\":3}", "{\"seg\":1.0,\"seq\":3}", "{\"seg\":null,\"seq\":3}",
            "{\"seg\":1,\"seq\":0}", "{\"seg\":1,\"seq\":-2}", "{\"seg\":1,\"seq\":\"3\"}", "{\"seg\":1,\"seq\":3.5}", "{\"seg\":1,\"seq\":99999999999}",
            "{\"seg\":1,\"seq\":3,\"replaces\":\"1\"}", "{\"seg\":1,\"seq\":3,\"replaces\":[\"1\"]}", "{\"seg\":1,\"seq\":3,\"replaces\":[0]}",
            "{\"seg\":1,\"seq\":3,\"replaces\":[1.5]}", "{\"seg\":1,\"seq\":3,\"replaces\":{\"a\":1}}", "not json", "[1]", "",
        ]
        for h in bad { XCTAssertNil(CloudEntry.parseSegment(segment(h, e)), "[\(h)]") }
        XCTAssertNil(CloudEntry.parseSegment(segment(e, e)))
        XCTAssertNil(CloudEntry.parseSegment(segment(e, "{\"seg\":1,\"seq\":3}", e)), "a header that comes second is not looked for")
        XCTAssertNil(CloudEntry.parseSegment([]))
        XCTAssertNil(CloudEntry.parseSegment(Bytes.utf8("\n\n  \n")))
    }

    func testTheHeaderIsTheFirstNonBlankLineAndBlankLinesAnywhereElseAreIgnored() {
        let a = entry()
        var b = a
        b.id = String(repeating: "b", count: 64)
        let seg = CloudEntry.parseSegment(Bytes.utf8("\n  \n{\"seg\":1,\"seq\":4}\n\n\(a.json())\n \n\n\(b.json())\n\n"))
        XCTAssertEqual(seg, CloudEntry.Segment(seq: 4, replaces: [], entries: [a, b], malformed: 0))
    }

    func testTheGoodLinesOfASegmentWithDamagedLinesAreKeptAndTheDamageIsCounted() {
        let seg = CloudEntry.parseSegment(segment("{\"seg\":1,\"seq\":2}", entry().json(), "not json", line([("n", "5")]), line([("id", q(String(repeating: "c", count: 64)))]), "{\"v\":3,\"x\":1}"))!
        XCTAssertEqual(seg.entries.count, 2)
        XCTAssertEqual(seg.malformed, 2, "a line of a newer format is skipped on purpose and is not damage")
    }

    /// spec/CLOUD_DELETE.md sections 3.2, 3.5 and 4: a tombstone, an unknown kind, a damaged tombstone and a `v` 3 line raise the marker; a `v` written 2.0 does not.
    func testASegmentKeepsItsTombstonesAndCountsDamagedNewerAndMarkerRaisingLines() {
        let a = String(repeating: "a", count: 64)
        let tomb = "{\"v\":2,\"k\":\"del\",\"id\":\"\(a)\",\"at\":5,\"pa\":9}"
        let seg = CloudEntry.parseSegment(segment(
            "{\"seg\":1,\"seq\":2}", entry().json(), tomb, "{\"v\":2,\"k\":\"move\"}", "{\"v\":2,\"k\":\"del\",\"id\":\"\(a)\",\"at\":5}", "{\"v\":2.0,\"k\":\"del\"}", "{\"v\":3}"
        ))!
        XCTAssertEqual(seg.entries, [entry()])
        XCTAssertEqual(seg.tombstones, [Tombstone(id: a, atMs: 5, purgeAfterMs: 9)])
        XCTAssertEqual(seg.malformed, 2, "the damaged tombstone and the version written 2.0")
        XCTAssertEqual(seg.damagedTombstones, 1)
        XCTAssertEqual(seg.newer, 2)
        XCTAssertEqual(seg.markerRaising, 4)
        XCTAssertEqual(CloudEntry.parseLine(tomb), .tombstone(Tombstone(id: a, atMs: 5, purgeAfterMs: 9)))
        XCTAssertNil(CloudEntry.fromJson(tomb), "a tombstone is not an entry")
    }

    func testALineIsBlankOnlyWhenItHoldsNothingButAsciiSpaceTabAndReturnAndLinesEndOnlyAtNewLine() {
        let a = entry()
        var b = a
        b.id = String(repeating: "b", count: 64)
        let head = "{\"seg\":1,\"seq\":4}"
        let crlf = CloudEntry.parseSegment(Bytes.utf8("\(head)\r\n\r\n \t \r\n\(a.json())\r\n\t\n\(b.json())\r\n"))!
        XCTAssertEqual(crlf.entries, [a, b])
        XCTAssertEqual(crlf.malformed, 0)
        for odd in ["\u{a0}", "\u{3000}", "\u{85}", "\u{2028}", "\u{2007} ", "\u{a0}\r", "\u{b}", "\u{c}"] {
            let seg = CloudEntry.parseSegment(Bytes.utf8("\(head)\n\(a.json())\n\(odd)\n"))!
            XCTAssertEqual(seg.malformed, 1, "\(odd.unicodeScalars.map { String($0.value, radix: 16) })")
            XCTAssertEqual(seg.entries, [a])
            XCTAssertEqual(CloudEntry.parseLines(Bytes.utf8("\(a.json())\n\(odd)\n")).count, 1)
        }
        // A bare return, U+0085 or U+2028 does not end a line: two entries joined by one are one line, which is no entry.
        for joiner in ["\r", "\u{85}", "\u{2028}"] {
            let joined = CloudEntry.parseSegment(Bytes.utf8("\(head)\n\(a.json())\(joiner)\(b.json())\n"))!
            XCTAssertEqual(joined.entries, [])
            XCTAssertEqual(joined.malformed, 1)
        }
        XCTAssertEqual(CloudEntry.parseLines(Bytes.utf8(a.json() + "\r" + b.json())), [])
        XCTAssertNil(CloudEntry.parseSegment(Bytes.utf8("\(head)\r\(a.json())\n")))
        XCTAssertEqual(CloudEntry.parseSegment(Bytes.utf8("\r\n \r\n\(head)\n"))?.seq, 4)
    }

    func testTextThatIsNotValidUtf8IsDamageEverywhereAndNeverBecomesAReplacementCharacter() {
        let bad: [[UInt8]] = [[0xFF], [0xC0, 0x80], [0xED, 0xA0, 0x80], [0x80], [0xE2, 0x82], [0xF4, 0x90, 0x80, 0x80]]
        let good = Bytes.utf8(entry().json())
        let at = good.firstIndex(of: UInt8(ascii: "I"))!
        for b in bad {
            let inLine = Array(good[..<at]) + b + Array(good[(at + 1)...])
            XCTAssertNil(CloudEntry.parseSegment(Bytes.utf8("{\"seg\":1,\"seq\":2}\n") + inLine), "\(b)")
            XCTAssertEqual(CloudEntry.parseLines(inLine), [], "\(b)")
        }
        XCTAssertEqual(CloudEntry.parseLines(good), [entry()])
    }

    // MARK: merging

    func testAReaderMergesByIdInFirstSeenOrderAndTheLatestWriteWins() {
        let a = entry()
        var b = entry()
        b.id = String(repeating: "f", count: 64)
        b.name = "IMG_2.jpg"
        var newer = a
        newer.atMs += 5
        newer.sha256 = String(repeating: "cd", count: 32)
        newer.name = "renamed.jpg"
        let merged = CloudEntry.merge(CloudEntry.parseLines(CloudEntry.lines([a, b, newer])))
        XCTAssertEqual(merged.map(\.id), [a.id, b.id])
        XCTAssertEqual(merged[0], newer)
        // A tie goes to the entry listed first.
        var twin = a
        twin.name = "twin.jpg"
        XCTAssertEqual(CloudEntry.merge([a, twin]).single?.name, "IMG_1.jpg")
        XCTAssertEqual(CloudEntry.merge([twin, a]).single?.name, "twin.jpg")
    }

    func testMergingKeepsAnyHashOfTheSameFileEvenWhenTheLatestWriteHasNone() {
        var withHash = entry()
        withHash.sha256 = String(repeating: "ab", count: 32)
        withHash.atMs = 10
        var later = entry()
        later.atMs = 20
        later.name = "renamed.jpg"
        let merged = CloudEntry.merge([withHash, later]).single
        XCTAssertEqual(merged?.name, "renamed.jpg")
        XCTAssertEqual(merged?.sha256, withHash.sha256)
        var latest = later
        latest.sha256 = String(repeating: "cd", count: 32)
        XCTAssertEqual(CloudEntry.merge([withHash, latest]).single?.sha256, latest.sha256, "with two hashes the latest wins")
        var tied = withHash
        tied.sha256 = String(repeating: "ef", count: 32)
        XCTAssertEqual(CloudEntry.merge([withHash, tied, later]).single?.sha256, withHash.sha256, "of two hashes at one time the one listed first")
    }

    func testAFullEntryAlwaysBeatsARebuiltOneWhateverTheirTimes() {
        var full = entry()
        full.atMs = 100
        full.sha256 = String(repeating: "ab", count: 32)
        var cut = entry()
        cut.atMs = 900
        cut.name = "IMG_"
        cut.folder = ""
        cut.rebuilt = true
        for order in [[full, cut], [cut, full]] {
            let merged = CloudEntry.merge(order).single
            XCTAssertEqual(merged?.name, "IMG_1.jpg")
            XCTAssertEqual(merged?.sha256, full.sha256)
            XCTAssertEqual(merged?.rebuilt, false)
        }
        XCTAssertEqual(CloudEntry.merge([cut]).single?.rebuilt, true)
        XCTAssertTrue(cut.json().hasSuffix(",\"rb\":true}"))
        XCTAssertFalse(full.json().contains("\"rb\""), "a full entry carries no mark")
        XCTAssertEqual(CloudEntry.fromJson(cut.json()), cut)
        var early = cut
        early.atMs = 5
        XCTAssertEqual(CloudEntry.merge([early, cut]).single?.atMs, 900, "of two rebuilt ones the later stands")
    }
}

private extension Array {
    var single: Element? { count == 1 ? self[0] : nil }
}
