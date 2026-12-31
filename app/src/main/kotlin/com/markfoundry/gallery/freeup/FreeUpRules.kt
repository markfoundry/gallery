package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.Locale

/**
 * What the app knows about items besides the library itself, gathered on the phone ([FreeUpFactsReader]) and handed to the rules.
 * [idData]: ids in an album of the user's own, tagged, a memory cover or with a date set in Photos; [idDataUnknown]: one of those
 * stores could not be read, so every item is taken to carry such data. [privateFolders]: the folder keys marked private (whether
 * revealed now or not). [inUse]: ids another write holds (a kept original, a turn, a JPG to HEIC run); [inUseUnknown] as for
 * [idDataUnknown]. [privateUnknown]: the private folders could not be read whole (a damaged or read-only file), so every folder is
 * taken to be private. [vaultOffered]: ids offered to the Vault and not added yet (not filled in version 1: while the Vault's inbox
 * holds anything the whole feature waits, [FreeUpRefusal.VAULT_IMPORT_OPEN]). [volumes]: each item's VOLUME_NAME; an item missing
 * from it has no volume that can be told, and stays. [copiesSettledBeforeMs]: a copy written before this time can no longer be in
 * the phone's memory (the phone started, or the drive was seen unplugged, after it): the later of the two, 0 when neither is known.
 */
data class FreeUpFacts(
    val idData: Set<Long> = emptySet(),
    val idDataUnknown: Boolean = false,
    val privateFolders: Set<String> = emptySet(),
    val inUse: Set<Long> = emptySet(),
    val inUseUnknown: Boolean = false,
    val vaultOffered: Set<Long> = emptySet(),
    val volumes: Map<Long, String> = emptyMap(),
    val privateUnknown: Boolean = false,
    val copiesSettledBeforeMs: Long = 0,
)

/** When a drive was last seen unplugged ([atMs], wall clock) and in which boot of the phone ([boot]; -1 when not known). */
data class AwayNote(val atMs: Long, val boot: Int)

/**
 * A storage volume as Android lists it now (`StorageManager.getStorageVolumes`): its filesystem [uuid] (a card's or a USB drive's
 * "1234-ABCD"; null for the phone's own), whether it is the phone's [primary] storage, and whether it is [mounted].
 */
data class StorageVolumeInfo(val uuid: String?, val primary: Boolean, val mounted: Boolean)

/**
 * One item the Choose screen offers: the library item, its backup source (the ledger key), the ledger row and its group (empty:
 * alone), with [groupSize] the number of library items in that group (1 when alone).
 */
data class FreeUpCandidate(val item: MediaItem, val source: BackupSource, val record: BackupRecord, val group: String, val groupSize: Int = 1)

/**
 * What a ledger row says of the upload that made its copy ([FreeUpRules.uploadProof]): the SHA-256 of the bytes that upload sealed and
 * sent, and the cloud's tag of the object it stored. The Quick check's only source of either.
 */
data class UploadProof(val sha256: String, val tag: String)

/**
 * What a move takes from the kept choices ([FreeUpRules.movePlan]): [offered], the ids the rules offer with their group's size in the
 * library, [inFull], how far a copy must have been read for it to go, and [proofs]: null unless the choices ask for the Quick check,
 * then what each offered item's ledger row says of its upload now. A Quick-checked record moves only against the same proof.
 */
class MovePlan(val offered: Map<Long, Int>, val inFull: Boolean, val proofs: Map<Long, UploadProof>? = null)

/**
 * What the phone says now of the bucket that is the backup's destination: the repository's [stamp] for this key and place, or why it
 * cannot be used ([refusal]: no consent, or the saved key or settings cannot be used). Read through the cloud package, off the main thread.
 */
data class BucketPlace(val stamp: String?, val refusal: FreeUpRefusal?)

/** [offer] of the rules: the candidates, and the count of each reason the others stay. */
data class FreeUpChoice(val candidates: List<FreeUpCandidate>, val kept: Map<KeptReason, Int>, val backedUp: Int)

/**
 * The rules of Free up space (docs/FREE_UP_SPACE.md, "What is offered"), pure so every one is a unit test. Doubt keeps the photo:
 * a date that is not known, a volume that cannot be told, a store that cannot be read all count as a reason to stay.
 */
object FreeUpRules {
    /** Names an interrupted write leaves beside a photo (`CopyNames`), MediaStore's " (1)" included. */
    private val recoveryName = Regex("""_(original|earlier|unfinished)( \(\d+\))?$""", RegexOption.IGNORE_CASE)

    /** A Pixel burst's shots share this token ("00001IMG_00001_BURST20201010123456789.jpg"). */
    private val burst = Regex("""_BURST(\d+)""", RegexOption.IGNORE_CASE)

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** The system storage provider's roots on the phone's own storage: all of it, and its Documents folder (shown as "Documents"). */
    private val phoneRoots = setOf("primary", "home")

