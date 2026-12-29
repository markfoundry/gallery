package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudWhy
import com.markfoundry.gallery.backup.cloud.ShareStores
import com.markfoundry.gallery.backup.cloud.share.ShareCreator
import com.markfoundry.gallery.backup.cloud.share.ShareFailed
import com.markfoundry.gallery.backup.cloud.share.ShareList
import com.markfoundry.gallery.backup.cloud.share.ShareRegistrar
import com.markfoundry.gallery.backup.cloud.share.ShareRegistrationFailed
import com.markfoundry.gallery.backup.cloud.share.ShareRequest
import com.markfoundry.gallery.backup.cloud.share.ShareTools
import com.markfoundry.gallery.backup.cloud.library.ChunkSource
import com.markfoundry.gallery.backup.cloud.library.ChunkSourceException
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.library.CloudLibrary
import com.markfoundry.gallery.backup.cloud.library.CloudOriginals
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.library.LibraryIndex
import com.markfoundry.gallery.backup.cloud.library.LibraryRestoreList
import com.markfoundry.gallery.backup.cloud.library.LibraryRows
import com.markfoundry.gallery.backup.cloud.library.LibraryState
import com.markfoundry.gallery.backup.cloud.library.OpenResult
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import com.markfoundry.gallery.backup.cloud.library.OriginalOpener
import com.markfoundry.gallery.backup.cloud.library.PackedRows
import com.markfoundry.gallery.backup.cloud.library.PhonePlace
import com.markfoundry.gallery.backup.cloud.library.SegmentCache
import com.markfoundry.gallery.backup.cloud.library.ThumbResult
import com.markfoundry.gallery.backup.cloud.library.ThumbSource
import com.markfoundry.gallery.backup.cloud.library.ThumbStore
import com.markfoundry.gallery.backup.cloud.library.VideoHandle
import com.markfoundry.gallery.backup.cloud.restore.LocalMatch
import com.markfoundry.gallery.backup.cloud.restore.RestoreList
import com.markfoundry.gallery.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.vault.Rng
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A read-only session of the destination for one visit, or why there is none (no key, connections off, a destination that is not valid). */
sealed interface LibraryOpen {
    /** [share]: what links are made with over this session; null where links cannot be made (a test's parts). */
    class Ready(val reader: CloudReader, val share: ShareTools? = null) : LibraryOpen
    class Cannot(val why: CloudWhy) : LibraryOpen
}

/**
 * Rows drawn before the session's look at the phone came back (a first visit, or after Clear), or while it cannot be had: which are on this phone
 * is not known, so [CloudThumbs.phoneOf] says null for each and its tile asks the phone before the bucket; no row says it is on this phone (no
 * badge, no "on this phone" for TalkBack), and the "Not on this phone" chip lists none.
 */
class MarksPending(private val rows: LibraryRows) : LibraryRows by rows {
    override fun onPhone(i: Int): Boolean = false
}

/**
 * What a visit is made of: a read-only session of the bucket and the engine's pieces over it. The phone's are [PhoneLibraryParts]; the tests
 * and the debug harness give their own (a fake bucket, a bucket held in memory).
 */
interface LibraryParts {
    /** A read-only session of the destination, closed when [scope] ends; or why there is none. Reads the saved files: off the main thread. */
    fun open(scope: CoroutineScope): LibraryOpen
    fun index(reader: CloudReader): LibraryIndex

