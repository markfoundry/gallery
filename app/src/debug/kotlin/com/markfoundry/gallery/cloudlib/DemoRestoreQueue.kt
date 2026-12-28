package com.markfoundry.gallery.cloudlib

import com.markfoundry.gallery.backup.cloud.library.RestoreCheck
import com.markfoundry.gallery.backup.cloud.library.RestoreQueue
import com.markfoundry.gallery.backup.cloud.library.RestoreState
import com.markfoundry.gallery.backup.cloud.library.RestoreStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Debug builds only: a restore queue that writes nothing and fetches nothing. [scenario] sets the card it shows (see [CloudLibraryHarnessActivity]). */
class DemoRestoreQueue(scenario: String) : RestoreQueue {
    private val _state = MutableStateFlow(RestoreState(RestoreStatus.IDLE))
    override val state: StateFlow<RestoreState> get() = _state

    override suspend fun check(ids: List<String>): RestoreCheck = RestoreCheck(photos = ids.size, videos = 0, bytes = ids.size * 3_400_000L, freeBytes = 21_000_000_000L)

    override fun start(ids: List<String>, allowMetered: Boolean): Boolean = true

    override fun stop() {}

    override fun continueNow() {}

    override fun retryFailed() {}

    override fun clear() {
        _state.value = RestoreState(RestoreStatus.IDLE)
    }
}
