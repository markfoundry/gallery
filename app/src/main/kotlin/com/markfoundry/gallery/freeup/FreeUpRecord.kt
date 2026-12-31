package com.markfoundry.gallery.freeup

/**
 * Where one photo or video is in Free up space (docs/FREE_UP_SPACE.md, "States"). A candidate is not stored: it is worked out
 * from the library, the backup ledger and the rules ([FreeUpRules]) each time. Every state is written to the store before the
 * step that relies on it, so a kill leaves a state the next start can settle from MediaStore ([FreeUpRecovery]).
 */
enum class FreeUpState {
    /** Its copy is being read and compared. A kill leaves it here; the next start makes it a candidate again. */
    CHECKING,

    /**
     * The phone's original bytes equal the copy's as read back at [FreeUpRecord.verifiedAt] (whole, or a bucket's spot check:
     * [FreeUpRecord.readLevel]); valid [FreeUpLimits.VALID_MS], and only as far as the choices ask ([FreeUpRules.isValid]).
     */
    VERIFIED,

    /** Kept on the phone: the copy is missing or different, could not be read, or the photo changed ([FreeUpRecord.why]). The next check clears it. */
    NO_MATCH,

    /** A Trash request for its batch is about to be sent or has been sent. Written before the request. */
    MOVING,

    /** Our request moved it to Trash and the check after the move passed: the one state whose space is ours to count. */
    IN_TRASH,

    /** Taken out of Trash again (Undo, "Put them back", the user, or the check after the move failed and it was restored). */
    PUT_BACK,

    /**
     * Reserved for a permanent delete sent by Free up space. Version 1 never writes it: Free up space only moves to Trash (owner
     * rule of 24 Dec) and the Trash screen empties it. Recovery still settles one, so a later version can add the step.
     */
    EMPTYING,

    /** Its row is gone from MediaStore after it was [IN_TRASH] (the Trash was emptied, or Android's 30 days ran out). The record stays: it is the Freed up list. */
    FREED,

    /** Something else trashed or deleted it before our request, or it changed while it was moved and could not be put back: never counted as ours. */
    LEFT,

    /** Put back on the phone from its copy. */
    RESTORED,
    ;

    /** The record is history only: the photo it describes is no longer on the phone under this id. */
    val terminal: Boolean get() = this == FREED || this == RESTORED
}

/** Why a record is [FreeUpState.NO_MATCH], [FreeUpState.LEFT] or [FreeUpState.PUT_BACK]. Counts only on the screens; never logged with a name. */
enum class FreeUpWhy {
    /** The ledger has no row for the photo with its size and modified time now: it changed since the backup, or was never copied. */
    NOT_BACKED_UP_AS_NOW,

    /** The copy is not where the ledger says, or a folder is in its place. "Back up again" applies. */
    COPY_MISSING,

    /** The copy has another size or other bytes (a copy made without location access is one). "Back up again" applies. */
    COPY_DIFFERENT,

    /** The copy could not be listed or read (not the drive going away: that ends the check). Checked again next time. */
    COPY_NOT_CHECKED,

    /** The photo changed while it was read, or since the check (at the last look before the request). */
    PHOTO_CHANGED,

    /** The photo could not be read on the phone. */
    PHOTO_NOT_READ,

    /** The photo is on the same storage volume as the copy (a backup folder on the same memory card). */
    SAME_VOLUME,

    /** It was in Trash (or gone) before our request: another app, the Vault, JPG to HEIC or the user put it there. */
    ALREADY_IN_TRASH,

    /** Its row went from MediaStore without our request (deleted by something else). */
    GONE,

    /** Its bytes in Trash were not the bytes that were checked: it was put back, or stays in Trash as not ours. */
    CHANGED_WHILE_MOVED,

    /** Restored from Trash by Undo, "Put them back" or the user. */
    TAKEN_BACK,