    /**
     * The destination of [config] as Free up space may use it, or why not, from the tree alone. Only a tree of the system's storage
     * provider whose root is a volume's id: the phone's own roots ("primary", and "home", its Documents folder) free nothing and go
     * with the phone, and another app's provider says nothing about where its files are. Whether that volume is mounted now, and
     * not the phone's own, is [volumeRefusal]'s question.
     */
    fun destinationOf(config: BackupConfig, name: String = config.destName, bucket: BucketPlace? = null): Pair<FreeUpDestination?, FreeUpRefusal?> {
        if (isCloud(config.treeUri, config.hasDestination)) return bucketOf(config, name, bucket)
        val tree = config.treeUri ?: return null to FreeUpRefusal.NO_DESTINATION
        if (config.folderOnThisPhone != null || TreeIds.isPhoneStorage(tree)) return null to FreeUpRefusal.ON_THIS_PHONE
        if (TreeIds.authority(tree) != TreeIds.EXTERNAL_STORAGE) return null to FreeUpRefusal.UNKNOWN_STORAGE
        val volume = TreeIds.rootIdOf(tree)?.trim()?.takeIf { it.isNotEmpty() } ?: return null to FreeUpRefusal.UNKNOWN_STORAGE
        if (volume.lowercase(Locale.ROOT) in phoneRoots) return null to FreeUpRefusal.ON_THIS_PHONE
        if (inAndroidFolder(tree)) return null to FreeUpRefusal.IN_ANDROID_FOLDER
        return FreeUpDestination(target = BackupTargetIds.saf(tree), stamp = stampOf(volume), treeUri = tree, name = name, volumeId = volume) to null
    }

    /**
     * The bucket of [config] as Free up space checks it (sealed-bucket/spec/CLOUD_DELETE.md section 11): the cloud target id and the repository's stamp
     * ([BucketPlace.stamp], as "repo:<stamp>"), no tree and no volume. Without what the phone says of it ([bucket] null, or no stamp) it is
     * [FreeUpRefusal.CLOUD_DESTINATION]: never a guess.
     */
    private fun bucketOf(config: BackupConfig, name: String, bucket: BucketPlace?): Pair<FreeUpDestination?, FreeUpRefusal?> {
        val target = config.cloudTarget ?: return null to FreeUpRefusal.CLOUD_DESTINATION
        if (bucket == null) return null to FreeUpRefusal.CLOUD_DESTINATION
        bucket.refusal?.let { return null to it }
        val stamp = bucket.stamp?.takeIf { it.isNotBlank() } ?: return null to FreeUpRefusal.CLOUD_DESTINATION
        return FreeUpDestination(target = target, stamp = BUCKET_STAMP + stamp, treeUri = "", name = name, volumeId = "") to null
    }

    /**
     * The bucket [config] backs up to when [place] ([destinationOf]'s answer for it) gave no destination: its target and why, or null
     * (a drive, no backup, a bucket that can be used).
     */
    fun refusedOf(config: BackupConfig, place: Pair<FreeUpDestination?, FreeUpRefusal?>): RefusedBucket? {
        val target = config.cloudTarget ?: return null
        if (place.first != null || !isCloud(config.treeUri, config.hasDestination)) return null
        return RefusedBucket(target, place.second ?: FreeUpRefusal.CLOUD_DESTINATION)
    }

    /** The start of a bucket destination's stamp (a drive's is "vol:"). */
    const val BUCKET_STAMP = "repo:"

    /**
     * The order of [FreeUpEngine.refusal] for a bucket (sealed-bucket/spec/CLOUD_DELETE.md 13.2), each fact asked only when the ones before it passed:
     * the destination (no consent comes from there), photo access, location access (without it the original bytes cannot be read), the
     * Vault, a backup or a restore running, an unmetered network, and (when [probe] is given) the bucket's own answer about the key, the
     * format and the backup it holds. Damage in its list is found when a check reads it ([FreeUpRefusal.BUCKET_LIST_DAMAGED]).
     */
    fun bucketRefusalOf(
        destination: Pair<FreeUpDestination?, FreeUpRefusal?>,
        photoAccess: () -> Boolean,
        locationAccess: () -> Boolean,
        vaultOpen: () -> Boolean,
        busy: () -> Boolean,
        unmetered: () -> Boolean,
        probe: ((FreeUpDestination) -> FreeUpRefusal?)?,
    ): FreeUpRefusal? {
        val (dest, why) = destination
        if (why != null || dest == null) return why ?: FreeUpRefusal.NO_DESTINATION
        if (!photoAccess()) return FreeUpRefusal.NO_PHOTO_ACCESS
        if (!locationAccess()) return FreeUpRefusal.LOCATION_ACCESS_OFF
        if (vaultOpen()) return FreeUpRefusal.VAULT_IMPORT_OPEN
        if (busy()) return FreeUpRefusal.BACKUP_RUNNING
        if (!unmetered()) return FreeUpRefusal.BUCKET_OFFLINE
        return probe?.invoke(dest)
    }

    /**
     * Null when [destination]'s volume is among [volumes] now, mounted, and not the phone's own storage. A volume of that id that is
     * the phone's own is [FreeUpRefusal.ON_THIS_PHONE]; none mounted (a drive unplugged, or an id no volume has) is
     * [FreeUpRefusal.NOT_CONNECTED]. Nothing is taken on trust: only a mounted volume with exactly this id lets a check or a move go on.
     */
    fun volumeRefusal(destination: FreeUpDestination, volumes: List<StorageVolumeInfo>?): FreeUpRefusal? {
        val id = destination.volumeId
        // Android did not answer: nothing is known about the drive, so nothing goes on.
        if (volumes == null) return if (id.lowercase(Locale.ROOT) in phoneRoots) FreeUpRefusal.ON_THIS_PHONE else FreeUpRefusal.NOT_CONNECTED
        val same = volumes.filter { v -> v.uuid != null && v.uuid.equals(id, ignoreCase = true) }
        if (id.lowercase(Locale.ROOT) in phoneRoots || same.any { it.primary }) return FreeUpRefusal.ON_THIS_PHONE
        return if (same.any { it.mounted }) null else FreeUpRefusal.NOT_CONNECTED
    }

