import Foundation

/// The phone's own files (the app's adapter adds file protection and the backup exclusion, docs/IOS_APP.md section 5). Names are flat (`ledger.jsonl`).
public protocol FileStore: AnyObject {
    func read(_ name: String) throws -> [UInt8]?
    /// Adds [bytes] at the end and makes them durable before it returns. A kill during it may leave part of them.
    func append(_ name: String, _ bytes: [UInt8]) throws
    /// Puts [bytes] in place whole: written beside, made durable, renamed over, so a kill leaves the old file or the new one, never a mix.
    func replace(_ name: String, _ bytes: [UInt8]) throws
}

/// One object of a listing: its name under the prefix and its length.
public struct ListedObject: Equatable, Sendable {
    public let key: String
    public let size: Int64

    public init(key: String, size: Int64) {
        self.key = key
        self.size = size
    }
}

/// The bucket's S3 operations, with names under the destination's prefix (`o/<id>`, `t/<id>`, `x/<name>`, `k`, `repo.json`). Signing, retries and the error
/// classes of docs/CLOUD_BACKUP.md section 7 are the request layer's (W2): here a call either answers or throws.
public protocol Bucket: AnyObject {
    /// The object's bytes, nil when it is not there.
    func get(_ key: String) throws -> [UInt8]?
    /// The object's length, nil when it is not there.
    func head(_ key: String) throws -> Int64?
    /// A ranged `GET` of bytes [from] to [to], nil when it is not there.
    func rangedGet(_ key: String, from: Int64, to: Int64) throws -> RangedAnswer?
    /// [tag] is the keyed `x-amz-meta-gcb-m`, sent on `o/` objects only.
    func put(_ key: String, _ bytes: [UInt8], tag: String?) throws
    func list(_ prefix: String) throws -> [ListedObject]
    func createMultipart(_ key: String, tag: String?) throws -> String
    /// The part's ETag.
    func uploadPart(_ key: String, uploadId: String, number: Int, _ bytes: [UInt8]) throws -> String
    func complete(_ key: String, uploadId: String, etags: [String]) throws
    /// An upload the bucket no longer knows (`NoSuchUpload`, or any 4xx but 408 and 429: section 7) is gone and answers as done; only a busy or unreachable
    /// bucket throws, and the id is then kept for the next run.
    func abort(_ key: String, uploadId: String) throws
    /// The multipart uploads begun and not finished under [prefix], any phone's.
    func listUploads(_ prefix: String) throws -> [OpenUpload]
}

extension Bucket {
    /// A bucket that cannot list its open uploads answers none: an old upload of another phone is then left to the provider's own clean-up.
    public func listUploads(_ prefix: String) throws -> [OpenUpload] { [] }
}

public protocol Clock: AnyObject {
    func nowMs() -> Int64
}

/// One file of the photo library as the engine sees it (docs/IOS_APP.md section 3): the source key, the entry's fields that are known before the export, and
/// the `version` the planner compares (an original's never changes; an edited render's is the hash of its edit).
public struct PhotoItem: Equatable, Sendable {
    public let key: String
    public let name: String
    public let mime: String
    public let takenMs: Int64
    public let addedMs: Int64
    /// 0 for an original, the asset's modification time for an edited render.
    public let modifiedMs: Int64
    public let width: Int32
    public let height: Int32
    public let version: String
    /// The entry's `p`: shown blurred by the readers (on the iPhone, a hidden photo backed up because the user asked for hidden ones).
    public let privateFolder: Bool

    public init(
        key: String, name: String, mime: String, takenMs: Int64, addedMs: Int64, modifiedMs: Int64, width: Int32, height: Int32, version: String, privateFolder: Bool = false
    ) {
        self.key = key
        self.name = name
        self.mime = mime
        self.takenMs = takenMs
        self.addedMs = addedMs
        self.modifiedMs = modifiedMs
        self.width = width
        self.height = height
        self.version = version
        self.privateFolder = privateFolder
    }
}

/// An exported file, read from its start in pieces. Its length is the size (`PHAssetResource` has none before the export).
public protocol ExportedFile: AnyObject {
    var size: Int64 { get }
    /// Up to [max] bytes; empty at the end.
    func read(max: Int) throws -> [UInt8]
    /// Deletes the temporary export.
    func close()
}

public enum PhotoSourceError: Error, Equatable {
    /// An original that lives only in iCloud, with the network not allowed for the export (`PHPhotosErrorNetworkAccessRequired`).
    case notOnThisPhone
    /// Too little free space to export and seal it (docs/IOS_APP.md section 4.1): left for later, not failed. [needs] is the free space it needs, in bytes.
    case needsRoom(needs: Int64)
}

public protocol PhotoSource: AnyObject {
    func items() throws -> [PhotoItem]
    func export(_ item: PhotoItem) throws -> ExportedFile
    /// A small JPEG, nil when none can be made (a thumbnail never fails the file).
    func thumbnail(_ item: PhotoItem) -> [UInt8]?
}

/// A Stop the user (or the system's expiry of a background task) asks for; the engine looks at it between files and between parts.
public final class StopSignal: @unchecked Sendable {
    private let lock = NSLock()
    private var asked = false

    public init() {}

    public func request() { lock.withLock { asked = true } }

    public var requested: Bool { lock.withLock { asked } }
}
