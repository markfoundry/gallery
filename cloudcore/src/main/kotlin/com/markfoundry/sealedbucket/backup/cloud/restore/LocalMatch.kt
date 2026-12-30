package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.Fingerprint
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.library.PhonePlace
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.util.EnumMap
import java.util.Locale
import kotlin.math.abs

/** What [LocalMatch] found for one entry of the bucket. */
sealed interface Found {
    /**
     * On this phone, out of Trash, in [folder] (a relative path such as `DCIM/Camera/`). [newRow]: the library file whose bytes are the
     * object's and that the ledger has no row for as it is now; the restore gives it one pointing at the object, so its own backup uploads
     * nothing (design 3.6). Null: there is a row already, or the match was of the redacted view (the bucket holds a copy without the location,
     * so the file as it is, location included, is not backed up by it).
     */
    data class Here(val folder: String, val how: How, val newRow: BackupSource? = null) : Found

    /** Only in the phone's Trash: left out ("N are in Trash on this phone"); restoring from Trash is the better way back. */
    data object InTrash : Found

    /** Looked for by content and not found, or not certain: it is restored (a second copy costs space, a skipped one would be a loss). */
    data object NotHere : Found

    /** The list has no hash for it (tier D): download it, then [LocalMatch.matchDownloaded] with the hash of what came. */
    data object NeedsDownload : Found

    /** The phone cannot tell now (partial photo access, location access off, MediaStore did not answer): nothing is skipped or restored on it. */
    data object CannotTell : Found
}

/** Which tier found a match (design 3.4). */
@SealedBucketInternal
enum class How {
    /** A ledger row of this destination names the object, and its file is in the library with the row's size and modified time. */
    LEDGER,

    /** The object's id is the one a backup gives a library file now (its key, size and modified time). */
    ID,

    /** The file's original bytes hash to the entry's (or the downloaded) SHA-256. */
    CONTENT,

    /** Only the view without the location hashes to it (a backup that ran without location access). */
    REDACTED,
}

/**
 * "Already on this phone" (design 3.4), for one restore: one instance per run, so a candidate is read at most once while its row stays as
 * it was. Tiers in order: A (the ledger), B (the id a backup would give a library file now), C (library rows of exactly the entry's size,
 * Trash included, at most [cap], each read bracketed: as the original first, the redacted view only after an original read that did not
 * match), D ([matchDownloaded]: an entry with no hash, compared after its download). **Name, date and size never prove a match**: they only
 * choose and order the rows that are read. Every doubt (the cap, a row that keeps changing, a read that fails) ends as [Found.NotHere], so a
 * file is restored rather than skipped; a phone that cannot tell at all is [Found.CannotTell].
 */
