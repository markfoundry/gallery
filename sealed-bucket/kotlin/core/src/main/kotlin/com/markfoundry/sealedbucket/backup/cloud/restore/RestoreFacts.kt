package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal

/** One file chosen for a restore, as the sheet counts it: its size, its kind, and whether the cheap checks know it is on this phone. */
data class Chosen(val id: String, val size: Long, val video: Boolean, val onPhone: Boolean)

/** What the sheet's refusals are made of, read from the phone. */
data class RestoreFacts(
    val seesEverything: Boolean,
    val readsOriginals: Boolean,
    val freeBytes: Long,
    /** Backup work is running or queued (a waiting retry too): no backup is dropped for a restore (design 4). */
    val backupActive: Boolean,
    /** A queue that has not ended is here, or its work is: its card is where to go on. */
    val restoreQueued: Boolean,
) {
    companion object {
        /**
         * The files of [ids] (each once, in order): from [rows] when they hold the id, else from [details] (an older copy); an id neither knows is
         * left out (and the host's start refuses a list that is not the checked one).
         */
        suspend fun chosen(ids: List<String>, rows: LibraryRows?, details: suspend (String) -> CloudEntry?): List<Chosen> = ids.distinct().mapNotNull { id ->
            val r = rows?.indexOf(id) ?: -1
            if (r >= 0) Chosen(id, rows!!.sizeBytes(r), rows.isVideo(r), rows.onPhone(r)) else details(id)?.let { Chosen(it.id, it.size, it.mime.startsWith("video/"), onPhone = false) }
        }

        /**
         * The sheet's facts for [chosen], refusals most urgent first. What the cheap checks know is on this phone is counted in
         * [RestoreCheck.alreadyHere] and left out of the bytes (the run leaves it out too). Room: the other files plus the reserve the run leaves free.
         */
        fun check(chosen: List<Chosen>, f: RestoreFacts): RestoreCheck {
            val bytes = chosen.sumOf { if (it.onPhone) 0L else it.size }
            val refusals = buildList {
                if (!f.seesEverything) add(RestoreRefusal.PARTIAL_ACCESS)
                if (!f.readsOriginals) add(RestoreRefusal.NO_LOCATION_ACCESS)
                if (bytes + RestoreEngine.RESERVE_BYTES > f.freeBytes) add(RestoreRefusal.NO_ROOM)
                if (f.backupActive) add(RestoreRefusal.BACKUP_RUNNING)
                if (f.restoreQueued) add(RestoreRefusal.RESTORE_RUNNING)
            }
            val videos = chosen.count { it.video }
            return RestoreCheck(photos = chosen.size - videos, videos = videos, bytes = bytes, freeBytes = f.freeBytes, alreadyHere = chosen.count { it.onPhone }, refusals = refusals)
        }
    }
}
