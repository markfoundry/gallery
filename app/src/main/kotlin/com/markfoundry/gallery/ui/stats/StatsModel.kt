package com.markfoundry.gallery.ui.stats

import android.content.Context
import com.markfoundry.gallery.log.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.markfoundry.gallery.data.CameraDetails
import com.markfoundry.gallery.data.CameraDetailsPass
import com.markfoundry.gallery.data.CameraDetailsScheduler
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.LiveCameraDetails
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.StatsCacheFile
import com.markfoundry.gallery.data.StatsMaker
import com.markfoundry.gallery.data.cameraPassWork
import com.markfoundry.gallery.data.readCameraDetailsWhileOpen
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.LibraryStats
import com.markfoundry.gallery.domain.StatsCompute
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Everything the Stats screen draws, and what it is waiting for. */
@Immutable
internal data class StatsUi(
    /** The newest numbers; the saved ones until the library has been counted again. Null only before the first. */
    val stats: LibraryStats?,
    /** Counting failed and there is nothing to show instead. */
    val failed: Boolean,
    /** The camera details pass, live while it runs. */
    val reading: CameraDetailsPass.Progress,
    val readingNow: Boolean,
    /** The day it is on the clock of the phone, for the streak and the calendar. */
    val today: Long,
    val zone: ZoneId,
)

/** The one [StatsMaker] of the process, so a Stats screen opened again starts from the result in memory. */
internal object StatsHub {
    @Volatile private var maker: StatsMaker? = null

    fun maker(context: Context): StatsMaker = maker ?: synchronized(this) {
        maker ?: StatsMaker(StatsCacheFile(File(context.applicationContext.noBackupFilesDir, StatsCacheFile.FILE_NAME))).also { maker = it }
    }
}

/**
 * While camera details are read, the cameras part of the numbers is made again at most this often (docs/STATS.md):
 * from the details held in memory, so a tick reads no table and writes no file.
 */
internal const val RECOMPUTE_MS = 1_500L

private const val TAG = "StatsModel"

/**
 * The Stats numbers for the screen: the saved result at once (before the library is even read), the new one made off
 * the main thread only when the library or the camera details changed, and the camera details pass while the screen
 * is open. Counts only what the library shows (hidden albums stay out). [retry] counts again after a failure.
 */
@Composable
internal fun rememberStatsUi(vm: LibraryViewModel, retry: Int): StatsUi {
    val context = LocalContext.current.applicationContext
    val maker = remember(context) { StatsHub.maker(context) }
    val items by vm.items.collectAsStateWithLifecycle()
    val albumStore = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by albumStore.flow.collectAsStateWithLifecycle()
    val running by CameraDetails.running.collectAsStateWithLifecycle()
    val reading by CameraDetails.progress.collectAsStateWithLifecycle()
    // The camera details as the count sees them: read from the store once, then grown by each batch the pass saves.
    val live = remember(context) { LiveCameraDetails { CameraDetails.store(context).load() } }
    DisposableEffect(live) {
        val stop = CameraDetails.watch(live::add)
        onDispose { stop() }
    }
    // The day and the zone as they are now: read again each time the screen comes back (it may stay open past midnight
    // in the background, or the phone may have changed zone).
    var zone by remember { mutableStateOf(ZoneId.systemDefault()) }
    var today by remember { mutableLongStateOf(StatsCompute.epochDayOf(System.currentTimeMillis(), zone)) }
    LifecycleResumeEffect(Unit) {
        val now = ZoneId.systemDefault()
        if (now != zone) zone = now
        val day = StatsCompute.epochDayOf(System.currentTimeMillis(), now)
        if (day != today) today = day
        onPauseOrDispose {}
    }

    var stats by remember(maker) { mutableStateOf(maker.peek()) }
    var failed by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    // The first frame: the result saved by an earlier run, read off the main thread.
    LaunchedEffect(maker) {
        if (stats == null) stats = withContext(Dispatchers.IO) { maker.saved()?.stats }
    }

    // Camera and lens: read while the screen is on screen, and left to the charging worker when it is not finished. It
    // starts again only when the photos it reads change (not for a heart or a rename: a start reads the whole camera
    // table), stops when the screen is left for another app and goes on when it is back (`cameraPassWork`).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val started = remember(lifecycle) { MutableStateFlow(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> started.value = true
                Lifecycle.Event.ON_STOP -> started.value = false
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(vm, started) {
        cameraPassWork(vm.confirmedLibrary, vm.access, started).collectLatest { work ->
            if (work == null) return@collectLatest
            readCameraDetailsWhileOpen(
                progress = { withContext(Dispatchers.Default) { CameraDetailsPass.progressOf(work.items, live.rows()) } },
                queueWorker = { CameraDetailsScheduler.ensure(context) },
                // Waits for a pass that still holds the lock (the charging worker, or this screen's own that was just cancelled).
                run = { CameraDetails.runWhenFree(context, work.items, work.scope) },
                onError = { Log.w(TAG, "rememberStatsUi: the camera details pass failed", it) },
            )
        }
    }

    // While it reads, look again every 1.5 s if more was read; once more when it stops.
    LaunchedEffect(running) {
        if (!running) {
            tick++
            return@LaunchedEffect
        }
        var seen = CameraDetails.progress.value.done
        while (true) {
            delay(RECOMPUTE_MS)
            val now = CameraDetails.progress.value.done
            if (now != seen) {
                seen = now
                tick++
            }
        }
    }

    val visible = remember(items, prefs.hidden) { items?.let { Albums.visibleItems(it, prefs.hidden) } }
    LaunchedEffect(visible, tick, retry, today, zone) {
        val library = visible ?: return@LaunchedEffect
        failed = false
        try {
            stats = withContext(Dispatchers.Default) { makeStats(maker, live, library, zone, final = !CameraDetails.running.value) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A store that cannot be read (a full disk): the numbers on screen stay as they were.
            Log.w(TAG, "rememberStatsUi: the numbers could not be made", e)
            failed = true
        }
    }

    return StatsUi(stats, failed && stats == null, reading, running, today, zone)
}

private fun makeStats(maker: StatsMaker, live: LiveCameraDetails, library: List<MediaItem>, zone: ZoneId, final: Boolean): LibraryStats =
    maker.make(library, zone, System.currentTimeMillis(), live.key(), live::rows, final)