    /** A bucket only: the copy's index entry has no checksum (found again after a lost ledger), so the hash cannot be compared. Kept. */
    NO_CHECKSUM,

    /**
     * In Trash, not the checked bytes, from within a day of our request, but not taken as its Allow (another Trash request of this app
     * went out since, or that time could not be read): Free up space may have moved it there after it changed, or another app did (a
     * Deny, an edit, then any trash within the day looks the same). Never put back (the trash may be the Vault's), but said, with the
     * day Android deletes it, and in a permanent delete's note: it has no checked copy.
     */
    CHANGED_THEN_TRASHED,
    ;

    /** "Back up again" drops the ledger row of such an item, so the next backup makes a new copy beside the old one. */
    val backUpAgain: Boolean get() = this == COPY_MISSING || this == COPY_DIFFERENT
}

/**
 * The destination a check is bound to (design 1.6). [target] is the backup ledger's key (`saf:<tree>`), [stamp] says which
 * volume the tree is on ("vol:1234-ABCD"); a record made against another target or stamp is never valid here. [name] is what the
 * Back up page calls it.
 */
data class FreeUpDestination(val target: String, val stamp: String, val treeUri: String, val name: String, val volumeId: String) {
    /**
     * A bucket (sealed-bucket/spec/CLOUD_DELETE.md section 11): [target] is the cloud target id, [stamp] the repository's stamp for this key and place,
     * no tree and no volume. The volume rules are skipped for it, and its copies are read by [BucketCopyReader].
     */
    val isBucket: Boolean get() = target.startsWith(BUCKET_PREFIX)

    companion object {
        /** The start of a cloud target id (`BackupTargetIds.cloud`). */
        const val BUCKET_PREFIX = "cloud:"
    }
}

/**
 * How much of a copy a check read ([FreeUpRecord.readLevel]). [WHOLE]: every byte (a drive's copy always; a bucket's up to 32 MiB, or with
 * "Check videos in full"). [SPOT]: a bucket's copy over that, by its first and last parts, compared with the phone's file there, and the
 * checksum the backup recorded compared with the whole file. [NONE]: not known (a record from before this was kept): not a check.
 */
enum class ReadLevel {
    NONE,
    SPOT,
    WHOLE,

    /**
     * Not read back: the Quick check ([CheckMethod.QUICK]). The ledger row's upload hash was this file's hash at the check, and the
     * cloud reported the object with the size and the tag the upload recorded ([FreeUpRecord.copyTag], never empty for it). Weaker
     * than [SPOT]: valid only where the kept choices ask for the Quick check ([FreeUpRules.isValid]), never taken as a read-back.
     */
    QUICK,
}

/**
 * One item as the free-up store keeps it (design 3.1): names, folders, sizes, dates and a hash, no photo content, in `no_backup/`.
 * [modifiedMs] is MediaStore's DATE_MODIFIED in milliseconds (whole seconds, as the ledger keeps it); [generation] is
 * GENERATION_MODIFIED, a fast "something changed" signal only (it resets when MediaStore rebuilds). [sha256] and [sizeBytes] are
 * the original bytes the check read; [destPath] is where the copy is, under the backup folder. [group] ties a pair, a RAW with its
 * JPEG or a burst together (empty when alone): they move all or none. [batch] is the move it went to Trash in, [sentAt] when that
 * request was written, [expiresSec] the DATE_EXPIRES Android gave it in Trash. [volume] is the photo's VOLUME_NAME when it was
 * checked (a row that is not there is only "gone" while that volume is mounted and photo access is full); [groupSize] how many
 * library items its group had when it was checked (a group moves only with every one of them checked; 0 for a record from before
 * it was kept, which never moves as part of a group). [destName] is the drive's name as the backup showed it at the check (the Freed
 * up list says where each copy is, after a drive change too); "" for a record from before it was kept. Shown, never logged.
 * [firstSentAt] is when its last request was first written, before it went out ([sentAt] is taken again once it is out): a late
 * Allow's window starts there (0 for a record from before it was kept: [sentAt] then). [lookedAfter]: a bucket's only (sealed-bucket/spec/CLOUD_DELETE.md 12.1,
 * guard 6): its copy was looked at after the photo reached Trash and was there. False until then (and for every drive record, which has no
 * such look): a bucket's photo in Trash with it false is looked at again by the next session ([AfterMoveLook]) and said as not looked at.
 * [copyTag]: a bucket's only, the provider's `ETag` of the copy its check read back ("" when it gave none, and for a drive): the looks
 * before and after the move compare it, so a copy written again since with other bytes of the same length keeps the photo.
 * [readLevel]: how much of the copy its check read ([ReadLevel]); every check writes it, and a record kept by a build before it was kept
 * reads as [ReadLevel.NONE], so it is checked again, never trusted.
 */
