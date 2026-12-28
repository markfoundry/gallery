package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.LedgerFull
import com.markfoundry.gallery.backup.cloud.restore.PhoneRow
import com.markfoundry.gallery.backup.cloud.restore.PhoneSide
import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupSource
import java.io.IOException

/** The phone's own copy of an object of the bucket (docs/CLOUD_BACKUP.md section 13.9): what the cloud library shows from the phone, with no request. */
fun interface LocalCopies {
    /**
     * The content address of the file on this phone that is the object [id], checked now (still in the library, the same size and modified time, not
     * in Trash); null when it is not on this phone, or the phone cannot tell now. Blocking: off the main thread.
     */
    fun uriOf(id: String): String?
}

/**
 * [LocalCopies] over the phone's library ([PhoneSide], MediaStore on the phone) and this destination's backup ledger: the two cheap tiers of "already on
 * this phone" (design 3.4), which name the very file: **A**, a ledger row names `o/<id>` and its file is in the library with the row's size and
 * modified time (a restored file, whose modified time is not the one it was backed up with); **B**, the id a backup would give a library file now is
 * [id]. Then the file's row is read again ([PhoneSide.row]): gone, of another size or time (edited since), or in Trash, and it is not the object. The
 * same tiers as [com.markfoundry.gallery.backup.cloud.restore.LocalMatch.isHereCheaply] (a test holds them equal), which says only yes or no.
 * The library and the ledger are read once, at the first look; a phone that cannot be asked has nothing on it for this session.
 */
class PhoneCopies(
    private val phone: PhoneSide,
    /** This destination's ledger rows (`BackupLedger.records(targetId)`), read at the first look. */
    private val records: () -> Map<String, BackupRecord>,
    /** The id (64 lower-case hex) a backup gives a [BackupSource] under this session's key. */
    private val idOf: (BackupSource) -> String,
    /** The content address of a library file (`MediaStoreReader.uriOf`). */
    private val address: (BackupSource) -> String,
) : LocalCopies {
    private class Library(sources: List<BackupSource>, records: Map<String, BackupRecord>, idOf: (BackupSource) -> String) {
        val byKey: Map<String, BackupSource> = sources.associateBy { it.key }
        val byId: Map<String, BackupSource> = sources.associateBy(idOf)
        val byObject: Map<String, List<BackupRecord>> = records.values.groupBy { it.destPath.removePrefix(OBJECT_PREFIX) }
    }

    private var library: Library? = null
    private var read = false

    @Synchronized
    private fun library(): Library? {
        if (read) return library
        read = true
        library = try {
            Library(phone.library(), records(), idOf)
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: LedgerFull) {
            // The ledger could not be read (its database failed): nothing is known to be on the phone.
            null
        }
        return library
    }

    /** The library file that is the object [id] (tiers A then B), as the library listed it; null when none is. */
    fun sourceOf(id: String): BackupSource? {
        val lib = library() ?: return null
        for (r in lib.byObject[id].orEmpty()) {
            val s = lib.byKey[r.key] ?: continue
            // An older copy of an edited file is not: its row moved on with the file.
            if (s.sizeBytes == r.sizeBytes && s.modifiedMs == r.modifiedMs) return s
        }
        return lib.byId[id]
    }

    override fun uriOf(id: String): String? {
        val s = sourceOf(id) ?: return null
        val now = try {
            phone.row(PhoneRow(s.mediaId, s.relativePath, s.name, s.sizeBytes, s.modifiedMs, 0, s.dateMs, false))
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } ?: return null
        if (now.trashed || now.sizeBytes != s.sizeBytes || now.modifiedMs != s.modifiedMs) return null
        return address(s)
    }

    private companion object {
        const val OBJECT_PREFIX = "o/"
    }
}

/**
 * One look at the phone for a whole session, shared by what asks "is it on this phone": the thumbnails and originals ([copies], the file itself) and
 * the library's marks and Info ([match], [com.markfoundry.gallery.backup.cloud.restore.LocalMatch]). The library is read once (a read that failed is
 * tried again at the next question), the ledger once, and the id of each library file is made once, whoever asks first.
 */
class SessionPhone(
    /** The phone's port, made at the first question. */
    phone: () -> PhoneSide,
    /** This destination's ledger rows (`BackupLedger.records(targetId)`). */
    records: () -> Map<String, BackupRecord>,
    idOf: (BackupSource) -> String,
    address: (BackupSource) -> String,
) {
    private val once by lazy { OnceLibrary(phone()) }
    private val ledger: Map<String, BackupRecord> by lazy(records)
    private val ids = java.util.concurrent.ConcurrentHashMap<Triple<String, Long, Long>, String>()
    private val idOnce: (BackupSource) -> String = { s -> ids.getOrPut(Triple(s.key, s.sizeBytes, s.modifiedMs)) { idOf(s) } }

    /** The phone's own file of an object, for the thumbnails and the originals. */
    val copies: PhoneCopies by lazy { PhoneCopies(once, { ledger }, idOnce, address) }

    /**
     * A [com.markfoundry.gallery.backup.cloud.restore.LocalMatch] for the marks and Info over the same look, its library read now and every file's id
     * made (so the marks and Info it answers later never make one: the session may be closed by then); null when the phone, its ledger or an id cannot
     * be had now (the session closed during the first look: Home pressed), asked again at the next call. Never throws for those. Blocking.
     */
    fun match(): com.markfoundry.gallery.backup.cloud.restore.LocalMatch? = try {
        val m = com.markfoundry.gallery.backup.cloud.restore.LocalMatch(once, ledger, idOnce)
        m.isHereCheaply("")
        if (once.read) m else null
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    } catch (e: LedgerFull) {
        null
    }

    /** [phone] whose library is kept once it was read (a failure is not: the next question asks again). */
    private class OnceLibrary(private val phone: PhoneSide) : PhoneSide by phone {
        @Volatile private var sources: List<BackupSource>? = null

        val read: Boolean get() = sources != null

        @Synchronized
        override fun library(): List<BackupSource> = sources ?: phone.library().also { sources = it }
    }
}
