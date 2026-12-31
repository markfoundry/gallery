package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.data.MediaItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow

/** The fixed numbers of Free up space (docs/FREE_UP_SPACE.md). */
object FreeUpLimits {
    /** A drive check stays valid this long: a computer can change a file on a stick. Past it the item is checked again. */
    const val VALID_MS = 24L * 60 * 60 * 1000

    /** At most this many items in one Trash request: the size the HEIC converter uses and was seen working. */
    const val BATCH_SIZE = 200

    /** Android 16's own cap on Uris per request (an IllegalArgumentException above it), treated as a hard cap on every version. */
    const val MAX_URIS = 2000

    /** The age choices of the Choose screen, in days. */
    val AGE_CHOICES: List<Int> = listOf(7, 30, 90, 365)

    /**
     * A Quick check reads one copy back for every this many it passes on the cloud's word (about 5%, and far more than one in a
     * Trash request of [BATCH_SIZE]): the items wait together until that one is read, so none is checked without it.
     */
    const val QUICK_WINDOW = 20

    /** A cloud copy over this many bytes (32 MiB) is spot-checked unless "Check videos in full" is on: the cloud package's own limit (`BucketCopies.readBack`). */
    const val SPOT_OVER = 32L shl 20
    const val DEFAULT_AGE_DAYS = 30

    /** Never under a week, whatever is asked. */
    const val MIN_AGE_DAYS = 7

    /** Anything modified this recently stays (it may still be being written, or shared). */
    const val CHANGED_WITHIN_MS = 24L * 60 * 60 * 1000

    /**
     * A copy written this recently is not checked: reading it back could come from the phone's memory and not the drive. It must
     * also have been written before the phone last started or before the drive was last seen unplugged ([FreeUpFacts]).
     */
    const val COPY_SETTLE_MS = 24L * 60 * 60 * 1000

    /** Android keeps an item in Trash this long, and sets its DATE_EXPIRES that far after the moment it was trashed (measured). */
    const val TRASH_KEEPS_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * A trash found after a request whose answer was not seen counts as that request's Allow when it happened within this long
     * after the request was sent and no other Trash request of this app went out since ([FreeUpRules.noOtherTrashSince], [InAppTrash]:
     * after a Deny, the Vault trashes the same bytes). Later, the Vault, JPG to HEIC or the user may have trashed the same bytes: it is
     * taken as a dialog answered late only within [LATE_CLAIM_MS], with no other request since and the checked bytes read there
     * ([FreeUpRules.mayBeLateAllow]).
     */
    const val LATE_ALLOW_MS = 10L * 60 * 1000

    /** How many times a check's work may run before its long reads are no longer tried ([FreeUpRules.longReadsNow]). */
    const val LONG_READ_TRIES = 3

    /** The longest a dialog of ours is taken to have stayed up: a trash later than this after the request is never ours. */
    const val LATE_CLAIM_MS = 24L * 60 * 60 * 1000

    /**
     * This much before the request was first written still counts as its answer: DATE_EXPIRES is in whole seconds. The window starts
     * at [FreeUpRecord.firstSentAt] (before any of the request's writes) and ends [LATE_ALLOW_MS] after [FreeUpRecord.sentAt], the
     * time the request was really out.
     */
    const val TRASH_TIME_SLACK_MS = 5_000L

    /** The start-up line about changed photos is shown this long before Android's Restore dialog can cover it. */
    const val START_LINE_MS = 2_500L
}

/**
 * How a check proves a bucket's copy (docs/FREE_UP_SPACE.md section 16). [FULL], the default: every copy is read back from the
 * cloud. [QUICK]: a copy this phone's own upload recorded (its hash and the cloud's tag, on the ledger row) is taken when the cloud
 * still reports that very object and the phone's file still hashes the same, with one in [FreeUpLimits.QUICK_WINDOW] read back;
 * every other copy is read back as [FULL] does. A drive is always [FULL].
 */
enum class CheckMethod { FULL, QUICK }

/** Photos and videos, or one of them (the Choose screen's picker). */
enum class FreeUpKinds { PHOTOS_AND_VIDEOS, PHOTOS, VIDEOS }

/**
 * What the user chose on the Choose screen. [ageDays] is raised to [FreeUpLimits.MIN_AGE_DAYS] when lower. [folders]: a subset of
 * the backup's folders (folder keys, "DCIM/Camera/"); null takes all of them. Favourites and private folders stay unless included.
 */