    /**
     * Whether a check asked with [asked] may start against the choices the store keeps ([saved], the ones the move runs the rules
     * with again): only when they are the same, so every record a check writes was checked under the choices the move will use,
     * after a restart too. None kept (a save that did not finish, no room) is [CheckEnd.NO_ROOM]; others kept (a later check's,
     * saved while this one waited) is [CheckEnd.STOPPED]. Null: it may start.
     */
    fun choicesEnd(saved: FreeUpOptions?, asked: FreeUpOptions): CheckEnd? = when {
        saved == null -> CheckEnd.NO_ROOM
        saved != asked -> CheckEnd.STOPPED
        else -> null
    }

    /**
     * A start with [asked] replaces a check that runs or waits to retry when the choices kept before it ([before]) are other ones
     * (or none): left alone, that check would end STOPPED at its next start ([choicesEnd]) and hold the new one back. The same
     * choices again leave it alone.
     */
    fun replacesCheck(before: FreeUpOptions?, asked: FreeUpOptions): Boolean = before != asked

    /**
     * The backup has a destination that is not a folder: the cloud (a bucket has no tree; `BackupConfig.hasDestination` counts its
     * cloud target). Free up space works with a drive backup only for now, so it says so rather than "Back up first". Never true
     * before the cloud backup is merged, where a destination is always a tree.
     */
    fun isCloud(treeUri: String?, hasDestination: Boolean): Boolean = treeUri == null && hasDestination

    /**
     * A tree inside `Android/` of its volume (`Android/data/...`, `Android/media/...`): Android deletes those folders with the app
     * they belong to, and this app never makes one. The tree's own folder, decoded, compared without case.
     */
    fun inAndroidFolder(tree: String): Boolean {
        val path = TreeIds.treeDocumentId(tree)?.let(TreeIds::pathOf)?.trim('/') ?: return false
        return path.substringBefore('/').equals("Android", ignoreCase = true)
    }

    /**
     * The drive was seen unplugged: Android answered with its volumes, the phone's own among them (a list that is not whole says
     * nothing), and the destination's volume is not mounted. Only then is a time noted that settles copies written before it.
     */
    fun unplugSeen(volumes: List<StorageVolumeInfo>?, refusal: FreeUpRefusal?): Boolean =
        refusal == FreeUpRefusal.NOT_CONNECTED && volumes != null && volumes.any { it.primary }

    /**
     * Copies written before this cannot be read back from the phone's memory: the later of the phone's start ([nowMs] less the
     * time since boot) and the last time the drive was seen unplugged ([away]), which counts only when it was noted in this boot
     * ([boot], `Settings.Global.BOOT_COUNT`) and is not after [nowMs] (a clock set back). A note of another boot is older than this
     * boot's start, or was dated by a clock that was wrong.
     */
    fun settledBefore(nowMs: Long, sinceBootMs: Long, boot: Int?, away: AwayNote?): Long {
        val started = nowMs - sinceBootMs
        val unplugged = away?.takeIf { boot != null && it.boot == boot && it.atMs in 1..nowMs }?.atMs ?: 0L
        return maxOf(started, unplugged)
    }

    /**
     * The order of [FreeUpEngine.refusal] (design 2.4), each fact asked only when the ones before it passed: the destination, its
     * volume on this phone, photo access, location access, the grant, the Vault, a backup, the volume not mounted, and (when
     * [reachable] is given) the drive's root not answering.
     */
    fun refusalOf(
        destination: Pair<FreeUpDestination?, FreeUpRefusal?>,
        volume: (FreeUpDestination) -> FreeUpRefusal?,
        photoAccess: () -> Boolean,
        locationAccess: () -> Boolean,
        grant: (FreeUpDestination) -> Boolean,
        vaultOpen: () -> Boolean,
        backupRunning: () -> Boolean,
        reachable: ((FreeUpDestination) -> Boolean)?,
    ): FreeUpRefusal? {
        val (dest, why) = destination
        if (why != null || dest == null) return why ?: FreeUpRefusal.NO_DESTINATION
        val onVolume = volume(dest)
        if (onVolume == FreeUpRefusal.ON_THIS_PHONE) return onVolume
        if (!photoAccess()) return FreeUpRefusal.NO_PHOTO_ACCESS
        if (!locationAccess()) return FreeUpRefusal.LOCATION_ACCESS_OFF
        if (!grant(dest)) return FreeUpRefusal.NO_GRANT
        if (vaultOpen()) return FreeUpRefusal.VAULT_IMPORT_OPEN
        if (backupRunning()) return FreeUpRefusal.BACKUP_RUNNING
        if (onVolume != null) return onVolume
        if (reachable != null && !reachable(dest)) return FreeUpRefusal.NOT_CONNECTED
        return null
    }

