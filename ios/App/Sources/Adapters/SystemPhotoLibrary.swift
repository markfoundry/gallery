import Foundation
import Photos
import UIKit

/// How much of the library the app may read. Only full access backs up: a hand-picked subset would leave new photos out without saying so.
enum PhotoAccess: Equatable {
    case full, limited, denied, notAsked

    static func current() -> PhotoAccess { of(PHPhotoLibrary.authorizationStatus(for: .readWrite)) }

    /// Asks the system once (it shows its own sheet); asked only when the user presses a button.
    static func request() async -> PhotoAccess { of(await PHPhotoLibrary.requestAuthorization(for: .readWrite)) }

    static func of(_ status: PHAuthorizationStatus) -> PhotoAccess {
        switch status {
        case .authorized: return .full
        case .limited: return .limited
        case .notDetermined: return .notAsked
        default: return .denied
        }
    }
}

/// The PhotoKit side of the photo source: thin, every call blocks until PhotoKit answers.
final class SystemPhotoLibrary: PhotoLibrary {
    /// The library on this iPhone (shared albums are not backed up), one photo of each burst (`PHFetchOptions.includeAllBurstAssets` "Defaults to NO").
    private static func listing(includeHidden: Bool, allBurstFrames: Bool = false) -> PHFetchOptions {
        let options = PHFetchOptions()
        options.includeAssetSourceTypes = [.typeUserLibrary]
        options.includeHiddenAssets = includeHidden
        options.includeAllBurstAssets = allBurstFrames
        return options
    }

    func assets(includeHidden: Bool) -> [AssetFacts] {
        let options = Self.listing(includeHidden: includeHidden)
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: true)]
        let fetched = PHAsset.fetchAssets(with: options)
        var out: [AssetFacts] = []
        out.reserveCapacity(fetched.count)
        fetched.enumerateObjects { asset, _, _ in out.append(Self.facts(asset)) }
        return out
    }

    static func facts(_ asset: PHAsset) -> AssetFacts {
        let resources = PHAssetResource.assetResources(for: asset).map { r in
            ResourceFacts(type: r.type, filename: r.originalFilename, uti: uti(r), width: r.pixelWidth, height: r.pixelHeight)
        }
        var added: Date?
        if #available(iOS 26, *) { added = asset.addedDate }
        return AssetFacts(
            localId: asset.localIdentifier, created: asset.creationDate, modified: asset.modificationDate, added: added, width: asset.pixelWidth,
            height: asset.pixelHeight, resources: resources, hidden: asset.isHidden
        )
    }

    private static func uti(_ r: PHAssetResource) -> String {
        if #available(iOS 26, *) { return r.contentType.identifier }
        return r.uniformTypeIdentifier
    }

    func hiddenCount() -> Int {
        guard let hidden = PHAssetCollection.fetchAssetCollections(with: .smartAlbum, subtype: .smartAlbumAllHidden, options: nil).firstObject else { return 0 }
        let options = PHFetchOptions()
        options.includeAssetSourceTypes = [.typeUserLibrary]
        options.includeHiddenAssets = true
        return PHAsset.fetchAssets(in: hidden, options: options).count
    }

    /// Counted, not backed up: the frames of a burst beyond the one the library shows for it.
    func burstFramesLeftOut(includeHidden: Bool) -> Int {
        max(0, PHAsset.fetchAssets(with: Self.listing(includeHidden: includeHidden, allBurstFrames: true)).count - PHAsset.fetchAssets(with: Self.listing(includeHidden: includeHidden)).count)
    }

    private func asset(_ localId: String) -> PHAsset? {
        let options = PHFetchOptions()
        options.includeHiddenAssets = true
        return PHAsset.fetchAssets(withLocalIdentifiers: [localId], options: options).firstObject
    }

    private func resource(_ localId: String, _ type: PHAssetResourceType) -> PHAssetResource? {
        asset(localId).flatMap { a in PHAssetResource.assetResources(for: a).first { $0.type == type } }
    }

    func write(localId: String, type: PHAssetResourceType, to file: URL, network: Bool) throws {
        guard let r = resource(localId, type) else { throw PhotoKitError.gone }
        let options = PHAssetResourceRequestOptions()
        options.isNetworkAccessAllowed = network
        let waiter = Waiter()
        PHAssetResourceManager.default().writeData(for: r, toFile: file, options: options) { waiter.finish($0) }
        if let error = waiter.wait().error { throw error }
    }

    func data(localId: String, type: PHAssetResourceType) -> Data? {
        guard let r = resource(localId, type) else { return nil }
        let options = PHAssetResourceRequestOptions()
        options.isNetworkAccessAllowed = false
        let waiter = Waiter()
        PHAssetResourceManager.default().requestData(for: r, options: options, dataReceivedHandler: { waiter.add($0) }) { waiter.finish($0) }
        let (error, bytes) = waiter.wait()
        return error == nil ? bytes : nil
    }

    func thumbnail(localId: String, unadjusted: Bool, side: Int) -> Data? {
        guard let a = asset(localId) else { return nil }
        let options = PHImageRequestOptions()
        options.isSynchronous = true
        options.deliveryMode = .highQualityFormat
        options.resizeMode = .exact
        options.isNetworkAccessAllowed = false
        options.version = unadjusted ? .unadjusted : .current
        let waiter = Waiter()
        // Synchronous: the handler has run when this returns.
        PHImageManager.default().requestImage(for: a, targetSize: CGSize(width: side, height: side), contentMode: .aspectFit, options: options) { image, _ in
            if let jpeg = image?.jpegData(compressionQuality: 0.8) { waiter.add(jpeg) }
        }
        let jpeg = waiter.received
        return jpeg.isEmpty ? nil : jpeg
    }
}

/// The end of a PhotoKit request, waited for on the calling thread (the engine's, never the main one).
private final class Waiter: @unchecked Sendable {
    private let lock = NSLock()
    private let done = DispatchSemaphore(value: 0)
    private var failure: Error?
    private var bytes = Data()

    func add(_ d: Data) { lock.withLock { bytes.append(d) } }

    func finish(_ error: Error?) {
        lock.withLock { failure = error }
        done.signal()
    }

    func wait() -> (error: Error?, bytes: Data) {
        done.wait()
        return lock.withLock { (failure, bytes) }
    }

    var received: Data { lock.withLock { bytes } }
}

/// Wakes the planner when the library changes (a new photo, an edit, a hide). Registered only once full access is given.
final class PhotoLibraryWatcher: NSObject, PHPhotoLibraryChangeObserver {
    private let onChange: @Sendable () -> Void

    init(onChange: @escaping @Sendable () -> Void) {
        self.onChange = onChange
        super.init()
        PHPhotoLibrary.shared().register(self)
    }

    deinit { PHPhotoLibrary.shared().unregisterChangeObserver(self) }

    func photoLibraryDidChange(_ changeInstance: PHChange) { onChange() }
}
