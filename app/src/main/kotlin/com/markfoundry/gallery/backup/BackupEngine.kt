package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupLayout
import com.markfoundry.gallery.domain.BackupPlanner
import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupRun
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.domain.BackupSpace
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/** How far a run has got: files and bytes, and the name of the file it is on. */
data class BackupProgress(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long, val current: String)

/** What the caller can do to a run: [stop] is asked between chunks of a file, [progress] is told as it goes. */
class BackupControl(val stop: () -> Boolean = { false }, val progress: (BackupProgress) -> Unit = {})

/** Why a run ended. */
sealed interface BackupEnd {
    /** It went through every file (some may have failed: see [BackupResult.failed]). */
    data object Complete : BackupEnd

    /** The user (or the system) stopped it. What was copied stays; the next run goes on. */
    data object Stopped : BackupEnd

    /** The drive has too little room: nothing was copied. */
    data class Refused(val needed: Long, val free: Long) : BackupEnd

    /** The drive filled up part way. */
    data object DriveFull : BackupEnd

    /** The drive went away (unplugged, the card is out, the provider is not answering). */
    data object Unavailable : BackupEnd

    /** The system no longer lets Photos write to the destination (the grant was taken back). Checked before a run starts. */
    data object NoAccess : BackupEnd
}

data class BackupResult(
    val end: BackupEnd,
    val copied: Int,
    /** Files that were at the destination already (a lost ledger, or a kill before the ledger was written). */
    val alreadyThere: Int,
    val failed: Int,
    val bytes: Long,
    /** Files not looked at when the run ended early. */
    val remaining: Int,
)

/**
 * "Back up now": copies the files [BackupPlanner] says are new to a [BackupTarget], one at a time, and writes each into
 * the [ledger] only once it is verified at the destination.
 *
 * - **Never overwrites**: a name that is taken (by a different file) becomes "name (1).ext".
 * - **Never deletes from the phone**: [SourceReader] only opens. The only thing ever removed is a leftover partial file
 *   of its own, which has the [BackupLayout.TEMP_SUFFIX].
 * - **Verifies**: a file is written under a temporary name; its size at the destination must equal the bytes read
 *   and the size the library said, or it is thrown away and tried once more, then counted as failed.
 * - **Resumable**: every file is recorded on its own, so a run that dies (a kill, the drive pulled) loses at most the
 *   file it was on. A file moved into place just before a kill is found at the destination next time and recorded
 *   without a second copy.
 * - **Free space first**: what still has to be copied is counted, and a drive with less room than that (and a small
 *   reserve) refuses the run before it starts.
 *
 * Blocking: run it off the main thread.
 */
