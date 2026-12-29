import Foundation
import GalleryCore

/// A step that ended in words for the page.
struct Problem: Error, Equatable {
    let title: String
    let body: String

    init(_ title: String, _ body: String) {
        self.title = title
        self.body = body
    }

    init(_ w: (title: String, body: String)) { self.init(w.title, w.body) }

    /// Setup found the key and code of another place saved: it offers to forget them.
    static let anotherBucket = Problem(Words.Setup.anotherBucketTitle, Words.Setup.anotherBucketBody)

    /// What a request's failure says: the destination's own words, or "could not reach the bucket".
    static func of(_ error: Error) -> Problem {
        if let p = error as? Problem { return p }
        if let f = CloudErrors.classify(error) as? CloudFailure { return Problem(Words.ended(f.why)) }
        return Problem(Words.ended(.noConnection))
    }
}

/// How setup on a folder ended. The master key stays inside the service.
enum Adopted: Equatable {
    case ok, wrongCode, emptyKey, keyMissing
}

/// What became of the uploads this iPhone had begun and not finished when it stopped using the bucket.
enum Forgotten: Equatable {
    case noneOpen
    case cancelled(Int)
    /// The bucket could not be reached (or the place is no longer known): they stay there until the other phone clears them.
    case remain(Int)
}

/// What the screens ask of the backup, so their models are tested over a fake. Every call blocks: the models call it off the main thread.
protocol BackupWork: AnyObject, Sendable {
    func choices() -> Choices
    func save(_ choices: Choices) throws
    /// The place the saved key is for, nil when none is saved.
    func savedTarget() -> String?
    func look(_ form: CloudForm.Checked, stop: StopSignal) throws -> SetupFlow.Look
    /// Opens the folder with [code] and, when it opens, keeps the key, the code, the place and what to back up on this iPhone.
    func adopt(_ form: CloudForm.Checked, code: CloudCode, look: SetupFlow.Look, rule: Choices.DateRule, stop: StopSignal) throws -> Adopted
    func run(stop: StopSignal) -> Result<Choices.LastRun, Problem>
    /// The recovery code's text, for "Show the recovery code" (after the device's own check).
    func recoveryCode() -> String?
    func forget() throws -> Forgotten
}

/**
 * The app's pieces put together (docs/IOS_APP.md section 1): the file store, the Keychain, the photo library and the bucket over the URLSession transport, and the
 * core's engine. It holds no rule of its own beyond the order things are kept and forgotten in.
 */
final class BackupService: BackupWork, @unchecked Sendable {
    static let journal = "cloud-index.journal"
    static let state = "cloud-state.json"
    private let files: ProtectedFileStore
    private let keychain: KeychainStore
    private let choicesStore: ChoicesStore
    private let library: PhotoLibrary
    private let exports: URL
    private let network: NetworkWatch
    private let clock: Clock
    private let transports: TransportMaker
    private let lock = NSLock()

    /// Makes the transport of one setup step or run: the URLSession one in the app, a bucket in memory in the tests.
    typealias TransportMaker = (_ host: String, _ bucket: String, _ wifiOnly: Bool, _ stop: StopSignal) -> Transport

    init(files: ProtectedFileStore, keychain: KeychainStore, library: PhotoLibrary, exports: URL, network: NetworkWatch, clock: Clock = SystemClock(),
         transports: @escaping TransportMaker = { URLSessionTransport(host: $0, bucket: $1, wifiOnly: $2, stop: $3) }) {
        self.files = files
        self.transports = transports
        self.keychain = keychain
        self.library = library
        self.exports = exports
        self.network = network
        self.clock = clock
        choicesStore = ChoicesStore(store: files)
    }

    static func standard(network: NetworkWatch) throws -> BackupService {
        BackupService(files: try .standard(), keychain: KeychainStore(), library: SystemPhotoLibrary(),
                      exports: FileManager.default.temporaryDirectory.appendingPathComponent("exports", isDirectory: true), network: network)
    }

    func choices() -> Choices { lock.withLock { choicesStore.load() } }

    func save(_ c: Choices) throws { try lock.withLock { try choicesStore.save(c) } }

    func savedTarget() -> String? { (try? keychain.load())?.target }

