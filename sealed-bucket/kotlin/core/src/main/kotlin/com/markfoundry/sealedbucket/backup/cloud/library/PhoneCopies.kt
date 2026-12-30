package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.restore.LocalMatch
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneRow
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneSide
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** The phone's own copy of an object of the bucket (docs/CLOUD_BACKUP.md section 13.9): what the cloud library shows from the phone, with no request. */
@SealedBucketInternal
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
internal class PhoneCopies(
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
 * library's marks and Info ([match]). The ledger and then the library are read, every file's id made and the copies' and marks' maps made of them,
 * all on the reading thread. **Only the very first look is waited for**, and a first look that failed is not asked again for [FRESH_MS] (the
 * questions meanwhile answer at once: not known). Once a look is [FRESH_MS] old, the next question still answers from it
 * at once and starts one read again on a thread of its own ([background]), which replaces it when done (a restore that finished since put files
 * on the phone and the ledger rows that name them); a read again that fails keeps the look in use, and is tried again once [FRESH_MS] has passed
 * once more. [match] prefers the phone as it is now: a look that is due is read again on its own thread, unless a read is going on already, which
 * it never waits for. The id of each library file is made once a session: it is of the file's key, size and modified time, so it stays true
 * across the looks. Nothing here throws for a phone, a ledger or a session that cannot answer now: it is not on the phone.
 */
@SealedBucketInternal
class SessionPhone(
    /** The phone's port, made at the first question. */
    phone: () -> PhoneSide,
    /** This destination's ledger rows (`BackupLedger.records(targetId)`), read at each look. */
    private val records: () -> Map<String, BackupRecord>,
    idOf: (BackupSource) -> String,
    private val address: (BackupSource) -> String,
    /** Milliseconds that only go forward, for how old a look is (never the wall clock, which can be set back). */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Where a look that aged is read again (tests: a queue they run when they choose). */
    private val background: (Runnable) -> Unit = ::onLowThread,
    private val log: CoreLog = CoreLog.None,
) {
    private val port: PhoneSide by lazy(phone)
    private val ids = ConcurrentHashMap<Triple<String, Long, Long>, String>()
    private val idOnce: (BackupSource) -> String = { s -> ids.getOrPut(Triple(s.key, s.sizeBytes, s.modifiedMs)) { idOf(s) } }

    /** The library and the ledger as they were read, with every file's id and every map made: no question of this look makes one or waits for one. */
    private inner class Look(sources: List<BackupSource>, ledger: Map<String, BackupRecord>) {
        private val side: PhoneSide = object : PhoneSide by port {
            override fun library(): List<BackupSource> = sources
        }
        val copies = PhoneCopies(side, { ledger }, idOnce, address)
        val match = LocalMatch(side, ledger, idOnce)

        init {
            // Every file's id and every map made here, on the reading thread (throws when the session closed meanwhile; the look in use then stays):
            // the marks, Info and copies this look answers later never make one, nor wait behind one question that does.
            match.isHereCheaply("")
            copies.sourceOf("")
        }
    }

    private val lock = Any()
    private val first = Any()
    @Volatile private var look: Look? = null

    /** When the look in use was asked for, or a read again last started. Under [lock]. */
    private var askedAt = 0L

    /** A read again is going on. Under [lock]. */
    private var reading = false

    /** When the first look last failed (none in use yet), or null. Under [first]. */
    private var firstFailedAt: Long? = null

    /** A look made now: the ledger first (a broken one fails before the library is read), then the library, every id and map. Blocking; throws. */
    private fun read(): Look {
        val ledger = records()
        return Look(port.library(), ledger)
    }

    /** The look in use. The very first is read here (the one wait); one that is due starts a read again on [background] and still answers. */
    private fun current(): Look {
        look?.let { l ->
            if (claim()) startReadAgain()
            return l
        }
        synchronized(first) {
            look?.let { return it }
            val t = clock()
            // A first look that failed a moment ago: not asked again yet, so the tiles waiting here do not each read the phone in turn.
            firstFailedAt?.let { if (t - it < FRESH_MS) throw IOException("the phone could not be read a moment ago") }
            val made = try {
                read()
            } catch (e: Throwable) {
                firstFailedAt = t
                throw e
            }
            firstFailedAt = null
            synchronized(lock) {
                askedAt = t
                look = made
            }
            return made
        }
    }

    /** The read again [claim]ed, on [background]: nothing it throws (an OutOfMemoryError among them) leaves that thread, and one that cannot start is let go. */
    private fun startReadAgain() {
        try {
            background(Runnable {
                try {
                    readAgain()
                } catch (e: Throwable) {
                    log.w(TAG, "readAgain: the look in use stays, ${e.javaClass.simpleName}")
                }
            })
        } catch (e: Throwable) {
            synchronized(lock) { reading = false }
            log.w(TAG, "startReadAgain: not started, ${e.javaClass.simpleName}")
        }
    }

    /** True when the look in use is [FRESH_MS] old and no read again is going on: the caller then makes the one read again. */
    private fun claim(): Boolean = synchronized(lock) {
        val t = clock()
        if (reading || t - askedAt < FRESH_MS) return false
        reading = true
        askedAt = t
        true
    }

    /** The read again the caller claimed. The look it made, or the one in use when it failed (tried again once due). Never throws. */
    private fun readAgain(): Look = try {
        read().also { synchronized(lock) { look = it } }
    } catch (e: Exception) {
        // The phone, the ledger or the session could not answer: the look in use stays.
        checkNotNull(look)
    } finally {
        synchronized(lock) { reading = false }
    }

    /** The phone's own file of an object, for the thumbnails and the originals; null when it is not there or the phone cannot tell now. */
    val copies: LocalCopies = LocalCopies { id -> orNull { current().copies.uriOf(id) } }

    /**
     * A [LocalMatch] for the marks and Info over the same look: one that is due is read again here first, unless a read again is going on (the look
     * in use answers then); null when there is none and the phone, its ledger or an id cannot be had now (the session closed during it). Blocking.
     */
    fun match(): LocalMatch? = orNull {
        val l = look ?: return@orNull current().match
        if (claim()) readAgain().match else (look ?: l).match
    }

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
        /** How old a look is before it is read again: a restore that finished since is seen this long after, and a read later, at most. */
        const val FRESH_MS = 20_000L

        private const val TAG = "SessionPhone"

        /** A read again: on a thread of its own, low priority, that never keeps the process alive. */
        internal fun onLowThread(work: Runnable) {
            Thread(work, "cloud-phone-look").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }.start()
        }
    }
}
