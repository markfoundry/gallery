package com.markfoundry.gallery.data

import android.content.Context
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.markfoundry.gallery.domain.CameraDetail
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The one-at-a-time rule of the camera details pass. [ifFree] never waits (the charging worker: it is retried later);
 * [whenFree] waits for the pass that holds the lock, so a Stats screen that restarts its pass (the library changed, the
 * screen came back) is never turned away by the pass it just cancelled, which has not finished unwinding yet.
 */
class PassLock {
    private val mutex = Mutex()

    /** [block]'s result, or null at once when a pass holds the lock. */
    suspend fun <T> ifFree(block: suspend () -> T): T? {
        if (!mutex.tryLock()) return null
        try {
            return block()
        } finally {
            mutex.unlock()
        }
    }

    /** Waits for the lock (a cancel while waiting leaves it alone), then [block]'s result. */
    suspend fun <T> whenFree(block: suspend () -> T): T = mutex.withLock { block() }
}

/**
 * Runs the camera details pass ([CameraDetailsPass]) for the process: one pass at a time, on one low-priority thread
 * (reading EXIF never competes with the grid's thumbnail loads), slowed a little between batches. The Stats screen
 * runs it while it is open; [CameraDetailsWorker] runs it while the phone charges.
 */
object CameraDetails {
    private const val PAUSE_MS = 40L

    private val gate = PassLock()
    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "stats-details").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()

    @Volatile
    private var store: CameraDetailStore? = null

    private val _progress = MutableStateFlow(CameraDetailsPass.Progress(0, 0))

    /** Where the running (or last) pass is. */
    val progress: StateFlow<CameraDetailsPass.Progress> = _progress.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    fun store(context: Context): CameraDetailStore = store ?: synchronized(this) {
        store ?: SqliteCameraStore(context).also { store = it }
    }

    /**
     * One pass over [items] (the confirmed library). Returns null when a pass is running already: the caller watches
     * [progress] instead. Cancelling the caller stops the pass at the next batch; what was read is kept. Every saved
     * batch goes to the [watch]ers.
     */
    suspend fun run(context: Context, items: List<MediaItem>, scope: PruneScope): CameraDetailsPass.Outcome? = gate.ifFree { pass(context, items, scope) }

    /**
     * [run] that waits for a pass that is running (the charging worker, or this screen's own pass that was just
     * cancelled) and then reads what is left, instead of giving up. For the Stats screen, which has nobody to retry it.
     */
    suspend fun runWhenFree(context: Context, items: List<MediaItem>, scope: PruneScope): CameraDetailsPass.Outcome = gate.whenFree { pass(context, items, scope) }

    private suspend fun pass(context: Context, items: List<MediaItem>, scope: PruneScope): CameraDetailsPass.Outcome {
        _running.value = true
        try {
            val details = store(context)
            val pass = CameraDetailsPass(details, ExifCameraReader(context.applicationContext))
            return withContext(thread) {
                val job = currentCoroutineContext()[Job]
                // Rows of photos that are not in [items] go only when their absence proves they are gone ([CameraPrune]).
                val known = details.volumes()
                val decision = CameraPrune.decide(scope.access, scope.mounted, known)
                if (decision.volumes != known) details.saveVolumes(decision.volumes)
                pass.run(
                    items,
                    prune = decision.prune,
                    onProgress = { _progress.value = it },
                    active = { job?.isActive != false },
                    pause = { delay(PAUSE_MS) },
                    onRows = { rows -> for (w in watchers) w(rows) },
                )
            }
        } finally {
            _running.value = false
        }
    }

    private val watchers = CopyOnWriteArrayList<(Map<Long, CameraDetail>) -> Unit>()

    /** [listener] gets every batch any pass saves from now on, the worker's too. Call the result to stop. */
    fun watch(listener: (Map<Long, CameraDetail>) -> Unit): () -> Unit {
        watchers += listener
        return { watchers -= listener }
    }
}

/**
 * The camera details the Stats screen counts with: read from the store the first time they are asked for, then grown by
 * every batch a pass saves ([add], fed by [CameraDetails.watch]), so a count while the pass runs never reads the table
 * again. A row from a batch is newer than any the store held when it was read, so a late first read never overwrites one.
 */
class LiveCameraDetails(private val load: () -> Map<Long, CameraDetail>) {
    private val rows = ConcurrentHashMap<Long, CameraDetail>()
    private var loaded = false

