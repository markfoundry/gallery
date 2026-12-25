package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraDetail
import com.markfoundry.gallery.domain.LibraryStats
import com.markfoundry.gallery.domain.StatsCompute
import java.time.ZoneId

/**
 * Makes the Stats result and decides when it has to be made again (docs/STATS.md). The saved result is shown at once;
 * a new one is made only when the [StatsKey] of the library differs from the one it was made for. While camera details
 * are still being read ([make] with `final` false) and only they changed, just the cameras part is made again and
 * nothing is written: the rest of the numbers cannot have moved, and a save would rewrite 100 KB for nothing. The whole
 * result is saved when the work ends. Call it off the main thread: it reads the file and counts.
 */
class StatsMaker(private val file: StatsCacheFile?, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var last: CachedStats? = null
    private var unsaved = false
    private var savedAt: Long? = null

    /** The newest result held in memory, without touching the disk: what a screen opened a second time shows at once. */
    fun peek(): LibraryStats? = last?.stats

    /** The result of an earlier run (this process, or the file), for the first frame; null when there is none. */
    @Synchronized
    fun saved(): CachedStats? = last ?: file?.load()?.also { last = it }

    /**
     * The stats of [items] (the library the screen counts). [detailKey] is the [CameraFingerprint] of the camera details
     * read: the cheap part of the key. [details] gives them and is called only when the numbers have to be made.
     * [final] false while the details pass is still running; true for a result that will stand.
     */
    @Synchronized
    fun make(
        items: List<MediaItem>,
        zone: ZoneId,
        nowMs: Long,
        detailKey: Long,
        details: () -> Map<Long, CameraDetail>,
        final: Boolean = true,
    ): LibraryStats {
        val key = StatsKey.of(items, zone, detailKey, StatsCompute.epochDayOf(nowMs, zone))
        val kept = last ?: file?.load()
        if (kept != null && kept.matches(key)) {
            last = kept
            if (unsaved && final) save(kept)
            return kept.stats
        }
        if (!final && kept != null && kept.key.sameLibrary(key)) {
            // Only camera details were read since: the rest of the numbers stand, and nothing is written until the end.
            val stats = kept.stats.copy(cameras = StatsCompute.cameras(items, details()))
            last = CachedStats(key, stats)
            unsaved = true
            return stats
        }
        val stats = StatsCompute.of(items, zone, nowMs, details())
        val made = CachedStats(key, stats)
        last = made
        unsaved = true
        val at = savedAt
        if (final || at == null || clock() - at >= SAVE_EVERY_MS) save(made)
        return stats
    }

    private fun save(made: CachedStats) {
        try {
            file?.save(made.key, made.stats)
            unsaved = false
        } catch (_: Exception) {
            // A cache that cannot be written costs one more compute next time; never an error on screen.
        }
        savedAt = clock()
    }

    companion object {
        const val SAVE_EVERY_MS = 5_000L
    }
}