    /// [consent] is asked before every request: for a run, the user allowed exactly this host and bucket and has not withdrawn it; for a setup, the consent sheet
    /// was accepted to get there (nothing is kept until the setup ends).
    private func client(_ a: BucketAddress, keyId: String, appKey: String, wifiOnly: Bool, stop: StopSignal, maxTries: Int = 5, consent: @escaping () -> Bool)
        -> (S3Client, Transport)
    {
        let transport = transports(a.host, a.bucket, wifiOnly, stop)
        let credentials = BucketCredentials(keyId: keyId, appKey: appKey)
        return (S3Client(address: a, access: { credentials }, transport: transport, clock: clock, consent: consent, stop: stop, maxTries: maxTries), transport)
    }

    private func runConsent(_ a: BucketAddress) -> () -> Bool {
        { [weak self] in
            guard let c = self?.choices() else { return false }
            return c.allowed && c.address == a
        }
    }

    private static func close(_ t: Transport) { (t as? URLSessionTransport)?.close() }

    /// Setup's few small requests go over any network: "Only on Wi-Fi" is a rule of backups, and its switch is on a page reached only after setup.
    func look(_ form: CloudForm.Checked, stop: StopSignal) throws -> SetupFlow.Look {
        if let saved = savedTarget(), saved != form.address.targetId { throw Problem.anotherBucket }
        let (s3, transport) = client(form.address, keyId: form.keyId, appKey: form.appKey, wifiOnly: false, stop: stop) { true }
        defer { Self.close(transport) }
        do { return try SetupFlow.look(s3) } catch { throw Problem.of(error) }
    }

    func adopt(_ form: CloudForm.Checked, code: CloudCode, look: SetupFlow.Look, rule: Choices.DateRule, stop: StopSignal) throws -> Adopted {
        let (s3, transport) = client(form.address, keyId: form.keyId, appKey: form.appKey, wifiOnly: false, stop: stop) { true }
        defer { Self.close(transport) }
        let opened: SetupFlow.Opened
        do { opened = try SetupFlow.open(s3, code: code, look: look) } catch { throw Problem.of(error) }
        switch opened {
        case .wrongCode: return .wrongCode
        case .emptyKey: return .emptyKey
        case .keyMissing: return .keyMissing
        case let .ok(master):
            if stop.requested { throw Stopped() }
            do { try keep(form, code: code, master: master, rule: rule) } catch { throw Problem(Words.Setup.couldNotKeep, Words.Setup.couldNotKeepBody) }
            return .ok
        }
    }

    /// The end of setup (docs/CLOUD_BACKUP.md section 8): the ledger's rows of the place go when the key is not the one this iPhone held, the secrets are kept,
    /// then the journal and state of another key go, then the choices, with what to back up, in one write.
    private func keep(_ form: CloudForm.Checked, code: CloudCode, master: [UInt8], rule: Choices.DateRule) throws {
        let target = form.address.targetId
        let held = try? keychain.load()
        let sameKey = held.map { $0.target == target && Bytes.constantTimeEqual($0.master, master) } ?? false
        if !sameKey { try Ledger(store: files).clear(target) }
        try keychain.save(CloudSecrets(keyId: form.keyId, appKey: form.appKey, code: code.raw, master: master, target: target))
        if !sameKey {
            try files.remove(Self.journal)
            try files.remove(Self.state)
        }
        var c = choices()
        c.use(form.address)
        c.dateRule = rule
        c.lastRun = nil
        try save(c)
    }

