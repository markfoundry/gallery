import Foundation
import GalleryCore
import Photos

/// The PhotoKit calls the source makes, so its rules run in a test over a library in memory. Every call blocks: the engine runs off the main thread.
protocol PhotoLibrary: AnyObject {
    func assets(includeHidden: Bool) -> [AssetFacts]
    func hiddenCount() -> Int
    /// Writes the resource's bytes to [file]. [network]: an original that lives only in iCloud may be downloaded for it.
    func write(localId: String, type: PHAssetResourceType, to file: URL, network: Bool) throws
    /// A small resource's bytes (the edit's recipe), nil when there is none or it is not on this iPhone.
    func data(localId: String, type: PHAssetResourceType) -> Data?
    /// A JPEG of about [side] pixels on its long side; [unadjusted]: the original's look, not the edit's.
    func thumbnail(localId: String, unadjusted: Bool, side: Int) -> Data?
}

enum PhotoKitError: Error, Equatable {
    /// The engine asked for a second export while one was open: the source never holds two.
    case exportStillOpen
    /// The item is not in the last listing, or its asset or resource is gone.
    case gone
    case exportFailed
}

/**
 * The photo library as the engine's `PhotoSource` (docs/IOS_APP.md sections 3 and 4.1). Hidden assets are left out and counted unless the user asks for them;
 * an original that lives only in iCloud is skipped (`notOnThisPhone`) unless "Download originals from iCloud over Wi-Fi" is on and the network is unmetered;
 * one export at a time, to a file named by a random id (never the photo's name) that is deleted when the engine closes it, under the room rule.
 */
final class PhotoKitSource: PhotoSource {
    struct Choices: Equatable {
        var includeHidden = false
        var iCloudOriginals = false
    }

    private let library: PhotoLibrary
    private let room: FreeSpace
    private let folder: URL
    private let choices: Choices
    private let unmetered: () -> Bool
    private var places: [String: SourceItem] = [:]
    private var open = false
    /// Hidden assets the last listing left out.
    private(set) var hiddenLeftOut = 0

    init(library: PhotoLibrary, room: FreeSpace, folder: URL, choices: Choices, unmetered: @escaping () -> Bool) throws {
        self.library = library
        self.room = room
        self.folder = folder
        self.choices = choices
        self.unmetered = unmetered
        // A kill leaves an export behind: no run is going when a source is made, so whatever is here is stale.
        try? FileManager.default.removeItem(at: folder)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.protectionKey: ProtectedFileStore.protection])
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var f = folder
        try f.setResourceValues(values)
    }

    func items() throws -> [PhotoItem] {
        hiddenLeftOut = choices.includeHidden ? 0 : library.hiddenCount()
        places = [:]
        var out: [PhotoItem] = []
        for asset in library.assets(includeHidden: choices.includeHidden) {
            let hasRender = asset.resources.contains { PhotoRules.role($0.type) == .edited }
            for s in PhotoRules.items(asset, editVersion: hasRender ? editVersion(asset) : PhotoRules.originalVersion) where places[s.item.key] == nil {
                places[s.item.key] = s
                out.append(s.item)
            }
        }
        return out
    }

    /// The hash of the edit's recipe, so a favourite does not upload the render again and an edit does; without a recipe, the modification time.
    private func editVersion(_ asset: AssetFacts) -> String {
        if let recipe = library.data(localId: asset.localId, type: .adjustmentData) { return "edit:" + Crypto.sha256Hex([UInt8](recipe)) }
        return "mod:\(PhotoRules.ms(asset.modified))"
    }

    func export(_ item: PhotoItem) throws -> ExportedFile {
        guard !open else { throw PhotoKitError.exportStillOpen }
        guard let place = places[item.key] else { throw PhotoKitError.gone }
        guard RoomRule.canStart(available: room.availableBytes()) else { throw PhotoSourceError.needsRoom(needs: RoomRule.margin) }
        let file = folder.appendingPathComponent(UUID().uuidString, isDirectory: false)
        do {
            try library.write(localId: place.localId, type: place.type, to: file, network: choices.iCloudOriginals && unmetered())
        } catch {
            try? FileManager.default.removeItem(at: file)
            throw Self.mapped(error)
        }
        let export = try TempExport(file) { [weak self] in self?.open = false }
        open = true
        guard RoomRule.fitsAfterExport(size: export.size, available: room.availableBytes()) else {
            export.close()
            throw PhotoSourceError.needsRoom(needs: RoomRule.needed(size: export.size))
        }
        return export
    }

    func thumbnail(_ item: PhotoItem) -> [UInt8]? {
        guard let place = places[item.key] else { return nil }
        return library.thumbnail(localId: place.localId, unadjusted: !place.edited, side: PhotoRules.thumbnailSide).map { [UInt8]($0) }
    }

    /// `PHPhotosErrorNetworkAccessRequired` (`PHError.h`) is an original in iCloud only; a full disk is room; anything else fails the file.
    static func mapped(_ error: Error) -> Error {
        if error is PhotoKitError { return error }
        let e = error as NSError
        if e.domain == PHPhotosErrorDomain, e.code == PHPhotosError.Code.networkAccessRequired.rawValue { return PhotoSourceError.notOnThisPhone }
        if (e.domain == NSCocoaErrorDomain && e.code == NSFileWriteOutOfSpaceError) || (e.domain == NSPOSIXErrorDomain && e.code == Int(ENOSPC)) {
            return PhotoSourceError.needsRoom(needs: RoomRule.margin)
        }
        return PhotoKitError.exportFailed
    }
}

/// An export, read from its start and deleted when closed.
final class TempExport: ExportedFile {
    let size: Int64
    private let url: URL
    private var handle: FileHandle?
    private var onClose: (() -> Void)?

    init(_ url: URL, onClose: @escaping () -> Void) throws {
        self.url = url
        self.onClose = onClose
        size = (try FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
        handle = try FileHandle(forReadingFrom: url)
    }

    func read(max: Int) throws -> [UInt8] {
        guard let handle else { return [] }
        return [UInt8](try handle.read(upToCount: max) ?? Data())
    }

    func close() {
        try? handle?.close()
        handle = nil
        try? FileManager.default.removeItem(at: url)
        onClose?()
        onClose = nil
    }
}
