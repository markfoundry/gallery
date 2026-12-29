import GalleryCore
import Photos
import XCTest

@testable import Gallery

final class FakeLibrary: PhotoLibrary {
    var shown: [AssetFacts] = []
    var hidden: [AssetFacts] = []
    var bytes: [String: Data] = [:]
    var recipes: [String: Data] = [:]
    var failure: Error?
    var writes: [(type: PHAssetResourceType, network: Bool)] = []
    var thumbs: [(localId: String, unadjusted: Bool, side: Int)] = []

    func assets(includeHidden: Bool) -> [AssetFacts] { includeHidden ? shown + hidden : shown }

    func hiddenCount() -> Int { hidden.count }

    func write(localId: String, type: PHAssetResourceType, to file: URL, network: Bool) throws {
        writes.append((type, network))
        try Data([1]).write(to: file)  // a partial file, as a failed export may leave
        if let failure { throw failure }
        try (bytes[localId + "/\(type.rawValue)"] ?? Data()).write(to: file)
    }

    func data(localId: String, type: PHAssetResourceType) -> Data? { recipes[localId] }

    func thumbnail(localId: String, unadjusted: Bool, side: Int) -> Data? {
        thumbs.append((localId, unadjusted, side))
        return Data([0xFF, 0xD8])
    }
}

final class FakeRoom: FreeSpace {
    var free: [Int64?]
    init(_ free: Int64?...) { self.free = free }
    func availableBytes() -> Int64? { free.count > 1 ? free.removeFirst() : free.first ?? nil }
}

final class PhotoKitSourceTests: XCTestCase {
    private var folder: URL!
    private let library = FakeLibrary()

