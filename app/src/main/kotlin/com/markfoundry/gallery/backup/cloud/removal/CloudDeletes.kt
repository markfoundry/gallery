package com.markfoundry.gallery.backup.cloud.removal

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import kotlinx.coroutines.flow.StateFlow

/** One item the user chose to delete from the cloud, as the sheet showed it: an object id, never a name. */
data class DeleteItem(
    val id: String,
    val sizeBytes: Long,
    val isVideo: Boolean,
    val onPhone: Boolean,
    // For the list of deleted items, which the cloud's list no longer says these of: when it was taken, and whether it was private.
    val takenMs: Long = 0,
    val isPrivate: Boolean? = null,
    // The mark of the folder it was backed up from ([folderPrint]): a folder marked private later still blurs it.
    val folderPrint: String? = null,
)

/** What this phone keeps of a deleted item's folder: enough to tell that it is one marked private now, and no name. */
fun folderPrint(folder: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(folder.toByteArray(Charsets.UTF_8)).take(16).joinToString("") { "%02x".format(it) }

/** What a request was answered with. Saved means saved on this phone: nothing has reached the cloud yet. */
sealed interface DeleteAsked {
    data class Saved(val count: Int) : DeleteAsked

    /**
     * Nothing was saved. [why]: the destination's own reason, or null when the request itself could not be taken. [alreadyAsked]: how many of
     * the items an earlier request that still waits names (one of them refuses the whole request, and asking again does not change that).
     */
    data class Refused(val why: CloudWhy? = null, val alreadyAsked: Int = 0) : DeleteAsked
}

/**
 * What Cancel on the card did. [cancelled]: items taken back, of which nothing reached the cloud. [startedDeletes] and [startedErases]: items a
 * run had already started on (or finished), which no cancel takes back: asking again changes nothing for them. A put back that waits is
 * never cancelled from the card and is in none of the three.
 */
data class DeleteCancelled(val cancelled: Int, val startedDeletes: Int = 0, val startedErases: Int = 0) {
    val started: Int get() = startedDeletes + startedErases
}

/** Why what was asked has not been done yet. */
enum class DeleteWait {
    /** No run has looked at it yet, or the cloud could not be reached: it goes on Wi-Fi. */
    NETWORK,

    /** A backup or a restore is going. */
    BUSY,

    /** The cloud gave no time that can be read. */
    TIME,

    /** The cloud has not confirmed the change of its version file. */
    CONFIRM,

    /** The cloud refused, holds another backup or is of a newer format ([DeletesState.refused]). */
    CANNOT,
}

/**
 * What the last run did, in counts and sizes only. [held]: deleted and kept for [holdDays]; [erasing]: deleted and to be erased within a day;
 * [erased]: objects that are gone from the cloud now. A size is null when the size of any of its items is not known on this phone.
 */
data class DeleteResult(
    val held: Int = 0,
    val heldBytes: Long? = null,
    val holdDays: Int = CloudDeleteRules.HOLD_DAYS,
    val erasing: Int = 0,
    val erased: Int = 0,
    val erasedBytes: Long? = null,
    val putBack: Int = 0,
    val putBackElsewhere: Int = 0,
    val erasedElsewhere: Int = 0,
    val erasedBefore: Int = 0,
    val tooLate: Int = 0,
    /** The key in use cannot erase: what was "erased" is hidden and still stored. */
    val cannotErase: Boolean = false,
    /** Part of the cloud's list cannot be read: nothing is erased until it can. */
    val erasePaused: Boolean = false,
) {
    val nothing: Boolean get() = held + erasing + erased + putBack + putBackElsewhere + erasedElsewhere + erasedBefore + tooLate == 0 && !cannotErase && !erasePaused
}

/** What waits and what the last run did, for the card in the Cloud library. Counts only. */
data class DeletesState(
    /** Items asked to be deleted or erased that no run has applied yet. */
    val waitingDeletes: Int = 0,
    val waitingPutBacks: Int = 0,
    /** Of the deletes and erases, the ones no run has started on: Cancel takes exactly these back. Never a put back. */
    val cancellable: Int = 0,
    val wait: DeleteWait = DeleteWait.NETWORK,
    val refused: CloudWhy? = null,
    val result: DeleteResult? = null,
    /** Of the deletes and erases, the ones a run has started on (its line is recorded or stored): they may be applied in the cloud already. */
    val begunDeletes: Int = 0,
) {
    val waiting: Int get() = waitingDeletes + waitingPutBacks
}

/** Where a deleted item is. */
enum class HeldKind {
    /** Hidden everywhere, its files kept until its time: it can be put back, or erased now. */
    HELD,

    /** Its time has come, less than a day ago: it can still be put back. */
    BEING_ERASED,

    /** Its time came more than a day ago: it is erased by the next run, or is already. */
    DUE,

    /**
     * This phone's own run left its files alone (something of it was written late, or its delete was stored in the cloud less than a day ago,
     * and a later run may erase it): it can be put back, or erased now.
     */
    KEPT,

    /** Erased from the cloud, and its file is still on this phone. */
    ERASED_ON_PHONE,
}

/**
 * One deleted item as the list shows it. [atMs] and [purgeAfterMs] are the line of the cloud's list that was shown: a put back or an erase is asked
 * for with exactly these, and does nothing when another line has won since. [phoneKey]: the ledger's key of a file on this phone that held this
 * copy (null: none known). [asked]: a request for it waits (no button until it is applied).
 */
data class HeldItem(
    val id: String,
    val atMs: Long,
    val purgeAfterMs: Long,
    val kind: HeldKind,
    val sizeBytes: Long? = null,
    val isVideo: Boolean? = null,
    val phoneKey: String? = null,
    val againAsked: Boolean = false,
    val asked: Boolean = false,
    /** As this phone noted them when it deleted the item; null: deleted on another device or before they were noted, so not known. */
    val dateTakenMs: Long? = null,
    val isPrivate: Boolean? = null,
    val folderPrint: String? = null,
) {
    val onPhone: Boolean get() = phoneKey != null
    val canPutBack: Boolean get() = !asked && kind in setOf(HeldKind.HELD, HeldKind.BEING_ERASED, HeldKind.KEPT)
    val canEraseNow: Boolean get() = !asked && kind in setOf(HeldKind.HELD, HeldKind.KEPT)

    /** Only once it can no longer be put back: until then a put back brings the same copy back and sends nothing. */
    val canBackUpAgain: Boolean get() = !asked && !againAsked && phoneKey != null && kind in setOf(HeldKind.DUE, HeldKind.ERASED_ON_PHONE)
}

/** The deleted items. [known] false: the cloud's list was not read whole in this visit, so nothing is listed and nothing can be asked. */
data class HeldList(val known: Boolean, val items: List<HeldItem> = emptyList(), val cannotErase: Boolean = false)

/**
 * Deleting from the cloud, as the screens see it: every call saves a request on this phone or reads what is saved. **Nothing here reaches the cloud**;
 * the saved requests are applied later by the app's one worker, on Wi-Fi, never beside a backup or a restore.
 */
interface CloudDeletes {
    val state: StateFlow<DeletesState>

    /** Reads what waits and the last result again. */
    fun refresh()

    /** No delete has reached this cloud yet as far as this phone saw: the first one makes older versions of the app unable to open the backup. */
    suspend fun firstDelete(): Boolean

    /** Delete [items] from the cloud, kept for [CloudDeleteRules.HOLD_DAYS] days. Refused for no item. */
    suspend fun delete(items: List<DeleteItem>): DeleteAsked

    /** What the cloud's list read in this visit says was deleted, with what this phone knows of each. */
    suspend fun held(): HeldList

    suspend fun putBack(items: List<HeldItem>): DeleteAsked

    /** Erase [items] within a day. No undo. */
    suspend fun eraseNow(items: List<HeldItem>): DeleteAsked

    /** The phone's file of [item] is sent again as a new copy by the next backup. */
    suspend fun backUpAgain(item: HeldItem): Boolean

    /**
     * Takes back every delete and erase no run has started on, and says how many, and how many a run had started on. **A put back that waits
     * is left alone**: dropped, its item would be erased when its hold ends. Null: the saved requests could not be opened now, nothing changed.
     */
    suspend fun cancel(): DeleteCancelled?

    /** The last result was read: its card goes. */
    fun dismissResult()
}

/** The rules of the delete screens that decide something. Pure, so each is a unit test. */
object CloudDeleteRules {
    /** How long a deleted item is kept before its files are erased (owner decision D1). */
    const val HOLD_DAYS = 30

    const val DAY_MS = 86_400_000L

    /** [typed] is exactly the count, as plain digits (spaces around it do not matter). Nothing else passes: no sign, no words, no zero items. */
    fun typedMatches(typed: String, count: Int): Boolean {
        val t = typed.trim()
        return count > 0 && t.isNotEmpty() && t.length <= 9 && t.all { it in '0'..'9' } && t.toInt() == count
    }

    /**
     * Whether the red button works: something is chosen and its count was typed. Asked for every delete and every erase, so one tap never deletes,
     * and neither does "select all" followed by one tap. (Decision D6 asks it only for an erase of items with no copy on this phone: this is stricter.)
     */
    fun mayConfirm(count: Int, typed: String): Boolean = typedMatches(typed, count)

    /** More than this many items, or more than a quarter of the library, is said to be a large part of the backup. */
    const val LARGE_COUNT = 500

    fun largePart(count: Int, librarySize: Int): Boolean = count > LARGE_COUNT || (librarySize > 0 && count * 4L > librarySize)

    /** Whole days until [purgeAfterMs], never under 1 while the time has not come. */
    fun daysLeft(purgeAfterMs: Long, nowMs: Long): Int = (((purgeAfterMs - nowMs) + DAY_MS - 1) / DAY_MS).toInt().coerceAtLeast(1)

    /** What one line of the cloud's list reads as on this phone at [nowMs]; null: erased and no file of it is here, so it is not listed. */
    fun kindOf(purgeAfterMs: Long, nowMs: Long, erased: Boolean, kept: Boolean, onPhone: Boolean): HeldKind? = when {
        erased -> if (onPhone) HeldKind.ERASED_ON_PHONE else null
        purgeAfterMs > nowMs -> HeldKind.HELD
        nowMs - purgeAfterMs < DAY_MS -> HeldKind.BEING_ERASED
        kept -> HeldKind.KEPT
        else -> HeldKind.DUE
    }

    /** One line of the list: an id, when it was deleted and when its files may go. */
    data class Line(val id: String, val atMs: Long, val purgeAfterMs: Long)

    /** What this phone knows besides the list. [phoneKeys]: object id to the ledger key of a file here that held it, and whether "Back up again" was asked. */
    class Known(
        val erased: Set<String> = emptySet(),
        val kept: Set<String> = emptySet(),
        val phoneKeys: Map<String, Pair<String, Boolean>> = emptyMap(),
        val asked: Set<String> = emptySet(),
        val sizes: Map<String, Pair<Long, Boolean>> = emptyMap(),
    )

    /** The list the screen shows: what can still be put back first, soonest erased first within each kind. */
    fun held(lines: Collection<Line>, known: Known, nowMs: Long): List<HeldItem> = lines.mapNotNull { line ->
        val phone = known.phoneKeys[line.id]
        val kind = kindOf(line.purgeAfterMs, nowMs, line.id in known.erased, line.id in known.kept, phone != null) ?: return@mapNotNull null
        val size = known.sizes[line.id]
        HeldItem(line.id, line.atMs, line.purgeAfterMs, kind, size?.first, size?.second, phone?.first, againAsked = phone?.second == true, asked = line.id in known.asked)
    }.sortedWith(compareBy({ it.kind.ordinal }, { it.purgeAfterMs }, { it.id }))

    /** The bytes of [ids] when the size of every one is known, else null: a sum that leaves some out would be a false number. */
    fun bytesOf(ids: Collection<String>, sizes: (String) -> Long?): Long? {
        var sum = 0L
        for (id in ids) sum += sizes(id) ?: return null
        return sum
    }
}