    func run(stop: StopSignal) -> Result<Choices.LastRun, Problem> {
        let c = choices()
        guard let address = c.address, c.allowed else { return .failure(Problem(Words.ended(.notAllowed))) }
        guard c.dateRule != nil else { return .failure(Problem(Words.DateRule.notChosen)) }
        guard let s = try? keychain.load(), s.target == address.targetId, CloudRepo.usable(s.master) else { return .failure(Problem(Words.savedKeyUnusable)) }
        let (s3, transport) = client(address, keyId: s.keyId, appKey: s.appKey, wifiOnly: c.wifiOnly, stop: stop, consent: runConsent(address))
        defer { Self.close(transport) }
        let code = CloudCode(raw: s.code)
        defer { code.wipe() }
        let keys = CloudKeys(master: s.master)
        defer { keys.wipe() }
        // The engine's own stamp for this place: the state the wiped folder resets is the one the engine then reads.
        let stamp = keys.stamp(targetId: address.targetId)
        do {
            // The engine is made after this check and reads the state then, so a check made due here is run by this very run.
            switch try SetupFlow.beforeRun(s3, code: code, master: s.master, keyGone: { [files] in try CloudState(store: files, stamp: stamp).folderWiped() }) {
            case .ok: break
            case .newer: return .failure(Problem(Words.newerFormat))
            case .different: return .failure(Problem(Words.differentBackup))
            }
            let network = network
            let source = try PhotoKitSource(library: library, room: VolumeFreeSpace(url: exports), notes: RoomNotes(store: files), folder: exports,
                                            choices: .init(includeHidden: c.includeHidden, iCloudOriginals: c.iCloudOriginals)) { network.isUnmetered }
            let engine = try BackupEngine(keys: keys, bucket: S3Bucket(client: s3), source: source, store: files, clock: clock, stop: stop, host: address.host,
                                          bucketName: address.bucket, prefix: address.prefix, dateRuleMs: c.dateRuleMs)
            let result = try engine.run()
            return .success(remember(Choices.LastRun(result, atMs: clock.nowMs(), hiddenLeftOut: source.hiddenLeftOut, burstLeftOut: source.burstLeftOut)))
        } catch is Stopped {
            var r = RunResult()
            r.stopped = true
            return .success(remember(Choices.LastRun(r, atMs: clock.nowMs(), hiddenLeftOut: 0)))
        } catch {
            AppLog.info("BackupService.run: the run ended on an error")
            return .failure(Problem.of(error))
        }
    }

    /// The page says how the last run ended after the app was closed.
    private func remember(_ last: Choices.LastRun) -> Choices.LastRun {
        var now = choices()
        now.lastRun = last
        try? save(now)
        return last
    }

    func recoveryCode() -> String? {
        guard let s = try? keychain.load() else { return nil }
        let code = CloudCode(raw: s.code)
        defer { code.wipe() }
        return code.text
    }

    /**
     * Stop using (docs/CLOUD_BACKUP.md section 8). First, while the key and the state are still here, the uploads this iPhone began and did not finish are
     * cancelled in the bucket (one try each; one already gone is done; one this key may not cancel stays and the next is tried; the first unreachable answer
     * stops the tries, so a dead network does not hold the page). Then the ledger's rows go, so an iPhone with no room forgets nothing; then the journal, the
     * state, the room notes, the Keychain item and the choices of the place.
     */
    func forget() throws -> Forgotten {
        let c = choices()
        let secrets = try? keychain.load()
        let outcome = secrets.map { cancelOpenUploads($0, c) } ?? .noneOpen
        if let target = secrets?.target ?? c.address?.targetId { try Ledger(store: files).clear(target) }
        try files.remove(Self.journal)
        try files.remove(Self.state)
        try files.remove(RoomNotes.name)
        try keychain.delete()
        var now = c
        now.forgetDestination()
        try save(now)
        return outcome
    }

    private func cancelOpenUploads(_ s: CloudSecrets, _ c: Choices) -> Forgotten {
        let keys = CloudKeys(master: s.master)
        defer { keys.wipe() }
        guard let state = try? CloudState(store: files, stamp: keys.stamp(targetId: s.target)) else { return .noneOpen }
        let open = state.openUploads
        if open.isEmpty { return .noneOpen }
        guard let address = c.address, c.allowed, address.targetId == s.target else { return .remain(open.count) }
        // A few small requests, as in setup: "Only on Wi-Fi" is a rule of backups, and on mobile data alone it would leave every upload billed.
        let (s3, transport) = client(address, keyId: s.keyId, appKey: s.appKey, wifiOnly: false, stop: StopSignal(), maxTries: 1, consent: runConsent(address))
        defer { Self.close(transport) }
        var cancelled = 0
        for u in open {
            do {
                try s3.abort(u.key, uploadId: u.uploadId)
                cancelled += 1
            } catch let e as S3Error where e.refused {
                continue
            } catch {
                break
            }
        }
        return cancelled == open.count ? .cancelled(cancelled) : .remain(open.count - cancelled)
    }
}
