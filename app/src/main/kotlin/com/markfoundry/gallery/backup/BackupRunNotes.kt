package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.Reason

/**
 * What the engine tells about a run besides its progress, for the log (docs/CLOUD_BACKUP.md 13.15). Every method has an empty default: a
 * run with no log ([None]) costs nothing. Called from the run's own thread only.
 */
interface BackupRunNotes {
    /** The plan is made: [files] to copy, [bytes] of them, at most [uploads] at once (1 for a drive). */
    fun planned(files: Int, bytes: Long, uploads: Int) = Unit

    /** How far the run is: asked often (a poll of the uploads, each file end), says something at most once a minute. */
    fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) = Unit

    /** The run ends at a file boundary: [reason] is what the pacer said (the phone's state), else [held] is the Vault hold, else it was a Stop. */
    fun paused(reason: Reason?, held: Boolean) = Unit

    /** One file of the run ended: the library [id], its size, how long it took, and how it ended ([FILE_COPIED], [FILE_ALREADY], [FILE_FAILED], ...). */
    fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String) = Unit

    companion object {
        const val FILE_COPIED = "copied"
        const val FILE_ALREADY = "already_there"
        const val FILE_FAILED = "failed"
        const val FILE_TOO_BIG = "too_big"
        const val FILE_STOPPED = "stopped"
        const val FILE_ERROR = "error"
    }

    object None : BackupRunNotes
}
