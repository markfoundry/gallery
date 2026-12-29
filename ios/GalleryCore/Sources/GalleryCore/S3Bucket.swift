/**
 * The engine's [Bucket] over the [S3Client]. What ends a run comes out as [CloudFailure] or [Stopped] (`CloudErrors.classify`), and **three requests in a row that
 * kept failing** end it as "could not reach the bucket" (docs/CLOUD_BACKUP.md section 7); anything else is this one call's failure.
 */
public final class S3Bucket: Bucket {
    public static let unreachableAfter = 3
    public let client: S3Client

    public init(client: S3Client) { self.client = client }

    private func guarded<T>(_ body: () throws -> T) throws -> T {
        do {
            return try body()
        } catch {
            if let end = CloudErrors.endsTheRun(error) { throw end }
            if CloudErrors.isTransient(error), client.failedInARow >= Self.unreachableAfter { throw CloudFailure(.noConnection) }
            throw error
        }
    }

    public func get(_ key: String) throws -> [UInt8]? { try guarded { try client.get(key) } }

    public func head(_ key: String) throws -> Int64? { try guarded { try client.head(key)?.length } }

    public func rangedGet(_ key: String, from: Int64, to: Int64) throws -> RangedAnswer? {
        try guarded { try client.getRanged(key, from: from, to: to).flatMap { $0.status == 404 ? nil : $0 } }
    }

    public func put(_ key: String, _ bytes: [UInt8], tag: String?) throws { try guarded { try client.put(key, bytes, tag: tag) } }

    public func list(_ prefix: String) throws -> [ListedObject] { try guarded { try client.listAll(prefix).map { ListedObject(key: $0.key, size: $0.size) } } }

    public func createMultipart(_ key: String, tag: String?) throws -> String { try guarded { try client.createUpload(key, tag: tag) } }

    public func uploadPart(_ key: String, uploadId: String, number: Int, _ bytes: [UInt8]) throws -> String {
        try guarded { try client.uploadPart(key, uploadId: uploadId, number: number, bytes) }
    }

    public func complete(_ key: String, uploadId: String, etags: [String]) throws { try guarded { try client.complete(key, uploadId: uploadId, etags: etags) } }

    /// A refusal (4xx but 408 and 429: the id is gone, or this key may not abort) is done: the key was shown to work by the requests before it.
    public func abort(_ key: String, uploadId: String) throws {
        try guarded {
            do { try client.abort(key, uploadId: uploadId) } catch let e as S3Error where e.refused {}
        }
    }

    /// A key that may not list unfinished uploads is no reason to stop (`BucketBackupTarget.abortStale`): an old upload of another phone is left for later.
    public func listUploads(_ prefix: String) throws -> [OpenUpload] {
        try guarded {
            do { return try client.listUploads(prefix) } catch let e as S3Error where e.refused { return [] }
        }
    }
}
