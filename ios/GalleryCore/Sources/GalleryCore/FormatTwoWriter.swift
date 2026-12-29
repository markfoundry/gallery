/**
 * What a writer of format 2 writes for one id over a fresh view (docs/CLOUD_DELETE.md section 3.7, `vectors/lines2/writes.json`). Every time is by the writer
 * clock `W`, the later of the phone's clock and the bucket's (section 2.1); sums stop at the largest 64-bit integer, and a write whose `at` would be that
 * integer is refused, since nothing could be later to undo it. Pure: the removal flow that sends these (the iPhone's delete screens, D7) is not built yet.
 */
public enum FormatTwoWriter {
    public enum Write: Equatable {
        case tombstone(Tombstone)
        case entry(CloudEntry)
        case skip(Skip)
    }

    public enum Skip: String, Sendable {
        case atMax, alreadyDeleted, written, putBackElsewhere, changed, alreadyLive, noEntry
    }

    static let day: Int64 = 86_400_000

    /// The writer clock: the later of the two.
    public static func clock(phone: Int64, bucket: Int64) -> Int64 { max(phone, bucket) }

    private static func plus(_ a: Int64, _ b: Int64) -> Int64 {
        let (sum, over) = a.addingReportingOverflow(b)
        return over ? .max : sum
    }

    /// [at], or nil when it is the largest 64-bit integer.
    private static func undoable(_ at: Int64) -> Int64? { at == .max ? nil : at }

    /**
     * A delete: `at = max(W, G + 1)` (`W` alone when no entry names the id), `pa = at + hold`. Nothing for an id already held or due. A row applied again
     * after a kill passes [wrote], the tombstone it recorded: when that is in the index it writes nothing (`written`, or `putBackElsewhere` when an entry beat it).
     */
    public static func delete(_ id: String, in read: IndexRead, writerClock w: Int64, holdDays: Int64, wrote: Tombstone? = nil) -> Write {
        if let wrote, (read.tombstones[id] ?? []).contains(where: { $0.atMs == wrote.atMs && $0.purgeAfterMs == wrote.purgeAfterMs }) {
            return .skip(read.deleted[id] == nil ? .putBackElsewhere : .written)
        }
        if read.deleted[id] != nil { return .skip(.alreadyDeleted) }
        guard let at = undoable(read.latestEntryAt[id].map { max(w, plus($0, 1)) } ?? w) else { return .skip(.atMax) }
        let hold = holdDays.multipliedReportingOverflow(by: day)
        return .tombstone(Tombstone(id: id, atMs: at, purgeAfterMs: hold.overflow ? .max : plus(at, hold.partialValue)))
    }

    /// "Erase now": a second tombstone later than the winning one, `pa = at`, only when the winner is still the one the user saw ([seen]).
    public static func eraseNow(_ id: String, in read: IndexRead, writerClock w: Int64, seen: Tombstone) -> Write {
        guard let t = read.deleted[id] else { return .skip(.putBackElsewhere) }
        guard t.atMs == seen.atMs, t.purgeAfterMs == seen.purgeAfterMs else { return .skip(.changed) }
        guard let at = undoable(max(w, plus(t.atMs, 1))) else { return .skip(.atMax) }
        return .tombstone(Tombstone(id: id, atMs: at, purgeAfterMs: at))
    }

    /// A put back: the entry shown (merged hash, rebuilt or not) written again, every field as it was but `at = max(W, winning at + 1)`.
    public static func putBack(_ id: String, in read: IndexRead, writerClock w: Int64) -> Write {
        guard let t = read.deleted[id] else { return .skip(.alreadyLive) }
        guard var e = read.shown(id) else { return .skip(.noEntry) }
        guard let at = undoable(max(w, plus(t.atMs, 1))) else { return .skip(.atMax) }
        e.atMs = at
        return .entry(e)
    }

    /// The `at` of any other entry written for [id] (an upload after "Back up again"): later than every tombstone of it; the phone's time when it has none.
    /// Nil when it would be the largest 64-bit integer.
    public static func entryAt(_ id: String, in read: IndexRead, writerClock w: Int64, phone: Int64) -> Int64? {
        guard let last = (read.tombstones[id] ?? []).map(\.atMs).max() else { return phone }
        return undoable(max(w, plus(last, 1)))
    }
}
