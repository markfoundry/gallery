package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.library.CloudLibrary
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRow
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.ListRows
import com.markfoundry.sealedbucket.backup.cloud.library.OpenResult
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalOpener
import com.markfoundry.sealedbucket.backup.cloud.library.PhonePlace
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbResult
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbSource
import com.markfoundry.sealedbucket.backup.cloud.library.VideoHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** An object id for item [n]: 64 lower-case hex characters made at run time (the first 16 differ, as a real id's do). */
internal fun testId(n: Int): String = java.lang.Long.toHexString((n + 1) * -7046029254386353131L).padStart(16, '0') + "0".repeat(48)

internal fun row(n: Int, takenMs: Long = 1_000_000_000L - n * 1000L, mime: String = "image/jpeg", size: Long = 1_000L, onPhone: Boolean = false, lost: Boolean = false, private: Boolean = false, hasThumb: Boolean = true, older: Int = 0) =
    LibraryRow(testId(n), takenMs, size, mime, 800, 600, private, hasThumb, onPhone, lost, older)

internal fun rowsOf(vararg rows: LibraryRow): LibraryRows = ListRows(rows.toList())

/** A library that is told what to show, and notes how it was asked to read. */
internal class FakeLibrary(initial: LibraryState = LibraryState.Idle) : CloudLibrary {
    val flow = MutableStateFlow(initial)
    override val state: StateFlow<LibraryState> get() = flow
    val reads = ArrayList<Pair<CoroutineScope, Boolean>>()
    var cleared = 0

    override fun read(scope: CoroutineScope, allowMetered: Boolean) {
        reads += scope to allowMetered
    }

    override suspend fun details(id: String): CloudEntry? = null

    override suspend fun olderCopies(id: String): List<CloudEntry> = emptyList()

    override suspend fun phonePlace(id: String): PhonePlace = PhonePlace.NotChecked

    override val thumbs: ThumbSource = object : ThumbSource {
        override suspend fun jpeg(id: String, allowMetered: Boolean): ThumbResult = ThumbResult.None
    }

    override val originals: OriginalOpener = object : OriginalOpener {
        override suspend fun photo(id: String, allowMetered: Boolean, progress: (Long, Long) -> Unit): OpenResult = OpenResult.Failed(OpenWhy.MISSING)

        override fun video(id: String, allowMetered: Boolean): VideoHandle = throw UnsupportedOperationException()
    }

    override suspend fun clearSaved(): Boolean {
        cleared++
        return true
    }
}

internal class FakeQueue(initial: RestoreState = RestoreState()) : RestoreQueue {
    val flow = MutableStateFlow(initial)
    override val state: StateFlow<RestoreState> get() = flow
    var check = RestoreCheck(photos = 0, videos = 0, bytes = 0, freeBytes = 0)
    val started = ArrayList<Pair<List<String>, Boolean>>()
    val calls = ArrayList<String>()

    override suspend fun check(ids: List<String>): RestoreCheck = check

    override fun start(ids: List<String>, allowMetered: Boolean): Boolean {
        started += ids to allowMetered
        return true
    }

    override fun stop() {
        calls += "stop"
    }

    override fun continueNow() {
        calls += "continue"
    }

    override fun retryFailed() {
        calls += "retry"
    }

    override fun clear() {
        calls += "clear"
    }
}
