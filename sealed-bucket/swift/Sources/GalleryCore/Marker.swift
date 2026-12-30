/// `repo.json` to a reader and a writer of format 2 (spec/CLOUD_DELETE.md section 4, `vectors/lines2/markers.json`).
public enum Marker: Equatable, Sendable {
    /// 1 or 2 as a JSON integer of strict JSON; for 2, its raise time `r`, nil when missing or not an integer of 0 or more ("just raised").
    case accepted(version: Int32, raisedAt: Int64?, check: String?)
    /// Above 2, in any spelling: refused, never written over.
    case newer
    /// Anything else: a warning to a reader, never a refusal. [says] is the version its text says (1 or 2), which a repair counts.
    case damaged(says: Int32?)

    public init(_ bytes: [UInt8]) {
        if let text = Utf8.strict(bytes), let o = StrictJson.object(text) {
            switch o["gcb"] {
            case .integer(let g)? where g > Int64(CloudFormat.markerMax):
                self = .newer
                return
            case .bigInteger(negative: false)?:
                self = .newer
                return
            case .integer(let g)? where g >= 1:
                let raised: Int64? = if g == 2, case .integer(let r)? = o["r"], r >= 0 { r } else { nil }
                let check: String? = if case .string(let c)? = o["check"] { c } else { nil }
                self = .accepted(version: Int32(g), raisedAt: raised, check: check)
                return
            case .integer?, .bigInteger(negative: true)?:
                self = .damaged(says: nil)
                return
            default: break
            }
        }
        let said = CloudRepo.says(bytes)
        if let said, said > CloudFormat.markerMax {
            self = .newer
        } else {
            self = .damaged(says: said.flatMap { (1...CloudFormat.markerMax).contains($0) ? $0 : nil })
        }
    }

    /**
     * The version a repair writes, never lower than anything this device has seen: what the marker says, the format saved in `cloud-state.json`, and 2 when the
     * index read in the same run [raises] it (a line whose `v` is an integer of 2 or more).
     */
    public static func repairVersion(says: Int32?, saved: Int32?, raises: Bool) -> Int32 {
        min(CloudFormat.markerMax, max(Int32(CloudFormat.version), says ?? 1, saved ?? 1, raises ? 2 : 1))
    }

    /**
     * What a writer of format 2 puts in place of [marker] (nil: missing) once it has read the index in this run, nil when it leaves it as it is. Above 2 is never
     * written over. Ours at the version a repair would write, with an `r` when it is 2, stays; anything else is written at [repairVersion], a 2 with `r` =
     * [writerClockMs], the bucket clock: with none seen yet a 2 is written without `r` ("just raised"), and a 2 of ours missing its `r` waits for one. **A marker
     * is never lowered.** A raise before the first tombstone also needs its read-back gate, which is the removal's (not built here).
     */
    public static func toWrite(_ marker: [UInt8]?, code: CloudCode, saved: Int32, raises: Bool, writerClockMs: Int64?) -> [UInt8]? {
        let read = marker.map(Marker.init)
        let says: Int32?
        switch read {
        case .newer?: return nil
        case .accepted(let v, let r, let check)?:
            if check == CloudRepo.check(code), v >= repairVersion(says: v, saved: saved, raises: raises), v == 1 || r != nil || writerClockMs == nil { return nil }
            says = v
        case .damaged(let s)?: says = s
        case nil: says = nil
        }
        let version = repairVersion(says: says, saved: saved, raises: raises)
        return CloudRepo.repoJson(code, version: version, raisedAt: version == 2 ? writerClockMs : nil)
    }
}

/// What a run needs to repair `repo.json` after its index read (spec/CLOUD_DELETE.md section 4): the marker as the caller found it before the run (nil:
/// missing), the recovery code its check is made from, and the writer clock (the bucket clock, section 2.1; nil until a response carried a valid `Date`).
public struct MarkerRepair {
    public let found: [UInt8]?
    public let code: CloudCode
    public let writerClock: () -> Int64?

    public init(found: [UInt8]?, code: CloudCode, writerClock: @escaping () -> Int64?) {
        self.found = found
        self.code = code
        self.writerClock = writerClock
    }
}