data class FreeUpOptions(
    val ageDays: Int = FreeUpLimits.DEFAULT_AGE_DAYS,
    val kinds: FreeUpKinds = FreeUpKinds.PHOTOS_AND_VIDEOS,
    val folders: Set<String>? = null,
    val includeFavourites: Boolean = false,
    val includePrivate: Boolean = false,
    /** A bucket only: a video over 32 MiB is read back whole too, not spot-checked by its first and last chunk (off: the default). */
    val checkVideosInFull: Boolean = false,
    /** A bucket only: how the check proves a copy. A choice saved before this was kept is [CheckMethod.FULL]. */
    val method: CheckMethod = CheckMethod.FULL,
) {
    /** The age the rules use: never under the floor. */
    val effectiveAgeDays: Int get() = ageDays.coerceAtLeast(FreeUpLimits.MIN_AGE_DAYS)
}

/**
 * Why a backed-up item stays on the phone (design 2.1 and 1.7). Each item is counted once, under the first reason in this order,
 * so the counts add up; the screen shows a row for each that is not zero.
 */
enum class KeptReason {
    /** Not in the folders or the kind the user chose this time. */
    NOT_CHOSEN,

    /** Taken or added within the age chosen ("1,340 from the last 30 days"). */
    RECENT,

    /** Modified in the last day. */
    CHANGED_TODAY,

    /** No ledger row at this destination with its size and modified time now ("not backed up as they are now"). */
    NOT_BACKED_UP_AS_NOW,

    /** A favourite, and favourites were not included. */
    FAVOURITE,

    /** In a private (blurred) folder, and those were not included. */
    PRIVATE_FOLDER,

    /** In an album of the user's own, tagged, a memory cover or a date set in Photos: data a put-back could not carry. Always kept in version 1. */
    ID_DATA,

    /** Another write of this app holds it: a kept original for Undo, a turn or a JPG to HEIC run in the middle of it. */
    IN_USE,

    /** A file an interrupted write left beside a photo (`_original`, `_earlier`, `_unfinished`): the user should look at it first. */
    RECOVERY_COPY,

    /** Offered to the Vault and not added yet. */
    VAULT,

    /** On the same storage volume as the backup (a backup folder on this card), or its volume could not be told. */
    SAME_VOLUME,

    /** One of a pair, a RAW with its JPEG or a burst whose other part stays: they leave all or none. */
    PARTNER_KEPT,

    /** Its record says it is already moving, in Trash or freed. */
    IN_PROGRESS,

    /**
     * Its copy was written in the last day, or since the phone last started and the drive was last seen unplugged: reading it back
     * now could come from the phone's memory, not the drive ("Unplug the drive and plug it in again, or restart the phone, first").
     */
    COPY_JUST_WRITTEN,

    /**
     * An identical file in another folder (the backup kept the two as one copy on the drive), or one already moved or freed, has
     * the same copy: only one of them is freed, so every freed item has a copy of its own ("an identical photo is kept").
     */
    SHARES_A_COPY,

    /**
     * A bucket only: the ledger has a row for the file, of another size or modified time ("Changed since it was backed up"). For a
     * drive this is counted under [NOT_BACKED_UP_AS_NOW], as before; for a bucket that reason is "Not backed up yet".
     */
    CHANGED_SINCE_BACKUP,
}

/** Why Free up space cannot start now (design 2.4). The screens own the words. */
enum class FreeUpRefusal {
    /** No backup destination is set. */
    NO_DESTINATION,

    /** The destination is on this phone's own storage: a copy there frees no space and is lost with the phone. */
    ON_THIS_PHONE,

    /** The destination is not a drive or card the app can tell the storage of (another app's provider): not supported in version 1. */
    UNKNOWN_STORAGE,

    /** The app no longer holds the grant for the destination. */
    NO_GRANT,

    /** The drive is not plugged in or does not answer. */
    NOT_CONNECTED,

    /** ACCESS_MEDIA_LOCATION is off: without it the original bytes cannot be read. */
    LOCATION_ACCESS_OFF,

    /** No photo access at all. */
    NO_PHOTO_ACCESS,

    /** A Vault import is not finished. */
    VAULT_IMPORT_OPEN,

    /** A backup is running or queued: the check waits for it. */
    BACKUP_RUNNING,

