package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException

/** A Free up space notification: counts only, never a photo's name or the drive's, so it is safe on the lock screen. */
data class FreeUpNotice(val title: String, val text: String, val done: Int, val total: Int) {
    val indeterminate: Boolean get() = total <= 0
}

/** The notifications of the check (design 2.2): their channel, their ids and their words. */
object FreeUpNotices {
    const val CHANNEL_ID = "free_up"
    const val CHANNEL_NAME = "Free up space"
    const val CHANNEL_DESCRIPTION = "Progress of a check of your backup copies, and when it is done."

    /** One id each (NotificationIdsTest): the check while it runs, and the line it leaves when it is done. */
    const val NOTIFICATION_ID = 4126
    const val DONE_ID = 4127
    const val TITLE = "Checking copies"
    const val DONE_TITLE = "Free up space"
    const val STOP = "Stop"

    fun progress(p: CheckProgress?, locale: Locale = Locale.getDefault()): FreeUpNotice {
        if (p == null || p.total <= 0) return FreeUpNotice(TITLE, "Getting ready", 0, 0)
        val nf = NumberFormat.getIntegerInstance(locale)
        val done = p.done.coerceIn(0, p.total)
        val bytes = if (p.bytesTotal > 0) ", ${SizeFormat.bytes(p.bytesDone.coerceIn(0, p.bytesTotal), locale)} of ${SizeFormat.bytes(p.bytesTotal, locale)}" else ""
        return FreeUpNotice(TITLE, "${nf.format(done)} of ${nf.format(p.total)}$bytes", done, p.total)
    }

    /**
     * Whether a check that ended leaves [DONE_ID]: only when something is checked and no screen of the app is showing (the Free up
     * screen and the card show the result themselves; "Open <app> to finish" to someone looking at it says nothing).
     */
    fun doneWanted(verified: Int, appVisible: Boolean): Boolean = verified > 0 && !appVisible

    /** What a check that ended away from the screen leaves: "41 GB checked. Open <app> to finish". */
    fun done(bytes: Long, locale: Locale = Locale.getDefault()): FreeUpNotice =
        FreeUpNotice(DONE_TITLE, "${SizeFormat.bytes(bytes, locale)} checked. Open ${AppInfo.NAME} to finish", 0, 0)
}

/**
 * The line a permanent delete's confirm adds when items Free up space moved to Trash are among those to be deleted (design 4.4):
 * how many, when their copies were checked and against which drive, and whether that drive was looked at just now; and how many
 * it moved there after they changed, which have no checked copy. It states a past check, never that a copy is there now: a drive
 * can be changed or lost after it was read. [ofOne]: the confirm is for one photo (the viewer), so it speaks of "this photo".
 * [looking]: the drive's listing is being read for this confirm, so the line says so instead of what it found.
 */
object FreeUpTrashText {
    fun confirmLine(
        note: FreeUpTrashNote,
        locale: Locale = Locale.getDefault(),
        zone: TimeZone = TimeZone.getDefault(),
        ofOne: Boolean = false,
        looking: Boolean = false,
    ): String {
        if (note.unknown) return UNKNOWN
        val nf = NumberFormat.getIntegerInstance(locale)
        val parts = ArrayList<String>()
        // First: what a delete loses for good (the copy was not found in the bucket after the move).
        if (note.gone > 0) parts += goneLine(note.gone, nf, ofOne, note.goneElsewhere)
        if (note.count > 0) parts += freedLines(note, nf, locale, zone, ofOne, looking)
        if (note.changed > 0) {
            parts += when {
                ofOne -> "It was moved here by Free up space after it changed: it has no checked copy."
                else -> "${nf.format(note.changed)} of these ${if (note.changed == 1) "was" else "were"} moved here by Free up space after ${if (note.changed == 1) "it" else "they"} changed: ${if (note.changed == 1) "it has" else "they have"} no checked copy."
            }
        }
        val maybe = note.changedThenTrashed
        if (maybe > 0) {
            parts += when {
                ofOne -> "It may have been moved here by Free up space or another app after it changed: it has no checked copy."
                else -> "${nf.format(maybe)} of these may have been moved here by Free up space or another app after ${if (maybe == 1) "it" else "they"} changed: ${if (maybe == 1) "it has" else "they have"} no checked copy."
            }
        }
        return parts.joinToString(" ")
    }