    /** [takenOf]: the date taken of an id from the list on screen (null: not known), so the last week's thumbnails are kept last. */
    fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore
    fun originals(reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals

    /** "Already on this phone" for the marks and Info, over the session's look at the phone (`CloudCaches.localMatch`); null when the phone cannot be asked. */
    suspend fun match(reader: CloudReader): LocalMatch?

    /** "Clear saved copies" while there is no session (the bucket cannot be used now): the saved list and the saved thumbnails go all the same. */
    fun forgetSaved()

    /** "Clear saved copies", the copies of what was opened (docs/CLOUD_BACKUP.md 13.9), with or without a session. Blocking. */
    fun clearSavedCopies()

    /** The list of links of the destination stamped [stamp], with [keys] (the caller's own copy, wiped after); null where links are not kept. */
    fun shareList(keys: CloudKeys, stamp: String): ShareList? = null
}

/**
 * The Cloud library of the bucket that is the destination now (design 3.1 to 3.4): **one visit** of the library screen and its viewer, the real
 * [CloudLibrary] behind both. A visit holds one read-only session ([CloudSession.reader]) at a time, closed (every request in flight ends, the keys
 * are wiped) when no screen of the visit is on ([screenStopped]) and opened again at the next need; [end] closes it for good when the library is
 * left. Over the session: the bucket's list ([LibraryIndex], its sealed copies in `no_backup/cloud-library`), the thumbnails ([ThumbStore]) and the
 * originals ([CloudOriginals]).
 *
 * - **State** (the index builder's mapping): the list saved on this phone at once, then the bucket's parts as they come ([LibraryState.Reading]);
 *   a visit that ended is Ready; no network, Offline with what is saved; mobile data not allowed, NeedsMeteredOk; a bucket that did not answer,
 *   Refused(NO_CONNECTION) with what is saved; a refusal, Refused(why) with nothing.
 * - **Mobile data** (owner decision 1): nothing is fetched on it until "Use mobile data this time"; the tap then holds for the list and the
 *   thumbnails until the library is left (a trip to the viewer does not ask again). An original asks for its own tap every time; this never
 *   gives it one.
 * - **On this phone**: the rows are marked with the cheap tiers only (A, the ledger; B, the id a backup would give a library file now), over the
 *   session's look at the phone (`CloudCaches.localMatch`, read again once it is a little old) off the main thread; until it is back the rows are
 *   [MarksPending] and a tile asks the phone before the bucket; a phone that cannot be asked leaves them so (nothing is marked either way).
 *
 * Network state is read only through [DeviceLink] (ui/models/DeviceConditions). Nothing here writes to the bucket; logs say counts and states only.
 */
class BucketLibrary(
    private val parts: LibraryParts,
    private val now: () -> Long = System::currentTimeMillis,
) : CloudLibrary, ShareMaker {
    private val _state = MutableStateFlow<LibraryState>(LibraryState.Idle)
    override val state: StateFlow<LibraryState> = _state.asStateFlow()

    /** The visit's own: every session's job is a child of it. */
    private val visitJob = SupervisorJob()
    private val lock = Any()
    private var session: Session? = null
    private var screens = 0
    private var ended = false

    /** Why there is no session, when the last try to open one could not. */
    @Volatile private var cannot: CloudWhy? = null

    /** "Use mobile data this time" was tapped in this visit: it holds for the list and the thumbnails until the library is left. */
    @Volatile var meteredAllowed = false
        private set

    /** Bumped by every read and by Clear: what an older read finds later (its lanes report on threads of their own) is not shown. */
    private var generation = 0L
    private var reading: Job? = null

    /** When the list was last checked against the bucket in this visit. */
    @Volatile private var freshAtMs = 0L

    /** Sizes of entries the rows on screen do not name (a viewer that came back after the process was ended, before the list did). */
    private val sizes = ConcurrentHashMap<String, Long>()

    /** [looked]: the session's first look at the phone (its library and the ledger), asked when it opened; "on this phone" questions wait for it. */
    private class Session(val reader: CloudReader, val job: Job, val index: LibraryIndex, val thumbs: ThumbStore, val originals: CloudOriginals, val looked: Job, val share: ShareTools?) {
        /** The index holds a list to read names from (a read of this session, or the saved list). */
        @Volatile var primed = false
        val priming = Mutex()

        /** The newest read's "already on this phone" (the engine's look at the phone is short-lived, so a later read may see a newer one). */
        val match = AtomicReference<LocalMatch?>(null)
    }

    // ------------------------------------------------------------------------------------------------------------- the visit and its screens

    /** A screen of the visit (the library, the viewer) came on. */
    fun screenStarted() {
        synchronized(lock) { screens++ }
    }

    /** A screen of the visit went off. With none on, the session closes: every request in flight ends and the keys are wiped. */
    fun screenStopped() {
        val closing = synchronized(lock) {
            screens = (screens - 1).coerceAtLeast(0)
            if (screens == 0) session.also { session = null } else null
        }
        closing?.job?.cancel()
    }

    /** The library was left: the session closes and nothing of this visit runs on. */
    fun end() {
        val closing = synchronized(lock) {
            ended = true
            session.also { session = null }
        }
        closing?.job?.cancel()
        visitJob.cancel()
    }

    /**
     * The visit's session, opened when there is none. Null when the bucket cannot be read now ([cannot] says why), the visit is over, or no screen of
     * it is on: nothing opens a session (its keys, its requests) behind a screen that went off, such as a video's player loading ahead. Blocking.
     */
    private fun session(): Session? = synchronized(lock) {
        if (ended) return null
        session?.takeUnless { it.reader.closed }?.let { return it }
        if (screens == 0) return null
        val job = Job(visitJob)
        when (val opened = parts.open(CoroutineScope(job + Dispatchers.IO))) {
            is LibraryOpen.Cannot -> {
                job.cancel()
                cannot = opened.why
                Log.i(TAG, "session: cannot, why=${opened.why}")
                null
            }
            is LibraryOpen.Ready -> {
                cannot = null
                val r = opened.reader
                val index = parts.index(r)
                val thumbs = parts.thumbs(r, ::takenOf)
                // The first "on this phone" question of a session reads the whole library and the ledger: asked here, off the main thread, and
                // not by the first tile or page that needs it (an id no file has: only the read is wanted). The others wait for it without a thread.
                val looked = CoroutineScope(job + Dispatchers.IO).launch {
                    // Nothing it throws may end the session (a child's failure cancels its job) or reach the thread: the class name only.
                    try {
                        thumbs.onPhone(WARM_ID)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.w(TAG, "session: the first look at the phone failed, ${e.javaClass.simpleName}")
                    }
                }
                Session(r, job, index, thumbs, parts.originals(r, ::sizeOf), looked, opened.share).also { session = it }
            }
        }
    }

    /** Why nothing can be had now: the visit is over or no screen of it is on (nothing to say), or the bucket refuses (the reason beside it). */
    private fun whyNot(): Pair<OpenWhy, CloudWhy?> = synchronized(lock) {
        if (ended || screens == 0) OpenWhy.CLOSED to null else OpenWhy.REFUSED to (cannot ?: CloudWhy.NO_SECRETS)
    }

    // ------------------------------------------------------------------------------------------------------------- the list

    override fun read(scope: CoroutineScope, allowMetered: Boolean) {
        if (allowMetered) meteredAllowed = true
        val gen: Long
        val before: Job?
        synchronized(lock) {
            val s = _state.value
            // A list checked against the bucket a moment ago in this visit is not listed again because a screen came back on (the viewer closed, a turn).
            if (!allowMetered && s is LibraryState.Ready && s.fresh && now() - freshAtMs < RECHECK_MS) return
            gen = ++generation
            before = reading
        }
        val job = scope.launch(Dispatchers.IO) {
            // One read at a time: the one before ends first (its last request comes back, its lanes stop).
            before?.cancelAndJoin()
            visit(gen)
        }
        synchronized(lock) { if (generation == gen) reading = job }
    }

    private suspend fun visit(gen: Long) = coroutineScope {
        val s = session()
        if (s == null) {
            synchronized(lock) { cannot.takeUnless { ended || screens == 0 } }?.let { emit(gen, LibraryState.Refused(it)) }
            return@coroutineScope
        }
        val allow = meteredAllowed
        // The marks are read beside the list: the whole library once, and an HMAC per file (well under a second for 60,000).
        val match = async(Dispatchers.IO) { parts.match(s.reader).also { s.match.set(it) } }
        // Offline or on mobile data the visit's own answer is at once and brings the saved list (merged once): no "Checking" for that moment.
        val asks = s.reader.gate(allow) == null
        val before = _state.value
        var shown: LibraryRows? = CloudViewerModel.rowsOf(before)
        var savedAt = savedAtOf(before)
        // The first read of a visit shows the list saved on this phone at once while the bucket is asked what is new.
        if (shown == null && asks) {
            s.index.saved()?.let { saved ->
                s.primed = true
                shown = markedOrPending(saved.rows, match)
                savedAt = saved.savedAtMs
            }
        }
        val first = shown == null
        val going = AtomicReference(LibraryState.Reading(0, 0, shown, savedAt))
        if (asks) emit(gen, going.get())
        val v = s.index.visit(
            allow,
            progress = { done, total -> emit(gen, going.updateAndGet { it.copy(done = done, total = total) }) },
            // A first read shows the tiles of the parts that came (a list that was saved shows whole, and changes only at the end).
            partial = if (first) {
                { rows ->
                    s.primed = true
                    val m = markedOrPending(rows, match)
                    emit(gen, going.updateAndGet { it.copy(rows = m) })
                }
            } else {
                null
            },
        )
        val saved = when (v) {
            is LibraryIndex.Visit.Offline -> v.saved
            is LibraryIndex.Visit.NeedsMetered -> v.saved
            is LibraryIndex.Visit.Unreachable -> v.saved
            else -> null
        }
        // A saved list a visit merged is the index's list to read names from.
        if (saved != null || v is LibraryIndex.Visit.Done) s.primed = true
        val savedRows = saved?.rows?.let { marked(it, match.await()) }
        val end: LibraryState? = when (v) {
            is LibraryIndex.Visit.Done -> {
                freshAtMs = now()
                LibraryState.Ready(marked(v.rows, match.await()), v.health, v.savedAtMs, fresh = true)
            }
            is LibraryIndex.Visit.Offline -> LibraryState.Offline(savedRows, saved?.savedAtMs ?: 0)
            is LibraryIndex.Visit.NeedsMetered -> LibraryState.NeedsMeteredOk(v.estimateBytes, savedRows, saved?.savedAtMs ?: 0)
            // The bucket did not answer: Try again, with what is saved meanwhile.
            is LibraryIndex.Visit.Unreachable -> LibraryState.Refused(CloudWhy.NO_CONNECTION, savedRows, saved?.savedAtMs ?: 0)
            // Not this phone's backup, a newer format, the key, the consent: nothing of it is shown.
            is LibraryIndex.Visit.Refused -> LibraryState.Refused(v.why)
            // The screen went off or the visit ended: what is shown stays (the next read starts again from it).
            LibraryIndex.Visit.Closed -> null
        }
        if (end != null) emit(gen, end)
        match.cancel()
        Log.i(TAG, "visit: ${v.javaClass.simpleName}, rows ${end?.let(CloudViewerModel::rowsOf)?.size ?: 0}")
    }

    private fun emit(gen: Long, state: LibraryState) {
        synchronized(lock) {
            if (gen == generation) _state.value = state
        }
    }

    // ------------------------------------------------------------------------------------------------------------- names, on demand

    override suspend fun details(id: String): CloudEntry? = withContext(Dispatchers.IO) {
        val s = session() ?: return@withContext null
        entryOf(s, id)
    }

    override suspend fun olderCopies(id: String): List<CloudEntry> = withContext(Dispatchers.IO) {
        val s = session() ?: return@withContext emptyList()
        prime(s)
        s.index.olderCopies(id)
    }

    override suspend fun phonePlace(id: String): PhonePlace = withContext(Dispatchers.IO) {
        val s = session() ?: return@withContext PhonePlace.NotChecked
        val entry = entryOf(s, id) ?: return@withContext PhonePlace.NotChecked
        // The look at the phone as it is now (a file restored since the list was read is found; looks within a few seconds are shared, so this is
        // cheap), else the visit's own when the phone cannot be asked now.
        val m = parts.match(s.reader)?.also { s.match.set(it) } ?: s.match.get() ?: return@withContext PhonePlace.NotChecked
        // Info is asked for one file: the content tier too (one or two local reads per same-size file, at most 8).
        synchronized(m) { m.place(entry, byContent = true) }
    }

    /** The entry of [id] from the session's index; a session that read no list yet (a screen that came back after the process ended) reads the saved one first. */
    private suspend fun entryOf(s: Session, id: String): CloudEntry? {
        prime(s)
        return s.index.entry(id)
    }

    private suspend fun prime(s: Session) {
        if (s.primed) return
        s.priming.withLock {
            if (s.primed) return
            s.index.saved()
            s.primed = true
        }
    }

    override suspend fun clearSaved() {
        val before = synchronized(lock) {
            generation++
            reading.also { reading = null }
        }
        before?.cancelAndJoin()
        withContext(Dispatchers.IO) {
            val s = session()
            if (s != null) {
                s.index.clear()
                s.thumbs.clear()
                s.primed = false
            } else {
                parts.forgetSaved()
            }
            // The copies of what was opened are saved copies too, with or without a session.
            parts.clearSavedCopies()
        }
        sizes.clear()
        synchronized(lock) {
            freshAtMs = 0
            _state.value = LibraryState.Idle
        }
    }

    // ------------------------------------------------------------------------------------------------------------- share links

    override suspend fun entries(ids: List<String>): List<CloudEntry>? = withContext(Dispatchers.IO) {
        val s = session() ?: return@withContext null
        ids.mapNotNull { entryOf(s, it) }
    }

    override fun make(request: ShareRequest, service: ShareRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, stop: () -> Boolean): MadeLink {
        val s = session() ?: whyNot().let { throw ShareFailed(it.first, it.second) }
        val tools = s.share ?: throw ShareFailed(OpenWhy.CLOSED)
        val creator = ShareCreator(s.reader, tools.writer, tools.signing, service, now, Rng::bytes, AppLog)
        val made = if (failed == null) creator.create(request, progress, stop) else creator.fallBack(failed, request, progress, stop)
        // The link is made: a list that cannot take it leaves the link working and the sheet says so (Copy it now).
        val listed = try {
            val keys = s.reader.withMaster { CloudKeys(it) }
            try {
                parts.shareList(keys, s.reader.stamp)?.add(made.record) != null
            } finally {
                keys.wipe()
            }
        } catch (e: IOException) {
            Log.w(TAG, "make: the link could not be listed, ${e.javaClass.simpleName}")
            false
        }
        return MadeLink(made, listed)
    }

    /** The date taken of [id] from the rows on screen; null when they do not name it or do not know it. */
    private fun takenOf(id: String): Long? {
        val rows = CloudViewerModel.rowsOf(_state.value) ?: return null
        val row = rows.indexOf(id)
        return if (row >= 0) rows.takenMs(row).takeIf { it > 0 } else null
    }

    /** The list's size of [id]: the rows on screen, else what [knowSize] found in the index. Null: the list does not name it. */
    private fun sizeOf(id: String): Long? {
        val rows = CloudViewerModel.rowsOf(_state.value)
        val row = rows?.indexOf(id) ?: -1
        return if (row >= 0) rows!!.sizeBytes(row) else sizes[id]
    }

    private suspend fun knowSize(s: Session, id: String) {
        val rows = CloudViewerModel.rowsOf(_state.value)
        if ((rows?.indexOf(id) ?: -1) >= 0 || sizes.containsKey(id)) return
        entryOf(s, id)?.let { sizes[id] = it.size }
    }

    // ------------------------------------------------------------------------------------------------------------- thumbnails and originals

    /** The tap of this visit holds for every thumbnail of it (the library's and the viewer's posters). */
    override val thumbs: ThumbSource = object : ThumbSource {
        override suspend fun jpeg(id: String, allowMetered: Boolean): ThumbResult {
            val s = withContext(Dispatchers.IO) { session() } ?: return whyNot().let { ThumbResult.Unavailable(it.first, it.second) }
            return s.thumbs.jpeg(id, allowMetered || meteredAllowed)
        }

        // The phone's own file first (docs/CLOUD_BACKUP.md 13.9): asks nothing of the bucket.
        override suspend fun onPhone(id: String): String? = withContext(Dispatchers.IO) { session() }?.let { s -> s.looked.join(); s.thumbs.onPhone(id) }
    }

    /** Originals ask for their own tap on mobile data (once per file, with its size): the visit's tap is not passed on. */
    override val originals: OriginalOpener = object : OriginalOpener {
        override suspend fun photo(id: String, allowMetered: Boolean, progress: (done: Long, total: Long) -> Unit): OpenResult = withContext(Dispatchers.IO) {
            val s = session() ?: return@withContext whyNot().let { OpenResult.Failed(it.first, it.second) }
            knowSize(s, id)
            s.originals.photo(id, allowMetered, progress)
        }

        override fun video(id: String, allowMetered: Boolean): VideoHandle = LazyVideo(id, allowMetered)

        override suspend fun onPhone(id: String): String? = withContext(Dispatchers.IO) { session() }?.let { s -> s.looked.join(); s.originals.onPhone(id) }
    }

    /**
     * A video whose session is had on the player's loading thread (the viewer binds it on the main thread, and a session reads saved files). A
     * session that closed while the video stayed open (the app went to the background and came back) is replaced at the next read: the video goes
     * on from the chunks it kept, and fetches the rest through the new one.
     */
    private inner class LazyVideo(private val id: String, private val allowMetered: Boolean) : VideoHandle {
        override val uri: String = "${CloudOriginals.SCHEME}://" + CloudKeys.hex(Rng.bytes(8))
        @Volatile private var ended = false
        private var real: VideoHandle? = null
        private var from: Session? = null

        @Synchronized
        private fun current(): VideoHandle {
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            val r = real
            if (r != null && from?.reader?.closed == false) return r
            r?.close()
            val s = session() ?: whyNot().let { throw ChunkSourceException(it.first, it.second) }
            runBlocking { knowSize(s, id) }
            return s.originals.video(id, allowMetered).also {
                real = it
                from = s
            }
        }

        private inline fun <T> reading(block: (ChunkSource) -> T): T {
            val r = current()
            return try {
                block(r.source)
            } catch (e: ChunkSourceException) {
                // Closed under it, by the visit's session and not by the viewer: once more through a new session.
                if (e.why != OpenWhy.CLOSED || ended || from?.reader?.closed != true) throw e
                block(current().source)
            }
        }

        override val source: ChunkSource = object : ChunkSource {
            override fun open(): Long = reading { it.open() }

            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = reading { it.read(position, buffer, offset, length) }
        }

        override fun close() {
            ended = true
            synchronized(this) { real.also { real = null } }?.close()
        }
    }

    companion object {
        /** A list checked this long ago in the same visit is not listed again when a screen comes back on. */
        const val RECHECK_MS = 60_000L
        private const val TAG = "CloudLibrary"

        /** A well-formed id that names no object: asking for it reads the phone's library and the ledger once, and finds nothing. */
        internal val WARM_ID = "0".repeat(64)

        private fun savedAtOf(state: LibraryState): Long = when (state) {
            LibraryState.Idle -> 0
            is LibraryState.Reading -> state.savedAtMs
            is LibraryState.Ready -> state.savedAtMs
            is LibraryState.Offline -> state.savedAtMs
            is LibraryState.NeedsMeteredOk -> state.savedAtMs
            is LibraryState.Refused -> state.savedAtMs
        }

        /**
         * [rows] marked when the look at the phone came back; until then [MarksPending], so a tile asks the phone first and the bucket only after
         * (docs/CLOUD_BACKUP.md 13.10): no thumbnail of a file on this phone is fetched while the marks are still coming.
         */
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        internal fun markedOrPending(rows: PackedRows, match: kotlinx.coroutines.Deferred<LocalMatch?>): LibraryRows =
            if (match.isCompleted && !match.isCancelled) marked(rows, match.getCompleted()) else MarksPending(rows)

        /**
         * [rows] with exactly the files the cheap tiers find on this phone marked; [MarksPending] when [match] is null (the look failed, or cannot be
         * had now), so the tiles still ask the phone first and no row is called "not on this phone" for a look that did not happen.
         */
        internal fun marked(rows: PackedRows, match: LocalMatch?): LibraryRows {
            if (match == null) return MarksPending(rows)
            val here = ArrayList<String>()
            synchronized(match) {
                for (i in 0 until rows.size) {
                    val id = rows.id(i)
                    if (match.isHereCheaply(id)) here += id
                }
            }
            return rows.withOnPhone(here)
        }
    }
}

/**
 * The restore run's list (`RestoreWiring.list`, set at app start): the library's index over the run's own session and the saved list of its
 * destination, read on mobile data only when this restore allowed it. Reads the queue file: the run's thread.
 */
fun workerRestoreList(context: Context, reader: CloudReader): RestoreList {
    val allowMetered = RestoreQueueFile(RestoreScheduler.queueFile(context), reader.stamp).load()?.allowMetered == true
    return LibraryRestoreList(LibraryIndex(reader, PhoneLibraryParts.segments(context, reader.stamp), log = AppLog), allowMetered)
}

/** The phone's own parts of a visit: the saved choices and secrets, this phone's caches, its library and the backup ledger. */
class PhoneLibraryParts(context: Context) : LibraryParts {
    private val app = context.applicationContext