    /**
     * The backup folder is inside `Android/` on the drive or card (`Android/data`, `Android/media`): Android deletes those folders
     * when an app is uninstalled or its data is cleared, so a copy there is not one to free a photo against.
     */
    IN_ANDROID_FOLDER,

    /**
     * The backup goes to a bucket whose saved settings or key this phone cannot use now (no saved key, the format layer, a folder name,
     * the endpoint, the clock): the Back up page says which. A bucket that can be used is checked ([FreeUpDestination.isBucket]).
     */
    CLOUD_DESTINATION,

    /** A bucket: the user has not allowed (or withdrew) this host and bucket. */
    BUCKET_NO_CONSENT,

    /** A bucket: no network, or only a metered one (the check uses an unmetered network only). */
    BUCKET_OFFLINE,

    /** A bucket: it refuses the key. */
    BUCKET_WRONG_KEY,

    /** A bucket: its backup was made by a newer version of the app. */
    BUCKET_NEWER_FORMAT,

    /** A bucket: it holds a different backup (its key object does not open to this phone's key). */
    BUCKET_OTHER_BACKUP,

    /** A bucket: it did not answer after the tries. */
    BUCKET_UNREACHABLE,

    /** A bucket: `repo.json` or the key object is missing or damaged, so the backup is not proved to be this phone's; a backup repairs it. */
    BUCKET_REPOSITORY_DAMAGED,

    /**
     * A bucket: its list (the index) has an unreadable part, a gap, a damaged line or a line of a newer format (a deletion made by a
     * later version), so a deletion or an entry may be in the part that cannot be read (sealed-bucket/spec/CLOUD_DELETE.md section 3.5).
     */
    BUCKET_LIST_DAMAGED,
    ;

    /** No network to the destination now: the Choose numbers (the ledger's) still show, with this note. */
    val offline: Boolean get() = this == NOT_CONNECTED || this == BUCKET_OFFLINE

    /** A refusal of a bucket destination: its words are the bucket's (sealed-bucket/spec/CLOUD_DELETE.md 13.2). */
    val isBucket: Boolean get() = this == CLOUD_DESTINATION || name.startsWith("BUCKET_")

    /**
     * Said until Try again (its button) asks again: the screen's reads of the numbers do not ask the drive's root or the bucket, so they
     * cannot see it go (a drive plugged back in, Wi-Fi back, a list that reads whole again).
     */
    val keptUntilTryAgain: Boolean get() = this == NOT_CONNECTED || this == BUCKET_OFFLINE || this == BUCKET_UNREACHABLE || this == BUCKET_LIST_DAMAGED
}

/**
 * The Choose screen (design 2.3): what can leave the phone at [destination]. [count] and [bytes] are offered (to check, or
 * already checked: [checked] and [checkedBytes] are those with a valid check); [kept] counts the reasons the others stay.
 * [backedUp] is everything at this destination as it is now. From the ledger and the library only: the drive is not woken.
 */
data class FreeUpOffer(
    val destination: FreeUpDestination,
    val count: Int,
    val bytes: Long,
    val checked: Int,
    val checkedBytes: Long,
    val kept: Map<KeptReason, Int>,
    val backedUp: Int,
    /** A bucket only: what the check of those not checked yet downloads to read them back, and how many of them are spot-checked. */
    val readBackBytes: Long = 0,
    val spotChecked: Int = 0,
    /** With the Quick check chosen: of those not checked yet, how many it can take on the cloud's word, and how many it reads back as a full check does. */
    val quickCount: Int = 0,
    val quickFullCount: Int = 0,
)

/** How the last check ended. */
enum class CheckEnd {
    /** Every candidate was looked at. */
    DONE,

    /** Stopped by the user. */
    STOPPED,

    /** The phone said pause (heat, battery saver, low battery) or Android's time for background work ran out: it goes on by itself. */
    PAUSED,

    /** The drive went away mid-check ("plug it back in to go on"). */
    DESTINATION_GONE,

    /** The destination in the backup's settings is not the one the check started with. */
    DESTINATION_CHANGED,

    /** Location access was taken back mid-check. */
    LOCATION_ACCESS_LOST,

    /** The phone has no room to write the free-up list. */
    NO_ROOM,

    /** A backup started: the check waits for it and goes on after it. */
    BACKUP_RUNNING,

    /** A Vault import started. */
    VAULT_IMPORT_OPEN,

