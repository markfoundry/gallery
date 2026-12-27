package com.markfoundry.gallery.actions

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One lock per photo for every in-place write this app makes to it: a replace, an Undo, a date written into the file, Remove location, a
 * turn, the recovery of an interrupted write and the follow-up that moves a kept backup after a turn. Two of them on the same photo
 * never interleave, so the bytes a write starts from, the backup note and the photo always belong together.
 * The lock is per process, not per [ReplaceEngine] (each screen has its own), and reentrant for the coroutine that holds it (Remove
 * location holds it over its whole read, strip and replace, and the replace asks for it again).
 */
object PhotoWriteLocks {
    private val locks = ConcurrentHashMap<Long, Mutex>()

    /** The photos the running coroutine holds, so asking again for one of them does not wait for itself. */
    private class Held(val ids: Set<Long>) : CoroutineContext.Element {
        override val key: CoroutineContext.Key<*> get() = Key

        companion object Key : CoroutineContext.Key<Held>
    }

    suspend fun <T> withLock(id: Long, block: suspend () -> T): T {
        val held = coroutineContext[Held.Key]
        if (held != null && id in held.ids) return block()
        val mutex = locks.getOrPut(id) { Mutex() }
        return mutex.withLock { withContext(Held((held?.ids ?: emptySet()) + id)) { block() } }
    }

    /** [withLock] that does not wait: null when another write holds the photo (a sweep skips it and takes it at the next one). */
    suspend fun <T : Any> tryWithLock(id: Long, block: suspend () -> T): T? {
        val held = coroutineContext[Held.Key]
        if (held != null && id in held.ids) return block()
        val mutex = locks.getOrPut(id) { Mutex() }
        if (!mutex.tryLock()) return null
        try {
            return withContext(Held((held?.ids ?: emptySet()) + id)) { block() }
        } finally {
            mutex.unlock()
        }
    }

    /**
     * [tryWithLock] for many photos at once (Free up space, design 3.5): takes the lock of every one of [ids] that no other write
     * holds, in id order, runs [block] with the ids it holds (those another write holds are left out: "in use, try again later"), and
     * lets them all go together when [block] ends, also when it fails or is cancelled. Ids the running coroutine holds already count
     * as held and are not let go here.
     */
    suspend fun <T> tryWithLocks(ids: Collection<Long>, block: suspend (held: Set<Long>) -> T): T {
        val already = coroutineContext[Held.Key]?.ids ?: emptySet()
        val taken = ArrayList<Mutex>()
        val held = LinkedHashSet<Long>()
        try {
            for (id in ids.toSortedSet()) {
                if (id in already) {
                    held += id
                    continue
                }
                val mutex = locks.getOrPut(id) { Mutex() }
                if (mutex.tryLock()) {
                    taken += mutex
                    held += id
                }
            }
            return withContext(Held(already + held)) { block(held) }
        } finally {
            taken.asReversed().forEach { it.unlock() }
        }
    }
}
