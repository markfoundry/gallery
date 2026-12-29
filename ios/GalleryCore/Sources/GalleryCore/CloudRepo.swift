/// The repository's own objects: `repo.json`, the key object `k` and the code's check (docs/CLOUD_BACKUP.md sections 2 and 6, `CloudRepo` in `CloudEntry.kt`).
public enum CloudRepo {
    public static func newMaster() throws -> [UInt8] { try Crypto.random(32) }

    /// 32 zero bytes are what a wiped key looks like: such a key is never used, kept or written.
    public static func usable(_ master: [UInt8]) -> Bool { master.count == 32 && master.contains { $0 != 0 } }

    /// `HMAC(HKDF(code, "gcb1", "gcb1/check"), "gcb1 key check")`, base64url: informational, never a gate.
    public static func check(_ code: CloudCode) -> String {
        var key = Crypto.hkdf(ikm: code.raw, salt: Bytes.utf8("gcb1"), info: Bytes.utf8("gcb1/check"))
        defer { Bytes.wipe(&key) }
        return Bytes.base64url(Crypto.hmac(key, Bytes.utf8("gcb1 key check")))
    }

    /// The marker for [code]. A new repository is still made with version 1; 2 is written only by the rules of docs/CLOUD_DELETE.md section 4.
    public static func repoJson(_ code: CloudCode, version: Int32 = Int32(CloudFormat.version)) -> [UInt8] {
        Bytes.utf8(JsonWriter.object([("gcb", "\(version)"), ("check", JsonWriter.string(check(code)))]))
    }

    /// What `repo.json` says: its version (a number past 32 bits is the largest version, never damage) and its check when it has one.
    public struct Repo: Equatable {
        public let version: Int32
        public let check: String?

        /// "This is our repository": a version from 1 to [max] and [code]'s check. The default is the version 1 rule; a reader of format 2 passes
        /// `CloudFormat.markerMax` (docs/CLOUD_DELETE.md section 4).
        public func isFor(_ code: CloudCode, upTo max: Int32 = Int32(CloudFormat.version)) -> Bool { version >= 1 && version <= max && check == CloudRepo.check(code) }
    }

    /// Nil when it is not strict JSON (strict UTF-8, no byte order mark) holding an object with an integer `gcb`: damage, not a newer format.
    public static func parseRepo(_ bytes: [UInt8]) -> Repo? {
        guard let text = Utf8.strict(bytes), let o = StrictJson.object(text) else { return nil }
        let version: Int32
        switch o["gcb"] {
        case .integer(let g)?:
            if g > Int64(Int32.max) { version = .max } else if g < Int64(Int32.min) { return nil } else { version = Int32(g) }
        case .bigInteger(negative: false)?: version = .max
        default: return nil
        }
        if case .string(let c)? = o["check"] { return Repo(version: version, check: c) }
        return Repo(version: version, check: nil)
    }

    /**
     * The version a marker's bytes **say**, or nil when they say none: first as strict JSON, and when that fails by looking for the field itself, as the
     * Kotlin reader's pattern `["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})` does (ASCII white space and digits, over text decoded leniently), so a marker of a
     * newer format that this reader cannot parse is still seen as newer.
     */
    public static func markerVersion(_ bytes: [UInt8]) -> Int32? {
        if let repo = parseRepo(bytes) { return repo.version }
        let s = Array(String(decoding: bytes, as: UTF8.self).unicodeScalars)
        for start in s.indices {
            if let digits = gcbField(s, start) {
                let value = digits.drop { $0 == "0" }
                if value.count > 10 { return .max }
                let n = value.reduce(Int64(0)) { $0 * 10 + Int64($1.value - 48) }
                return n > Int64(Int32.max) ? .max : Int32(n)
            }
        }
        return nil
    }

    /// The digits of the pattern when it matches at [i]. Each part's characters differ from the next part's, so a greedy walk finds what the pattern finds.
    private static func gcbField(_ s: [Unicode.Scalar], _ start: Int) -> [Unicode.Scalar]? {
        let quotes: Set<Unicode.Scalar> = ["\"", "'"]
        let space: Set<Unicode.Scalar> = [" ", "\t", "\n", "\u{0B}", "\u{0C}", "\r"]
        var i = start
        func take(_ set: Set<Unicode.Scalar>) -> Bool {
            guard i < s.count, set.contains(s[i]) else { return false }
            i += 1
            return true
        }
        guard take(quotes), take(["g"]), take(["c"]), take(["b"]), take(quotes) else { return nil }
        while take(space) {}
        guard take([":", "="]) else { return nil }
        _ = take([">"])
        while take(space) {}
        _ = take(quotes)
        _ = take(["+"])
        var digits: [Unicode.Scalar] = []
        while digits.count < 64, i < s.count, ("0"..."9").contains(s[i]) {
            digits.append(s[i])
            i += 1
        }
        return digits.isEmpty ? nil : digits
    }

    /// A marker that says a version above [max], however it is spelled, is refused and never written over. The default is the version 1 rule; a reader of
    /// format 2 passes `CloudFormat.markerMax`, so it accepts 2 and refuses 3 and above.
    public static func isNewer(_ bytes: [UInt8], than max: Int32 = Int32(CloudFormat.version)) -> Bool { (markerVersion(bytes) ?? 0) > max }

    /**
     * What a writer of format 2 puts in place of [marker] before a run, nil when it leaves it as it is (docs/CLOUD_DELETE.md section 4). A marker above 2 is
     * refused and never written over. **A marker is never lowered**: one that is missing, damaged, of another check or below [seen] (the highest version this
     * device has seen for the repository: its saved format, and 2 once the index held a `v` 2 line) is written again at the highest of [seen], the version its
     * text says and 1.
     */
    public static func markerToWrite(_ marker: [UInt8]?, code: CloudCode, seen: Int32) -> [UInt8]? {
        if let marker, isNewer(marker, than: CloudFormat.markerMax) { return nil }
        let version = min(CloudFormat.markerMax, max(Int32(CloudFormat.version), seen, marker.flatMap(markerVersion) ?? 0))
        if let repo = marker.flatMap(parseRepo), repo.isFor(code, upTo: CloudFormat.markerMax), repo.version >= version { return nil }
        return repoJson(code, version: version)
    }

    /// The key object: [master] wrapped by a key made from [code], plaintext `0x01 || M`.
    public static func wrapMaster(_ code: CloudCode, _ master: [UInt8]) throws -> [UInt8] {
        try CloudSeal.seal(code.raw, kind: CloudFormat.kindKey, id: CloudFormat.noId, plain: [CloudFormat.version] + master)
    }

    /// The master key; throws for a wrong code, a changed object, or a plaintext that is not exactly 33 bytes starting with 1.
    public static func unwrapMaster(_ code: CloudCode, _ keyObject: [UInt8]) throws -> [UInt8] {
        var plain = try CloudSeal.open(code.raw, kind: CloudFormat.kindKey, id: CloudFormat.noId, bytes: keyObject)
        defer { Bytes.wipe(&plain) }
        guard plain.count == 33, plain[0] == CloudFormat.version else { throw CloudCryptoError("the key object is not one of ours") }
        return Array(plain[1...])
    }
}
