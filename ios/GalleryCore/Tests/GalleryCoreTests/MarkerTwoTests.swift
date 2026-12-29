import XCTest
@testable import GalleryCore

/// The marker of format 2 (docs/CLOUD_DELETE.md section 4): 2 accepted and 3 refused by a reader of format 2, a version 1 reader still refusing 2, a
/// marker never lowered, a repair at the highest version seen, and the device's saved format.
final class MarkerTwoTests: XCTestCase {
    private let code = CloudCode(raw: Fixtures.fixed("marker two code", 16))
    private let other = CloudCode(raw: Fixtures.fixed("marker two other", 16))

    private func marker(_ version: Int32, _ c: CloudCode? = nil) -> [UInt8] { CloudRepo.repoJson(c ?? code, version: version) }

    func testAReaderOfFormat2AcceptsMarker2AndRefuses3InAnySpellingAndAVersion1ReaderRefuses2() {
        let max = CloudFormat.markerMax
        XCTAssertFalse(CloudRepo.isNewer(marker(2), than: max))
        XCTAssertFalse(CloudRepo.isNewer(marker(1), than: max))
        for text in ["{\"gcb\":3}", "\u{FEFF}{'gcb':3,}", "{\"gcb\" => 4}", "{\"gcb\":99999999999999999999}", "{\"gcb\":\"+3\"}"] {
            XCTAssertTrue(CloudRepo.isNewer(Bytes.utf8(text), than: max), text)
        }
        // The version 1 rule is kept as it was: such a reader refuses a bucket of format 2.
        XCTAssertTrue(CloudRepo.isNewer(marker(2)))
        XCTAssertTrue(CloudRepo.parseRepo(marker(2))!.isFor(code, upTo: max))
        XCTAssertFalse(CloudRepo.parseRepo(marker(2))!.isFor(code), "a version 1 reader does not call it its repository")
        XCTAssertFalse(CloudRepo.parseRepo(marker(2, other))!.isFor(code, upTo: max))
        XCTAssertFalse(CloudRepo.parseRepo(marker(3))!.isFor(code, upTo: max))
        XCTAssertFalse(CloudRepo.parseRepo(marker(0))!.isFor(code, upTo: max))
        XCTAssertEqual(String(decoding: marker(2), as: UTF8.self), "{\"gcb\":2,\"check\":\"\(CloudRepo.check(code))\"}", "the same check as version 1")
        XCTAssertEqual(CloudRepo.repoJson(code), marker(1), "a new repository is still made with 1")
    }

    func testAMarkerAbove2IsNeverWrittenOverAndOneOf2IsNeverLowered() {
        for text in ["{\"gcb\":3}", "{'gcb':3}"] { XCTAssertNil(CloudRepo.markerToWrite(Bytes.utf8(text), code: code, seen: 2), text) }
        XCTAssertNil(CloudRepo.markerToWrite(marker(2), code: code, seen: 1), "2 is kept when this device has seen only 1")
        XCTAssertNil(CloudRepo.markerToWrite(marker(1), code: code, seen: 1))
        XCTAssertNil(CloudRepo.markerToWrite(marker(2), code: code, seen: 2), "2 over 2 is a no-op")
    }

    func testARepairWritesTheHighestVersionSeen() {
        XCTAssertEqual(CloudRepo.markerToWrite(nil, code: code, seen: 1), marker(1))
        XCTAssertEqual(CloudRepo.markerToWrite(nil, code: code, seen: 2), marker(2), "its own saved format")
        XCTAssertEqual(CloudRepo.markerToWrite([], code: code, seen: 2), marker(2))
        XCTAssertEqual(CloudRepo.markerToWrite(Bytes.utf8("garbage"), code: code, seen: 1), marker(1))
        XCTAssertEqual(CloudRepo.markerToWrite(Bytes.utf8("{'gcb':2}"), code: code, seen: 1), marker(2), "the version the marker's text says")
        XCTAssertEqual(CloudRepo.markerToWrite(marker(1), code: code, seen: 2), marker(2), "a 1 under which this device saw 2 is raised again")
        XCTAssertEqual(CloudRepo.markerToWrite(marker(2, other), code: code, seen: 1), marker(2), "another check is written again, at its version")
        XCTAssertEqual(CloudRepo.markerToWrite(marker(1, other), code: code, seen: 1), marker(1))
    }

    func testTheSavedFormatOnlyRisesAndAVersion1FileKeepsItsBytes() throws {
        let store = MemoryStore()
        let s = try CloudState(store: store, stamp: "s")
        try s.setNextSeq(3)
        let v1 = store.files["cloud-state.json"]
        XCTAssertEqual(s.format, 1)
        try s.sawFormat(1)
        XCTAssertEqual(store.files["cloud-state.json"], v1, "no format field for a version 1 repository")
        XCTAssertFalse(String(decoding: v1!, as: UTF8.self).contains("format"))
        try s.sawFormat(2)
        XCTAssertEqual(try CloudState(store: store, stamp: "s").format, 2)
        try CloudState(store: store, stamp: "s").sawFormat(1)
        XCTAssertEqual(try CloudState(store: store, stamp: "s").format, 2, "never lowered")
        try CloudState(store: store, stamp: "s").folderWiped()
        XCTAssertEqual(try CloudState(store: store, stamp: "s").format, 2, "a wiped folder keeps what was seen")
        XCTAssertEqual(try CloudState(store: store, stamp: "another").format, 1, "another place or key starts again")
    }
}
