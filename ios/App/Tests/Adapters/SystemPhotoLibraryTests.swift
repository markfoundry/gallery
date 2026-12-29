import Photos
import UIKit
import XCTest

@testable import Gallery

/**
 * PhotoKit itself, on the simulator's library: run only when full access was granted before the run, since asking would show a sheet no one taps. The media
 * is added with `simctl addmedia`. Hidden and edited assets are not made here: hiding asks the user ("Allow ... to hide this photo?", seen on the simulator),
 * an asset created hidden is not returned to the app, and an asset created with a render and a recipe is refused (`PHPhotosErrorChangeNotSupported`).
 */
final class SystemPhotoLibraryTests: XCTestCase {
    private let library = SystemPhotoLibrary()

    override func setUpWithError() throws {
        guard PhotoAccess.current() == .full else { throw XCTSkip("no full photo access granted on this simulator") }
    }

    private static func jpeg(_ color: UIColor, _ size: CGSize = CGSize(width: 600, height: 400)) -> Data {
        UIGraphicsImageRenderer(size: size, format: { let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f }()).jpegData(withCompressionQuality: 0.9) { c in
            color.setFill()
            c.fill(CGRect(origin: .zero, size: size))
        }
    }

    private func find(_ name: String) -> AssetFacts? {
        library.assets(includeHidden: false).first { $0.resources.contains { $0.filename == name } }
    }

    func testTheAddedMediaIsListedWithItsResources() throws {
        let assets = library.assets(includeHidden: false)
        let names = assets.flatMap { $0.resources.map(\.filename) }
        for n in ["IMG_0101.JPG", "IMG_0102.JPG", "IMG_0103.PNG", "IMG_0104.MP4"] where !names.contains(n) {
            throw XCTSkip("the test media was not added with simctl addmedia (\(n) missing)")
        }
        let video = try XCTUnwrap(assets.first { $0.resources.contains { $0.filename == "IMG_0104.MP4" } })
        let item = try XCTUnwrap(PhotoRules.items(video, editVersion: "x").first)
        XCTAssertEqual(item.type, .video)
        XCTAssertEqual(item.item.mime, "video/mp4")
        XCTAssertEqual([item.item.width, item.item.height], [320, 240])
        let photo = try XCTUnwrap(assets.first { $0.resources.contains { $0.filename == "IMG_0101.JPG" } })
        XCTAssertEqual(photo.resources.map(\.type), [.photo])
        XCTAssertEqual(try XCTUnwrap(PhotoRules.items(photo, editVersion: "x").first).item.mime, "image/jpeg")
    }

    func testAnExportIsTheResourcesBytesAndTheThumbnailIs320Pixels() throws {
        let photo = try XCTUnwrap(find("IMG_0101.JPG") ?? library.assets(includeHidden: false).first { $0.resources.first?.type == .photo })
        let r = try XCTUnwrap(photo.resources.first { $0.type == .photo })
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: file) }
        try library.write(localId: photo.localId, type: r.type, to: file, network: false)
        let bytes = try Data(contentsOf: file)
        XCTAssertGreaterThan(bytes.count, 1000)
        XCTAssertEqual(Array(bytes.prefix(2)), [0xFF, 0xD8], "a JPEG")
        let thumb = try XCTUnwrap(library.thumbnail(localId: photo.localId, unadjusted: true, side: 320))
        let image = try XCTUnwrap(UIImage(data: thumb)?.cgImage)
        XCTAssertEqual(max(image.width, image.height), 320)
    }

    /// Adds a photo to the library and leaves it there (deleting it needs a tap): run only on the simulator, never on the iPhone, where it would be backed up.
    func testAChangeWakesTheWatcher() throws {
        #if !targetEnvironment(simulator)
            throw XCTSkip("adds a photo to the library: simulator only")
        #endif
        let woke = expectation(description: "the library changed")
        woke.assertForOverFulfill = false
        let watcher = PhotoLibraryWatcher { woke.fulfill() }
        try PHPhotoLibrary.shared().performChangesAndWait {
            let r = PHAssetCreationRequest.forAsset()
            r.addResource(with: .photo, data: Self.jpeg(.systemPink, CGSize(width: 40, height: 40)), options: nil)
        }
        wait(for: [woke], timeout: 10)
        withExtendedLifetime(watcher) {}
    }
}