    /** When [row] went to Trash, from its DATE_EXPIRES (Android sets it [FreeUpLimits.TRASH_KEEPS_MS] ahead); 0 when not known. */
    fun trashedAtMs(row: LocalRow): Long = if (row.trashed && row.expiresSec > 0) row.expiresSec * 1000 - FreeUpLimits.TRASH_KEEPS_MS else 0L

    /**
     * [row] in Trash is the Allow of [r]'s own request: one was sent ([FreeUpRecord.sentAt]) and the trash happened from just
     * before it to [FreeUpLimits.LATE_ALLOW_MS] after. Anything else (no expiry date, a later trash) is not this window's:
     * [mayBeLateAllow] says whether it can still be ours, and otherwise it is something else's.
     */
    fun answers(r: FreeUpRecord, row: LocalRow): Boolean {
        val at = trashedAtMs(row)
        if (at <= 0 || r.sentAt <= 0) return false
        // From the first time it was asked (before any of its writes) to the window's end after the time it was really out.
        val from = requestFrom(r)
        return at >= from - FreeUpLimits.TRASH_TIME_SLACK_MS && at <= r.sentAt + FreeUpLimits.LATE_ALLOW_MS
    }

    /** When [r]'s last request started: its first stamp (before any of its writes) when it can be believed, else its second. */
    private fun requestFrom(r: FreeUpRecord): Long = if (r.firstSentAt in 1..r.sentAt) r.firstSentAt else r.sentAt

    /**
     * No other Trash request of this app went out since [r]'s request started ([otherTrashAt], [InAppTrash.lastAt]: the Vault, JPG to
     * HEIC, the library's Move to Trash, an undo's copies; a permanent delete is no Trash request and keeps no time). Without it, an item
     * of [r]'s found in Trash may be that request's Allow or the other's trash of the same bytes (after a Deny, the Vault trashes the very
     * bytes that were checked), so it is never taken as ours, in the window ([answers]) or after it ([mayBeLateAllow]). It is still read
     * when [mayBeOurTrash], only to tell a photo that changed ([FreeUpWhy.CHANGED_THEN_TRASHED]).
     */
    fun noOtherTrashSince(r: FreeUpRecord, otherTrashAt: Long): Boolean = r.sentAt > 0 && otherTrashAt < requestFrom(r)

    /**
     * [row] in Trash outside [answers]'s window may still be a dialog of [r]'s request answered late (it stayed up past the wait), so
     * it is taken as ours on its bytes there ([AfterMove.inTrash]) only when all of these hold: a checked hash is kept, it went to Trash
     * within [mayBeOurTrash]'s day, and no other Trash request of this app went out since the request ([otherTrashAt],
     * [InAppTrash.lastAt]: after a Deny, the Vault trashes the very bytes that were checked, and putting those back would undo the
     * Vault). Decided before anything is read: the read only says whether the bytes are the checked ones.
     */
    fun mayBeLateAllow(r: FreeUpRecord, row: LocalRow, otherTrashAt: Long): Boolean =
        r.sha256.isNotEmpty() && noOtherTrashSince(r, otherTrashAt) && inLateSpan(r, row)

    /**
     * [row] in Trash may have been put there by a dialog of [r]'s request: in [answers]'s window, or from just before the request to
     * [FreeUpLimits.LATE_CLAIM_MS] after it. Whether it is ours is [answers] and [mayBeLateAllow]'s to say; one that is not taken as ours
     * is still read, so a photo that changed since its check is said and kept in a delete's note ([FreeUpWhy.CHANGED_THEN_TRASHED]),
     * never put back. Later or earlier than that, it is something else's and not read.
     */
    fun mayBeOurTrash(r: FreeUpRecord, row: LocalRow): Boolean = answers(r, row) || inLateSpan(r, row)

    private fun inLateSpan(r: FreeUpRecord, row: LocalRow): Boolean {
        val at = trashedAtMs(row)
        if (at <= 0 || r.sentAt <= 0) return false
        val from = requestFrom(r)
        return at >= from - FreeUpLimits.TRASH_TIME_SLACK_MS && at <= from + FreeUpLimits.LATE_CLAIM_MS
    }

    /**
     * A check run may start a long read (a bucket's video read whole, [FreeUpChecker]'s `longOver`) only in the foreground (its
     * notification up, so Android lets it run to the end) and only while the work has run fewer than [FreeUpLimits.LONG_READ_TRIES]
     * times. [attempts] is WorkManager's `runAttemptCount`, which also counts a retry for a busy engine or the pacer: those use up tries too.
     */
    fun longReadsNow(foreground: Boolean, attempts: Int): Boolean = foreground && attempts < FreeUpLimits.LONG_READ_TRIES

    /**
     * A check that ended done with [waiting] long reads left runs again later (Android may let it run in the foreground then) when it
     * ran in the background and has tries left for a run that can still read them ([longReadsNow]); else it ends and says so.
     */
    fun retryForLongReads(waiting: Int, foreground: Boolean, attempts: Int): Boolean =
        waiting > 0 && !foreground && attempts < FreeUpLimits.LONG_READ_TRIES - 1