    private fun freedLines(note: FreeUpTrashNote, nf: NumberFormat, locale: Locale, zone: TimeZone, ofOne: Boolean, looking: Boolean): List<String> {
        val one = note.count == 1
        val copies = if (one) "copy" else "copies"
        val drive = note.destination.ifBlank {
            when {
                one -> "the drive it was backed up to"
                note.mixed -> "the drive or cloud they were backed up to"
                else -> "the drive they were backed up to"
            }
        }
        val dates = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).apply { timeZone = zone }
        val first = dates.format(Date(note.firstCheckedMs))
        val last = dates.format(Date(note.lastCheckedMs))
        val `when` = when {
            note.firstCheckedMs <= 0 || note.lastCheckedMs <= 0 -> ""
            first == last -> " on $first"
            else -> " between $first and $last"
        }
        val freed = when {
            ofOne -> "Free up space moved this here."
            one -> "1 of these was freed up."
            else -> "${nf.format(note.count)} of these were freed up."
        }
        // A bucket's photo whose copy could not be looked at after its move, alone or among a drive's.
        val which = if (note.notLookedElsewhere) "that" else "your"
        val notLooked = when {
            note.notLookedAfter <= 0 -> null
            one -> "Its copy could not be looked at in $which cloud after the move."
            else -> "${nf.format(note.notLookedAfter)} of them could not be looked at in $which cloud after the move."
        }
        // A bucket is never looked at for a confirm: when they were verified there, and that it is not looked at now (never "not connected").
        if (note.bucket) {
            // Moved on a Quick check: the copy was not read back, so "verified against" is never said of it, and how it was checked is.
            val quick = note.quick > 0
            val how = when {
                !quick -> null
                note.count == 1 -> "That check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
                note.quick == 1 -> "For 1 of them the check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
                else -> "For ${nf.format(note.quick)} of them the check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
            }
            // Some of the backup's own bucket and some of one it no longer uses: each group is said as it is.
            val own = note.count - note.elsewhereCount
            if (note.elsewhere && note.elsewhereCount > 0 && own > 0) {
                val ours = when {
                    quick -> if (own == 1) "1 was checked in your cloud$`when`." else "${nf.format(own)} were checked in your cloud$`when`."
                    own == 1 -> "1 was verified against its copy in your cloud$`when`."
                    else -> "${nf.format(own)} were verified against their copies in your cloud$`when`."
                }
                val verb = if (quick) "checked" else "verified"
                val old = if (note.elsewhereCount == 1) {
                    "1 was $verb in a cloud, or under a key, that your backup no longer uses, so it is not looked at."
                } else {
                    "${nf.format(note.elsewhereCount)} were $verb in a cloud, or under a key, that your backup no longer uses, so they are not looked at."
                }
                return listOfNotNull(freed, ours, old, how, notLooked, note.refusedNow?.let(::bucketCannotBeUsed) ?: BUCKET_NOT_LOOKED)
            }
            if (note.elsewhere) {
                val verified = when {
                    quick -> if (one) "It was checked in the cloud it was backed up to$`when`." else "They were checked in the cloud they were backed up to$`when`."
                    one -> "It was verified against its copy in the cloud it was backed up to$`when`."
                    else -> "They were verified against their copies in the cloud they were backed up to$`when`."
                }
                return listOfNotNull(freed, verified, how, notLooked, BUCKET_ELSEWHERE)
            }
            val verified = when {
                quick -> if (one) "It was checked in your cloud$`when`." else "They were checked in your cloud$`when`."
                one -> "It was verified against its copy in your cloud$`when`."
                else -> "They were verified against their copies in your cloud$`when`."
            }
            return listOfNotNull(freed, verified, how, notLooked, note.refusedNow?.let(::bucketCannotBeUsed) ?: BUCKET_NOT_LOOKED)
        }
        val checked = if (one) "It was checked against its copy on $drive$`when`." else "They were checked against their copies on $drive$`when`."
        val its = if (one) "its copy was" else "the copies were"
        val now = when {
            looking && note.destination.isNotBlank() -> listOf("Looking at ${note.destination} now.")
            !note.looked && note.destination.isBlank() -> listOf("${its.replaceFirstChar { it.uppercase() }} not looked at now.")
            !note.looked -> listOf("${note.destination} is not connected or could not be read, so $its not looked at now.")
            note.notFound == 0 && note.notListed == 0 ->
                listOf(if (one) "Just now ${note.destination} listed the copy with the same size." else "Just now ${note.destination} listed every copy with the same size.")
            else -> listOfNotNull(
                if (note.notFound > 0) (if (one) "Just now the copy was missing on ${note.destination} or had another size." else "Just now ${nf.format(note.notFound)} of the copies were missing on ${note.destination} or had another size.") else null,
                if (note.notListed > 0) (if (one) "The copy could not be looked at." else "${nf.format(note.notListed)} of the copies could not be looked at.") else null,
            )
        }
        return listOf(freed, checked) + now + listOfNotNull(notLooked)
    }

    /**
     * Photos in Trash whose copy was not found in the bucket after their move: said plainly, first, and what a delete means for them.
     * [elsewhere]: some were moved against a bucket or key the backup no longer uses, so the bucket is the one they were backed up to.
     */
    private fun goneLine(n: Int, nf: NumberFormat, ofOne: Boolean, elsewhere: Boolean): String {
        val bucket = when {
            !elsewhere -> "your cloud"
            ofOne || n == 1 -> "the cloud it was backed up to"
            else -> "the cloud they were backed up to"
        }
        return when {
            ofOne -> "Its copy was not found in $bucket after Free up space moved it here, so it has no copy there. Deleting it is permanent, and nothing can bring it back."
            n == 1 -> "1 of these has no copy in $bucket: it was not found there after Free up space moved it here. Deleting it is permanent, and nothing can bring it back."
            else -> "${nf.format(n)} of these have no copy in $bucket: they were not found there after Free up space moved them here. Deleting them is permanent, and nothing can bring them back."
        }
    }

    /** The bucket's line in place of a look: a confirm never reads the bucket (sealed-bucket/spec/CLOUD_DELETE.md section 11). */
    const val BUCKET_NOT_LOOKED = "Your cloud is not looked at for this."

    /** A bucket's note when that bucket or its key is not the backup's now. */
    const val BUCKET_ELSEWHERE = "Your backup no longer uses that cloud or key, so it is not looked at."

    /**
     * The backup's bucket that cannot be used now ([RefusedBucket]), said where its photos are (a confirm, Freed up): the fix when it is
     * the consent, else where to see why.
     */
    fun bucketCannotBeUsed(r: FreeUpRefusal): String =
        if (r == FreeUpRefusal.BUCKET_NO_CONSENT) "Your cloud cannot be used now: cloud backup is not allowed. Allow this cloud in Backup."
        else "Your cloud cannot be used now. Open Backup to see why."

    /** When Free up space could not tell (its list or the Trash could not be read): the confirm asks and says so, rather than say nothing. */
    const val UNKNOWN = "Free up space could not tell whether any of these were freed up."

    /**
     * The shell's line at start when photos Free up space moved to Trash had changed since their check (design 3.3), shown a moment
     * before it asks Android to take them out of Trash (Android's dialog follows unless media management is on).
     */
    fun changedAtStart(n: Int, locale: Locale = Locale.getDefault()): String =
        if (n == 1) "A photo changed while Free up space moved it to Trash. It has no checked copy, so it is being put back."
        else "${NumberFormat.getIntegerInstance(locale).format(n)} photos changed while Free up space moved them to Trash. They have no checked copy, so they are being put back."

    /** Within this of Android's deleting them, [changedThenTrashed] says so as now. */
    const val SOON_MS = 3L * 24 * 60 * 60 * 1000

    /**
     * Photos Free up space, or another app, may have moved to Trash after they changed ([FreeUpWhy.CHANGED_THEN_TRASHED]): never put
     * back by itself (the trash may be the Vault's), so the owner is told where they are and until when. [endsSec]: the earliest day
     * Android deletes one of them ([FreeUpSummary.changedThenTrashedEndsSec]; they may have been in Trash for weeks before this was seen),
     * said as now within [SOON_MS] of [nowMs]; 0 when not known ("for up to 30 days"). The shell at start and the Free up pages.
     */
    fun changedThenTrashed(n: Int, endsSec: Long, nowMs: Long, locale: Locale = Locale.getDefault(), zone: ZoneId = ZoneId.systemDefault()): String {
        val one = n == 1
        val head = if (one) "1 photo may have been moved to Trash by Free up space or another app after it changed."
        else "${NumberFormat.getIntegerInstance(locale).format(n)} photos may have been moved to Trash by Free up space or another app after they changed."
        val day = DateTimeFormatter.ofPattern("d MMM", locale).format(Instant.ofEpochSecond(endsSec).atZone(zone))
        val them = if (one) "it" else "them"
        return head + when {
            endsSec <= 0 -> if (one) " Check Trash; it stays there for up to 30 days." else " Check Trash; they stay there for up to 30 days."
            endsSec * 1000 - nowMs <= SOON_MS ->
                " Android deletes $them for good from $day. Check Trash now, and restore ${if (one) "it to keep it" else "those you want to keep"}."
            else -> " Check Trash: Android deletes $them by itself from $day."
        }
    }

    /**
     * The shell's one line at start (a second one would take the first's place): [changed] being put back ([changedAtStart]), then
     * [changedThenTrashed]'s with [endsSec]; each only when it is not 0. It is said by the start whose settle filed them, once: a shell
     * that could not show it then does not say it again (the Free up pages and a delete's confirm still do).
     */
    fun atStart(changed: Int, changedThenTrashed: Int, endsSec: Long, nowMs: Long, locale: Locale = Locale.getDefault(), zone: ZoneId = ZoneId.systemDefault()): String =
        listOfNotNull(
            changedAtStart(changed, locale).takeIf { changed > 0 },
            changedThenTrashed(changedThenTrashed, endsSec, nowMs, locale, zone).takeIf { changedThenTrashed > 0 },
        ).joinToString(" ")
}