    /** It could not start: [FreeUpCheckState.refusal] says why. */
    REFUSED,
}

/**
 * The check as the Checking screen and the card show it, from the worker's own progress: [done] of [total] items, [bytesDone] of
 * [bytesTotal]. [lastEnd] is how the last check ended (null while none has), [refusal] why it could not start.
 */
data class FreeUpCheckState(
    val running: Boolean = false,
    val queued: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val lastEnd: CheckEnd? = null,
    val refusal: FreeUpRefusal? = null,
    /** Items over 32 MiB the last check could not read in full: not in the foreground (or restarted too often), so they wait. */
    val waitingLong: Int = 0,
    /** The last check was a Quick one that read a copy back, found it wrong or unreadable, and checked the rest in full. */
    val quickDropped: Boolean = false,
) {
    val active: Boolean get() = running || queued
}

/**
 * The store as the Ready and Result screens and the card count it, for the current destination. [verified]: checked and still
 * valid, until [verifiedUntilMs] at the earliest. [noMatch] by reason ([backUpAgain] of them can be backed up again). [moving]: a
 * request that has not settled. [inTrash]: moved by Free up space, [trashEndsSec] the earliest day Android empties them. [freed]:
 * gone from the phone after that. [left]: put in Trash by something else or changed while moved, never counted as ours.
 */
data class FreeUpSummary(
    val destination: FreeUpDestination?,
    val verified: Int = 0,
    val verifiedBytes: Long = 0,
    val verifiedUntilMs: Long = 0,
    val noMatch: Map<FreeUpWhy, Int> = emptyMap(),
    val backUpAgain: Int = 0,
    val moving: Int = 0,
    val inTrash: Int = 0,
    val inTrashBytes: Long = 0,
    val trashEndsSec: Long = 0,
    val freed: Int = 0,
    val freedBytes: Long = 0,
    val left: Int = 0,
    /**
     * A bucket only, whatever the backup goes to now: photos in Trash whose copy was gone from the bucket after their move
     * ([FreeUpMover.isGoneBatch]), and their batches; and photos in Trash whose copy has not been looked at since ([AfterMoveLook]).
     */
    val copyGone: Int = 0,
    val goneBatches: List<String> = emptyList(),
    val notLookedAfter: Int = 0,
    /** Of [copyGone] and [notLookedAfter], those moved against a bucket or key the backup no longer uses ([FreeUpCounts.elsewhere]). */
    val goneElsewhere: Int = 0,
    val notLookedElsewhere: Int = 0,
    /** With no [destination]: the backup's bucket when it cannot be used now, whose photos are still "your bucket"'s. */
    val refusedBucket: RefusedBucket? = null,
    /** Of [verified], those whose copy was spot-checked (its first and last parts), not read whole: the move's words say so. */
    val verifiedSpot: Int = 0,
    /** Of [verified], those checked by the Quick check (not read back): the move's words say so. */
    val verifiedQuick: Int = 0,
    /**
     * The ids of [verified]: what the confirm built from this summary is about, and all a move it starts may send ([FreeUpEngine.move]).
     * None by default: a summary made without them moves nothing.
     */
    val verifiedIds: Set<Long> = emptySet(),
    /**
     * Whatever the backup goes to now: photos in Trash that Free up space may have moved there after they changed
     * ([FreeUpWhy.CHANGED_THEN_TRASHED]), until they leave that trash. The pages say them and do not invite emptying Trash.
     */
    val changedThenTrashed: Int = 0,
    /** The earliest day Android deletes one of [changedThenTrashed] (the DATE_EXPIRES their records kept); 0 when not known. */
    val changedThenTrashedEndsSec: Long = 0,
)

/**
 * The backup still goes to the bucket of [target] (its cloud target id), but the phone cannot use it now: [refusal] says why (consent
 * off, the saved key, a newer format, the place). Its photos are still "your bucket"'s, never ones moved against a bucket the backup no
 * longer uses ([FreeUpRules.refusedOf]).
 */
data class RefusedBucket(val target: String, val refusal: FreeUpRefusal)

/**
 * The screen's Trash and Restore requests ([com.markfoundry.gallery.actions.MediaActions]): direct writes with media management,
 * else one system dialog. The returned Job ends once the direct writes are done and the request is sent, before anyone answers:
 * what moved is read from MediaStore afterwards, never from it. [answered] counts the dialogs answered so far (an answer seen
 * lets a wait end early).
 */
