package com.markfoundry.gallery.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Stats screen's camera pass starts on: a new pass only when the work changes, none while the screen is stopped. */
class CameraPassWorkTest {
    private fun photo(id: Long, modified: Long = 1_000, favorite: Boolean = false) = MediaItem(
        id = id, isVideo = false, mime = "image/jpeg", name = "IMG_$id.jpg", takenMs = 1_700_000_000_000L, dateSource = DateSource.TAKEN,
        sizeBytes = 5_000, width = 1, height = 1, durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = favorite, modifiedSec = modified,
    )

    private val library = (1L..5L).map { photo(it) }
    private val primary = setOf("external_primary")

    private class Harness(val confirmed: MutableStateFlow<ConfirmedLibrary?>, val access: MutableStateFlow<Access>, val started: MutableStateFlow<Boolean>) {
        val out = Channel<CameraPassWork?>(Channel.UNLIMITED)
        val scope = CoroutineScope(Dispatchers.Default)

        init {
            scope.launch { cameraPassWork(confirmed, access, started).collect { out.send(it) } }
        }

        suspend fun next(): CameraPassWork? = withTimeout(3_000) { out.receive() }
        suspend fun quiet(): Boolean = withTimeoutOrNull(300) { out.receive() } == null
        fun stop() {
            scope.cancel()
        }
    }

    private fun harness(lib: ConfirmedLibrary? = ConfirmedLibrary(library, primary), access: Access = Access.FULL, started: Boolean = true) =
        Harness(MutableStateFlow(lib), MutableStateFlow(access), MutableStateFlow(started))

    @Test
    fun theFirstLibraryStartsOnePassWithItsPruneScope() = runBlocking {
        val h = harness()
        val work = h.next()!!
        assertSame(library, work.items)
        assertEquals(PruneScope(Access.FULL, primary), work.scope)
        assertTrue(h.quiet())
        h.stop()
    }

    @Test
    fun aLibraryThatChangesOnlyInAHeartDoesNotStartThePassAgain() = runBlocking {
        val h = harness()
        h.next()
        h.confirmed.value = ConfirmedLibrary(library.map { it.copy(favorite = true) }, primary)
        assertTrue("same files: the running pass is left alone", h.quiet())
        h.stop()
    }

    @Test
    fun aPhotoThatChangedOnDiskStartsItAgain() = runBlocking {
        val h = harness()
        h.next()
        val edited = library.toMutableList().also { it[2] = photo(3, modified = 2_000) }
        h.confirmed.value = ConfirmedLibrary(edited, primary)
        assertSame(edited, h.next()!!.items)
        h.stop()
    }

    @Test
    fun leavingTheScreenStopsThePassAndComingBackResumesIt() = runBlocking {
        val h = harness()
        h.next()
        h.started.value = false
        assertNull("stopped: nothing runs in the background", h.next())
        h.started.value = true
        assertSame(library, h.next()!!.items)
        h.stop()
    }

    @Test
    fun noLibraryYetMeansNoPass() = runBlocking {
        val h = harness(lib = null)
        assertNull(h.next())
        h.confirmed.value = ConfirmedLibrary(library, primary)
        assertNotNull(h.next())
        h.stop()
    }

    @Test
    fun aChangeOfAccessOrVolumesStartsThePassWithTheNewScope() = runBlocking {
        val h = harness()
        h.next()
        h.access.value = Access.PARTIAL
        assertEquals(Access.PARTIAL, h.next()!!.scope.access)
        h.confirmed.value = ConfirmedLibrary(library, primary + "1234-ABCD")
        assertEquals(primary + "1234-ABCD", h.next()!!.scope.mounted)
        h.stop()
    }
}