    /**
     * The move's [MovePlan] ([FreeUpEngine.move]): [candidates] (what the rules offer now under the kept [options]) with their group's
     * size in the library, read as far as [options] ask ([FreeUpOptions.checkVideosInFull]).
     */
    fun movePlan(options: FreeUpOptions, candidates: List<FreeUpCandidate>): MovePlan = MovePlan(
        candidates.associate { it.item.id to it.groupSize },
        options.checkVideosInFull,
        if (options.method != CheckMethod.QUICK) null else candidates.mapNotNull { c -> uploadProof(c.record)?.let { c.item.id to it } }.toMap(),
    )

    /**
     * What [row] says of its upload, only when it keeps both a SHA-256 (64 lower-case hex characters) and a tag: a row from before
     * they were kept, a file found already there, a duplicate, or a cloud whose tag is of another form has none, and the Quick check
     * then reads the copy back as a full check does.
     */
    fun uploadProof(row: BackupRecord): UploadProof? {
        val sha = row.sha256 ?: return null
        val tag = row.copyTag ?: return null
        if (sha.length != 64 || !sha.all { it in '0'..'9' || it in 'a'..'f' } || !CHECKSUM_TAG.matches(tag)) return null
        return UploadProof(sha, tag)
    }

    /** The form of a tag that is a write's checksum: 32 hex characters, or those with a dash and a count of parts. Nothing else is an upload's record. */
    private val CHECKSUM_TAG = Regex("[0-9a-fA-F]{32}(-[1-9][0-9]{0,4})?")

    /**
     * The Quick check may take an item of [sizeBytes]: not one the choices want read back whole ([inFull], "Check videos in full",
     * and over [FreeUpLimits.SPOT_OVER]). Such an item is read back in full, as that switch says.
     */
    fun quickTakes(sizeBytes: Long, inFull: Boolean): Boolean = !inFull || sizeBytes <= FreeUpLimits.SPOT_OVER

    /**
     * The choices a check's work runs under: [asked], the ones it was started with, unless they ask for the Quick check and the
     * kept ones ([saved]) are the same with the full read-back. That is a Quick check that dropped to full ([QuickCheck.dropped]):
     * its work going on after a pause stays full, and says so ([dropped]).
     */
    fun checkOptions(saved: FreeUpOptions?, asked: FreeUpOptions, stopped: Boolean): FreeUpOptions = if (saved != null && dropped(saved, asked, stopped)) saved else asked

    /**
     * [stopped]: the kept choices were written by a Quick check that stopped itself ([FreeUpStore.quickStopped]). Without it the
     * same pair is only a save of the Quick choices that failed and left the older ones: not a stop, and never said as one.
     */
    fun dropped(saved: FreeUpOptions?, asked: FreeUpOptions, stopped: Boolean): Boolean =
        stopped && saved != null && asked.method == CheckMethod.QUICK && saved == asked.copy(method = CheckMethod.FULL)

    /**
     * A Quick check stopped itself: whatever choices [store] keeps now (this check's, or a later start's) go back to the full
     * read-back, marked as stopped, before anything else is written. False when they could not be written: the store then believes
     * no choices at all, and nothing moves. Choices that cannot be read are left so (they move nothing as they are), but [refused]
     * is still written into their file ([FreeUpStore.refuse]): a kill before the copy's own record is filed must not lose it.
     */
    fun keepFull(store: FreeUpStore, refused: String? = null): Boolean {
        val kept = store.options() ?: return refused == null || store.refuse(refused)
        return store.saveOptions(kept.copy(method = CheckMethod.FULL), quickStopped = true, refuse = refused)
    }

    /**
     * [r] is kept because of its copy: a read-back found it missing or different, could not vouch for it, or it has no checksum.
     * Such an item never passes the Quick check: only a full read-back that matches clears it. Or its [key]
     * ([FreeUpStore.refusedKey]) is among [kept], the copies the choices keep as refused ([FreeUpStore.refusedCopies]): written with
     * the stop itself, for a record that could not be filed after it.
     */
    fun copyRefused(r: FreeUpRecord?, key: String? = null, kept: Set<String> = emptySet()): Boolean = (key != null && key in kept) ||
        (r != null && r.state == FreeUpState.NO_MATCH && r.why in setOf(FreeUpWhy.COPY_MISSING, FreeUpWhy.COPY_DIFFERENT, FreeUpWhy.COPY_NOT_CHECKED, FreeUpWhy.NO_CHECKSUM))

    /** The provider's tags of [records]' copies as their checks read them back ([FreeUpRecord.copyTag]), by copy path: none for those it gave none. */
    fun copyTags(records: Collection<FreeUpRecord>): Map<String, String> = records.filter { it.copyTag.isNotEmpty() }.associate { it.destPath to it.copyTag }

    /**
     * [row] is still the photo an [FreeUpState.IN_TRASH] record put there: in Trash, with the size and modified time that were
     * checked (trashing changes neither, measured), and the same expiry date when one was kept (a second trash gets a new one).
     */
    fun stillAsMoved(r: FreeUpRecord, row: LocalRow): Boolean =
        row.trashed && row.sizeBytes == r.sizeBytes && row.modifiedSec * 1000 == r.modifiedMs && (r.expiresSec <= 0 || row.expiresSec == r.expiresSec)

