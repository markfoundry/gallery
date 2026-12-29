import Foundation
import GalleryCore

/**
 * What the app remembers that is not a secret (the Android `cloud.json` and the backup page's switches): where the backup goes, the consent the user gave for
 * that host and bucket, the rules, and how the last run ended. Kept in the file store (left out of the iPhone's own backups: the folder name is private).
 */
struct Choices: Codable, Equatable {
    /// 1 Dec 2026, a placeholder until the owner types the day the other phone took over (O9).
    static let defaultDateRuleMs: Int64 = 1_796_083_200_000

    var host = ""
    var region = ""
    var bucket = ""
    var prefix = ""
    var consentHost = ""
    var consentBucket = ""
    var dateRuleOn = true
    var dateRuleMs = Choices.defaultDateRuleMs
    var wifiOnly = true
    var chargingOnly = true
    var keepScreenOn = false
    var iCloudOriginals = false
    var includeHidden = false
    var reminderOn = false
    var lastRun: LastRun?

    var configured: Bool { !host.isEmpty && !bucket.isEmpty && !region.isEmpty }

    /// The user allowed exactly this host and bucket: a request to anything else is refused.
    var allowed: Bool { configured && consentHost == host && consentBucket == bucket }

    var address: BucketAddress? { configured ? BucketAddress(host: host, bucket: bucket, prefix: prefix, region: region) : nil }

    var dateRule: Int64? { dateRuleOn ? dateRuleMs : nil }

    mutating func use(_ a: BucketAddress) {
        (host, region, bucket, prefix) = (a.host, a.region, a.bucket, a.prefix)
        (consentHost, consentBucket) = (a.host, a.bucket)
    }

    /// Forgets the destination and how its last run went; the rules stay for the next one.
    mutating func forgetDestination() {
        (host, region, bucket, prefix, consentHost, consentBucket) = ("", "", "", "", "", "")
        lastRun = nil
    }

    /// A run's counts, kept so the page can say them after the app was closed.
    struct LastRun: Codable, Equatable {
        var atMs: Int64
        var uploaded = 0, alreadyThere = 0, unchanged = 0, skippedByDate = 0, notOnThisPhone = 0, needsRoom = 0, tooBig = 0, failed = 0, lost = 0, damaged = 0
        var needsRoomLargest: Int64 = 0
        var stopped = false
        var ended: String?
        var hiddenLeftOut = 0

        init(_ r: RunResult, atMs: Int64, hiddenLeftOut: Int) {
            self.atMs = atMs
            (uploaded, alreadyThere, unchanged, skippedByDate, notOnThisPhone) = (r.uploaded, r.alreadyThere, r.unchanged, r.skippedByDate, r.notOnThisPhone)
            (needsRoom, needsRoomLargest, tooBig, failed, lost, damaged) = (r.needsRoom, r.needsRoomLargest, r.tooBig, r.failed, r.lost, r.damaged)
            stopped = r.stopped
            ended = r.ended?.rawValue
            self.hiddenLeftOut = hiddenLeftOut
        }

        var result: RunResult {
            var r = RunResult()
            (r.uploaded, r.alreadyThere, r.unchanged, r.skippedByDate, r.notOnThisPhone) = (uploaded, alreadyThere, unchanged, skippedByDate, notOnThisPhone)
            (r.needsRoom, r.needsRoomLargest, r.tooBig, r.failed, r.lost, r.damaged) = (needsRoom, needsRoomLargest, tooBig, failed, lost, damaged)
            r.stopped = stopped
            r.ended = ended.flatMap(CloudWhy.init(rawValue:))
            return r
        }
    }
}

/// `choices.json` in the file store. One that cannot be read is taken as nothing chosen: setup asks again, and nothing secret is lost (that is in the Keychain).
final class ChoicesStore {
    static let name = "choices.json"
    private let store: FileStore

    init(store: FileStore) { self.store = store }

    func load() -> Choices {
        guard let bytes = try? store.read(Self.name), let c = try? JSONDecoder().decode(Choices.self, from: Data(bytes)) else { return Choices() }
        return c
    }

    func save(_ c: Choices) throws {
        try store.replace(Self.name, [UInt8](try JSONEncoder().encode(c)))
    }
}
