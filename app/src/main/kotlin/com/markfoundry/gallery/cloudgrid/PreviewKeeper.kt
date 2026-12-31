package com.markfoundry.gallery.cloudgrid

import android.content.Context
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.cloudlib.phoneLibraryHost
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** What the thumbnail folder holds now: the object ids with a sealed copy, and their bytes together. */
class KeptPreviews(val ids: Set<String>, val bytes: Long) {
    companion object {
        /** Read from [root] (`cache/cloud-thumbs`, a folder a key): the names that are object ids. One listing, no file opened. */
        fun read(root: File): KeptPreviews {
            val ids = HashSet<String>()
            var bytes = 0L
            for (dir in root.listFiles().orEmpty()) {
                if (!dir.isDirectory) continue
                for (file in dir.listFiles().orEmpty()) {
                    if (file.name.length != CloudTileIndex.ID_LENGTH || !file.isFile) continue
                    ids += file.name
                    bytes += file.length()
                }
            }
            return KeptPreviews(ids, bytes)
        }
    }
}

/**
 * Keeps the previews of the photos Free up space moved to the bucket (docs/CLOUD_GRID.md): a photo that left the phone has a tile in
 * Photos, and its picture is the sealed thumbnail in `cache/cloud-thumbs`. Free up space fetches none, so this does, **only when asked**
 * ([kick]: Photos came on, the moved photos changed, a tile on screen had no picture) and never on a timer: what a pass did not get is
 * tried at the next ask.
 *
 * - On Wi-Fi only ([unmetered]); on mobile data or offline a kick opens no session.
 * - One pass at a time ([PreviewPasses]); a kick while one runs, or within [GAP_MS] of the last one's end, does nothing. Tiles that came on
 *   screen with no picture while a pass ran get one more pass straight after it, for them alone. The pass itself
 *   is [MovePreviews]: a few at once, a time limit that closes the session, a floor of free space, ended by Stop using.
 * - **What a pass asks for** ([plan]): first the photos whose tile was on screen with no picture, then the newest of the others, until
 *   the folder holds [FILL_BYTES] (under the thumbnail store's cap, so the store does not throw out one preview for the next). With more
 *   moved photos than fit, the older ones have the "not saved on this phone" tile until they are scrolled to.
 * - A photo the bucket has no preview of is remembered for this process and not asked for again.
 * - Logs: counts only.
 */
