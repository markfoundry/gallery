import GalleryCore
import Photos
import XCTest

@testable import Gallery

/// Assets as plain values, for the rules and the source.
enum Assets {
    static let created = Date(timeIntervalSince1970: 1_767_225_600)  // 1 Jan 2026
    static let modified = Date(timeIntervalSince1970: 1_767_312_000)

    static func r(_ type: PHAssetResourceType, _ name: String, _ uti: String, _ w: Int = 0, _ h: Int = 0) -> ResourceFacts {
        ResourceFacts(type: type, filename: name, uti: uti, width: w, height: h)
    }

    static func asset(_ id: String, _ resources: [ResourceFacts], added: Date? = nil) -> AssetFacts {
        AssetFacts(localId: id, created: created, modified: modified, added: added, width: 4032, height: 3024, resources: resources)
    }

    static func photo(_ id: String = "P1/L0/001") -> AssetFacts { asset(id, [r(.photo, "IMG_0001.HEIC", "public.heic", 4032, 3024)]) }

    static func live(_ id: String = "L1/L0/001") -> AssetFacts {
        asset(id, [r(.photo, "IMG_0002.HEIC", "public.heic"), r(.pairedVideo, "IMG_0002.MOV", "com.apple.quicktime-movie", 1920, 1440)])
    }

    static func edited(_ id: String = "E1/L0/001") -> AssetFacts {
        asset(id, [
            r(.photo, "IMG_0003.JPG", "public.jpeg"), r(.fullSizePhoto, "FullSizeRender.jpg", "public.jpeg"), r(.adjustmentData, "Adjustments.plist", "com.apple.property-list"),
            r(.adjustmentBasePhoto, "IMG_0003.JPG", "public.jpeg"),
        ])
    }
}

final class PhotoRulesTests: XCTestCase {
    /// Pinned against Python's hashlib: sha256(b"ABC-123/L0/001" + b"\x00" + b"1") and b"9".
    func testTheKeyHashesTheIdAndTheTypeOnEveryKey() {
        XCTAssertEqual(PhotoRules.key(localId: "ABC-123/L0/001", filename: "IMG_0001.HEIC", type: .photo), "iPhone/IMG_0001.HEIC#003c1219c68906e4")
        XCTAssertEqual(PhotoRules.key(localId: "ABC-123/L0/001", filename: "IMG_0001.MOV", type: .pairedVideo), "iPhone/IMG_0001.MOV#cc84658923b85d0e")
    }

    func testWhichResourcesAreBackedUp() {
        for t: PHAssetResourceType in [.photo, .video, .audio, .pairedVideo, .alternatePhoto] { XCTAssertEqual(PhotoRules.role(t), .original, "\(t.rawValue)") }
        for t: PHAssetResourceType in [.fullSizePhoto, .fullSizeVideo, .fullSizePairedVideo] { XCTAssertEqual(PhotoRules.role(t), .edited, "\(t.rawValue)") }
        for t: PHAssetResourceType in [.adjustmentData, .adjustmentBasePhoto, .adjustmentBaseVideo, .adjustmentBasePairedVideo, .photoProxy] {
            XCTAssertEqual(PhotoRules.role(t), .skipped, "\(t.rawValue)")
        }
        XCTAssertEqual(PhotoRules.role(PHAssetResourceType(rawValue: 99)!), .skipped, "a type a later iOS adds")
    }

    func testAnOriginal() throws {
        let s = try XCTUnwrap(PhotoRules.items(Assets.photo(), editVersion: "x").first)
        XCTAssertEqual(s.item.name, "IMG_0001.HEIC")
        XCTAssertEqual(s.item.mime, "image/heic")
        XCTAssertEqual(s.item.modifiedMs, 0, "an original's bytes never change, so its id never moves")
        XCTAssertEqual(s.item.version, PhotoRules.originalVersion)
        XCTAssertEqual(s.item.takenMs, 1_767_225_600_000)
        XCTAssertEqual(s.item.addedMs, 1_767_225_600_000, "below iOS 26 the creation date stands in for the added date")
        XCTAssertEqual([s.item.width, s.item.height], [4032, 3024])
        XCTAssertFalse(s.edited)
    }

    func testALivePhotoIsTwoItemsWithTheirOwnKeys() {
        let items = PhotoRules.items(Assets.live(), editVersion: "x")
        XCTAssertEqual(items.map(\.item.name), ["IMG_0002.HEIC", "IMG_0002.MOV"])
        XCTAssertEqual(items.map(\.item.mime), ["image/heic", "video/quicktime"])
        XCTAssertNotEqual(items[0].item.key, items[1].item.key)
        XCTAssertEqual([items[1].item.width, items[1].item.height], [1920, 1440], "the resource's own size")
        XCTAssertEqual([items[0].item.width, items[0].item.height], [4032, 3024], "the asset's when the resource has none")
    }

    func testAnEditedPhotoIsItsOriginalAndItsRender() {
        let items = PhotoRules.items(Assets.edited(), editVersion: "edit:abc")
        XCTAssertEqual(items.map(\.item.name), ["IMG_0003.JPG", "IMG_0003 (edited).jpg"])
        XCTAssertEqual(items.map(\.type), [.photo, .fullSizePhoto])
        XCTAssertEqual(items[1].item.modifiedMs, 1_767_312_000_000, "a render changes, so its id moves with the modification time")
        XCTAssertEqual(items[1].item.version, "edit:abc")
        XCTAssertEqual(items[0].item.version, PhotoRules.originalVersion)
        XCTAssertTrue(items[1].edited)
    }

    func testTheEditedNameTakesTheRendersExtensionOrItsType() {
        XCTAssertEqual(PhotoRules.editedName(own: "IMG_0004.MOV", render: Assets.r(.fullSizeVideo, "FullSizeRender.mov", "com.apple.quicktime-movie")), "IMG_0004 (edited).mov")
        XCTAssertEqual(PhotoRules.editedName(own: "IMG_0005.HEIC", render: Assets.r(.fullSizePhoto, "render", "public.jpeg")), "IMG_0005 (edited).jpeg")
    }

    func testTheAddedDateIsUsedWhenThereIsOne() throws {
        let a = Assets.asset("A/L0/001", [Assets.r(.photo, "IMG_9.JPG", "public.jpeg")], added: Date(timeIntervalSince1970: 1_798_761_600))
        XCTAssertEqual(try XCTUnwrap(PhotoRules.items(a, editVersion: "x").first).item.addedMs, 1_798_761_600_000)
    }

    func testAnUnknownTypeHasNoMime() {
        XCTAssertEqual(PhotoRules.mime("com.example.unknown"), "")
    }
}