@SealedBucketInternal
class LocalMatch(
    private val phone: PhoneSide,
    /** This destination's ledger rows (`BackupLedger.records(targetId)`), as they are when the restore starts. */
    records: Map<String, BackupRecord>,
    /** The id (64 lower-case hex) a backup files [BackupSource] under (`CloudKeys.id` of its key, size and modified time). */
    private val idOf: (BackupSource) -> String,
    private val cap: Int = CANDIDATES,
) {
    private val records = HashMap(records)

    /** Ledger rows by the object they name (more than one key may name one object). */
    private val byObject: Map<String, List<BackupRecord>> = records.values.groupBy { it.destPath.removePrefix(OBJECT_PREFIX) }

    private class Library(val sources: List<BackupSource>) {
        val byKey: Map<String, BackupSource> = sources.associateBy { it.key }
        val byMedia: Map<Long, BackupSource> = sources.associateBy { it.mediaId }
        var byId: Map<String, BackupSource>? = null
    }

    private var library: Library? = null

    /** Hashes read this restore, by the row as it was through the read (a row that changed is another key, so it is read again). */
    private val hashes = HashMap<PhoneRow, EnumMap<View, Fingerprint>>()

    /** Tiers A and B only (no read of a file): the library screen's "on this phone" mark. False when the phone did not answer. */
    fun isHereCheaply(id: String): Boolean = libraryOrNull()?.let { cheap(it, id) } != null

    /** Where [entry]'s file is on this phone for Info: the cheap tiers, and tier C too when [byContent] (one or two reads per candidate). */
    fun place(entry: CloudEntry, byContent: Boolean): PhonePlace {
        libraryOrNull()?.let { lib -> cheap(lib, entry.id)?.let { return PhonePlace.Here(it.folder) } }
        if (!byContent) return PhonePlace.NotChecked
        return when (val f = find(entry)) {
            is Found.Here -> PhonePlace.Here(f.folder)
            Found.InTrash -> PhonePlace.InTrash
            Found.NotHere -> PhonePlace.NotFound
            Found.NeedsDownload, Found.CannotTell -> PhonePlace.NotChecked
        }
    }

    /** Tiers A to C for [entry]; [Found.NeedsDownload] when it has no hash and the cheap tiers did not find it. */
    fun find(entry: CloudEntry): Found {
        if (!phone.seesEverything() || !phone.readsOriginals()) return Found.CannotTell
        val lib = libraryOrNull() ?: return Found.CannotTell
        cheap(lib, entry.id)?.let { return it }
        val sha = entry.sha256 ?: return Found.NeedsDownload
        return byContent(lib, entry, sha)
    }

    /** Tier D: [entry] (which had no hash) was downloaded, and its bytes hash to [sha256]. The same reads as tier C. */
    fun matchDownloaded(entry: CloudEntry, sha256: String): Found {
        if (!phone.seesEverything() || !phone.readsOriginals()) return Found.CannotTell
        val lib = libraryOrNull() ?: return Found.CannotTell
        return byContent(lib, entry, sha256)
    }

    /** A ledger row was written for [record]'s file: it counts as recorded for the rest of this restore. */
    fun recorded(record: BackupRecord) {
        records[record.key] = record
    }

    private fun libraryOrNull(): Library? = library ?: try {
        Library(phone.library()).also { library = it }
    } catch (e: IOException) {
        null
    }

    private fun isRecorded(s: BackupSource): Boolean = records[s.key]?.let { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs } == true

    private fun cheap(lib: Library, id: String): Found.Here? {
        // A: the ledger names the object, and its file is in the library as the row says (an older copy of an edited file is not: its row moved on).
        for (r in byObject[id].orEmpty()) {
            val s = lib.byKey[r.key] ?: continue
            if (s.sizeBytes == r.sizeBytes && s.modifiedMs == r.modifiedMs) return Found.Here(s.relativePath, How.LEDGER)
        }
        // B: a library file a backup would file under this very id now.
        val ids = lib.byId ?: lib.sources.associateBy(idOf).also { lib.byId = it }
        val s = ids[id] ?: return null
        return Found.Here(s.relativePath, How.ID, newRow = s.takeUnless(::isRecorded))
    }

    private fun byContent(lib: Library, entry: CloudEntry, sha: String): Found {
        val want = sha.lowercase(Locale.ROOT)
        val rows = try {
            phone.sameSize(entry.size)
        } catch (e: IOException) {
            return Found.CannotTell
        }
        val chosen = rows.filter { it.sizeBytes == entry.size }.sortedWith(order(entry)).take(cap)
        try {
            // A file in the library beats one in Trash; the original view beats the redacted one (only that one earns a ledger row).
            for (group in chosen.partition { !it.trashed }.toList()) {
                val readAsOriginal = ArrayList<PhoneRow>()
                for (c in group) {
                    val fp = hashOf(c, View.ORIGINAL) ?: continue
                    readAsOriginal += c
                    if (fp.sha256 == want) return hit(lib, c, How.CONTENT)
                }
                // The redacted view only of a row whose original was read and did not match: never in place of an original that could not be read.
                for (c in readAsOriginal) {
                    val fp = hashOf(c, View.REDACTED) ?: continue
                    if (fp.sha256 == want) return hit(lib, c, How.REDACTED)
                }
            }
        } catch (e: NoLocationAccess) {
            return Found.CannotTell
        }
        return Found.NotHere
    }

    private fun hit(lib: Library, row: PhoneRow, how: How): Found {
        if (row.trashed) return Found.InTrash
        // A ledger row only for the file exactly as it is (the original view), and only when the library item is the row that was read.
        val source = if (how == How.CONTENT) lib.byMedia[row.mediaId]?.takeIf { it.sizeBytes == row.sizeBytes && it.modifiedMs == row.modifiedMs && !isRecorded(it) } else null
        return Found.Here(row.relativePath, how, newRow = source)
    }

    /** Same name first, then the nearest date taken, then the newest row: only which rows are read, and in what order. */
    private fun order(entry: CloudEntry): Comparator<PhoneRow> {
        val name = plainName(entry.name)
        return compareBy<PhoneRow>({ if (it.trashed) 1 else 0 }, { if (plainName(it.name) == name) 0 else 1 }, { abs(it.takenMs - entry.takenMs) }, { -it.mediaId })
    }

    /**
     * [c]'s bytes as [view], read between two looks at its row (the FREE_UP_SPACE.md rule): the row must be the same before and after and the
     * bytes read its size, or the read is thrown away and done again, [TRIES] times. Null: gone, not read, or still changing.
     */
    private fun hashOf(c: PhoneRow, view: View): Fingerprint? {
        repeat(TRIES) {
            val before = rowNow(c) ?: return null
            if (before.sizeBytes != c.sizeBytes || before.trashed != c.trashed) return null
            hashes[before]?.get(view)?.let { return it }
            val fp = read(before, view) ?: return null
            val after = rowNow(c) ?: return null
            if (after == before && fp.size == before.sizeBytes) {
                hashes.getOrPut(before) { EnumMap(View::class.java) }[view] = fp
                return fp
            }
        }
        return null
    }

    private fun rowNow(c: PhoneRow): PhoneRow? = try {
        phone.row(c)
    } catch (e: IOException) {
        null
    }

    private fun read(row: PhoneRow, view: View): Fingerprint? = try {
        phone.hash(row, view)
    } catch (e: NoLocationAccess) {
        throw e
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    } catch (e: IllegalStateException) {
        // A provider that fails oddly: not read, so not a match.
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: UnsupportedOperationException) {
        null
    }

    companion object {
        /** Same-size rows read for one entry, at most. */
        const val CANDIDATES = 8

        /** Reads of one row before it counts as still changing. */
        const val TRIES = 3

        private const val OBJECT_PREFIX = "o/"
        private val TRASHED = Regex("""^\.trashed-[0-9]+-""")

        /** A name as it compares for ordering: without case, and without the prefix Android gives a file in Trash. */
        private fun plainName(name: String): String = name.replace(TRASHED, "").lowercase(Locale.ROOT)
    }
}