class PreviewKeeper(
    private val wanted: () -> List<MovedItem>,
    private val kept: () -> KeptPreviews,
    private val unmetered: () -> Boolean,
    private val passes: PreviewPasses,
    private val previews: (onNone: (String) -> Unit) -> MovePreviews,
    private val nowMs: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val log: (String) -> Unit = {},
) {
    private val busy = AtomicBoolean()
    private val none: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val missed = LinkedHashSet<String>()
    @Volatile private var endedAt = Long.MIN_VALUE / 2
    @Volatile private var missKickAt = Long.MIN_VALUE / 2

    /** A tile of [objectId] was on screen and had no picture: it goes first in the next pass, and asks for one (at most every [MISS_GAP_MS]). */
    fun missed(objectId: String) {
        synchronized(missed) {
            missed.remove(objectId)
            missed += objectId
            while (missed.size > MISSED_MAX) missed.remove(missed.first())
        }
        val now = nowMs()
        if (now - missKickAt < MISS_GAP_MS) return
        // The minute counts from a pass that really started: an ask that was refused (one runs, one just ended, no Wi-Fi) uses up nothing.
        if (kick()) missKickAt = now
    }

    /** Asks for a pass. Returns at once; false when none was started (one runs, one just ended, no Wi-Fi). */
    fun kick(): Boolean {
        if (nowMs() - endedAt < GAP_MS || !unmetered()) return false
        if (!busy.compareAndSet(false, true)) return false
        passes.run {
            try {
                val first = synchronized(missed) { missed.toList() }
                val ids = plan(wanted(), kept(), none, first)
                if (ids.isNotEmpty()) {
                    val got = previews { none += it }.keep(ids)
                    synchronized(missed) { missed.removeAll(ids.toSet()) }
                    log("pass: $got of ${ids.size} previews kept")
                }
                // Tiles that came on screen with no picture while that pass ran were not in its plan: they get one pass of their own
                // at once (they are on screen now), and no more than that.
                val late = synchronized(missed) { missed.toList() }
                if (late.isNotEmpty() && unmetered()) {
                    val more = plan(wanted(), kept(), none, late, fillBytes = 0)
                    if (more.isNotEmpty()) {
                        val got = previews { none += it }.keep(more)
                        log("pass: $got of ${more.size} previews kept, for tiles on screen")
                    }
                    synchronized(missed) { missed.removeAll(late.toSet()) }
                }
            } finally {
                endedAt = nowMs()
                busy.set(false)
            }
        }.invokeOnCompletion {
            // A pass that was cancelled before it began (Stop using) never ran its own end.
            busy.set(false)
        }
        return true
    }

    /** The bucket was left: what was learnt of it is forgotten. (The passes are ended by [PreviewPasses.stop].) */
    fun forget() {
        none.clear()
        synchronized(missed) { missed.clear() }
    }

    companion object {
        const val GAP_MS = 15_000L
        const val MISS_GAP_MS = 60_000L
        const val MISSED_MAX = 200
        const val MAX_A_PASS = 2_000

        /** The folder is filled up to here; the thumbnail store's cap is 256 MB. */
        const val FILL_BYTES = 200L * 1024 * 1024

        /** A sealed thumbnail, about. */
        const val ABOUT_BYTES = 30L * 1024

        /**
         * The object ids a pass asks for, in order: of [wanted] (no lost photo: the bucket has no copy of it to show), those not [kept] and
         * not known to have [none], and not still in this phone's Trash (those tiles draw the file's own thumbnail); the [missed] ones first, latest miss first, then the newest by date taken while the folder has room
         * under [fillBytes]. At most [max].
         */
        fun plan(
            wanted: List<MovedItem>,
            kept: KeptPreviews,
            none: Set<String>,
            missed: List<String>,
            fillBytes: Long = FILL_BYTES,
            max: Int = MAX_A_PASS,
        ): List<String> {
            val open = LinkedHashMap<String, MovedItem>()
            for (item in wanted) if (!item.lost && item.objectId !in kept.ids && item.objectId !in none) open.putIfAbsent(item.objectId, item)
            if (open.isEmpty()) return emptyList()
            val first = missed.asReversed().filter { it in open }.distinct()
            // A photo still in this phone's Trash draws its own thumbnail: its preview is fetched only if its tile asked for one after all.
            open.values.removeIf { it.inTrashUntilSec > 0 && it.objectId !in first }
            val room = ((fillBytes - kept.bytes) / ABOUT_BYTES).coerceIn(0, max.toLong()).toInt()
            val firstSet = first.toSet()
            val rest = if (room == 0) emptyList() else open.values.filter { it.objectId !in firstSet }.sortedByDescending { it.takenMs }.take(room).map { it.objectId }
            return (first + rest).take(max)
        }

        @Volatile private var phoneKeeper: PreviewKeeper? = null

        /** The phone's: the tiles the grid shows now, the app's own cache folder, the device's link, the phone's passes. */
        fun phone(context: Context): PreviewKeeper = phoneKeeper ?: synchronized(this) {
            phoneKeeper ?: run {
                val app = context.applicationContext
                val host by lazy { phoneLibraryHost(app) }
                PreviewKeeper(
                    wanted = { CloudTileIndex.tiles.moved },
                    kept = { KeptPreviews.read(File(app.cacheDir, THUMBS)) },
                    unmetered = { host.link() == Link.UNMETERED },
                    passes = PreviewPasses.phone,
                    previews = { onNone -> MovePreviews.phone(app, { Log.w(TAG, it) }, onNone, unmetered = { host.link() == Link.UNMETERED }) },
                    log = { Log.i(TAG, it) },
                ).also { phoneKeeper = it }
            }
        }

        /** The phone's keeper if one was made: for Stop using, which must not make one. */
        fun phoneIfAny(): PreviewKeeper? = phoneKeeper

        private const val THUMBS = "cloud-thumbs"
        private const val TAG = "PreviewKeeper"
    }
}