/**
 * What a permanent delete's confirm shows from Free up space (the Trash screen and the viewer): its [note], or [unknown] when its
 * list or the Trash could not be read ([FreeUpTrashNote.unknown]). Either one makes the confirm ask whatever the "confirm permanent delete" setting says ([ask]).
 * [looking]: the quick note, shown while the drive's listing is read ([of] with look, which then takes its place).
 */
data class DeleteNote(val note: FreeUpTrashNote?, val unknown: Boolean = false, val looking: Boolean = false) {
    /** The confirm's extra line; null when Free up space has nothing to say. */
    fun line(ofOne: Boolean = false): String? = when {
        unknown -> FreeUpTrashText.UNKNOWN
        note != null -> FreeUpTrashText.confirmLine(note, ofOne = ofOne, looking = looking)
        else -> null
    }

    companion object {
        /** [engine]'s note for [ids], quick ([FreeUpEngine.trashNote]) or with the drive's listing ([FreeUpEngine.trashLook]). Never throws but to cancel. */
        suspend fun of(engine: FreeUpEngine, ids: Collection<Long>, look: Boolean = false): DeleteNote = try {
            val note = if (look) engine.trashLook(ids) else engine.trashNote(ids)
            if (note?.unknown == true) DeleteNote(null, unknown = true) else DeleteNote(note)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DeleteNote(null, unknown = true)
        }

        /** The confirm asks: Free up space moved some of them there (or cannot tell), or the user asked to be asked. */
        fun ask(note: DeleteNote, setting: Boolean): Boolean = note.note != null || note.unknown || setting

        /**
         * Whether the drive is worth a look for this confirm: some of them were freed up (a changed one has no copy to look at), against a
         * drive (a bucket is never looked at here, so the confirm never says "Looking at" it).
         */
        fun looks(note: DeleteNote): Boolean = note.note?.let { it.count > 0 && !it.bucket } ?: false

        /** What the confirm shows once the look ended: the looked note, or the quick one (not looked) when the look failed. */
        fun after(quick: DeleteNote, looked: DeleteNote): DeleteNote = if (looked.note != null) looked else quick.copy(looking = false)
    }
}