class BackupEngine(
    private val target: BackupTarget,
    private val ledger: BackupLedger,
    private val reader: SourceReader,
    private val arrangement: BackupArrangement,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Dir(val folders: List<String>) {
        val entries = HashMap<String, TargetEntry>()

        fun key(name: String) = name.lowercase(Locale.ROOT)

        fun taken(name: String) = key(name) in entries
    }

    /** One file of the run: where it goes, and whether it is already there. */
    private class Job(val source: BackupSource, val dir: Dir, val name: String, val alreadyThere: Boolean)

    private sealed interface Attempt {
        data class Copied(val bytes: Long) : Attempt
        data object Failed : Attempt
        data object Stopped : Attempt
    }

    fun run(sources: List<BackupSource>, control: BackupControl = BackupControl()): BackupResult {
        val records = ledger.records(target.id)
        val plan = BackupPlanner.plan(sources, records)
        var copied = 0
        var already = 0
        var failed = 0
        var bytes = 0L
        var jobs: List<Job> = emptyList()

        fun result(end: BackupEnd): BackupResult {
            val remaining = (jobs.size - copied - already - failed).coerceAtLeast(0)
            if (copied > 0 || end == BackupEnd.Complete) {
                ledger.setLastRun(target.id, BackupRun(now(), copied, bytes, failed, complete = end == BackupEnd.Complete))
            }
            return BackupResult(end, copied, already, failed, bytes, remaining)
        }

        try {
            jobs = resolve(plan.pending, records)
            val toCopy = jobs.filterNot { it.alreadyThere }
            val needed = toCopy.sumOf { it.source.sizeBytes }
            val space = BackupSpace.check(needed, if (toCopy.isEmpty()) null else target.freeBytes())
            if (space is BackupSpace.Refused) return BackupResult(BackupEnd.Refused(space.needed, space.free), 0, 0, 0, 0, jobs.size)

            var done = 0
            fun report(current: String, partial: Long = 0) =
                control.progress(BackupProgress(done, jobs.size, bytes + partial, needed, current))

            for (job in jobs) {
                if (control.stop()) return result(BackupEnd.Stopped)
                val s = job.source
                if (job.alreadyThere) {
                    ledger.record(target.id, record(job, job.name))
                    already++
                } else {
                    when (val a = copyFile(job, control) { partial -> report(s.name, partial) }) {
                        is Attempt.Copied -> {
                            copied++
                            bytes += a.bytes
                        }
                        Attempt.Failed -> failed++
                        Attempt.Stopped -> return result(BackupEnd.Stopped)
                    }
                }
                done++
                report(s.name)
            }
            return result(BackupEnd.Complete)
        } catch (e: TargetUnavailable) {
            return result(BackupEnd.Unavailable)
        } catch (e: TargetFull) {
            return result(BackupEnd.DriveFull)
        }
    }

    /** Where every pending file goes, reading each destination folder once. Names are claimed so two files never get one. */
    private fun resolve(pending: List<BackupSource>, records: Map<String, BackupRecord>): List<Job> {
        val dirs = HashMap<String, Dir>()
        val owners = HashMap<String, String>()
        for (r in records.values) owners[r.destPath.lowercase(Locale.ROOT)] = r.key
        val jobs = ArrayList<Job>(pending.size)
        for (s in pending) {
            val folders = BackupLayout.folders(arrangement, s, zone)
            val dir = dirs.getOrPut(folders.joinToString("/")) { load(folders) }
            val wanted = BackupLayout.fileName(s.name)
            val path = BackupLayout.path(folders, wanted).lowercase(Locale.ROOT)
            val existing = dir.entries[dir.key(wanted)]
            val owner = owners[path]
            if (existing != null && !existing.isDir && sameFile(existing, s) && (owner == null || owner == s.key)) {
                owners[path] = s.key
                jobs += Job(s, dir, existing.name, alreadyThere = true)
            } else {
                val name = BackupLayout.freeName(wanted) { dir.taken(it) }
                dir.entries[dir.key(name)] = TargetEntry(name, s.sizeBytes, s.modifiedMs, false)
                owners[BackupLayout.path(folders, name).lowercase(Locale.ROOT)] = s.key
                jobs += Job(s, dir, name, alreadyThere = false)
            }
        }
        return jobs
    }

    /** Lists [folders] and removes the partial files an earlier run left in it. */
    private fun load(folders: List<String>): Dir {
        val dir = Dir(folders)
        for (e in target.list(folders)) {
            if (!e.isDir && BackupLayout.isTemp(e.name)) {
                target.delete(folders, e.name)
            } else {
                dir.entries[dir.key(e.name)] = e
            }
        }
        return dir
    }

    private fun sameFile(existing: TargetEntry, s: BackupSource): Boolean =
        existing.sizeBytes == s.sizeBytes &&
            (!target.keepsModifiedTime || existing.modifiedMs <= 0 || abs(existing.modifiedMs - s.modifiedMs) <= TIME_SLACK_MS)

    private fun record(job: Job, name: String) =
        BackupRecord(job.source.key, job.source.sizeBytes, job.source.modifiedMs, BackupLayout.path(job.dir.folders, name), now())

    /** One file, tried twice. A drive that is gone or full ends the run instead ([TargetUnavailable], [TargetFull]). */
    private fun copyFile(job: Job, control: BackupControl, partial: (Long) -> Unit): Attempt {
        var last: Attempt = Attempt.Failed
        repeat(ATTEMPTS) {
            last = try {
                attempt(job, control, partial)
            } catch (e: TargetUnavailable) {
                throw e
            } catch (e: TargetFull) {
                throw e
            } catch (e: IOException) {
                Attempt.Failed
            }
            if (last !is Attempt.Failed) return last
        }
        return last
    }

    private fun attempt(job: Job, control: BackupControl, partial: (Long) -> Unit): Attempt {
        val source = job.source
        val input = openOrNull(source) ?: return Attempt.Failed
        input.use {
            val file = target.startFile(job.dir.folders, BackupLayout.tempName(job.name))
            try {
                val buffer = ByteArray(CHUNK)
                var total = 0L
                var reported = 0L
                while (true) {
                    if (control.stop()) {
                        file.discard()
                        return Attempt.Stopped
                    }
                    val n = input.read(buffer)
                    if (n < 0) break
                    file.output.write(buffer, 0, n)
                    total += n
                    if (total - reported >= REPORT_EVERY) {
                        reported = total
                        partial(total)
                    }
                }
                val size = file.finish()
                // The bytes read, the bytes at the destination and the size the library gave must all agree.
                if (size != total || total != source.sizeBytes) {
                    file.discard()
                    return Attempt.Failed
                }
                file.commit(job.name, source.modifiedMs)
                ledger.record(target.id, record(job, job.name))
                return Attempt.Copied(total)
            } catch (e: IOException) {
                runCatching { file.discard() }
                throw e
            }
        }
    }

    private fun openOrNull(source: BackupSource): java.io.InputStream? = try {
        reader.open(source)
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private companion object {
        const val CHUNK = 256 * 1024
        const val REPORT_EVERY = 8L * 1024 * 1024
        const val ATTEMPTS = 2

        /** FAT and exFAT keep modified times to two seconds. */
        const val TIME_SLACK_MS = 2_000L
    }
}
