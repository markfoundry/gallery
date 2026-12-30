package com.markfoundry.gallery.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Debug builds only: a restore queue that writes nothing and fetches nothing. [scenario] is the card it starts in: `idle`, `going` (goes on by itself to
 * the end), `going-static`, `paused-network`, `paused-system`, `paused-backup`, `cannot-tell`, `no-room`, `stopped`, `refused`, `bad-answers`, `done`, `done-dates`, `partial`, `trash`. [check] is
 * what the sheet finds: `ok`, `already` (6 are here), `all-here`, `partial-access`, `no-location`, `no-room`, `backup`, `restore-running`, `slow`, `many`
 * (everything at once). Restore starts a run that moves; Stop, Continue, Try again and Clear work on it (see [CloudLibraryHarnessActivity]).
 */
class DemoRestoreQueue(scenario: String, private val check: String = "ok") : RestoreQueue {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(initial(scenario))
    override val state: StateFlow<RestoreState> get() = _state
    private var job: Job? = null

    init {
        if (scenario == "going") go()
    }

    private fun initial(scenario: String): RestoreState {
        val base = RestoreState(RestoreStatus.IDLE, total = 120, restored = 34, alreadyHere = 6, bytesTotal = 3_400_000_000, bytesDone = 1_100_000_000)
        return when (scenario) {
            "going", "going-static" -> base.copy(status = RestoreStatus.GOING)
            "paused-network" -> base.copy(status = RestoreStatus.PAUSED_NETWORK)
            "paused-system" -> base.copy(status = RestoreStatus.PAUSED_SYSTEM)
            "paused-backup" -> base.copy(status = RestoreStatus.PAUSED_BACKUP)
            "cannot-tell" -> base.copy(status = RestoreStatus.CANNOT_TELL)
            "no-room" -> base.copy(status = RestoreStatus.NO_ROOM, needBytes = 640_000_000)
            "stopped" -> base.copy(status = RestoreStatus.STOPPED)
            "refused" -> base.copy(status = RestoreStatus.REFUSED, refused = CloudWhy.NOT_ALLOWED)
            "bad-answers" -> base.copy(status = RestoreStatus.BAD_ANSWERS)
            "done" -> base.copy(status = RestoreStatus.DONE, restored = 114, bytesDone = 3_400_000_000)
            "done-dates" -> base.copy(status = RestoreStatus.DONE, restored = 114, bytesDone = 3_400_000_000, datesNotKept = 3)
            "partial" -> partial()
            "trash" -> base.copy(status = RestoreStatus.GOING, inTrash = 2)
            else -> RestoreState(RestoreStatus.IDLE)
        }
    }

    private fun partial() = RestoreState(
        RestoreStatus.DONE, total = 120, restored = 110, alreadyHere = 6, bytesTotal = 3_400_000_000, bytesDone = 3_400_000_000,
        failed = mapOf(RestoreWhy.DAMAGED to 2, RestoreWhy.MISSING to 1, RestoreWhy.NOT_WRITTEN to 1), failedIds = listOf(DemoRows.idOf(2), DemoRows.idOf(5), DemoRows.idOf(8), DemoRows.idOf(11)),
    )

    /** Goes on from where the state is, one file at a time, to the end. */
    private fun go() {
        job?.cancel()
        _state.value = _state.value.copy(status = RestoreStatus.GOING)
        job = scope.launch {
            while (true) {
                delay(450)
                val s = _state.value
                if (s.status != RestoreStatus.GOING) return@launch
                val done = s.restored + 1
                val bytes = (s.bytesDone + s.bytesTotal / s.total.coerceAtLeast(1)).coerceAtMost(s.bytesTotal)
                _state.value = if (s.total - done - s.alreadyHere <= 0) s.copy(status = RestoreStatus.DONE, restored = done, bytesDone = s.bytesTotal) else s.copy(restored = done, bytesDone = bytes)
            }
        }
    }

    override suspend fun check(ids: List<String>): RestoreCheck {
        if (check == "slow") delay(2500)
        val n = ids.size
        val refusals = when (check) {
            "partial-access" -> listOf(RestoreRefusal.PARTIAL_ACCESS)
            "no-location" -> listOf(RestoreRefusal.NO_LOCATION_ACCESS)
            "no-room" -> listOf(RestoreRefusal.NO_ROOM)
            "backup" -> listOf(RestoreRefusal.BACKUP_RUNNING)
            "restore-running" -> listOf(RestoreRefusal.RESTORE_RUNNING)
            "many" -> RestoreRefusal.entries.toList()
            else -> emptyList()
        }
        val bytes = n * 3_400_000L
        return RestoreCheck(
            photos = n - n / 9, videos = n / 9, bytes = bytes,
            freeBytes = if (check == "no-room" || check == "many") bytes / 3 else 21_000_000_000L,
            alreadyHere = when (check) {
                "already", "many" -> 6.coerceAtMost(n)
                "all-here" -> n
                else -> 0
            },
            refusals = refusals,
        )
    }

    override fun start(ids: List<String>, allowMetered: Boolean): Boolean {
        if (check in REFUSED_NOW) return false
        _state.value = RestoreState(RestoreStatus.GOING, total = ids.size, alreadyHere = ids.size / 10, bytesTotal = ids.size * 3_400_000L, allowMetered = allowMetered)
        go()
        return true
    }

    override fun stop() {
        job?.cancel()
        _state.value = _state.value.copy(status = RestoreStatus.STOPPED)
    }

    override fun continueNow() = go()

    override fun retryFailed() {
        val s = _state.value
        _state.value = s.copy(status = RestoreStatus.GOING, restored = s.restored, failed = emptyMap(), failedIds = emptyList(), total = s.total)
        go()
    }

    override fun clear() {
        job?.cancel()
        _state.value = RestoreState(RestoreStatus.IDLE)
    }

    private companion object {
        /** The sheet's checks that keep Restore off (the queue refuses a start the same way). */
        val REFUSED_NOW = setOf("partial-access", "no-location", "no-room", "backup", "restore-running", "many")
    }
}
