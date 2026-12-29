package com.markfoundry.gallery.backup.cloud.library

import android.content.Context
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.MediaStoreReader
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.restore.AndroidRestorePhone
import com.markfoundry.gallery.backup.cloud.restore.ChunkBucket
import com.markfoundry.gallery.backup.cloud.restore.LocalMatch
import com.markfoundry.gallery.log.AppLog
import java.io.File
import java.io.InterruptedIOException
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where the cloud library keeps its caches on this phone, and the free space they are measured against (design 3.2 and 3.3): the sealed thumbnails
 * in `cache/cloud-thumbs`, the sealed copies of originals opened in `cache/cloud-media` (docs/CLOUD_BACKUP.md 13.9), a big photo open now in
 * `cache/cloud-open`. The screens make their [ThumbStore] and [CloudOriginals] here, so both measure the volume the files go to.
 */
object CloudCaches {
    fun thumbsRoot(context: Context): File = File(context.applicationContext.cacheDir, ThumbStore.DIR)

    fun openRoot(context: Context): File = File(context.applicationContext.cacheDir, ChunkCache.DIR)

    fun mediaRoot(context: Context): File = File(context.applicationContext.cacheDir, SealedStore.DIR)

    /** The cache folder's free space now: the cache folder always exists (a folder under it may not yet, and would say 0). */
    fun freeBytes(context: Context): () -> Long {
        val dir = context.applicationContext.cacheDir
        return { dir.usableSpace }
    }

    /** The owner's cap on the saved copies (one of [CachePolicy.CAP_CHOICES]), kept in `files/cloud.json`. */
    fun capBytes(context: Context): Long = CachePolicy.capOrDefault(CloudStores.config(context.applicationContext).flow.value.savedCapBytes)

    /** The cap read again at every write and sweep, so a new choice holds from the next one. */
    private fun cap(context: Context): () -> Long {
        val app = context.applicationContext
        return { capBytes(app) }
    }

    /** A new cap (the Settings row): one of [CachePolicy.CAP_CHOICES]; what is over it goes now. Blocking: off the main thread. */
    fun setCapBytes(context: Context, bytes: Long) {
        require(bytes in CachePolicy.CAP_CHOICES) { "not a cap the owner can choose" }
        CloudStores.config(context.applicationContext).update { it.copy(savedCapBytes = bytes) }
        SealedStore.sweepAll(mediaRoot(context), cap(context), freeBytes(context))
    }

    /**
     * What the saved copies of the destination in use hold now ("N items, X MB saved on this phone"): copies kept under another key or place are not
     * counted, and go now. Nothing when no destination could be opened. Reads the sealed key once: blocking, off the main thread.
     */
    fun savedCopies(context: Context): SealedStore.Saved = savedCopies(context, currentStamp(context))

    /** [savedCopies] for the destination whose stamp is [stamp] (null: none). */
    internal fun savedCopies(context: Context, stamp: String?): SealedStore.Saved =
        stamp?.let { SealedStore.savedOf(mediaRoot(context), it, cap(context), freeBytes(context)) } ?: SealedStore.Saved(0, 0)

    /** The stamp a session of the destination saved now would have (its key and place), or null when there is none that could open. Blocking. */
    private fun currentStamp(context: Context): String? {
        val app = context.applicationContext
        val config = CloudStores.config(app).flow.value
        val secrets = CloudStores.secrets(app).load() ?: return null
        return try {
            if (CloudSession.cannotStart(config, secrets) != null) {
                null
            } else {
                val keys = CloudKeys(secrets.master)
                try {
                    keys.stamp(BackupTargetIds.cloud(config.host, config.bucket, config.prefix))
                } finally {
                    keys.wipe()
                }
            }
        } finally {
            secrets.master.fill(0)
            secrets.code.wipe()
        }
    }

    /** "Clear saved copies": every kept original goes (what is open now reads from the bucket); they are kept again from the next open. Blocking. */
    fun clearSavedCopies(context: Context) {
        SealedStore.clearAll(mediaRoot(context))
    }

    /** The saved copies of [reader]'s destination, one per process. */
    fun media(context: Context, reader: CloudReader): SealedStore = SealedStore.of(mediaRoot(context), reader.stamp, cap(context), freeBytes(context), log = AppLog)

    fun thumbs(context: Context, reader: CloudReader, takenOf: (String) -> Long? = { null }): ThumbStore =
        ThumbStore(reader, thumbsRoot(context), freeBytes = freeBytes(context), takenOf = takenOf, phone = phone(context, reader), log = AppLog)

    /** A library visit's originals: kept copies first, the phone's own file before both. The visit sweeps the copies (what expired, another key's). */
    fun originals(context: Context, reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals {
        val store = media(context, reader)
        val root = mediaRoot(context)
        val stamp = reader.stamp
        background("cloud-media-visit") {
            SealedStore.dropOthers(root, stamp)
            store.sweep()
        }
        return CloudOriginals(reader, openRoot(context), sizeOf, freeBytes(context), store = store, phone = phone(context, reader))
    }

    /** One look at the phone a session ([SessionPhone]): made at the first question, it holds the session only weakly (it goes with it). */
    private val phones = WeakHashMap<CloudReader, SessionPhone>()

    private fun session(context: Context, reader: CloudReader): SessionPhone = synchronized(phones) {
        phones.getOrPut(reader) {
            val app = context.applicationContext
            val targetId = reader.targetId
            val ref = WeakReference(reader)
            SessionPhone(
                { AndroidRestorePhone(app) },
                { BackupStores.ledger(app).records(targetId) },
                { source -> ChunkBucket(ref.get() ?: throw InterruptedIOException("the session is over")).idOf(source) },
                { MediaStoreReader.uriOf(it).toString() },
                log = AppLog,
            )
        }
    }

    private fun phone(context: Context, reader: CloudReader): LocalCopies = session(context, reader).copies

    /**
     * The library's marks and Info ("already on this phone") over the same look at the phone as the session's thumbnails and originals: read again
     * here once it is [SessionPhone.FRESH_MS] old, unless a read again is going on already (the look in use answers then); every file's id made
     * once a session; null when the phone, the ledger or the session cannot answer now. Blocking: off the main thread.
     */
    fun localMatch(context: Context, reader: CloudReader): LocalMatch? = session(context, reader).match()

    /** App start: [sweepNow]. */
    fun sweepAtStart(context: Context) = sweepNow(context)

    /**
     * What a killed process left open goes ([ChunkCache.sweepOnce]: once a process, never what is opened since), and every saved copy past its time,
     * on a thread of its own: at app start, and when the app comes back to the front (a process that lives for days would otherwise keep a copy past
     * its day until the next library visit). One at a time: a call while one runs does nothing more. Returns at once.
     */
    fun sweepNow(context: Context) {
        val open = openRoot(context)
        val media = mediaRoot(context)
        val cap = cap(context)
        val free = freeBytes(context)
        if (!sweeping.compareAndSet(false, true)) return
        sweepsStarted.incrementAndGet()
        background("cloud-cache-sweep") {
            try {
                ChunkCache.sweepOnce(open)
                SealedStore.sweepAll(media, cap, free)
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