interface TrashRequests {
    val answered: Int

    /** How many requests could not be shown at all (no dialog opened): a wait for one ends at once. */
    val unasked: Int get() = 0

    fun trash(items: List<MediaItem>): Job?

    fun restore(items: List<MediaItem>): Job?
}

/** How a move to Trash ended. */
enum class MoveEnd {
    /** Every batch was asked and settled. */
    DONE,

    /** The user declined a batch: it and the rest stay checked. */
    DECLINED,

    /** Stopped between batches. */
    STOPPED,

    /** Android could not show its dialog ("Could not ask Android. Try again."). */
    COULD_NOT_ASK,

    /** No answer within the wait: the batch is settled at the next open or start. */
    NO_ANSWER,

    /** The drive is not there for the last look before the request ("Plug in <Drive>"). */
    DESTINATION_GONE,

    /** The destination changed since the check: every check of the old one is dropped. */
    DESTINATION_CHANGED,

    /** Location access is off. */
    LOCATION_ACCESS_LOST,

    /** The phone has no room to write the free-up list. */
    NO_ROOM,

    /** Another move or check of Free up space is going. */
    BUSY,

    /** No checked item is waiting. */
    NOTHING_TO_MOVE,
}

/**
 * What "Put them back" did, read from MediaStore: [back] of the [total] items of the move that were in Trash came out; [stillInTrash]
 * are there still (a request declined or not answered: Android takes at most [FreeUpLimits.MAX_URIS] a request, so a big move is put
 * back [FreeUpLimits.BATCH_SIZE] at a time, and the first that does not come back whole stops it). Calling again puts those back.
 * [gone]: not Free up space's to put back any more (deleted from Trash meanwhile, or taken out and trashed again); back, still in
 * Trash and gone add up to [total]. [busy]: another job held the engine and nothing was asked.
 */
data class PutBackResult(val back: Int, val total: Int, val stillInTrash: Int, val busy: Boolean = false, val gone: Int = 0)

/** [moved] of [total] are in Trash so far (read from MediaStore). */
data class MoveProgress(val moved: Int, val total: Int)

/**
 * What a move did, every count read back from MediaStore after the last batch settled (never from a dialog answer). [moved] and
 * [movedBytes] are in Trash now, [trashEndsSec] the earliest day Android empties them. [notMoved] stay checked (declined, stopped,
 * could not ask). [changed] dropped at the last look before the request, or changed while moved and still in Trash after a declined
 * Restore (no checked copy), [inUse] held by another write, [copyMissing] whose copy was not there at the last look,
 * [alreadyInTrash] put there by something else, [putBack] changed while moved and put back, [waiting] with no answer yet. [batch] names the move, for "Put them back". [notOffered]: checked, but the rules no longer offer
 * them: put in an album, tagged or given a date since, changed, deleted, out of view, already in Trash (a late Allow, settled by
 * recovery), or the choices of the check were others; they are not moved. [landedEarlier]: an earlier request of ours whose
 * Allow landed between the rules' read of the library and the gate, their bytes in Trash the checked ones (in Trash now, not in
 * [moved]); rare, as the rules leave out what is in Trash already. [copyGone] (a bucket only): moved, and the look after the move
 * found their copies gone or changed in the bucket (an erase on another device in between); they are in [moved] and in Trash, and
 * "Put them back" with [goneBatch] takes exactly those out again (one an earlier move left is filed under that move's own). [notLookedAfter]
 * (a bucket only): photos in Trash whose copy could not be looked at after their move (no unmetered network, the bucket did not
 * answer): the page says so and does not invite a delete. [expired]: their check was over 24 hours old by the time Android was to be
 * asked, so they were not moved and need a new check (not in [notMoved], which stay checked). [notCounted]: checked after the confirm
 * was built (a request settled back to checked, a check that ended), so not what it said: they stay checked, for the next confirm.
 * [changedThenTrashed]: in Trash from within a day of an earlier request of ours, not taken as its Allow, and not the checked bytes
 * ([FreeUpWhy.CHANGED_THEN_TRASHED]): Free up space may have moved them after they changed; not in [alreadyInTrash], never put back.
 */
