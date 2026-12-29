import Foundation

/// The free space for the app's files, nil when the system does not say.
protocol FreeSpace {
    func availableBytes() -> Int64?
}

/// `volumeAvailableCapacityForImportantUsage` (`NSURL.h`): the space the system would free for a task the user asked for.
struct VolumeFreeSpace: FreeSpace {
    let url: URL

    func availableBytes() -> Int64? { try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage }
}

/**
 * The room rule of docs/IOS_APP.md section 4.1: a file needs about twice its size (the export and its sealed copy) plus 64 MiB. The size is known only after
 * the export (`PHAssetResource` has none), so the rule is asked twice: 64 MiB free before the export, and its size plus 64 MiB still free after it, which is the
 * same as twice its size plus 64 MiB before. Unknown free space does not stop a file: a write that finds the disk full is "needs room" too.
 */
enum RoomRule {
    static let margin: Int64 = 64 << 20

    static func canStart(available: Int64?) -> Bool { available.map { $0 >= margin } ?? true }

    static func fitsAfterExport(size: Int64, available: Int64?) -> Bool { available.map { $0 >= size + margin } ?? true }

    /// The free space a file of [size] needs before its export.
    static func needed(size: Int64) -> Int64 { 2 * size + margin }
}