    /** Everything known now. The first call reads the store: call it off the main thread. */
    @Synchronized
    fun rows(): Map<Long, CameraDetail> {
        if (!loaded) {
            for ((id, d) in load()) rows.putIfAbsent(id, d)
            loaded = true
        }
        return rows
    }

    fun add(batch: Map<Long, CameraDetail>) {
        rows.putAll(batch)
    }

    /** The [CameraFingerprint] of [rows]: the part of a Stats key that says which camera details were counted. */
    fun key(): Long = CameraFingerprint.of(rows())
}

/** The pass in the background, while the phone charges ([CameraDetailsScheduler]). It goes on where the last one stopped. */
class CameraDetailsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Without access there is nothing to read, and a list the user only partly let us see drops no rows ([CameraPrune]).
        val access = MediaAccess.current(applicationContext)
        if (access == Access.NONE) return Result.success()
        // The volumes are read before and after the library: only the ones mounted both times count.
        val before = mountedVolumes(applicationContext)
        // Read from MediaStore directly: the app may not be open, so there is no view model to ask.
        val items = (MediaSource.read(applicationContext) as? MediaRead.Items)?.items ?: return Result.retry()
        val scope = PruneScope(access, CameraPrune.stable(before, mountedVolumes(applicationContext)))
        // null: the Stats screen runs the pass right now. Not done: come back (the work is still wanted).
        return if (CameraDetails.run(applicationContext, items, scope).finished()) Result.success() else Result.retry()
    }
}

/** What one camera pass runs on: the [items] it reads and the [scope] that says how much its prune may trust them. */
internal class CameraPassWork(val items: List<MediaItem>, val scope: PruneScope)

/**
 * The work the Stats screen's camera pass runs, as it changes (collect it with `collectLatest`, so each new value cancels
 * the pass before it). A new value only when the files the pass reads change (`CameraDetailsPass.workKey`: not for a heart
 * or a rename, which would cancel a pass every library sync), or the access or volumes it prunes by. [started] false
 * (the screen was left for another app) is null: the pass stops, and comes back with the screen. The key is made off the
 * main thread: it walks the whole library.
 */
internal fun cameraPassWork(confirmed: Flow<ConfirmedLibrary?>, access: Flow<Access>, started: Flow<Boolean>): Flow<CameraPassWork?> =
    confirmed
        .map { lib -> lib to lib?.let { CameraDetailsPass.workKey(it.items) } }
        .flowOn(Dispatchers.Default)
        .distinctUntilChangedBy { (lib, key) -> key to lib?.volumes }
        .combine(access) { (lib, _), a -> lib?.let { CameraPassWork(it.items, PruneScope(a, it.volumes)) } }
        .combine(started.distinctUntilChanged()) { work, on -> work.takeIf { on } }

/** The external volumes Android has mounted now; null when it will not say. */
internal fun mountedVolumes(context: Context): Set<String>? = runCatching { MediaStore.getExternalVolumeNames(context).toSet() }.getOrNull()

/** The pass read everything it could. A stopped pass, or none because another one holds the lock ([CameraDetails.run] null), is not. */
internal fun CameraDetailsPass.Outcome?.finished(): Boolean = this == CameraDetailsPass.Outcome.DONE

/**
 * The camera details pass while the Stats screen is open. When something is left to read, the charging worker is queued
 * FIRST: the screen may be left at any moment, which cancels this and would otherwise leave the rest to nobody (the
 * queue keeps one request, so asking again is harmless). Nothing a store throws (a full disk) leaves here, only a
 * cancel: Stats keeps what it has.
 */
internal suspend fun readCameraDetailsWhileOpen(
    progress: suspend () -> CameraDetailsPass.Progress,
    queueWorker: () -> Unit,
    run: suspend () -> CameraDetailsPass.Outcome?,
    onError: (Exception) -> Unit,
) {
    try {
        val left = progress()
        if (left.done >= left.total) return
        queueWorker()
        run()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onError(e)
    }
}

object CameraDetailsScheduler {
    const val WORK = "camera-details"

    /** Queues one pass for when the phone is charging and its battery is not low; one already queued or running stays. */
    fun ensure(context: Context) {
        val request = OneTimeWorkRequestBuilder<CameraDetailsWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
            .addTag(WORK)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
    }
}