data class MoveResult(
    val end: MoveEnd,
    val moved: Int = 0,
    val movedBytes: Long = 0,
    val trashEndsSec: Long = 0,
    val notMoved: Int = 0,
    val changed: Int = 0,
    val inUse: Int = 0,
    val copyMissing: Int = 0,
    val alreadyInTrash: Int = 0,
    val putBack: Int = 0,
    val waiting: Int = 0,
    val batch: String = "",
    val notOffered: Int = 0,
    val landedEarlier: Int = 0,
    val copyGone: Int = 0,
    val goneBatch: String = "",
    val notLookedAfter: Int = 0,
    val expired: Int = 0,
    val notCounted: Int = 0,
    val changedThenTrashed: Int = 0,
)

/**
 * For a confirm before deleting for good: [count] of the items were freed up by Free up space. Their copies were checked against
 * [destination] ("" when it is not the current backup drive) between [firstCheckedMs] and [lastCheckedMs]; that is a past check,
 * never a promise that the copies are there now. [looked]: the drive was connected and its listing was read just now, which found
 * [notFound] copies missing or of another size and could not list [notListed]. Not looked means the copies were not seen now.
 * Only items whose row in Trash is still the one Free up space put there count (same size, modified time and expiry date).
 * [changed]: items Free up space moved there that had changed since their check and are still in Trash: they have no checked
 * copy, and a confirm always asks for them. [unknown]: MediaStore did not answer, so which of them are still the photos it moved
 * cannot be told: nothing is counted, and the confirm asks and says so. [bucket]: they were all freed against a bucket, which this confirm
 * never looks at (sealed-bucket/spec/CLOUD_DELETE.md section 11): the note says when they were verified there, never that it was looked at or not connected.
 * [mixed]: some were freed against a drive and some against a bucket, so the note names neither. [gone]: of a bucket, in Trash after
 * the look after their move found their copy gone or changed: not in [count], never vouched for, and the note says a delete loses them
 * for good. [notLookedAfter]: of [count], a bucket's whose copy could not be looked at after their move. [elsewhere]: [bucket], and that
 * bucket or its key is not the one the backup uses now: the note never calls it "your bucket". [refusedNow]: [bucket], all of the
 * bucket the backup goes to but cannot use now ([RefusedBucket]), and why: still "your bucket", and the note says it cannot be used.
 * [goneElsewhere], [notLookedElsewhere]: some of [gone], or of [notLookedAfter], were moved against a bucket or key the backup no
 * longer uses (a drive's note too): their line never says "your bucket". [changedThenTrashed]: items Free up space may have moved there
 * after they changed ([FreeUpWhy.CHANGED_THEN_TRASHED]), still in that trash: no checked copy, said apart from [changed].
 */
data class FreeUpTrashNote(
    val count: Int,
    val destination: String,
    val firstCheckedMs: Long = 0,
    val lastCheckedMs: Long = 0,
    val looked: Boolean = false,
    val notFound: Int = 0,
    val notListed: Int = 0,
    val changed: Int = 0,
    val unknown: Boolean = false,
    val bucket: Boolean = false,
    val mixed: Boolean = false,
    val gone: Int = 0,
    val notLookedAfter: Int = 0,
    val elsewhere: Boolean = false,
    val refusedNow: FreeUpRefusal? = null,
    /** How many of [count] are of a bucket or key the backup does not use now ([elsewhere] when any); the rest are the backup's own bucket's. */
    val elsewhereCount: Int = 0,
    val goneElsewhere: Boolean = false,
    val notLookedElsewhere: Boolean = false,
    val changedThenTrashed: Int = 0,
    /**
     * How many of [count] went on a Quick check ([ReadLevel.QUICK]): their copy was not read back, the bucket's word for its length and
     * checksum was compared. The note never says such a copy was verified against.
     */
    val quick: Int = 0,
)

/**
 * Free up space for the screens (design 2.3): what the Choose, Checking, Ready, Moving, Result and Freed up screens and the Cleanup
 * card call. Every suspend function works off the main thread itself. It never deletes: items go to Trash, and the Trash screen
 * empties it (owner rule of 24 Dec).
 */
interface FreeUpEngine {
    /**
     * Why it cannot start now, or null. Reads the backup's settings, the grant, the permissions, the Vault and whether a backup runs,
     * then asks the drive's root once whether it answers ([FreeUpRefusal.NOT_CONNECTED]); it never lists the drive.
     */
    suspend fun refusal(): FreeUpRefusal?

