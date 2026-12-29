package com.markfoundry.gallery.backup.cloud.library

import android.content.Context
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app's side of the cloud library's caches on this phone (the package's `Repository` keeps them, design 3.2 and 3.3, under `cacheDir`): the
 * owner's cap in `files/cloud.json`, the counts the screens show, the sweep at app start and when the app comes back to the front, and the forget
 * of Stop using.
 */
object CloudCaches {
    fun thumbsRoot(context: Context): File = File(context.applicationContext.cacheDir, ThumbStore.DIR)

    fun openRoot(context: Context): File = File(context.applicationContext.cacheDir, ChunkCache.DIR)

    fun mediaRoot(context: Context): File = File(context.applicationContext.cacheDir, SealedStore.DIR)

    /** The owner's cap on the saved copies (one of [CachePolicy.CAP_CHOICES]), kept in `files/cloud.json`. */
    fun capBytes(context: Context): Long = CachePolicy.capOrDefault(CloudStores.config(context.applicationContext).flow.value.savedCapBytes)

    /** The cap read again at every write and sweep, so a new choice holds from the next one. */
    internal fun cap(context: Context): () -> Long {
        val app = context.applicationContext
        return { capBytes(app) }
    }

    /** A new cap (the Settings row): one of [CachePolicy.CAP_CHOICES]; what is over it goes now. Blocking: off the main thread. */
    fun setCapBytes(context: Context, bytes: Long) {
        require(bytes in CachePolicy.CAP_CHOICES) { "not a cap the owner can choose" }
        CloudStores.config(context.applicationContext).update { it.copy(savedCapBytes = bytes) }
        CloudSession.phoneRepository(context).sweepSaved(cap(context))
    }

    /**
     * What the saved copies of the destination in use hold now ("N items, X MB saved on this phone"): copies kept under another key or place are not
     * counted, and go now. Nothing when no destination could be opened. Reads the sealed key once: blocking, off the main thread.
     */
    fun savedCopies(context: Context): SavedCopies = CloudSession.phoneRepository(context).savedCopies(cap(context))

    /** App start: [sweepNow]. */
    fun sweepAtStart(context: Context) = sweepNow(context)

    /**
     * What a killed process left open goes, and every saved copy past its time (the package's `Repository.sweepOpen`), on a thread of its own: at app
     * start, and when the app comes back to the front (a process that lives for days would otherwise keep a copy past its day until the next library
     * visit). One at a time: a call while one runs does nothing more. Returns at once: the phone's repository is made on that thread too (its
     * folders are looked up there, not on the main thread).
     */
    fun sweepNow(context: Context) {
        val app = context.applicationContext
        val cap = cap(app)
        if (!sweeping.compareAndSet(false, true)) return
        sweepsStarted.incrementAndGet()
        background("cloud-cache-sweep") {
            try {
                CloudSession.phoneRepository(app).sweepOpen(cap)
            } finally {
                sweeping.set(false)
            }
        }
    }

    private val sweeping = AtomicBoolean(false)

    /** Tests: how many sweeps [sweepNow] started in this process. */
    internal val sweepsStarted = AtomicInteger()

    /** Tests: waits up to [timeoutMs] for the sweep going on, if any, to end; whether none is going on now. */
    internal fun awaitSweep(timeoutMs: Long): Boolean {
        val until = System.nanoTime() + timeoutMs * 1_000_000
        while (sweeping.get() && System.nanoTime() < until) Thread.sleep(5)
        return !sweeping.get()
    }

    private fun background(name: String, work: () -> Unit) {
        Thread(work, name).apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    /** Stop using, a new destination: every kept thumbnail, every saved copy and everything open goes. Blocking. */
    fun forget(context: Context) {
        ThumbStore.forget(thumbsRoot(context))
        SealedStore.forgetAll(mediaRoot(context))
        ChunkCache.sweep(openRoot(context))
    }
}
