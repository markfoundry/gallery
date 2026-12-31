package com.markfoundry.gallery.backup.selected

import com.markfoundry.sealedbucket.domain.BackupRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The set with no file behind it, for tests of what is done with it. */
class MemorySelectedStore : SelectedStore {
    private val state = MutableStateFlow(SelectedSet())
    override val set: StateFlow<SelectedSet> = state

    private fun change(f: (SelectedSet) -> SelectedSet) {
        state.value = f(state.value)
    }

    override fun add(request: SelectedRequest, items: List<SelectedItem>): Boolean {
        change { it.added(request, items) }
        return true
    }

    override fun done(target: String, mediaIds: Collection<Long>) = change { it.done(target, mediaIds) }
    override fun copied(target: String, mediaId: Long, record: BackupRecord) = change { it.copied(target, mediaId, record) }
    override fun uploaded(target: String, mediaIds: Collection<Long>) = change { it.uploaded(target, mediaIds) }
    override fun resend(target: String, mediaIds: Collection<Long>) = change { it.unsent(target, mediaIds) }
    override fun asked(target: String) = change { it.asked(target) }
    override fun listed(target: String) = change { it.listed(target) }
    override fun failed(target: String, mediaId: Long, why: SelectedFailure) = change { it.failed(target, mediaId, why) }
    override fun retry(target: String) = change { it.retried(target) }
    override fun stop(target: String) = change { it.stopped(target) }
    override fun release(target: String) = change { it.released(target) }
    override fun forget(target: String) = change { it.forgotten(target) }
    override fun keepOnly(target: String) = change { it.keptOnly(target) }
}
