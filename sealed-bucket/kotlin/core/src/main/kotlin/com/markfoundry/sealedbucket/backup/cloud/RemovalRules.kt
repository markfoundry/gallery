package com.markfoundry.sealedbucket.backup.cloud

/** Why a writer wrote nothing for an id (spec/CLOUD_DELETE.md section 3.7). Each is an end state, not a failure to try again. */
@SealedBucketInternal
enum class SkipWhy {
    /** The tombstone this row recorded is in the index and the id is still deleted: a row applied again after a kill. */
    WRITTEN,

    /** The id is live again by an entry later than the tombstone: it was put back on another device. */
    PUT_BACK_ELSEWHERE,

    /** A delete of an id that is held or due already. */
    ALREADY_DELETED,

    /** The line's time would be at the end of the 64-bit range, where nothing could ever be written after it. */
    AT_MAX,

    /** Another tombstone wins than the one the user saw (an "Erase now" or a delete on another device). */
    CHANGED,

    /** "Erase now" of an id that is due and that this phone's purge did not keep: a new tombstone would only move its erase later. */
    ALREADY_DUE,

    /** A put back of an id that is live. */
    ALREADY_LIVE,

    /** A put back of an id due for a day or more that this phone's purge did not keep. */
    NOT_HELD,

    /** A put back of an id no entry names. */
    NO_ENTRY,
}

/** What a writer writes for one id, or why it writes nothing. */
@SealedBucketInternal
sealed interface Written {
    data class Del(val tombstone: Tombstone) : Written

    /** [entry] is the entry shown, every field as it was except its time. */
    data class Entry(val entry: CloudEntry) : Written

    data class Skip(val why: SkipWhy) : Written
}

/**
 * What a writer writes (spec/CLOUD_DELETE.md section 3.7; `vectors/lines2/writes.json`), decided from the lines of one id in a view read fresh and the
 * **writer clock**, which is the bucket's own (section 2.1), never the phone's. Pure: nothing here reaches a bucket or a file. A tombstone is always later than
 * every entry its writer saw, and an undo later than the tombstone, whatever any phone's clock says.
 */
@SealedBucketInternal
object RemovalRules {
    const val DAY_MS = IndexView.DAY_MS

    /** A tombstone stops two below the largest `Long`, so that a put back after it still fits. */
    private fun tombstoneAt(at: Long): Long? = at.takeIf { it < Long.MAX_VALUE - 1 }

    /** An entry stops one below it: a line at the end could never be beaten, so never undone. */
    private fun entryAt(at: Long): Long? = at.takeIf { it < Long.MAX_VALUE }