    override func setUp() {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: folder)
    }

    private func source(room: FreeSpace = FakeRoom(1 << 40), choices: PhotoKitSource.Choices = .init(), unmetered: Bool = true) throws -> PhotoKitSource {
        try PhotoKitSource(library: library, room: room, folder: folder, choices: choices) { unmetered }
    }

    private func leftovers() throws -> [String] { try FileManager.default.contentsOfDirectory(atPath: folder.path) }

    func testHiddenAssetsAreLeftOutAndCountedUnlessAskedFor() throws {
        library.shown = [Assets.photo()]
        library.hidden = [Assets.photo("H/L0/001"), Assets.photo("H/L0/002")]
        let s = try source()
        XCTAssertEqual(try s.items().count, 1)
        XCTAssertEqual(s.hiddenLeftOut, 2)
        let all = try source(choices: .init(includeHidden: true))
        XCTAssertEqual(try all.items().count, 3)
        XCTAssertEqual(all.hiddenLeftOut, 0)
    }

    func testARendersVersionIsTheHashOfItsRecipeElseTheModificationTime() throws {
        library.shown = [Assets.edited()]
        library.recipes["E1/L0/001"] = Data("recipe".utf8)
        XCTAssertEqual(try source().items()[1].version, "edit:" + Crypto.sha256Hex(Bytes.utf8("recipe")))
        library.recipes = [:]
        XCTAssertEqual(try source().items()[1].version, "mod:1767312000000")
    }

    func testAnExportReadsTheBytesAndIsDeletedWhenClosed() throws {
        library.shown = [Assets.photo()]
        library.bytes["P1/L0/001/1"] = Data((0..<3000).map { UInt8($0 % 251) })
        let s = try source()
        let item = try XCTUnwrap(s.items().first)
        let file = try s.export(item)
        XCTAssertEqual(file.size, 3000)
        var read: [UInt8] = []
        while case let piece = try file.read(max: 1024), !piece.isEmpty { read += piece }
        XCTAssertEqual(read, [UInt8](library.bytes["P1/L0/001/1"]!))
        XCTAssertEqual(try leftovers().count, 1)
        XCTAssertFalse(try leftovers()[0].contains("IMG"), "an export is named by a random id, never the photo's name")
        file.close()
        XCTAssertEqual(try leftovers(), [])
    }

    func testOneExportAtATime() throws {
        library.shown = [Assets.live()]
        let s = try source()
        let items = try s.items()
        let first = try s.export(items[0])
        XCTAssertThrowsError(try s.export(items[1])) { XCTAssertEqual($0 as? PhotoKitError, .exportStillOpen) }
        first.close()
        XCTAssertNoThrow(try s.export(items[1]).close())
    }

    func testAnOriginalInICloudOnlyIsNotOnThisPhoneAndLeavesNoFile() throws {
        library.shown = [Assets.photo()]
        library.failure = NSError(domain: PHPhotosErrorDomain, code: 3164)
        let s = try source()
        XCTAssertThrowsError(try s.export(try s.items()[0])) { XCTAssertEqual($0 as? PhotoSourceError, .notOnThisPhone) }
        XCTAssertEqual(try leftovers(), [])
        XCTAssertEqual(library.writes.map(\.network), [false], "the network is not allowed for the export by default")
    }

    func testICloudDownloadsOnlyWithTheSwitchAndAnUnmeteredNetwork() throws {
        library.shown = [Assets.photo()]
        for (on, unmetered, network) in [(true, true, true), (true, false, false), (false, true, false)] {
            library.writes = []
            let s = try source(choices: .init(iCloudOriginals: on), unmetered: unmetered)
            try s.export(try s.items()[0]).close()
            XCTAssertEqual(library.writes.map(\.network), [network], "switch \(on), unmetered \(unmetered)")
        }
    }

    func testAFullDiskIsRoomAndAnyOtherFailureFailsTheFile() throws {
        library.shown = [Assets.photo()]
        library.failure = NSError(domain: NSCocoaErrorDomain, code: NSFileWriteOutOfSpaceError)
        let s = try source()
        let item = try s.items()[0]
        XCTAssertThrowsError(try s.export(item)) { XCTAssertEqual($0 as? PhotoSourceError, .needsRoom(needs: RoomRule.margin)) }
        library.failure = NSError(domain: "other", code: 1)
        XCTAssertThrowsError(try s.export(item)) { XCTAssertEqual($0 as? PhotoKitError, .exportFailed) }
        XCTAssertEqual(try leftovers(), [])
    }

    func testNoRoomBeforeTheExportAsksPhotoKitNothing() throws {
        library.shown = [Assets.photo()]
        let s = try source(room: FakeRoom(RoomRule.margin - 1))
        XCTAssertThrowsError(try s.export(try s.items()[0])) { XCTAssertEqual($0 as? PhotoSourceError, .needsRoom(needs: RoomRule.margin)) }
        XCTAssertTrue(library.writes.isEmpty)
    }

    /// After the export its size and 64 MiB must still be free, which is twice its size and 64 MiB before it.
    func testNoRoomAfterTheExportDeletesItAndSaysWhatTheFileNeeds() throws {
        library.shown = [Assets.photo()]
        library.bytes["P1/L0/001/1"] = Data(count: 1000)
        let s = try source(room: FakeRoom(1 << 40, RoomRule.margin + 999))
        let item = try s.items()[0]
        XCTAssertThrowsError(try s.export(item)) { XCTAssertEqual($0 as? PhotoSourceError, .needsRoom(needs: 2000 + RoomRule.margin)) }
        XCTAssertEqual(try leftovers(), [])
        let fits = try source(room: FakeRoom(1 << 40, RoomRule.margin + 1000))
        XCTAssertNoThrow(try fits.export(try fits.items()[0]).close(), "exactly enough is enough, and the slot was freed")
    }

    func testAStaleExportIsSweptWhenTheSourceIsMade() throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data([1]).write(to: folder.appendingPathComponent("left-by-a-kill"))
        _ = try source()
        XCTAssertEqual(try leftovers(), [])
        XCTAssertEqual(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
    }

    func testThumbnailsAreAbout320PixelsWithTheOriginalsLookForAnOriginal() throws {
        library.shown = [Assets.edited()]
        let s = try source()
        let items = try s.items()
        XCTAssertNotNil(s.thumbnail(items[0]))
        XCTAssertNotNil(s.thumbnail(items[1]))
        XCTAssertEqual(library.thumbs.map(\.unadjusted), [true, false])
        XCTAssertEqual(library.thumbs.map(\.side), [320, 320])
    }

    func testAnItemNotInTheLastListingIsGone() throws {
        let s = try source()
        let item = PhotoItem(key: "iPhone/x#0", name: "x", mime: "", takenMs: 0, addedMs: 0, modifiedMs: 0, width: 0, height: 0, version: "original")
        XCTAssertThrowsError(try s.export(item)) { XCTAssertEqual($0 as? PhotoKitError, .gone) }
    }
}
