package com.markfoundry.gallery.ui.stats

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.CameraDetails
import com.markfoundry.gallery.data.CameraDetailsPass
import com.markfoundry.gallery.data.CameraDetailsScheduler
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.StatsCacheFile
import com.markfoundry.gallery.data.StatsMaker
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.LibraryStats
import com.markfoundry.gallery.domain.StatsCompute
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

/** While camera details are read, the numbers are made again at most this often (docs/STATS.md). */
internal const val RECOMPUTE_MS = 1_500L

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
    val confirmed by vm.confirmedItems.collectAsStateWithLifecycle()
    val albumStore = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by albumStore.flow.collectAsStateWithLifecycle()
    val running by CameraDetails.running.collectAsStateWithLifecycle()
    val reading by CameraDetails.progress.collectAsStateWithLifecycle()
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(zone) { StatsCompute.epochDayOf(System.currentTimeMillis(), zone) }

    var stats by remember(maker) { mutableStateOf(maker.peek()) }
    var failed by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    // The first frame: the result saved by an earlier run, read off the main thread.
    LaunchedEffect(maker) {
        if (stats == null) stats = withContext(Dispatchers.IO) { maker.saved()?.stats }
    }

    // Camera and lens: read while the screen is open, and left to the charging worker when it is not finished.
    LaunchedEffect(confirmed) {
        val library = confirmed ?: return@LaunchedEffect
        val left = CameraDetails.progressOf(context, library)
        if (left.done < left.total) {
            CameraDetails.run(context, library)
            val after = CameraDetails.progressOf(context, library)
            if (after.done < after.total) CameraDetailsScheduler.ensure(context)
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
    LaunchedEffect(visible, tick, retry) {
        val library = visible ?: return@LaunchedEffect
        failed = false
        try {
            stats = withContext(Dispatchers.Default) { makeStats(context, maker, library, zone, final = !CameraDetails.running.value) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    return StatsUi(stats, failed && stats == null, reading, running, today, zone)
}

private fun makeStats(context: Context, maker: StatsMaker, library: List<MediaItem>, zone: ZoneId, final: Boolean): LibraryStats {
    val store = CameraDetails.store(context)
    return maker.make(library, zone, System.currentTimeMillis(), store.count(), { store.load() }, final)
}