    /** `a + b`, stopping at the largest `Long` (both are 0 or more). */
    private fun plus(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    private fun after(at: Long): Long = plus(at, 1)

    /**
     * A delete of [id] with a hold of [holdDays] (0: "Erase those within a day", due as soon as it is written). [wrote]: the tombstone this request
     * recorded before an earlier try, when there was one.
     */
    fun delete(x: IdView, id: String, clockMs: Long, holdDays: Int, wrote: Tombstone? = null): Written {
        require(holdDays >= 0)
        if (wrote != null && x.tombstones.any { it.atMs == wrote.atMs && it.purgeAfterMs == wrote.purgeAfterMs }) {
            return Written.Skip(if (x.deleted) SkipWhy.WRITTEN else SkipWhy.PUT_BACK_ELSEWHERE)
        }
        if (x.deleted) return Written.Skip(SkipWhy.ALREADY_DELETED)
        val at = tombstoneAt(x.latestEntryAt?.let { maxOf(clockMs, after(it)) } ?: clockMs) ?: return Written.Skip(SkipWhy.AT_MAX)
        var pa = at
        repeat(holdDays) { pa = plus(pa, DAY_MS) }
        return Written.Del(Tombstone(id, at, pa))
    }

    /** "Erase now" over the tombstone the user [seen]; [kept]: this phone's purge kept the id under that tombstone. */
    fun eraseNow(x: IdView, id: String, clockMs: Long, seen: Tombstone?, kept: Boolean): Written {
        val t = x.tombstone
        if (!x.deleted || t == null) return Written.Skip(SkipWhy.PUT_BACK_ELSEWHERE)
        if (!same(t, seen)) return Written.Skip(SkipWhy.CHANGED)
        if (t.purgeAfterMs <= clockMs && !kept) return Written.Skip(SkipWhy.ALREADY_DUE)
        val at = tombstoneAt(maxOf(clockMs, after(t.atMs))) ?: return Written.Skip(SkipWhy.AT_MAX)
        return Written.Del(Tombstone(id, at, at))
    }

    /**
     * The phone's writer begins no put back in the last hour of the day the purge waits: a purge on another device may start when that day ends, and a
     * put back's thumbnail that lands between that purge's last look and its erase of the original would not save it.
     */
    const val PUT_BACK_MARGIN_MS = 3_600_000L

    /**
     * A put back of an id under [t] can still be begun at [clockMs]: the id is held, or due for less than a day less [marginMs] (the day the purge
     * waits, so no purge can have started on it).
     */
    fun inTime(t: Tombstone, clockMs: Long, marginMs: Long = 0): Boolean =
        // `clock - pa` only after `clock >= pa`: it cannot pass a Long.
        t.purgeAfterMs > clockMs || clockMs - t.purgeAfterMs < DAY_MS - marginMs

    /**
     * A put back over the tombstone the user [seen]: of a held id, of one due for less than a day ([inTime]; [marginMs] is what a writer stops short
     * of that day by), or of a due one this phone [kept] (its purge left it alone, or it has held it back for this very put back).
     */
    fun putBack(x: IdView, clockMs: Long, seen: Tombstone?, kept: Boolean, marginMs: Long = 0): Written {
        val t = x.tombstone
        if (!x.deleted || t == null) return Written.Skip(SkipWhy.ALREADY_LIVE)
        if (!same(t, seen)) return Written.Skip(SkipWhy.CHANGED)
        if (!inTime(t, clockMs, marginMs) && !kept) return Written.Skip(SkipWhy.NOT_HELD)
        val entry = x.entry ?: return Written.Skip(SkipWhy.NO_ENTRY)
        val at = entryAt(maxOf(clockMs, after(t.atMs))) ?: return Written.Skip(SkipWhy.AT_MAX)
        return Written.Entry(entry.copy(atMs = at))
    }

    /**
     * The time of any other entry written for an id (an upload): the phone's own, as in version 1, when no tombstone names the id; later than the greatest
     * tombstone when one does. Null: it would be at the end of the range, and nothing is written.
     */
    fun uploadAt(x: IdView, phoneMs: Long, clockMs: Long?): Long? {
        val last = x.tombstones.maxOfOrNull { it.atMs } ?: return phoneMs
        return entryAt(maxOf(clockMs ?: return null, after(last)))
    }

    private fun same(t: Tombstone, seen: Tombstone?): Boolean = seen != null && t.atMs == seen.atMs && t.purgeAfterMs == seen.purgeAfterMs

    /** What a put back's look at its two objects says (section 5.2, step 4; `vectors/lines2/putback.json`). */
    enum class Check { GO, DONE, RETRY, COPY_BACK, ERASED, HIDE, EMPTY_THUMB }

    /**
     * [original] and [thumb]: the status a `HEAD` of `o/<id>` and `t/<id>` answered (200, 404, or anything else, which decides nothing). [before]: before
     * anything is written, or after the entry was. [versionLeft]: the bucket keeps a data version of the original that can be copied back.
     */
    fun check(before: Boolean, original: Int, thumb: Int, versionLeft: Boolean): Check {
        fun known(status: Int) = status == 200 || status == 404
        if (!known(original)) return Check.RETRY
        if (original == 404) return if (versionLeft) Check.COPY_BACK else if (before) Check.ERASED else Check.HIDE
        if (!known(thumb)) return Check.RETRY
        if (thumb == 404) return Check.EMPTY_THUMB
        return if (before) Check.GO else Check.DONE
    }
}
