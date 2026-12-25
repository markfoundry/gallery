package com.markfoundry.gallery.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassLockTest {
    @Test
    fun aCallerThatDoesNotWaitGetsNullWhileAPassRuns() = runBlocking {
        val lock = PassLock()
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch { lock.whenFree { inside.complete(Unit); release.await() } }
        inside.await()
        assertNull(lock.ifFree { "second" })
        release.complete(Unit)
        holder.join()
        assertEquals("free again", "third", lock.ifFree { "third" })
    }

    @Test
    fun aCallerThatWaitsRunsAsSoonAsTheLockIsFreeNotNever() = runBlocking {
        val lock = PassLock()
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch { lock.whenFree { inside.complete(Unit); release.await() } }
        inside.await()
        val order = ArrayList<String>()
        val second = async(start = CoroutineStart.UNDISPATCHED) { lock.whenFree { order += "second"; "ran" } }
        yield()
        assertTrue("still waiting", order.isEmpty())
        release.complete(Unit)
        first.join()
        assertEquals("ran", withTimeout(2_000) { second.await() })
        assertEquals(listOf("second"), order)
    }

    @Test
    fun aPassThatIsCancelledFreesTheLockForTheOneThatReplacesIt() = runBlocking {
        val lock = PassLock()
        val inside = CompletableDeferred<Unit>()
        val old = launch { lock.whenFree { inside.complete(Unit); awaitCancellation() } }
        inside.await()
        // The screen restarts the effect: the old pass is cancelled and the new one starts at once.
        old.cancel()
        assertEquals("new", withTimeout(2_000) { lock.whenFree { "new" } })
    }

    @Test
    fun aWaiterThatIsCancelledNeverTakesTheLock() = runBlocking {
        val lock = PassLock()
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch { lock.whenFree { inside.complete(Unit); release.await() } }
        inside.await()
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { lock.whenFree { error("must not run") } }
        waiter.cancel()
        waiter.join()
        release.complete(Unit)
        first.join()
        assertEquals("free", lock.ifFree { "free" })
    }
}
