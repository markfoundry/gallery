import Foundation
import GalleryCore

struct FileStoreError: Error, Equatable {
    let errno: Int32
}

/**
 * The core's files (ledger, journal, state) and the app's choices, in one folder (docs/IOS_APP.md section 5). Each file is readable after the first unlock
 * (`completeUntilFirstUserAuthentication`, so a background run can read it while the iPhone is locked) and left out of the iPhone's own backups. Writes are
 * made durable with `F_FULLFSYNC` (`man fsync`: plain `fsync` does not ask the drive to flush). Names are flat: one with a slash is refused.
 */
final class ProtectedFileStore: FileStore {
    static let protection = FileProtectionType.completeUntilFirstUserAuthentication
    let folder: URL

    init(folder: URL) throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.protectionKey: Self.protection])
        self.folder = folder
        try Self.keepOutOfBackups(folder)
    }

    /// Application Support/cloud, the app's own and never shown in the Files app.
    static func standard() throws -> ProtectedFileStore {
        let base = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        return try ProtectedFileStore(folder: base.appendingPathComponent("cloud", isDirectory: true))
    }

    func read(_ name: String) throws -> [UInt8]? {
        let url = try path(name)
        do {
            return [UInt8](try Data(contentsOf: url))
        } catch CocoaError.fileReadNoSuchFile {
            return nil
        }
    }

    func append(_ name: String, _ bytes: [UInt8]) throws {
        let url = try path(name)
        try write(url, bytes, flags: O_WRONLY | O_APPEND | O_CREAT)
    }

    func replace(_ name: String, _ bytes: [UInt8]) throws {
        let url = try path(name)
        let beside = url.appendingPathExtension("new")
        try write(beside, bytes, flags: O_WRONLY | O_CREAT | O_TRUNC)
        guard rename(beside.path, url.path) == 0 else { throw FileStoreError(errno: errno) }
        try syncFolder()
        // A rename can reset the exclusion of the file it puts in place (NSURL.h): it is set again.
        try Self.keepOutOfBackups(url)
    }

    /// Deletes [name]; one that is not there is already deleted.
    func remove(_ name: String) throws {
        let url = try path(name)
        guard unlink(url.path) == 0 || errno == ENOENT else { throw FileStoreError(errno: errno) }
    }

    private func path(_ name: String) throws -> URL {
        guard !name.isEmpty, name != ".", name != "..", !name.contains("/"), !name.contains("\0") else { throw FileStoreError(errno: EINVAL) }
        return folder.appendingPathComponent(name, isDirectory: false)
    }

    private func write(_ url: URL, _ bytes: [UInt8], flags: Int32) throws {
        let fd = open(url.path, flags | O_CLOEXEC, 0o600)
        guard fd >= 0 else { throw FileStoreError(errno: errno) }
        defer { close(fd) }
        var done = 0
        while done < bytes.count {
            let n = bytes[done...].withUnsafeBytes { Darwin.write(fd, $0.baseAddress, $0.count) }
            if n < 0 {
                if errno == EINTR { continue }
                throw FileStoreError(errno: errno)
            }
            done += n
        }
        try Self.flush(fd)
        try FileManager.default.setAttributes([.protectionKey: Self.protection], ofItemAtPath: url.path)
        try Self.keepOutOfBackups(url)
    }

    private func syncFolder() throws {
        let fd = open(folder.path, O_RDONLY | O_CLOEXEC)
        guard fd >= 0 else { throw FileStoreError(errno: errno) }
        defer { close(fd) }
        try Self.flush(fd)
    }

    private static func flush(_ fd: Int32) throws {
        if fcntl(fd, F_FULLFSYNC) == 0 { return }
        guard fsync(fd) == 0 else { throw FileStoreError(errno: errno) }
    }

    private static func keepOutOfBackups(_ url: URL) throws {
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var u = url
        try u.setResourceValues(values)
    }
}