    override fun open(scope: CoroutineScope): LibraryOpen = when (val made = CloudSession.reader(app, scope) { DeviceLink.now(app) }) {
        is CloudSession.ReaderMade.Ready -> LibraryOpen.Ready(made.reader, made.share)
        is CloudSession.ReaderMade.Cannot -> LibraryOpen.Cannot(made.why)
    }

    override fun index(reader: CloudReader): LibraryIndex {
        val folders = PrivateFoldersStore.of(app)
        return LibraryIndex(reader, segments(app, reader.stamp), privateFolder = { folders.flow.value.isMarked(it) }, log = AppLog)
    }

    override fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore = CloudCaches.thumbs(app, reader, takenOf)

    override fun originals(reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals = CloudCaches.originals(app, reader, sizeOf)

    override suspend fun match(reader: CloudReader): LocalMatch? = withContext(Dispatchers.IO) { CloudCaches.localMatch(app, reader) }

    override fun forgetSaved() {
        File(app.noBackupFilesDir, SegmentCache.ROOT).deleteRecursively()
        ThumbStore.forget(CloudCaches.thumbsRoot(app))
    }

    override fun clearSavedCopies() = CloudCaches.clearSavedCopies(app)

    override fun shareList(keys: CloudKeys, stamp: String): ShareList = ShareList(ShareStores.listFile(app), keys, stamp)

    companion object {
        /** The library's saved list of [stamp]'s destination (`no_backup/cloud-library`), measured against that folder's own free space. */
        fun segments(context: Context, stamp: String): SegmentCache {
            val dir = context.applicationContext.noBackupFilesDir
            return SegmentCache(File(dir, SegmentCache.ROOT), stamp, AppLog) { dir.usableSpace }
        }
    }
}
