package com.markfoundry.gallery.cloudgrid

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
) {
    fun has(id: Long): Boolean = at.containsKey(id)

    /** When the file [id] was backed up as it is now (epoch ms), or null. */
    fun at(id: Long): Long? = at[id]

    val size: Int get() = at.size

    /** Whether the question "is it backed up" has an answer for [item] at all: a file a backup could take, with a destination set up. */
    fun applies(item: MediaItem): Boolean = active && BackupSelection.canBackUp(item, insideFolder)

    /** The files of [items] that a backup could take and that are not backed up as they are now: what the "Not backed up" chip shows. */
    fun notBackedUp(items: List<MediaItem>): List<MediaItem> = if (!active) items else items.filter { applies(it) && !has(it.id) }

    override fun equals(other: Any?): Boolean =
        other is BackupMarks && active == other.active && notBackedUp == other.notBackedUp && insideFolder == other.insideFolder && at == other.at

    override fun hashCode(): Int = at.hashCode() * 31 + notBackedUp

    companion object {
        /** No cloud destination: nothing is marked and nothing is counted. */
        val NONE = BackupMarks(emptyMap(), active = false, notBackedUp = 0, insideFolder = null)

        /** The marks of [items] (the library as it is now) against [ledger] (the destination's rows by key). */
        fun of(items: List<MediaItem>, ledger: Map<String, BackupRecord>, insideFolder: String? = null): BackupMarks {
            val sources = BackupSelection.sources(items, items.mapTo(HashSet()) { Albums.keyOf(it) }, insideFolder)
            val at = HashMap<Long, Long>(sources.size * 2)
            for (s in sources) {
                val row = ledger[s.key] ?: continue
                if (row.sizeBytes == s.sizeBytes && row.modifiedMs == s.modifiedMs && row.destPath.isNotBlank()) at[s.mediaId] = row.atMs
            }
            return BackupMarks(at, active = true, notBackedUp = sources.size - at.size, insideFolder = insideFolder)
        }
    }
}

/** Where the backup goes, as far as the marks need it: the cloud destination's ledger target (null: none set up) and the backup's own folder. */
data class MarksPlace(val target: String?, val insideFolder: String? = null)

/**
 * Makes the [BackupMarks] and keeps them current, never on the main thread: the destination's ledger rows are read ([rows], blocking, on
 * [io]) when the destination changes and when [ledgerChanged] ticks, **at most once every [COALESCE_MS]** (a backup writes a row a file:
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
    work: CoroutineDispatcher = Dispatchers.Default,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val warn: (String) -> Unit = {},
) {
    private class Read(val place: MarksPlace, val rows: Map<String, BackupRecord>?)

    private val read: Flow<Read> = combine(
        place.distinctUntilChanged(),
        ledgerChanged.conflate().transform {
            emit(Unit)
            delay(COALESCE_MS)
        },
    ) { p, _ -> p }.conflate().map { p -> Read(p, p.target?.let(::rowsOf)) }.flowOn(io)

    private fun rowsOf(target: String): Map<String, BackupRecord>? = try {
        rows(target)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        warn("marks: the backup's rows could not be read, ${e.javaClass.simpleName}")
        null
    }

    val marks: StateFlow<BackupMarks> = combine(local, read) { items, r ->
        when {
            r.place.target == null -> BackupMarks.NONE
            // A destination is set up, but the library or the rows are not there (yet): no mark, and none taken for "not backed up".
            items == null || r.rows == null -> EMPTY
            else -> BackupMarks.of(items, r.rows, r.place.insideFolder)
        }
    }.conflate().distinctUntilChanged().flowOn(work).stateIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), BackupMarks.NONE)

    companion object {
        const val COALESCE_MS = 2_000L
        const val STOP_AFTER_MS = 5_000L

        /** A destination with nothing known yet. */
        val EMPTY = BackupMarks.of(emptyList(), emptyMap())
    }
}