    /** [row] is still in the trash a record saw (its expiry date kept and the same): not taken out and trashed again since. */
    fun sameTrash(r: FreeUpRecord, row: LocalRow): Boolean = row.trashed && r.expiresSec > 0 && row.expiresSec == r.expiresSec

    /** The stamp of a drive: the volume its tree is on. A card formatted again gets a new serial, and with it a new stamp. */
    fun stampOf(volumeId: String): String = "vol:" + volumeId.lowercase(Locale.ROOT)

    /**
     * True when a photo whose MediaStore VOLUME_NAME is [photoVolume] is on the storage the destination's tree is on ([treeVolume],
     * "primary" or a card's "1234-ABCD"). A blank volume cannot be told apart, and counts as the same.
     */
    fun sameVolume(photoVolume: String?, treeVolume: String): Boolean {
        val photo = photoVolume?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (photo.isEmpty()) return true
        val tree = treeVolume.trim().lowercase(Locale.ROOT)
        if (photo == "external_primary" || photo == "external") return tree == "primary"
        return photo == tree
    }

    /**
     * A check of [r] still counts at [destination] at [nowMs] (design 1.6): verified there, under its stamp, less than a day ago, and its copy
     * read as far as the choices ask now: whole, or spot-checked while [inFull] ("Check videos in full") is off. A record that does not say
     * how far ([ReadLevel.NONE]: kept by a build before this was) never counts: it is checked again. A Quick-checked record
     * ([ReadLevel.QUICK]) counts only when [quick] says the choices ask for the Quick check (never by default), at a bucket, with the
     * tag its upload recorded: nowhere else is it taken as a read-back. With [inFull] an item over [FreeUpLimits.SPOT_OVER] is to be
     * read back whole: a Quick-checked record of one is refused as a spot check is ([quickTakes]).
     */
    fun isValid(r: FreeUpRecord, destination: FreeUpDestination, nowMs: Long, inFull: Boolean, quick: Boolean = false): Boolean =
        r.state == FreeUpState.VERIFIED && !r.revoked && r.target == destination.target && r.stamp == destination.stamp && r.sha256.isNotEmpty() &&
            r.verifiedAt in 1..nowMs && nowMs - r.verifiedAt < FreeUpLimits.VALID_MS &&
            (
                r.readLevel == ReadLevel.WHOLE || (r.readLevel == ReadLevel.SPOT && !inFull) ||
                    (r.readLevel == ReadLevel.QUICK && quick && destination.isBucket && r.copyTag.isNotEmpty() && quickTakes(r.sizeBytes, inFull))
                )

    /**
     * [r] may go to Trash now: [isValid], and for a Quick-checked record the ledger row must say now what it said at its check
     * ([proofs], from the rules' offer of this move: the same hash and the same tag). [proofs] null: the kept choices do not ask for
     * the Quick check, and no Quick-checked record moves.
     */
    fun movable(r: FreeUpRecord, destination: FreeUpDestination, nowMs: Long, inFull: Boolean, proofs: Map<Long, UploadProof>?): Boolean =
        isValid(r, destination, nowMs, inFull, quick = proofs != null) &&
            (r.readLevel != ReadLevel.QUICK || proofs?.get(r.mediaId) == UploadProof(r.sha256, r.copyTag))

    /**
     * [r]'s Quick check was taken back while its Trash request was out: it waits for recovery to settle that request (a late Allow,
     * or its time running out, up to [FreeUpLimits.VALID_MS]). Until then a check does not read it again and it is not offered: the
     * offer's counts and the check's work are the same items.
     */
    fun waitsForRecovery(r: FreeUpRecord?): Boolean = r != null && r.revoked && r.askedOnce && r.state == FreeUpState.VERIFIED

    /** States in which the item is in a step of its own: it is not offered again until that settles. */
    private val busy = setOf(FreeUpState.MOVING, FreeUpState.IN_TRASH, FreeUpState.EMPTYING, FreeUpState.FREED, FreeUpState.RESTORED)

    /** The group [item] belongs to among [all] (the library): a burst by its token, else the folder and the name before the extension. */
    fun groupOf(item: MediaItem): String {
        val folder = Albums.keyOf(item).lowercase(Locale.ROOT)
        burst.find(item.name)?.let { return "$folder|burst:${it.groupValues[1]}" }
        return "$folder|${item.name.substringBeforeLast('.').lowercase(Locale.ROOT)}"
    }

    /** The copy at [destPath] (`o/<id>` in a cloud) is one of [leaving], the object ids being deleted from the cloud ([BucketCopies.leaving]). */
    fun isLeaving(destPath: String, leaving: Set<String>): Boolean = leaving.isNotEmpty() && destPath.substringAfterLast('/') in leaving

    /**
     * The rows of the backup's list Free up space may count as backed up: none whose copy is [leaving] the cloud, and none at all when
     * that cannot be read now (null). Such an item is then offered as little as one that was never backed up.
     */
    fun stillBackedUp(ledger: Map<String, BackupRecord>, leaving: Set<String>?): Map<String, BackupRecord> = when {
        leaving == null -> emptyMap()
        leaving.isEmpty() -> ledger
        else -> ledger.filterValues { !isLeaving(it.destPath, leaving) }
    }

