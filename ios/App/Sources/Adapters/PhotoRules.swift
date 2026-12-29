import Foundation
import GalleryCore
import Photos
import UniformTypeIdentifiers

/// One resource of an asset as plain values: a `PHAssetResource` cannot be made in a test.
struct ResourceFacts: Equatable {
    let type: PHAssetResourceType
    let filename: String
    let uti: String
    /// 0 when unknown.
    let width: Int
    let height: Int
}

struct AssetFacts: Equatable {
    let localId: String
    let created: Date?
    let modified: Date?
    /// `addedDate` (iOS 26, `PHAsset.h`); nil below it, where the creation date stands in.
    let added: Date?
    let width: Int
    let height: Int
    let resources: [ResourceFacts]
    /// In the Hidden album: backed up only when the user asks, and then marked private so the readers blur it.
    var hidden = false
}

/// An item and where its bytes are.
struct SourceItem: Equatable {
    let item: PhotoItem
    let localId: String
    let type: PHAssetResourceType
    let edited: Bool
}

/// What the photo source makes of an asset (docs/IOS_APP.md section 3): one item per resource that is backed up, its key, name, type and dates.
enum PhotoRules {
    static let folder = "iPhone/"
    /// An original's bytes never change on iOS (an edit is a resource of its own), so its version never does.
    static let originalVersion = "original"
    static let thumbnailSide = 320

    enum Role { case original, edited, skipped }

    static func role(_ type: PHAssetResourceType) -> Role {
        switch type {
        case .photo, .video, .audio, .pairedVideo, .alternatePhoto: return .original
        case .fullSizePhoto, .fullSizeVideo, .fullSizePairedVideo: return .edited
        // The edit's recipe and intermediates, a temporary proxy, and any type a later iOS adds.
        default: return .skipped
        }
    }

    /// `iPhone/` + name + `#` + the first 16 hex characters of SHA-256(localIdentifier || 0x00 || the type in decimal), on every key.
    static func key(localId: String, filename: String, type: PHAssetResourceType) -> String {
        let hash = Crypto.sha256Hex(Bytes.utf8(localId) + [0] + Bytes.utf8(String(type.rawValue)))
        return folder + filename + "#" + hash.prefix(16)
    }

    /// "IMG_0001 (edited).jpg": the original's own name with " (edited)" before its extension, and the render's extension.
    static func editedName(own: String, render: ResourceFacts) -> String {
        let base = (own as NSString).deletingPathExtension
        var ext = (render.filename as NSString).pathExtension
        if ext.isEmpty { ext = UTType(render.uti)?.preferredFilenameExtension ?? "" }
        return base + " (edited)" + (ext.isEmpty ? "" : "." + ext)
    }

    static func mime(_ uti: String) -> String { UTType(uti)?.preferredMIMEType ?? "" }

    /// The resource a render is the edit of.
    private static func own(of render: PHAssetResourceType) -> PHAssetResourceType? {
        switch render {
        case .fullSizePhoto: return .photo
        case .fullSizeVideo: return .video
        case .fullSizePairedVideo: return .pairedVideo
        default: return nil
        }
    }

    static func ms(_ date: Date?) -> Int64 { date.map { Int64(($0.timeIntervalSince1970 * 1000).rounded(.down)) } ?? 0 }

    /// The items of [asset]; [editVersion] is the version of its renders (the hash of its edit).
    static func items(_ asset: AssetFacts, editVersion: String) -> [SourceItem] {
        asset.resources.compactMap { r in
            let role = role(r.type)
            guard role != .skipped else { return nil }
            let edited = role == .edited
            var name = r.filename
            if edited {
                let ownName = own(of: r.type).flatMap { t in asset.resources.first { $0.type == t }?.filename } ?? r.filename
                name = editedName(own: ownName, render: r)
            }
            let item = PhotoItem(
                key: key(localId: asset.localId, filename: r.filename, type: r.type), name: name, mime: mime(r.uti), takenMs: ms(asset.created),
                addedMs: ms(asset.added ?? asset.created), modifiedMs: edited ? ms(asset.modified) : 0,
                width: Int32(clamping: r.width > 0 ? r.width : asset.width), height: Int32(clamping: r.height > 0 ? r.height : asset.height),
                version: edited ? editVersion : originalVersion, privateFolder: asset.hidden
            )
            return SourceItem(item: item, localId: asset.localId, type: r.type, edited: edited)
        }
    }
}
