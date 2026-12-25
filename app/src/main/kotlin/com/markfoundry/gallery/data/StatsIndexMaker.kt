package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraDetail
import com.markfoundry.gallery.domain.LibraryStats
import com.markfoundry.gallery.domain.StatsCompute
import java.time.ZoneId

/**
 * Makes the Stats result and decides when it has to be made again (docs/STATS.md). The saved result is shown at once;
 * a new one is made only when the [StatsKey] of the library differs from the one it was made for, and saved to disk
 * at most every [SAVE_EVERY_MS] while camera details are still being read (every few seconds would rewrite 100 KB
 * for nothing), and once more when that work ends. Call it off the main thread: it reads the file and counts.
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
     * The stats of [items] (the library the screen counts). [detailCount] is how many camera details are stored: the
     * cheap part of the key. [details] reads them all and is called only when the numbers have to be made.
     * [final] false while the details pass is still running (saves are spaced out); true for a result that will stand.
     */
    @Synchronized
    fun make(
        items: List<MediaItem>,
        zone: ZoneId,
        nowMs: Long,
        detailCount: Int,
        details: () -> Map<Long, CameraDetail>,
        final: Boolean = true,
    ): LibraryStats {
        val key = StatsKey.of(items, zone, detailCount)
        val kept = last ?: file?.load()
        if (kept != null && kept.matches(key)) {
            last = kept
            if (unsaved && final) save(kept)
            return kept.stats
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
