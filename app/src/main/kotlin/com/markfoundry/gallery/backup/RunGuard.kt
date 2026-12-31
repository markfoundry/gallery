package com.markfoundry.gallery.backup

/**
 * What keeps a backup run from ending for good without a word: a restore in its way, a library that does not answer, an error nobody
 * expected. Pure, so each rule is a unit test ([RunGuardTest]); [BackupRun] applies them and keeps the counts in [BackupWatchState].
 */
internal object RunGuard {
    /** A library that does not answer (MediaProvider restarting) is tried again this many times in a row, then reported. */
    const val MAX_LIBRARY_FAILS = 3

    /** Errors in a row after which the work is not asked for again: a run that can only crash must not spin. */
    const val MAX_ERRORS = 3

    /** What is done next, what is remembered, and whether that was the last try. */
    data class Step(val next: RunNext, val state: BackupWatchState, val gaveUp: Boolean)

    /**
     * Another run holds the flag. A restore ([restoreActive]: queued or going): this backup is run again when it may, since work that ends
     * here would end the backup's whole chain. Another backup run: this one has nothing to do, unless it carries files of its own
     * ([ownFiles]: a run for chosen files, which no other run copies): that one is always run again. And a run over the library that finds a
     * **selection's** run going ([behindSelection]) is run again too: the selection copies none of its files, and a slice of the automatic
     * backup that ended here would leave its chain waiting for the next look, hours later.
     */
    fun whenBusy(restoreActive: Boolean, ownFiles: Boolean = false, behindSelection: Boolean = false): RunNext =
        if (restoreActive || ownFiles || behindSelection) RunNext.AGAIN else RunNext.DONE

    /**
     * Another run holds the flag and it is the one that may use mobile data ([mobileRunning]): it takes a few new files and ends. A run that
     * is not of that kind ([mobile] false: the Wi-Fi backup's, a press) is run again after the back-off, under the constraints it always
     * had. Ended here it would be lost, and what the mobile run does not take would wait for the next look, hours later.
     */
    fun behindMobile(mobile: Boolean, mobileRunning: () -> Boolean): Boolean = !mobile && mobileRunning()

    /** The library could not be read. The count is the run's own: WorkManager's attempt count grows with every slice of a long backup. */
    fun libraryFailed(state: BackupWatchState): Step =
        if (state.libraryFails < MAX_LIBRARY_FAILS) Step(RunNext.AGAIN, state.copy(libraryFails = state.libraryFails + 1), gaveUp = false)
        else Step(RunNext.DONE, state.copy(libraryFails = 0), gaveUp = true)

    /** The library was read: the same object when there is nothing to forget, so nothing is written. */
    fun libraryRead(state: BackupWatchState): BackupWatchState = if (state.libraryFails == 0) state else state.copy(libraryFails = 0)

    /** A run was ended by an error at [nowMs]. */
    fun failed(state: BackupWatchState, nowMs: Long): Step {
        val errors = state.errors + 1
        return if (errors < MAX_ERRORS) Step(RunNext.AGAIN, state.copy(errors = errors, errorAtMs = nowMs), gaveUp = false)
        else Step(RunNext.DONE, state.copy(errors = 0, errorAtMs = nowMs), gaveUp = true)
    }

    /** A run ended its own way: the same object when there is no error to forget. */
    fun ended(state: BackupWatchState): BackupWatchState = if (state.errors == 0 && state.errorAtMs == 0L) state else state.copy(errors = 0, errorAtMs = 0)
}