    /**
     * The Choose screen's numbers for [options]; null when a refusal other than [FreeUpRefusal.NOT_CONNECTED] holds. From the
     * ledger and the library only: the drive is not asked.
     */
    suspend fun offer(options: FreeUpOptions): FreeUpOffer?

    /** Starts the check of what [offer] offers (a foreground worker; one at a time, a second start while one runs does nothing). */
    fun startCheck(options: FreeUpOptions)

    /** Stops the check at its next item: what was checked stays checked. */
    fun stopCheck()

    /** The check's progress and how the last one ended. */
    fun checkState(): Flow<FreeUpCheckState>

    /** The store's counts for the current destination. */
    suspend fun summary(): FreeUpSummary

    /**
     * Moves the valid checked items of [counted] (the confirm's [FreeUpSummary.verifiedIds]) to Trash through [requests], in batches
     * of at most [FreeUpLimits.BATCH_SIZE], each looked at once more first (copy listed, photo unchanged, under its lock) and checked
     * again after it lands. One checked since the confirm was built (a request settled back to checked, a check that ended) is not
     * among them and stays, so the move never sends what the confirm did not say. Needs the screen: the requests may show Android's
     * dialog. [stop] is asked between batches.
     */
    suspend fun move(requests: TrashRequests, counted: Set<Long>, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult

    /**
     * "Put them back" and Undo: takes the items of the move [batch] out of Trash again, at most [FreeUpLimits.BATCH_SIZE] a request,
     * groups whole, stopping at the first request that does not come back whole. How many of how many, read from MediaStore; the
     * rest is put back by calling again.
     */
    suspend fun putBack(requests: TrashRequests, batch: String): PutBackResult

    /**
     * "Look again": a bucket's photos in Trash whose copy has not been looked at since their move ([AfterMoveLook]), looked at now over a
     * session of their own (nothing else need be checked), or why no look could be made ([LookAgain]). Reads only.
     */
    suspend fun lookAfterMoves(): LookAgain

    /**
     * "Put them back" for a bucket's photos in Trash whose copy has not been looked at since their move ([AfterMoveLook.isPending]),
     * whatever their batch: when no look can vouch for them (the list damaged, another key, the backup gone elsewhere), they leave Trash.
     */
    suspend fun putBackNotLooked(requests: TrashRequests): PutBackResult

    /**
     * Settles what a kill or a late answer left (design 3.3): from MediaStore and the bytes, never by sending a Trash request. With
     * [requests], an item whose bytes in Trash were not the checked ones is put back (Android's Restore dialog may show: say why
     * first, [FreeUpTrashText.changedAtStart]). With null it only settles: no request, no dialog, so a screen may call it on every
     * opening. While a check or a move holds the engine it does nothing.
     */
    suspend fun recover(requests: TrashRequests?)

    /** The items whose copy does not match ("Show them"). */
    suspend fun noMatches(): List<FreeUpRecord>

    /** "Back up again": forgets the ledger rows of the items whose copy is missing or different and starts a backup. Their count. */
    suspend fun backUpAgain(): Int

    /** The items Free up space freed, newest first (the Freed up list). */
    suspend fun freed(): List<FreeUpRecord>

        /**
     * For a permanent delete's confirm (Trash screen and viewer): how many of [ids] Free up space moved there and are still as it put
     * them, when their copies were checked, and how many it moved there after they changed (no checked copy); null when none.
     * Quick: MediaStore and the store only, the drive is not looked at (see [trashLook]).
     */
    suspend fun trashNote(ids: Collection<Long>): FreeUpTrashNote?

    /**
     * [trashNote] with what the drive lists for those copies now, when it is mounted: a listing per folder, which a sleeping drive
     * can make slow, so the confirm is shown first with [trashNote] and this fills its line in later.
     */
    suspend fun trashLook(ids: Collection<Long>): FreeUpTrashNote? = trashNote(ids)

    /**
     * The choices of the last check (what [startCheck] saved, which [move] uses again), so the Choose and Ready screens of a new
     * process can start from them; null when none were saved or they cannot be read whole (then [move] moves nothing).
     */
    suspend fun savedOptions(): FreeUpOptions? = null

    /**
     * The kept choices were put back to the full read-back by a Quick check that stopped itself (a copy it read back was wrong or
     * could not be read), and no check was started since. The screen then shows Full, and starts no Quick check the user did not pick again.
     */
    suspend fun quickStopped(): Boolean = false
}
