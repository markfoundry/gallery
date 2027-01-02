package com.markfoundry.gallery.backup.selected

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.cloud.engine.planOnEngine
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupSkip

/**
 * What the phone says at the moment "Back up" is tapped on a selection. [covered]: the item is in a blurred folder and not shown now.
 * [records] and [skipped] are the ledger's for the destination; [isThere] is false for a copy the destination is known to have lost, judged by its place
 * alone.
 */
class AskFacts(
    val config: BackupConfig,
    val library: List<MediaItem>,
    val covered: (MediaItem) -> Boolean,
    val records: Map<String, BackupRecord>,
    val skipped: Map<String, BackupSkip>,
    val isThere: (BackupRecord) -> Boolean = { true },
    val link: Link,
    val restoring: Boolean,
    val vaultImport: Boolean,
    val runGoing: Boolean,
    /** Files whose copy was deleted from the backup on purpose: a selection does not send them again. */
    val removed: Map<String, BackupRemoved> = emptyMap(),
)

/** The chosen items, sorted: what goes into the set ([items], with its counts), and what does not and why, by library id. */
class Sorted(
    val items: List<SelectedItem>,
    val photos: Int,
    val videos: Int,
    val bytes: Long,
    /** The ledger has them, unchanged since. */
    val already: List<Long>,
    /** The destination refused them for their size and they have not changed. */
    val tooBig: List<Long>,
    val refused: Map<Long, SelectedRefusal>,
)

sealed interface AskPlan {
    data object NoDestination : AskPlan

    /** A restore from the bucket goes: a backup never runs beside it. */
    data object Restoring : AskPlan

    /** An import into the Vault is not finished: its originals are still in the library and must not be copied. */
    data object VaultFirst : AskPlan

    /** The phone has no room to read the backup's list or to write the request down ([SelectedBackups.ask] says it; nothing is queued). */
    data object PhoneFull : AskPlan

    /** The backup engine cannot be used, so what waits is not known: nothing is queued. */
    data object CannotRun : AskPlan
    class NothingToDo(val sorted: Sorted) : AskPlan

    /** A bucket, the phone on mobile data, and nobody said yet whether this selection may use it: asked once, before anything is kept or sent. */
    class MobileData(val sorted: Sorted) : AskPlan

    /** [queued]: a run is going, this waits behind it. [waitsForWifi]: it is for a bucket and starts once the phone is on an unmetered network. */
    class Go(val sorted: Sorted, val queued: Boolean, val mobileData: Boolean, val waitsForWifi: Boolean) : AskPlan
}

/** The rules of "Back up" for a selection, before anything is written or queued. Pure Kotlin. */
object SelectedAsk {
    /**
     * [mobileData]: the answer to the question about mobile data, null while it was not asked. Backing up is not destructive, so nothing else is
     * asked; what cannot go is left out and said.
     */
    fun plan(chosen: List<MediaItem>, facts: AskFacts, mobileData: Boolean?): AskPlan {
        if (!facts.config.hasDestination) return AskPlan.NoDestination
        if (facts.restoring) return AskPlan.Restoring
        if (facts.vaultImport) return AskPlan.VaultFirst
        val sorted = sort(chosen, facts) ?: return AskPlan.CannotRun
        if (sorted.items.isEmpty()) return AskPlan.NothingToDo(sorted)
        val cloud = facts.config.isCloud
        if (cloud && facts.link == Link.METERED && mobileData == null) return AskPlan.MobileData(sorted)
        val allowed = cloud && mobileData == true
        return AskPlan.Go(sorted, queued = facts.runGoing, mobileData = allowed, waitsForWifi = cloud && !allowed && facts.link != Link.UNMETERED)
    }

    /** Null: what waits is not known, as the engine cannot be used. */
    fun sort(chosen: List<MediaItem>, facts: AskFacts): Sorted? {
        val own = facts.config.folderOnThisPhone
        val refused = LinkedHashMap<Long, SelectedRefusal>()
        val taken = HashSet<Long>()
        for (item in chosen) {
            val why = refusalOf(item, own, facts.covered)
            if (why != null) refused[item.id] = why else taken += item.id
        }
        // The same sources, with the same keys, as the run will make of them.
        val sources = BackupSelection.explicit(facts.library, taken, own)
        val lost = facts.records.values.filterNot(facts.isThere).mapTo(HashSet()) { it.destPath.removePrefix("o/") }
        val plan = LedgerFacts(facts.records, facts.skipped, facts.removed).planOnEngine(sources, lost) ?: return null
        val pending = plan.pending.mapTo(HashSet()) { it.mediaId }
        val already = ArrayList<Long>()
        val tooBig = ArrayList<Long>()
        val items = ArrayList<SelectedItem>()
        var videos = 0
        var bytes = 0L
        for (s in sources) {
            when {
                s.mediaId in pending -> {
                    items += SelectedItem(s.mediaId, s.key, s.sizeBytes, s.modifiedMs)
                    if (s.mime.startsWith("video/")) videos++
                    bytes += s.sizeBytes
                }
                // Asked before the ledger's copied row, as the planner does.
                facts.removed[s.key]?.let { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs && !it.again } == true -> refused[s.mediaId] = SelectedRefusal.DELETED_FROM_CLOUD
                facts.records[s.key]?.let { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs } == true -> already += s.mediaId
                else -> tooBig += s.mediaId
            }
        }
        // Chosen from a list that is older than the library (deleted a moment ago): not there to back up.
        val found = sources.mapTo(HashSet()) { it.mediaId }
        for (id in taken) if (id !in found) refused[id] = SelectedRefusal.NOT_IN_LIBRARY
        return Sorted(items, items.size - videos, videos, bytes, already, tooBig, refused)
    }

    private fun refusalOf(item: MediaItem, ownFolder: String?, covered: (MediaItem) -> Boolean): SelectedRefusal? = when {
        item.id < 0 || item.source != null -> SelectedRefusal.NOT_IN_LIBRARY
        item.expiresSec > 0 -> SelectedRefusal.IN_TRASH
        ownFolder != null && BackupSelection.isInside(item.relativePath, ownFolder) -> SelectedRefusal.BACKUP_FOLDER
        covered(item) -> SelectedRefusal.COVERED
        else -> null
    }
}
