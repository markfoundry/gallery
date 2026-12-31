package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.backup.BackupStatus
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.sealedbucket.domain.BackupRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform

/**
 * Which files of this phone are backed up to the cloud **as they are now** (docs/CLOUD_GRID.md, "Backup marks"): the library ids whose
 * ledger row has the file's size and modified time now, and when each was copied. The rule is the one Free up space offers a file by
 * (`FreeUpRules.offer`): the file's key as a backup keys it (`BackupSelection.sources`, so two files that share a folder and a name are
 * `key#id`), the row's size and modified time equal to the file's, and a copy path in the row. So an edited or replaced file has no
 * mark until it is backed up again, and neither has a file in Trash, a file that is not in the library (a negative id: a photo that is
 * only in the cloud has its own badge), or anything when no cloud destination is set up ([NONE]).
 *
 * **A copy the bucket's last check found missing is no backup** (the Back up page's rule, `BackupStatus.cloudPresence`): such a file has
 * no mark and counts as not backed up, so nobody deletes the phone's file on the word of a tick. And while the rows or that list cannot
 * be read ([UNKNOWN]) nothing is said either way: no mark, no count, no file in the filter, no line in Info.
 *
 * Every folder is asked, not only the ones the backup takes now: a file backed up before its folder was taken off the list still has
 * its copy. Two files of one folder and name are always in one folder, so the `key#id` rule gives each the key a run gave it.
 *
 * Immutable; made off the main thread ([BackupMarksSource]) and read by the tiles as one set lookup each.
 */
class BackupMarks private constructor(
    /** The time each backed-up file was copied (epoch ms), by library id. */
    private val at: Map<Long, Long>,
    /** A cloud destination is set up: with false there are no marks, no chip and no line in Info. */
    val active: Boolean,
    /** Files a backup could take that are not backed up as they are now. */
    val notBackedUp: Int,
    private val insideFolder: String?,
    /** The rows were read: with false nothing is known, so nothing is called backed up or not backed up. */
    private val known: Boolean = true,
) {
    fun has(id: Long): Boolean = at.containsKey(id)

    /** When the file [id] was backed up as it is now (epoch ms), or null. */
    fun at(id: Long): Long? = at[id]

    val size: Int get() = at.size

    /** Whether the question "is it backed up" has an answer for [item] at all: a file a backup could take, with a destination set up. */
    fun applies(item: MediaItem): Boolean = active && known && BackupSelection.canBackUp(item, insideFolder)

    /** The files of [items] that a backup could take and that are not backed up as they are now: what the "Not backed up" chip shows. */
    fun notBackedUp(items: List<MediaItem>): List<MediaItem> = if (!active) items else items.filter { applies(it) && !has(it.id) }

    override fun equals(other: Any?): Boolean =
        other is BackupMarks && active == other.active && known == other.known && notBackedUp == other.notBackedUp && insideFolder == other.insideFolder && at == other.at

    override fun hashCode(): Int = at.hashCode() * 31 + notBackedUp

    companion object {
        /** No cloud destination: nothing is marked and nothing is counted. */
        val NONE = BackupMarks(emptyMap(), active = false, notBackedUp = 0, insideFolder = null)

        /** A destination is set up and its rows could not be read (yet): the chip counts nothing and its filter lists nothing. */
        val UNKNOWN = BackupMarks(emptyMap(), active = true, notBackedUp = 0, insideFolder = null, known = false)

        /**
         * The marks of [items] (the library as it is now) against [ledger] (the destination's rows by key). [lost]: the ids of the copies
         * the bucket's last check found missing (`CloudState.lostIds`); a row whose copy is one of them marks nothing.
         */
        fun of(items: List<MediaItem>, ledger: Map<String, BackupRecord>, insideFolder: String? = null, lost: Set<String> = emptySet()): BackupMarks {
            val isThere = BackupStatus.cloudPresence(lost)
            val sources = BackupSelection.sources(items, items.mapTo(HashSet()) { Albums.keyOf(it) }, insideFolder)
            val at = HashMap<Long, Long>(sources.size * 2)
            for (s in sources) {
                val row = ledger[s.key] ?: continue
                if (isThere != null && !isThere(row)) continue
                if (row.sizeBytes == s.sizeBytes && row.modifiedMs == s.modifiedMs && row.destPath.isNotBlank()) at[s.mediaId] = row.atMs
            }
            return BackupMarks(at, active = true, notBackedUp = sources.size - at.size, insideFolder = insideFolder)
        }
    }
}

/** Where the backup goes, as far as the marks need it: the cloud destination's ledger target (null: none set up) and the backup's own folder. */
data class MarksPlace(val target: String?, val insideFolder: String? = null)

/**
 * Makes the [BackupMarks] and keeps them current, never on the main thread: the destination's ledger rows and the bucket's list of lost
 * copies are read ([rows], [lost], blocking, on [io]) when the destination changes and when [ledgerChanged] or [lostChanged] ticks (a
 * check that finds a copy missing writes no row), **at most once every [COALESCE_MS]** (a backup writes a row a file:
 * a run of thousands is a handful of reads), and the marks are made again from the rows held when the library changes. **Marks equal to
 * the last ones publish nothing**, so no tile is drawn again for a read that changed nothing. With no cloud destination nothing is read
 * at all. Started only while something collects [marks] (Photos or the viewer is on).
 *
 * Nothing thrown here reaches the screen: a read that fails is no mark, and [warn] gets the class of what was thrown, never a name.
 */
class BackupMarksSource(
    scope: CoroutineScope,
    local: StateFlow<List<MediaItem>?>,
    place: Flow<MarksPlace>,
    ledgerChanged: Flow<*>,
    private val rows: (target: String) -> Map<String, BackupRecord>,
    private val lost: () -> Set<String> = { emptySet() },
    lostChanged: Flow<*> = flowOf(Unit),
    work: CoroutineDispatcher = Dispatchers.Default,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val warn: (String) -> Unit = {},
) {
    /** [rows] null: the rows or the lost list could not be read. */
    private class Read(val place: MarksPlace, val rows: Map<String, BackupRecord>?, val lost: Set<String>)

    private val read: Flow<Read> = combine(
        place.distinctUntilChanged(),
        combine(ledgerChanged, lostChanged) { _, _ -> }.conflate().transform {
            emit(Unit)
            delay(COALESCE_MS)
        },
    ) { p, _ -> p }.conflate().map { p -> p.target?.let { readOf(p, it) } ?: Read(p, null, emptySet()) }.flowOn(io)

    // The list of lost copies first: a row read after it can only be of a copy made since.
    private fun readOf(place: MarksPlace, target: String): Read = try {
        val gone = lost()
        Read(place, rows(target), gone)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        warn("marks: the backup's rows could not be read, ${e.javaClass.simpleName}")
        Read(place, null, emptySet())
    }

    val marks: StateFlow<BackupMarks> = combine(local, read) { items, r ->
        when {
            r.place.target == null -> BackupMarks.NONE
            // A destination is set up, but the library or the rows are not there (yet): no mark, and none taken for "not backed up".
            items == null || r.rows == null -> BackupMarks.UNKNOWN
            else -> BackupMarks.of(items, r.rows, r.place.insideFolder, r.lost)
        }
    }.conflate().distinctUntilChanged().flowOn(work).stateIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), BackupMarks.NONE)

    companion object {
        const val COALESCE_MS = 2_000L
        const val STOP_AFTER_MS = 5_000L
    }
}
