package com.markfoundry.gallery.cloudlib

import com.markfoundry.gallery.backup.cloud.removal.CloudDeletes
import com.markfoundry.gallery.backup.cloud.removal.DeleteAsked
import com.markfoundry.gallery.backup.cloud.removal.DeleteCancelled
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.backup.cloud.removal.DeleteResult
import com.markfoundry.gallery.backup.cloud.removal.DeleteWait
import com.markfoundry.gallery.backup.cloud.removal.DeletesState
import com.markfoundry.gallery.backup.cloud.removal.HeldItem
import com.markfoundry.gallery.backup.cloud.removal.HeldKind
import com.markfoundry.gallery.backup.cloud.removal.HeldList
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Debug builds only: the delete screens over nothing. It saves nothing, sends nothing and deletes nothing; a request only changes the card.
 * [scenario] is the card it starts with: `none`, `waiting`, `busy`, `time`, `cannot`, `done`, `mixed`, `hidden`. [list] is what the list of
 * deleted items shows: `some`, `empty`, `unknown`, `cannot-erase` (see `CloudLibraryHarnessActivity`).
 */
class DemoCloudDeletes(scenario: String, private val list: String = "some", private val refuse: Boolean = false) : CloudDeletes {
    private val _state = MutableStateFlow(initial(scenario))
    override val state: StateFlow<DeletesState> get() = _state

    private fun initial(scenario: String) = when (scenario) {
        "waiting" -> DeletesState(waitingDeletes = 12, cancellable = 12)
        "busy" -> DeletesState(waitingDeletes = 12, waitingPutBacks = 2, wait = DeleteWait.BUSY)
        "time" -> DeletesState(waitingDeletes = 3, wait = DeleteWait.TIME)
        "cannot" -> DeletesState(waitingDeletes = 3, cancellable = 3, wait = DeleteWait.CANNOT, refused = CloudWhy.WRONG_KEY)
        "done" -> DeletesState(result = DeleteResult(held = 12, heldBytes = 340_000_000))
        "mixed" -> DeletesState(result = DeleteResult(held = 4, erasing = 2, erased = 5, erasedBytes = 120_000_000, putBack = 1, tooLate = 1))
        "hidden" -> DeletesState(result = DeleteResult(cannotErase = true))
        else -> DeletesState()
    }

    override fun refresh() = Unit

    override suspend fun firstDelete(): Boolean = true

    override suspend fun delete(items: List<DeleteItem>): DeleteAsked {
        if (refuse || items.isEmpty()) return DeleteAsked.Refused()
        _state.value = DeletesState(waitingDeletes = items.size, cancellable = items.size)
        return DeleteAsked.Saved(items.size)
    }

    override suspend fun held(): HeldList {
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        fun item(n: Int, kind: HeldKind, pa: Long, size: Long? = null, video: Boolean? = null, key: String? = null, again: Boolean = false, asked: Boolean = false) =
            HeldItem(DemoRows.idOf(n), now - day, pa, kind, size, video, key, again, asked)
        return when (list) {
            "unknown" -> HeldList(known = false)
            "empty" -> HeldList(known = true)
            else -> HeldList(
                known = true,
                items = listOf(
                    item(1, HeldKind.HELD, now + 12 * day, 2_100_000, false, "k1"),
                    item(2, HeldKind.HELD, now + 29 * day, 48_000_000, true),
                    item(3, HeldKind.HELD, now + day / 2, asked = true),
                    item(4, HeldKind.BEING_ERASED, now - 1000, 3_400_000, false),
                    item(5, HeldKind.KEPT, now - 3 * day),
                    item(6, HeldKind.DUE, now - 3 * day, 1_200_000, false, "k6"),
                    item(7, HeldKind.ERASED_ON_PHONE, now - 9 * day, key = "k7"),
                    item(8, HeldKind.ERASED_ON_PHONE, now - 9 * day, key = "k8", again = true),
                ),
                cannotErase = list == "cannot-erase",
            )
        }
    }

    override suspend fun putBack(items: List<HeldItem>): DeleteAsked = DeleteAsked.Saved(items.size)

    override suspend fun eraseNow(items: List<HeldItem>): DeleteAsked = DeleteAsked.Saved(items.size)

    override suspend fun backUpAgain(item: HeldItem): Boolean = true

    override suspend fun cancel(): DeleteCancelled = DeleteCancelled(_state.value.cancellable).also { _state.value = DeletesState() }

    override fun dismissResult() {
        _state.value = _state.value.copy(result = null)
    }
}
