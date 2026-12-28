package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.LedgerFull
import com.markfoundry.gallery.backup.cloud.restore.LocalMatch
import com.markfoundry.gallery.backup.cloud.restore.PhoneRow
import com.markfoundry.gallery.backup.cloud.restore.PhoneSide
import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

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
 * same tiers as [LocalMatch.isHereCheaply] (a test holds them equal), which says only yes or no. The library and the ledger are read once, at the
 * first look that succeeds; a phone that cannot be asked now has nothing on it, and is asked again at the next look.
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

    @Synchronized
    private fun library(): Library? = library ?: try {
        // Kept only when it was read: one failure (MediaStore busy a moment) does not make the phone empty for the rest of the session.
        Library(phone.library(), records(), idOf).also { library = it }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    } catch (e: LedgerFull) {
        // The ledger could not be read (its database failed): nothing is known to be on the phone.
        null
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
 * One look at the phone, shared in a session by what asks "is it on this phone": the thumbnails and originals ([copies], the file itself) and the
 * library's marks and Info ([match]). The library and the ledger are read together, and read again once that look is [FRESH_MS] old (a restore that
 * finished since put files on the phone and the ledger rows that name them); a look that failed is tried again at the next question. The id of each
 * library file is made once a session, whoever asks first: it is of the file's key, size and modified time, so it stays true across the looks.
 * Nothing here throws for a phone, a ledger or a session that cannot answer now: it is not on the phone.
 */
class SessionPhone(
    /** The phone's port, made at the first question. */
    phone: () -> PhoneSide,
    /** This destination's ledger rows (`BackupLedger.records(targetId)`), read at each look. */
    private val records: () -> Map<String, BackupRecord>,
    idOf: (BackupSource) -> String,
    private val address: (BackupSource) -> String,
    /** Milliseconds that only go forward, for how old a look is (never the wall clock, which can be set back). */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val port: PhoneSide by lazy(phone)
    private val ids = ConcurrentHashMap<Triple<String, Long, Long>, String>()
    private val idOnce: (BackupSource) -> String = { s -> ids.getOrPut(Triple(s.key, s.sizeBytes, s.modifiedMs)) { idOf(s) } }

    /** The library and the ledger as they were at [at], and what the copies and the marks make of them (each made at its first question). */
    private inner class Look(val at: Long, sources: List<BackupSource>, ledger: Map<String, BackupRecord>) {
        private val side: PhoneSide = object : PhoneSide by port {
            override fun library(): List<BackupSource> = sources
        }
        val copies = PhoneCopies(side, { ledger }, idOnce, address)

        /** Its library read and every file's id made now, so the marks and Info it answers later never make one (the session may be closed by then). */
        val match: LocalMatch by lazy { LocalMatch(side, ledger, idOnce).also { it.isHereCheaply("") } }
    }

    private var look: Look? = null

    @Synchronized
    private fun look(): Look {
        val t = clock()
        look?.takeIf { t - it.at < FRESH_MS }?.let { return it }
        look = null
        return Look(t, port.library(), records()).also { look = it }
    }

    /** The phone's own file of an object, for the thumbnails and the originals; null when it is not there or the phone cannot tell now. */
    val copies: LocalCopies = LocalCopies { id -> orNull { look().copies.uriOf(id) } }

    /** A [LocalMatch] for the marks and Info over the same look; null when the phone, its ledger or an id cannot be had now (the session closed during it). Blocking. */
    fun match(): LocalMatch? = orNull { look().match }

    private inline fun <T> orNull(block: () -> T?): T? = try {
        block()
    } catch (e: IOException) {
        // A closed session's InterruptedIOException (Home pressed during the look) among them.
        null
    } catch (e: SecurityException) {
        null
    } catch (e: LedgerFull) {
        null
    }

    companion object {
        /** How long one look at the phone answers: a restore that finished since is seen this long after at most. */
        const val FRESH_MS = 20_000L
    }
}