    /**
     * What can leave the phone (design 2.1): of [items] (the library as it is now), those in the backup's folders that the ledger
     * ([ledger], the destination's rows) has as they are now, older than the age chosen, not changed today, and with none of the
     * reasons of [KeptReason]. Two or more items of one folder with one name (a still and its clip, a RAW and its JPEG) and a burst's
     * shots are one group: one member that stays keeps them all. [records]: the free-up store's rows of this destination by id.
     */
    fun offer(
        items: List<MediaItem>,
        config: BackupConfig,
        destination: FreeUpDestination,
        ledger: Map<String, BackupRecord>,
        records: Map<Long, FreeUpRecord>,
        facts: FreeUpFacts,
        options: FreeUpOptions,
        nowMs: Long,
    ): FreeUpChoice {
        val sources = BackupSelection.sources(items, config.albums, insideFolder = config.folderOnThisPhone)
        val byId = items.associateBy { it.id }
        val ageMs = options.effectiveAgeDays * DAY_MS
        val folders = options.folders?.mapTo(HashSet(), BackupSelection::normal)
        val reasons = HashMap<Long, KeptReason>()
        val rows = HashMap<Long, Pair<BackupSource, BackupRecord>>()
        var backedUp = 0
        for (s in sources) {
            val item = byId[s.mediaId] ?: continue
            val any = ledger[s.key]
            val row = any?.takeIf { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs && it.destPath.isNotBlank() }
            if (row != null) {
                backedUp++
                rows[item.id] = s to row
            }
            reasonOf(item, row?.atMs, any != null, records[item.id], facts, options, folders, destination, ageMs, nowMs)?.let { reasons[item.id] = it }
        }
        // The backup keeps identical files of one name and date once: of the items that share a copy, one may go (the lowest id),
        // and none when the copy already freed another item.
        val taken = records.values.filter { it.state in busy }.mapTo(HashSet()) { pathKey(it.destPath) }
        rows.entries.filter { it.key !in reasons }.groupBy { pathKey(it.value.second.destPath) }.forEach { (path, sharing) ->
            val stay = if (path in taken) sharing else sharing.sortedBy { it.key }.drop(1)
            stay.forEach { reasons[it.key] = KeptReason.SHARES_A_COPY }
        }
        // A group leaves whole or not at all: its members are every library item of the group, chosen or not.
        val groups = items.groupBy(::groupOf).filterValues { it.size > 1 }
        val groupOfId = HashMap<Long, String>()
        for ((g, members) in groups) {
            members.forEach { groupOfId[it.id] = g }
            // A member the backup does not take (another folder cannot share a group; a kind not taken can) stays, and so does the group.
            val stays = members.any { m -> m.id in reasons || m.id !in rows }
            if (stays) members.forEach { m -> if (m.id in rows && m.id !in reasons) reasons[m.id] = KeptReason.PARTNER_KEPT }
        }
        val candidates = ArrayList<FreeUpCandidate>()
        for (s in sources) {
            val (source, row) = rows[s.mediaId] ?: continue
            if (s.mediaId in reasons) continue
            val group = groupOfId[s.mediaId].orEmpty()
            candidates += FreeUpCandidate(byId.getValue(s.mediaId), source, row, group, groups[group]?.size ?: 1)
        }
        val kept = reasons.values.groupingBy { it }.eachCount()
        return FreeUpChoice(candidates, kept, backedUp)
    }

    private fun reasonOf(
        item: MediaItem,
        copyAtMs: Long?,
        hasRow: Boolean,
        record: FreeUpRecord?,
        facts: FreeUpFacts,
        options: FreeUpOptions,
        folders: Set<String>?,
        destination: FreeUpDestination,
        ageMs: Long,
        nowMs: Long,
    ): KeptReason? {
        val kindChosen = when (options.kinds) {
            FreeUpKinds.PHOTOS_AND_VIDEOS -> true
            FreeUpKinds.PHOTOS -> !item.isVideo
            FreeUpKinds.VIDEOS -> item.isVideo
        }
        val dated = dateOf(item)
        val addedMs = item.addedSec * 1000
        val modifiedMs = item.modifiedSec * 1000
        return when {
            !kindChosen || (folders != null && BackupSelection.normal(Albums.keyOf(item)) !in folders) -> KeptReason.NOT_CHOSEN
            // Taken AND added long enough ago: an old photo received yesterday stays. A date that is not known is not old.
            dated <= 0 || addedMs <= 0 || nowMs - dated < ageMs || nowMs - addedMs < ageMs -> KeptReason.RECENT
            modifiedMs <= 0 || nowMs - modifiedMs < FreeUpLimits.CHANGED_WITHIN_MS -> KeptReason.CHANGED_TODAY
            // A bucket's words tell a file that changed since its backup from one never backed up; a drive's say both at once.
            copyAtMs == null -> if (destination.isBucket && hasRow) KeptReason.CHANGED_SINCE_BACKUP else KeptReason.NOT_BACKED_UP_AS_NOW
            // A copy read back soon after it was written may come from the phone's memory, not the drive (no public call drops it). A
            // bucket's copy is read back over the network from the bucket itself, never from this phone, so the rule is a drive's only.
            !destination.isBucket && (copyAtMs <= 0 || nowMs - copyAtMs < FreeUpLimits.COPY_SETTLE_MS || copyAtMs >= facts.copiesSettledBeforeMs) -> KeptReason.COPY_JUST_WRITTEN
            item.favorite && !options.includeFavourites -> KeptReason.FAVOURITE
            (facts.privateUnknown || Albums.keyOf(item) in facts.privateFolders) && !options.includePrivate -> KeptReason.PRIVATE_FOLDER
            facts.idDataUnknown || item.id in facts.idData -> KeptReason.ID_DATA
            facts.inUseUnknown || item.id in facts.inUse -> KeptReason.IN_USE
            isRecoveryCopy(item.name) -> KeptReason.RECOVERY_COPY
            item.id in facts.vaultOffered -> KeptReason.VAULT
            // The volume rules are a drive's: a bucket is on no storage of this phone.
            !destination.isBucket && sameVolume(facts.volumes[item.id], destination.volumeId) -> KeptReason.SAME_VOLUME
            record != null && (record.state in busy || waitsForRecovery(record)) -> KeptReason.IN_PROGRESS
            else -> null
        }
    }

