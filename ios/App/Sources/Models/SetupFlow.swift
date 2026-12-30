import Foundation
import GalleryCore

/// The bucket calls setup and the check before a run make (`S3Client` has them; a fake in the tests).
protocol RepoAccess: AnyObject {
    /// The first [max] names under the folder, with their sizes.
    func firstNames(_ max: Int) throws -> [(key: String, size: Int64)]
    func getKeyObject() throws -> [UInt8]?
    func getMarker() throws -> [UInt8]?
    func put(_ name: String, _ bytes: [UInt8], tag: String?) throws
}

extension S3Client: RepoAccess {
    func firstNames(_ max: Int) throws -> [(key: String, size: Int64)] { try list("", maxKeys: max).objects.map { ($0.key, $0.size) } }
}

/**
 * Setting up this iPhone on a backup (sealed-bucket/spec/FORMAT.md section 6, docs/IOS_APP.md section 5). The form is checked on the iPhone, consent comes first (no
 * request before it), the folder is looked at, and the recovery code opens its key object: that is the only test of the code. Nothing is written to the bucket but
 * a marker that is missing or damaged, never one that says it is newer. **A new repository is not made from the iPhone** (an empty folder is answered with
 * words): the iPhone adds to the backup the other phone makes.
 */
enum SetupFlow {
    enum Look: Equatable {
        case existing, partial, empty, notOurs, newer
    }

    /// What is in the folder: a listing first (it tests the key and the bucket), then the marker, then the key object.
    static func look(_ repo: RepoAccess) throws -> Look {
        // A folder made in a provider's web page is still empty: Backblaze's zero-length `.bzEmpty`, the S3 and R2 consoles' object named for the folder itself.
        let names = try repo.firstNames(3).filter { !($0.key.isEmpty || ($0.key == ".bzEmpty" && $0.size == 0)) }
        if let marker = try repo.getMarker(), !marker.isEmpty {
            if CloudRepo.isNewer(marker) { return .newer }
            if CloudRepo.parseRepo(marker) != nil { return .existing }
        }
        if try repo.getKeyObject() != nil { return .partial }
        return names.isEmpty ? .empty : .notOurs
    }

    enum Opened: Equatable {
        case ok(master: [UInt8])
        case wrongCode
        case emptyKey
        /// A marker and no key object: no code can be checked here (the other phone writes `k` again at its next run).
        case keyMissing
    }

    /// The master key the code opens. A folder whose marker is missing or damaged gets one, read back once (a proxy that answers the old text is not an error).
    static func open(_ repo: RepoAccess, code: CloudCode, look: Look) throws -> Opened {
        guard let k = try repo.getKeyObject() else { return .keyMissing }
        guard let master = try? CloudRepo.unwrapMaster(code, k) else { return .wrongCode }
        guard CloudRepo.usable(master) else { return .emptyKey }
        if look == .partial { try writeMarker(repo, code) }
        return .ok(master: master)
    }

    private static func writeMarker(_ repo: RepoAccess, _ code: CloudCode) throws {
        try repo.put("repo.json", CloudRepo.repoJson(code), tag: nil)
        if try repo.getMarker() != CloudRepo.repoJson(code) { AppLog.info("SetupFlow: the marker read back is not what was written") }
    }

    enum RunCheck: Equatable {
        case ok, newer, different
    }

    /**
     * Before a run (sealed-bucket/spec/FORMAT.md section 6, step 7): a marker of a newer format is refused and left as it is; the key object must open to this iPhone's
     * master key; one that is gone is written again from it (nothing else can open the files without it) and read back; a marker that is missing, damaged or of
     * another check is written again once the key opens. Asked at every press, which costs two reads.
     *
     * A key object that is gone means the folder was wiped or replaced, so the ledger and the index describe objects that may not be there: [keyGone] runs
     * **before** `k` is written (`BucketBackupTarget.checkKeyObject`), so a kill between the two still leaves the check of the index against the bucket due.
     */
    static func beforeRun(_ repo: RepoAccess, code: CloudCode, master: [UInt8], keyGone: () throws -> Void) throws -> RunCheck {
        let marker = try repo.getMarker()
        if let marker, CloudRepo.isNewer(marker) { return .newer }
        if let k = try repo.getKeyObject() {
            guard let opened = try? CloudRepo.unwrapMaster(code, k), Bytes.constantTimeEqual(opened, master) else { return .different }
        } else {
            try keyGone()
            try repo.put("k", try CloudRepo.wrapMaster(code, master), tag: nil)
            guard let back = try repo.getKeyObject(), let opened = try? CloudRepo.unwrapMaster(code, back), Bytes.constantTimeEqual(opened, master) else { return .different }
        }
        if marker.flatMap(CloudRepo.parseRepo)?.isFor(code) != true { try writeMarker(repo, code) }
        return .ok
    }
}
