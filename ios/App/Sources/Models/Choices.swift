import Foundation
import GalleryCore

/**
 * What the app remembers that is not a secret (the Android `cloud.json` and the backup page's switches): where the backup goes, the consent the user gave for
 * that host and bucket, the rules, and how the last run ended. Kept in the file store (left out of the iPhone's own backups: the folder name is private).
 *
 * **Read field by field**: a field the file lacks (one added by a later version, or one this version dropped) takes its default and every other field is kept,
 * so an update never forgets the destination, the consent or a rule.
 */
struct Choices: Codable, Equatable {
    /// What to back up (O9). Nil until the user chose: setup asks, and a run waits for the answer. There is no default date.
    enum DateRule: Codable, Equatable {
        case everything
        /// Items added from the start of that day (the iPhone's own calendar) on; older ones are left out.
        case addedFrom(Int64)
    }

    var host = ""
    var region = ""
    var bucket = ""
    var prefix = ""
    var consentHost = ""
    var consentBucket = ""
    var dateRule: DateRule?
    var wifiOnly = true
    var chargingOnly = true
    var keepScreenOn = false
    var iCloudOriginals = false
    var includeHidden = false
    var reminderOn = false
    var lastRun: LastRun?

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = Choices()
        func v<T: Decodable>(_ key: CodingKeys, _ fallback: T) -> T { (try? c.decodeIfPresent(T.self, forKey: key)) ?? fallback }
        host = v(.host, d.host)
        region = v(.region, d.region)
        bucket = v(.bucket, d.bucket)
        prefix = v(.prefix, d.prefix)
        consentHost = v(.consentHost, d.consentHost)
        consentBucket = v(.consentBucket, d.consentBucket)
        dateRule = try? c.decodeIfPresent(DateRule.self, forKey: .dateRule)
        wifiOnly = v(.wifiOnly, d.wifiOnly)
        chargingOnly = v(.chargingOnly, d.chargingOnly)
        keepScreenOn = v(.keepScreenOn, d.keepScreenOn)
        iCloudOriginals = v(.iCloudOriginals, d.iCloudOriginals)
        includeHidden = v(.includeHidden, d.includeHidden)
        reminderOn = v(.reminderOn, d.reminderOn)
        lastRun = try? c.decodeIfPresent(LastRun.self, forKey: .lastRun)
    }

    var configured: Bool { !host.isEmpty && !bucket.isEmpty && !region.isEmpty }

    /// The user allowed exactly this host and bucket: a request to anything else is refused.
    var allowed: Bool { configured && consentHost == host && consentBucket == bucket }

    var address: BucketAddress? { configured ? BucketAddress(host: host, bucket: bucket, prefix: prefix, region: region) : nil }

    /// The engine's date rule: nil backs up everything.
    var dateRuleMs: Int64? {
        if case let .addedFrom(ms) = dateRule { return ms }
        return nil
    }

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
        var burstLeftOut = 0

        init(_ r: RunResult, atMs: Int64, hiddenLeftOut: Int, burstLeftOut: Int = 0) {
            self.atMs = atMs
            (uploaded, alreadyThere, unchanged, skippedByDate, notOnThisPhone) = (r.uploaded, r.alreadyThere, r.unchanged, r.skippedByDate, r.notOnThisPhone)
            (needsRoom, needsRoomLargest, tooBig, failed, lost, damaged) = (r.needsRoom, r.needsRoomLargest, r.tooBig, r.failed, r.lost, r.damaged)
            stopped = r.stopped
            ended = r.ended?.rawValue
            self.hiddenLeftOut = hiddenLeftOut
            self.burstLeftOut = burstLeftOut
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            func v<T: Decodable>(_ key: CodingKeys, _ fallback: T) -> T { (try? c.decodeIfPresent(T.self, forKey: key)) ?? fallback }
            atMs = v(.atMs, 0)
            (uploaded, alreadyThere, unchanged, skippedByDate, notOnThisPhone) = (v(.uploaded, 0), v(.alreadyThere, 0), v(.unchanged, 0), v(.skippedByDate, 0), v(.notOnThisPhone, 0))
            (needsRoom, tooBig, failed, lost, damaged) = (v(.needsRoom, 0), v(.tooBig, 0), v(.failed, 0), v(.lost, 0), v(.damaged, 0))
            needsRoomLargest = v(.needsRoomLargest, 0)
            stopped = v(.stopped, false)
            ended = try? c.decodeIfPresent(String.self, forKey: .ended)
            hiddenLeftOut = v(.hiddenLeftOut, 0)
            burstLeftOut = v(.burstLeftOut, 0)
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

/// `choices.json` in the file store. One that cannot be read at all is taken as nothing chosen: setup asks again, and nothing secret is lost (that is in the
/// Keychain).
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