data class FreeUpRecord(
    val target: String,
    val stamp: String,
    val mediaId: Long,
    val key: String,
    val name: String,
    val folder: String,
    val mime: String,
    val video: Boolean,
    val untyped: Boolean,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val generation: Long,
    val sha256: String,
    val destPath: String,
    val favorite: Boolean,
    val takenMs: Long,
    val group: String,
    val state: FreeUpState,
    val why: FreeUpWhy? = null,
    val verifiedAt: Long = 0,
    val batch: String = "",
    val sentAt: Long = 0,
    val trashedAt: Long = 0,
    val expiresSec: Long = 0,
    val freedAt: Long = 0,
    val volume: String = "",
    val groupSize: Int = 0,
    val destName: String = "",
    val firstSentAt: Long = 0,
    val lookedAfter: Boolean = false,
    val copyTag: String = "",
    val readLevel: ReadLevel = ReadLevel.NONE,
    /**
     * Its Quick check was taken back: the Quick check stopped itself after this record was filed ([FreeUpChecker]). It is never a
     * check again ([FreeUpRules.isValid]), but it keeps everything else: its level (the notes still say it was Quick-checked,
     * never read back) and its request times (a late Allow is still settled by recovery, with its look after the move).
     */
    val revoked: Boolean = false,
) {
    /** Checked against a bucket (its target is a cloud one): only such a record has a look after its move ([lookedAfter]). */
    val ofBucket: Boolean get() = target.startsWith(FreeUpDestination.BUCKET_PREFIX)

    /**
     * A Trash request was sent for it once: found in Trash in that request's window with no other Trash request of the app since, its
     * bytes there decide whether it is ours ([FreeUpRules.answers], [FreeUpRules.noOtherTrashSince]); later only as
     * [FreeUpRules.mayBeLateAllow] allows (within a day, no other request since).
     */
    val askedOnce: Boolean get() = sentAt > 0

    /** Kept because its photo changed after its request went out: a late Allow of that request may still trash it. */
    val changedAfterAsking: Boolean get() = state == FreeUpState.NO_MATCH && why == FreeUpWhy.PHOTO_CHANGED && askedOnce

    /** Moved to Trash by Free up space after it changed since its check: no checked copy, and to be put back. */
    val isChangedLeft: Boolean get() = state == FreeUpState.LEFT && why == FreeUpWhy.CHANGED_WHILE_MOVED

    /** In Trash with no checked copy, maybe moved there by Free up space after it changed ([FreeUpWhy.CHANGED_THEN_TRASHED]): said, never put back. */
    val isChangedThenTrashed: Boolean get() = state == FreeUpState.LEFT && why == FreeUpWhy.CHANGED_THEN_TRASHED

    /** The id the store files it under: one record per library id and destination. */
    val storeKey: String get() = keyOf(target, mediaId)

    /** How MediaStore is asked about it. */
    val ref: LocalRef get() = LocalRef(mediaId, video, untyped)

    companion object {
        fun keyOf(target: String, mediaId: Long): String = "$target|$mediaId"
    }
}
