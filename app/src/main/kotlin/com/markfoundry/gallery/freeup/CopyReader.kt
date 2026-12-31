package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.sealedbucket.backup.TargetUnavailable

/**
 * The backup's side of a check (design 1.4): reads a copy back from the destination. Nothing the ledger, an older listing or an
 * index says is believed: every [read] lists the copy's folder afresh and reads it back, whole on a drive ([DriveCopyReader]); a
 * bucket's large item is spot-checked unless the choices ask for it whole ([BucketCopyReader], [CopyRead.Read.level]). Tests use a
 * folder or a fake provider.
 *
 * A destination that is gone (unplugged, the grant taken back) throws [com.markfoundry.sealedbucket.backup.TargetUnavailable] from
 * any call: the check ends there and the item it was on is not verified.
 */
interface CopyReader {
    /** The destination this reader reads; a check made through it is bound to it. */
    val destination: FreeUpDestination

    /** Before a session: the grant is held and the drive answers. Throws [com.markfoundry.sealedbucket.backup.TargetUnavailable] otherwise. */
    fun prepare()

    /**
     * The copy at [destPath] (relative to the backup folder, "2026/12/IMG_1.jpg"): a fresh listing of its folder, then the file read
     * back through that listing's entry (whole, or spot-checked: [CopyRead.Read.level]), its length and SHA-256. [expectedSize] is the size of the phone's original: a
     * listed size that differs ends it as [CopyRead.OtherSize] without a read; a size the drive does not give is not believed,
     * the read decides. [stop] is asked between chunks.
     */
    fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead

    /**
     * The quick look before a move (design 1.6): each copy of [copies] (path to size) listed with that size, one listing per
     * folder, nothing read. A failed listing is [CopyLook.NOT_CHECKED], never "there".
     */
    fun look(copies: Map<String, Long>): Map<String, CopyLook>
}

/**
 * A [CopyReader] that knows each copy's hash without reading it (a bucket's index): the mover's looks give it what each copy was
 * checked as (path to size and SHA-256), and it compares the hash too. Its plain [CopyReader.look] proves nothing. [tags]: path to
 * the provider's tag of the copy its check read back ([CopyRead.Read.tag], [FreeUpRecord.copyTag]); another tag now is another copy.
 */
interface HashedLook {
    fun lookHashed(copies: Map<String, Fingerprint>, tags: Map<String, String> = emptyMap()): Map<String, CopyLook>

    /**
     * The look of the Quick check, for a copy that was not read back: as [lookHashed], and stricter ([BucketSession.lookStrict]): the
     * upload's tag must be given and be the very one the cloud answers now, and the object must be one a read reaches at once.
     */
    fun lookQuick(copies: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook>

    /**
     * The look after the photos reached Trash, which never throws and is never silent: what it can prove of each copy now (gone, changed,
     * there), and [CopyLook.NOT_CHECKED] only where it could not look at all (no unmetered network, the bucket did not answer).
     */
    fun lookHashedAfter(copies: Map<String, Fingerprint>, tags: Map<String, String> = emptyMap()): Map<String, CopyLook>
}

/** [length] bytes of a copy's content from [offset], as a spot check read them back: the SHA-256 (lower-case hex) of those bytes. */
data class CopyPart(val offset: Long, val length: Int, val sha256: String)

/** What [CopyReader.read] found. Only [Read] can make an item verified, and only when [Read.print] equals the original's. */
sealed interface CopyRead {
    /**
     * The copy as read back: its length and SHA-256 (of the bytes read whole, or for a spot check the one the backup recorded), and the
     * name the drive lists it under. [tag]: a bucket's `ETag` of the bytes read back ("" when the provider gave none, and for a drive),
     * which the looks before and after the move compare ([HashedLook]). [level]: how much was read, with no default (a reader that
     * does not say is not believed: [ReadLevel.NONE] is not a check); a spot check's [parts] are compared with the phone's file at the
     * same offsets by the checker.
     */
    data class Read(val print: Fingerprint, val name: String, val tag: String = "", val level: ReadLevel, val parts: List<CopyPart> = emptyList()) : CopyRead

    /** No file of that name in the folder, the folder is gone, or a folder is in its place. */
    data object Missing : CopyRead

    /** The listing gives another size than the original's. */
    data class OtherSize(val size: Long) : CopyRead

    /** The folder could not be listed or the file could not be opened or read to its end. */
    data object NotChecked : CopyRead

    /** A bucket only: the copy's index entry has no checksum to compare with (found again after a lost ledger). */
    data object NoChecksum : CopyRead

    /** [CopyReader.read]'s stop said so mid-read. */
    data object Stopped : CopyRead
}

/** What [CopyReader.look] found for one copy. */
enum class CopyLook { THERE, MISSING, OTHER_SIZE, NOT_CHECKED }

/** [NoDrive] for a bucket destination: it keeps [destination] for the mover's records and reads nothing (Put them back reads no copy). */
internal class NoCopies(override val destination: FreeUpDestination) : CopyReader {
    override fun prepare() = throw TargetUnavailable("no session")

    override fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead = CopyRead.NotChecked

    override fun look(copies: Map<String, Long>): Map<String, CopyLook> = copies.mapValues { CopyLook.NOT_CHECKED }
}

/**
 * A reader with no drive behind it, for what needs no copy: Put them back and the restore of a photo that changed while it was
 * moved, which must work when the backup destination was forgotten or changed. It reads nothing and cannot prepare, so a move
 * through it ends at once.
 */
internal object NoDrive : CopyReader {
    override val destination = FreeUpDestination(target = "", stamp = "", treeUri = "", name = "", volumeId = "")

    override fun prepare() = throw TargetUnavailable("no destination")

    override fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead = CopyRead.NotChecked

    override fun look(copies: Map<String, Long>): Map<String, CopyLook> = copies.mapValues { CopyLook.NOT_CHECKED }
}
