package com.markfoundry.gallery.backup

import androidx.work.Constraints
import androidx.work.NetworkType
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.sealedbucket.backup.BackupProgress
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.cloud.engine.planOnEngine
import com.markfoundry.sealedbucket.domain.BackupSource
import java.time.Instant
import java.time.ZoneId

/**
 * "Back up new items on mobile data" (docs/CLOUD_BACKUP.md 13.17): off until the user allows it, and then only for photos and videos added
 * after that moment, up to a limit a day, never while roaming. Which items, how much, and on which link are decided here, apart from
 * Android, so each rule is a unit test ([MobileDataTest]). The Wi-Fi backup knows nothing of this: its work and its rules are as they were.
 */
internal object MobileData {
    private const val MB = 1_000_000L

    /** The limits a day the page offers (decimal, as the page writes sizes). */
    val LIMITS = listOf(100 * MB, 300 * MB, 1_000 * MB)
    const val DEFAULT_LIMIT = 300 * MB

    /** The limit in use for what the settings hold: one of [LIMITS], else the default. Never more for a value nobody could have chosen. */
    fun limitOrDefault(bytes: Long): Long = if (bytes in LIMITS) bytes else DEFAULT_LIMIT

    /** Whether the mobile backup's work should exist: the automatic backup's own does ([CloudAuto.wanted]) and mobile data is allowed. */
    fun wanted(config: BackupConfig, cloud: CloudConfig): Boolean = CloudAuto.wanted(config, cloud) && cloud.mobileAllowed

    /**
     * Whether an item may go over mobile data at all: the library got it ([addedSec]: MediaStore's date added, as [countsFromSec] counts it
     * for a real item) at or after the moment the user allowed mobile data, by the second. The library as it was before that never goes,
     * and an item with no such date does not either.
     */
    fun isNew(addedSec: Long, consentAtMs: Long): Boolean = consentAtMs > 0 && addedSec > 0 && addedSec >= consentAtMs / 1000

    /** How far before the moment mobile data was allowed an item's own date may lie and the item still be new: a day, for a camera's clock or a time zone that is off. */
    const val MADE_SLACK_SEC = 24 * 60 * 60L

    /**
     * The second an item counts as in the library from, for [isNew]: its date added ([addedSec]), but never more than a day after its own
     * date ([madeSec]: the date taken that a camera wrote, else the file's last change). A copy of an old photo and a media list that Android
     * rebuilt both give an old file a date added of today, and that alone must not send it over mobile data; a photo taken now has both
     * dates now and waits for nothing. An item with no date added or no date of its own is never new (0): it goes on Wi-Fi like the rest.
     */
    fun countsFromSec(addedSec: Long, madeSec: Long): Long = if (addedSec <= 0 || madeSec <= 0) 0 else minOf(addedSec, madeSec + MADE_SLACK_SEC)

    /** An item's own date in seconds: the date taken only when the file itself says it (never one the user set or the app estimated), else its last change. */
    fun madeSec(item: MediaItem): Long = if (item.dateSource == DateSource.TAKEN && item.takenMs > 0) item.takenMs / 1000 else item.modifiedSec