    /** A copy's path as the drive tells names apart (FAT and exFAT ignore case). */
    private fun pathKey(destPath: String): String = destPath.lowercase(Locale.ROOT)

    /** Taken, else modified, else added, as the backup dates a file (`BackupSelection.dateOf`); 0 when there is no date at all. */
    fun dateOf(item: MediaItem): Long = when {
        item.takenMs > 0 -> item.takenMs
        item.modifiedSec > 0 -> item.modifiedSec * 1000
        item.addedSec > 0 -> item.addedSec * 1000
        else -> 0L
    }

    /** `IMG_1_original.jpg`, `IMG_1_earlier (1).jpg`, `IMG_1_unfinished.mp4`: left by an interrupted write, kept for the user to look at. */
    fun isRecoveryCopy(name: String): Boolean = recoveryName.containsMatchIn(name.substringBeforeLast('.'))

    /**
     * The checked records that may go to Trash now: valid at [destination], in groups that are valid whole (one member that is not
     * keeps the others, and a group goes only when every member it had in the library at the check is checked: a check that stopped
     * between a still and its clip moves neither), each group whole in one batch of at most [size] (a group bigger than that never
     * goes: it stays checked). [offered]: when given, the ids the rules offer now with their group's size in the library now; an
     * item not among them, or a group that is another size now, stays. Oldest first, so what goes first is what was kept longest.
     */
    fun batches(
        records: Collection<FreeUpRecord>,
        destination: FreeUpDestination,
        nowMs: Long,
        size: Int = FreeUpLimits.BATCH_SIZE,
        offered: Map<Long, Int>? = null,
        inFull: Boolean,
        quick: Boolean = false,
        proofs: Map<Long, UploadProof>? = null,
    ): List<List<FreeUpRecord>> {
        val limit = size.coerceIn(1, FreeUpLimits.MAX_URIS)
        val here = records.filter { it.target == destination.target }
        val units = here.groupBy { it.group.ifEmpty { "id:${it.mediaId}" } }.values
            // [quick] alone counts what the Quick check proved (the summary); a move gives [proofs] too, and each must still hold.
            .filter { members ->
                members.size <= limit && isWhole(members, offered) &&
                    members.all { if (proofs != null) movable(it, destination, nowMs, inFull, proofs) else isValid(it, destination, nowMs, inFull, quick) }
            }
            .sortedWith(compareBy({ unit -> unit.minOf { it.takenMs } }, { unit -> unit.minOf { it.mediaId } }))
        return pack(units, limit)
    }

    /**
     * [records] to take out of Trash, in requests of at most [size] (Android 16 takes no more than [FreeUpLimits.MAX_URIS] in one),
     * each group whole in one request, so a request declined between two never leaves half a pair in Trash. A group bigger than
     * [size] (none is, in practice) is split rather than never put back.
     */
    fun putBackChunks(records: Collection<FreeUpRecord>, size: Int = FreeUpLimits.BATCH_SIZE): List<List<FreeUpRecord>> {
        val limit = size.coerceIn(1, FreeUpLimits.MAX_URIS)
        val units = records.groupBy { it.group.ifEmpty { "id:${it.mediaId}" } }.values.flatMap { it.sortedBy { r -> r.mediaId }.chunked(limit) }
        return pack(units, limit)
    }

    /** [units] in order, into lists of at most [limit], a unit never split. */
    private fun pack(units: Collection<List<FreeUpRecord>>, limit: Int): List<List<FreeUpRecord>> {
        val out = ArrayList<List<FreeUpRecord>>()
        var current = ArrayList<FreeUpRecord>()
        for (unit in units) {
            if (current.isNotEmpty() && current.size + unit.size > limit) {
                out += current
                current = ArrayList()
            }
            current.addAll(unit.sortedBy { it.mediaId })
            if (current.size >= limit) {
                out += current
                current = ArrayList()
            }
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /** A unit of [batches] that may go: alone, or its group's every member checked, and with [offered] each one offered now. */
    private fun isWhole(members: List<FreeUpRecord>, offered: Map<Long, Int>?): Boolean {
        if (offered != null && members.any { it.mediaId !in offered }) return false
        if (members.first().group.isEmpty()) return true
        if (members.any { it.groupSize != members.size }) return false
        return offered == null || members.all { offered[it.mediaId] == members.size }
    }
}
