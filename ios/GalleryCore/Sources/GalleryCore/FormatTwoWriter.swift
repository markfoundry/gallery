/**
 * What a writer of format 2 writes for one id over a fresh view (docs/CLOUD_DELETE.md section 3.7, `vectors/lines2/writes.json`). Every time is by the writer
 * clock `W`, the bucket clock (section 2.1); held and due are judged by it too. Sums stop at the largest 64-bit integer: a tombstone at one below it or more is
 * refused (its put back must still fit after it), and so is an entry at it (nothing could undo it). Pure: the removal flow that sends these (the iPhone's delete
 * screens, D7) is not built yet.
 */
public enum FormatTwoWriter {
    public enum Write: Equatable {
        case tombstone(Tombstone)
        case entry(CloudEntry)
        case skip(Skip)
    }

    public enum Skip: String, Sendable {
        case atMax, alreadyDeleted, written, putBackElsewhere, changed, alreadyDue, alreadyLive, notHeld, noEntry
    }

    static let day: Int64 = 86_400_000

    private static func plus(_ a: Int64, _ b: Int64) -> Int64 {
        let (sum, over) = a.addingReportingOverflow(b)
        return over ? .max : sum
    }

    private static func tombstoneAt(_ at: Int64) -> Int64? { at >= .max - 1 ? nil : at }
    private static func entryAt(_ at: Int64) -> Int64? { at == .max ? nil : at }
    private static func same(_ t: Tombstone, _ seen: Tombstone) -> Bool { t.atMs == seen.atMs && t.purgeAfterMs == seen.purgeAfterMs }

    /**
     * A delete: `at = max(W, G + 1)` (`W` alone when no entry names the id), `pa = at + hold`. Nothing for an id already held or due. A row applied again
     * after a kill passes [wrote], the tombstone it recorded: when that is in the index it writes nothing (`written`, or `putBackElsewhere` when an entry beat it).
     */
    public static func delete(_ id: String, in read: IndexRead, writerClock w: Int64, holdDays: Int64, wrote: Tombstone? = nil) -> Write {
        if let wrote, (read.tombstones[id] ?? []).contains(where: { same($0, wrote) }) {
            return .skip(read.deleted[id] == nil ? .putBackElsewhere : .written)
        }
        if read.deleted[id] != nil { return .skip(.alreadyDeleted) }
        guard let at = tombstoneAt(read.latestEntryAt[id].map { max(w, plus($0, 1)) } ?? w) else { return .skip(.atMax) }
        let hold = holdDays.multipliedReportingOverflow(by: day)
        return .tombstone(Tombstone(id: id, atMs: at, purgeAfterMs: hold.overflow ? .max : plus(at, hold.partialValue)))
    }

    /// "Erase now", of a held id: a second tombstone later than the winning one, `pa = at`, only when the winner is still the one the user saw ([seen]).
    public static func eraseNow(_ id: String, in read: IndexRead, writerClock w: Int64, seen: Tombstone) -> Write {
        guard let t = read.deleted[id] else { return .skip(.putBackElsewhere) }
        guard same(t, seen) else { return .skip(.changed) }
        guard t.isHeld(at: w) else { return .skip(.alreadyDue) }
        guard let at = tombstoneAt(max(w, plus(t.atMs, 1))) else { return .skip(.atMax) }
        return .tombstone(Tombstone(id: id, atMs: at, purgeAfterMs: at))
    }

    /**
     * A put back, of a held id or of a due one this phone's purge [kept], only over the tombstone the user saw ([seen]): the entry shown (merged hash, rebuilt
     * or not) written again, every field as it was but `at = max(W, winning at + 1)`.
     */
    public static func putBack(_ id: String, in read: IndexRead, writerClock w: Int64, seen: Tombstone, kept: Bool = false) -> Write {
        guard let t = read.deleted[id] else { return .skip(.alreadyLive) }
        guard same(t, seen) else { return .skip(.changed) }
        guard t.isHeld(at: w) || kept else { return .skip(.notHeld) }
        guard var e = read.shown(id) else { return .skip(.noEntry) }
        guard let at = entryAt(max(w, plus(t.atMs, 1))) else { return .skip(.atMax) }
        e.atMs = at
        return .entry(e)
    }

    /// The `at` of any other entry written for [id] (an upload after "Back up again"): later than every tombstone of it; the phone's time when it has none.
    /// Nil when it would be the largest 64-bit integer.
    public static func entryAt(_ id: String, in read: IndexRead, writerClock w: Int64, phone: Int64) -> Int64? {
        guard let last = (read.tombstones[id] ?? []).map(\.atMs).max() else { return phone }
        return entryAt(max(w, plus(last, 1)))
    }
}
