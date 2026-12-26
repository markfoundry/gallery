package com.markfoundry.gallery.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every in-place write of one photo takes this lock: they never interleave, and the holder can ask again. */
class PhotoWriteLocksTest {
    @Test
    fun twoWritesOfTheSamePhotoRunOneAfterTheOther() = runBlocking {
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val first = launch(Dispatchers.Default) {
            PhotoWriteLocks.withLock(1L) {
                order += "first in"
                inside.complete(Unit)
                release.await()
                order += "first out"
            }
        }
        withTimeout(10_000) { inside.await() }
        val second = async(Dispatchers.Default) { PhotoWriteLocks.withLock(1L) { order += "second" } }
        delay(200)
        assertFalse("the second write waits", second.isCompleted)
        release.complete(Unit)
        first.join()
        withTimeout(10_000) { second.await() }
        assertEquals(listOf("first in", "first out", "second"), order)
    }

    @Test
    fun writesOfDifferentPhotosDoNotWaitForEachOther() = runBlocking {
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(2L) { inside.complete(Unit); release.await() } }
        withTimeout(10_000) { inside.await() }
        val other = withTimeout(10_000) { async(Dispatchers.Default) { PhotoWriteLocks.withLock(3L) { "done" } }.await() }
        assertEquals("done", other)
        release.complete(Unit)
        first.join()
    }

    @Test
    fun theHolderCanAskAgainForItsOwnPhoto() = runBlocking {
        val r = withTimeout(10_000) {
            PhotoWriteLocks.withLock(4L) { PhotoWriteLocks.withLock(4L) { PhotoWriteLocks.withLock(5L) { PhotoWriteLocks.withLock(4L) { "nested" } } } }
        }
        assertEquals("nested", r)
    }

    @Test
    fun aFailureInsideReleasesThePhoto() = runBlocking {
        try {
            PhotoWriteLocks.withLock(6L) { error("the write failed") }
        } catch (_: IllegalStateException) {
            // expected
        }
        assertTrue(withTimeout(10_000) { PhotoWriteLocks.withLock(6L) { true } })
    }
}
