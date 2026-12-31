package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.MediaItem

/**
 * What the file check found for each JPG, kept for as long as the file is the same one (its id, size and last change).
 * The check reads the start and the end of every JPG, gigabytes over a large library, and the library changes all the
 * time (a new photo, a converted one): with this a check that runs again reads only the files that are new or changed.
 * Kept in memory only, so the first check after the app starts still reads them all.
 */
class ScanMemo {
    private data class Seen(val sizeBytes: Long, val modifiedSec: Long, val verdict: SkipRules.Verdict)

    private val seen = HashMap<Long, Seen>()

    /** The kept verdict for [item], or [inspect]'s, which is then kept. A read that throws is not kept: the next check tries again. */
    fun verdict(item: MediaItem, inspect: () -> SkipRules.Verdict): SkipRules.Verdict {
        synchronized(seen) { seen[item.id] }?.takeIf { it.sizeBytes == item.sizeBytes && it.modifiedSec == item.modifiedSec }?.let { return it.verdict }
        val verdict = inspect()
        synchronized(seen) { seen[item.id] = Seen(item.sizeBytes, item.modifiedSec, verdict) }
        return verdict
    }

    /** Forgets every photo not in [ids] (it left the library). */
    fun keepOnly(ids: Set<Long>) = synchronized(seen) { seen.keys.retainAll(ids) }

    /** Everything is read again (what the app may read has changed). */
    fun clear() = synchronized(seen) { seen.clear() }
}

/** What to do with a request for the file check. */
enum class ScanStep {
    /** A run is converting: the check would fight it for the disk and start over after every photo. It runs when the run ends. */
    AFTER_RUN,

    /** The answer on screen, or the check in progress, is already for this library. */
    NOTHING,
    START,
}

object ScanRules {
    /** A library change waits this long for the next one before the check starts over (photos arrive in bursts). */
    const val SETTLE_MS = 400L

    fun step(running: Boolean, force: Boolean, sameAsShown: Boolean, sameAsChecking: Boolean): ScanStep = when {
        running -> ScanStep.AFTER_RUN
        !force && (sameAsShown || sameAsChecking) -> ScanStep.NOTHING
        else -> ScanStep.START
    }
}