    /** The local calendar day of [nowMs], as a number that goes up by one a day. */
    fun dayOf(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toEpochDay()

    /** What was sent over mobile data on [today]. A day before the one remembered (the clock was set back) is still that day: nothing is given back. */
    fun spent(state: BackupWatchState, today: Long): Long = if (today > state.mobileDay) 0 else state.mobileBytes.coerceAtLeast(0)

    /**
     * [state] with the day it counts on brought back to [today] when the clock stands more than a day before it (it was set far forward,
     * something was sent, and it was set back). What was counted stays counted, for today, so nothing is given back; and the next day
     * starts at nothing as every day does. Left as it was, a total counted on a day far ahead held until the calendar got there. One day
     * back is not touched: that is a clock put right around midnight, and it is still that day ([spent]). The same object when nothing changes.
     */
    fun settled(state: BackupWatchState, today: Long): BackupWatchState = if (today > 0 && today < state.mobileDay - 1) state.copy(mobileDay = today) else state

    /** [state] after [sent] more bytes went over mobile data on [today]: the largest day seen is the one kept, unless it lies far ahead ([settled]). */
    fun add(state: BackupWatchState, today: Long, sent: Long): BackupWatchState {
        if (sent <= 0) return state
        val now = settled(state, today)
        return if (today > now.mobileDay) now.copy(mobileDay = today, mobileBytes = sent) else now.copy(mobileBytes = now.mobileBytes.coerceAtLeast(0) + sent)
    }

    /** What is left of [limit] on [today]. */
    fun left(limit: Long, state: BackupWatchState, today: Long): Long = (limit - spent(state, today)).coerceAtLeast(0)

    /** What a mobile run takes: [taken], of [fresh] new items that wait. The others wait whole, for Wi-Fi or for tomorrow. */
    class Plan(val taken: List<BackupSource>, val fresh: Int) {
        val waiting: Int get() = fresh - taken.size
    }

    /**
     * Of [pending] (files not backed up yet), the new ones ([isNew], by [addedSec] of a library id) that fit in [left] together, smallest
     * first so that one large video does not hold the photos behind it. A file is taken whole or not at all.
     */
    fun take(pending: List<BackupSource>, addedSec: (Long) -> Long, consentAtMs: Long, left: Long): Plan {
        val fresh = pending.filter { isNew(addedSec(it.mediaId), consentAtMs) }
        var room = left
        val taken = ArrayList<BackupSource>()
        for (s in fresh.sortedWith(compareBy<BackupSource> { it.sizeBytes }.thenBy { it.mediaId })) {
            val size = s.sizeBytes.coerceAtLeast(0)
            if (size > room) break
            room -= size
            taken += s
        }
        return Plan(taken, fresh.size)
    }

    /**
     * [take] for a run or a count: [covered] is what the backup covers, [facts] the ledger's whole word on it, [items] the library that says when each was added.
     * Null: what waits is not known, as the engine cannot be used.
     */
    fun plan(
        covered: List<BackupSource>,
        facts: LedgerFacts,
        items: List<MediaItem>,
        cloud: CloudConfig,
        watch: BackupWatchState,
        today: Long,
    ): Plan? {
        val pending = facts.planOnEngine(covered)?.pending ?: return null
        return take(MobileCuts.left(pending, watch, today), addedOf(items), cloud.mobileConsentAtMs, left(limitOrDefault(cloud.mobileLimitBytes), watch, today))
    }

    /**
     * By library id, the second an item counts as added ([countsFromSec]: MediaStore's date added, held back to the item's own date for a
     * file that was only dated again); 0 for an id the library does not have.
     */
    fun addedOf(items: List<MediaItem>): (Long) -> Long {
        val added = HashMap<Long, Long>(items.size * 2)
        for (item in items) added[item.id] = countsFromSec(item.addedSec, madeSec(item))
        return { id -> added[id] ?: 0 }
    }

    /** The phone's link as the mobile backup needs it ([com.markfoundry.gallery.ui.models.DeviceConditions]). [dataSaver]: Data Saver keeps this app off mobile data in the background. */
    data class Link(val connection: Connection, val roaming: Boolean, val dataSaver: Boolean)

    /** Why the mobile backup does not start now. Each is one word in the log. */
    enum class No {
        OFF, ON_WIFI, NO_NETWORK, ROAMING, DATA_SAVER, NOTHING_NEW,

        /** New items wait, and none fits what is left of today's limit. */
        LIMIT,

        /** What also holds the Wi-Fi backup: a run going, a restore, a Stop, battery saver ([BackupAutoRule.cloudStart]). */
        HELD,
    }

    /**
     * What the link says, before anything is read. On Wi-Fi the mobile backup does nothing: that is the Wi-Fi backup's, which waits for the
     * charger. Data Saver is asked before the network, since an app it blocks is shown no network at all; it is never worked around.
     */
    fun linkNo(link: Link): No? = when {
        link.connection == Connection.WIFI -> No.ON_WIFI
        link.dataSaver -> No.DATA_SAVER
        link.connection == Connection.NONE -> No.NO_NETWORK
        link.roaming -> No.ROAMING
        else -> null
    }

    /** Why a mobile run that has come to start does nothing, or null: its switches as they are now, then the link as it is now. */
    fun runNo(config: BackupConfig, cloud: CloudConfig, link: Link): No? = if (!wanted(config, cloud)) No.OFF else linkNo(link)

    /** What the mobile backup's looks and its run wait for: a network that is not roaming and a battery that is not low. No charger. */
    fun constraints(): Constraints.Builder = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.NOT_ROAMING)
        .setRequiresBatteryNotLow(true)
}

/**
 * Counts what a mobile run sent, from the run's own progress ([seen]: the bytes done so far). Written ([add]) at most once every [everyMs]
 * or [everyBytes], so a run that is killed loses little of its count. Bytes that went while the phone was on Wi-Fi ([onWifi], asked when
 * they are written) are not counted: the limit is for mobile data. Every rise of the count is added up: it falls back when a file is tried
 * again or fails, and what is sent after that went over the link too.
 */
internal class MobileMeter(
    private val onWifi: () -> Boolean,
    private val add: (Long) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val everyMs: Long = 1_000,
    private val everyBytes: Long = 1_000_000,
) {
    private var last = 0L
    private var seen = 0L
    private var counted = 0L
    private var at = clock()

    /** A run's progress: what it sent so far. A file the bucket already held moves the bar and sends nothing, so it is not counted. */
    fun seen(p: BackupProgress) = seen(p.bytesDone - p.bytesSkipped)

    @Synchronized
    fun seen(bytesDone: Long) {
        if (bytesDone > last) seen += bytesDone - last
        last = bytesDone
        val waiting = seen - counted
        if (waiting >= everyBytes || (waiting > 0 && clock() - at >= everyMs)) write()
    }

    /**
     * Bytes the run downloaded that its progress does not show (the cloud's list, read before a file is sent): counted like the bytes it sent, and
     * written at once (a run that sends nothing after it has still used them).
     */
    @Synchronized
    fun read(bytes: Long) {
        if (bytes <= 0) return
        seen += bytes
        write()
    }

    /** The run ended: what was not written yet is. */
    @Synchronized
    fun close() = write()

    private fun write() {
        val sent = seen - counted
        if (sent <= 0) return
        counted = seen
        at = clock()
        if (!onWifi()) add(sent)
    }
}
