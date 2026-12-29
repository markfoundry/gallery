import Foundation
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

    private func toWrite(_ m: [UInt8]?, saved: Int32 = 1, raises: Bool = false) -> [UInt8]? {
        Marker.toWrite(m, code: code, saved: saved, raises: raises, writerClockMs: 777)
    }

    private func raised(_ c: CloudCode? = nil) -> [UInt8] { CloudRepo.repoJson(c ?? code, version: 2, raisedAt: 777) }

    func testAMarkerAbove2IsNeverWrittenOverAndOneOf2IsNeverLowered() {
        for text in ["{\"gcb\":3}", "{'gcb':3}"] { XCTAssertNil(toWrite(Bytes.utf8(text), saved: 2, raises: true), text) }
        XCTAssertNil(toWrite(raised()), "2 is kept when this device has seen only 1")
        XCTAssertNil(toWrite(marker(1)))
        XCTAssertNil(toWrite(raised(), saved: 2, raises: true), "2 over 2 is a no-op")
        XCTAssertEqual(toWrite(marker(2)), raised(), "a 2 without its raise time gets one")
        XCTAssertEqual(String(decoding: raised(), as: UTF8.self), "{\"gcb\":2,\"check\":\"\(CloudRepo.check(code))\",\"r\":777}")
    }

    func testARepairAfterTheIndexReadWritesTheHighestVersionSeen() {
        XCTAssertEqual(toWrite(nil), marker(1))
        XCTAssertEqual(toWrite(nil, saved: 2), raised(), "its own saved format")
        XCTAssertEqual(toWrite(nil, raises: true), raised(), "a line of v 2 or more in the index read in this run")
        XCTAssertEqual(toWrite([], saved: 2), raised())
        XCTAssertEqual(toWrite(Bytes.utf8("garbage")), marker(1))
        XCTAssertEqual(toWrite(Bytes.utf8("{'gcb':2}")), raised(), "the version the marker's text says")
        XCTAssertEqual(toWrite(marker(1), saved: 2), raised(), "a 1 under which this device saw 2 is raised again")
        XCTAssertEqual(toWrite(marker(1), raises: true), raised())
        XCTAssertEqual(toWrite(marker(2, other)), raised(), "another check is written again, at its version")
        XCTAssertEqual(toWrite(marker(1, other)), marker(1))
    }

    func testWithNoBucketClockYetA2IsWrittenWithoutItsRaiseTime() {
        XCTAssertEqual(Marker.toWrite(marker(1), code: code, saved: 1, raises: true, writerClockMs: nil), marker(2), "a repair over tombstones: {gcb 2, check}, no r")
        XCTAssertNil(Marker.toWrite(marker(2), code: code, saved: 2, raises: false, writerClockMs: nil), "its r waits for a valid Date")
        XCTAssertEqual(Marker.toWrite(nil, code: code, saved: 1, raises: false, writerClockMs: nil), marker(1), "a 1 carries no time")
        XCTAssertEqual(String(decoding: marker(2), as: UTF8.self), "{\"gcb\":2,\"check\":\"\(CloudRepo.check(code))\"}")
    }

    /// Version 1 reads a `repo.json` over 4 KiB as empty and writes `{"gcb":1}` over it (docs/CLOUD_DELETE.md section 4).
    func testTheLargestMarkerAWriterMakesStaysUnder4KiB() {
        XCTAssertLessThan(CloudRepo.repoJson(code, version: CloudFormat.markerMax, raisedAt: .max).count, 4096)
        XCTAssertLessThan(CloudRepo.repoJson(code, version: CloudFormat.markerMax, raisedAt: .min).count, 4096)
    }

    private struct MarkerCase: Decodable {
        let name: String
        let text: String
        let verdict: String
        let version: Int32?
        let r: String?
        let says: Int32?
    }

    private struct RepairCase: Decodable {
        let name: String
        let says: Int32?
        let saved: Int32?
        let raises: Bool
        let write: Int32
    }

    private struct MarkerFile: Decodable {
        let cases: [MarkerCase]
        let repairs: [RepairCase]
    }

    /// Every case of `vectors/lines2/markers.json` through `Marker` and `Marker.repairVersion`.
    func testEveryMarkerCaseAndRepairOfTheVectors() throws {
        let file = try JSONDecoder().decode(MarkerFile.self, from: Data(try Fixtures.bytes("lines2/markers.json")))
        XCTAssertFalse(file.cases.isEmpty)
        XCTAssertFalse(file.repairs.isEmpty)
        for c in file.cases {
            switch Marker(Bytes.utf8(c.text)) {
            case let .accepted(version, raisedAt, _):
                XCTAssertEqual(c.verdict, "accepted", c.name)
                XCTAssertEqual(version, c.version, c.name)
                XCTAssertEqual(raisedAt.map(String.init), c.r, c.name)
            case .newer: XCTAssertEqual(c.verdict, "newer", c.name)
            case .damaged(let says):
                XCTAssertEqual(c.verdict, "damaged", c.name)
                XCTAssertEqual(says, c.says, c.name)
            }
        }
        for r in file.repairs { XCTAssertEqual(Marker.repairVersion(says: r.says, saved: r.saved, raises: r.raises), r.write, r.name) }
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
