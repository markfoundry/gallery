package com.markfoundry.gallery.ui.models

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.ml.DownloadWork
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelDownloadScheduler
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.WorkPhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** One look at the three downloads: the models, whether the phone's battery is low, and the network (read only while a model is queued). */
data class SmartLook(val parts: List<SmartPart>, val batteryLow: Boolean, val connection: Connection = Connection.NONE)

/**
 * The downloads of the smart features as a flow of [SmartLook]s, for the status row. It reads the disk only while WorkManager
 * has a queued, running or failed download of one of the models (a phone with nothing to fetch pays nothing for the row, and
 * does not hash a 155 MB file at every start), and the battery and the network only while a model is queued (to tell "paused"
 * from waiting, and what the wait is for). Collecting it starts no work and holds no timer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal object SmartRowFeed {
    /** Whether any download work is queued, running or failed; said again only when that changes, so a model moving does not restart the look below. */
    fun busy(works: Flow<List<DownloadWork?>>): Flow<Boolean> = works
        .map { list -> list.any { it != null && (it.phase == WorkPhase.QUEUED || it.phase == WorkPhase.RUNNING || it.phase == WorkPhase.FAILED) } }
        .distinctUntilChanged()

    fun looks(context: Context, runtime: ModelRuntime): Flow<SmartLook> {
        val app = context.applicationContext
        val works: Flow<List<DownloadWork?>> = combine(ModelCatalog.all.map { ModelDownloadScheduler.work(app, it) }) { it.toList() }
        return busy(works).flatMapLatest { busy ->
            if (!busy) {
                flowOf(SmartLook(emptyList(), batteryLow = false))
            } else {
                combine(ModelCatalog.all.map { m -> runtime.ui(m).map { SmartPart(m, it) } }) { it.toList() }.flatMapLatest { parts ->
                    if (SmartRows.needsBattery(parts)) DeviceConditions.batteryLowFlow(app).map { SmartLook(parts, it, DeviceConditions.connection(app)) } else flowOf(SmartLook(parts, false))
                }
            }
        }
    }
}

/** The row's state for the screens that show it: what to draw, and what its buttons do. */
@Stable
class SmartRowUi internal constructor(
    /** What the Photos row shows: null while there is nothing to say or the person closed the row in this state. */
    val visible: State<SmartRowView?>,
    /** What the download is doing, closed or not: Settings > Downloaded models shows its sum. */
    val current: State<SmartRowView?>,
    private val close: () -> Unit,
    private val readyShown: () -> Unit,
    private val retry: () -> Unit,
) {
    fun close() = close.invoke()
    fun readyShown() = readyShown.invoke()

    /** "Try again": queues the models that failed, and only them. */
    fun retry() = retry.invoke()
}

/** The one tracker of this process: it remembers a closed row until the state changes, also when the screen that shows it comes and goes. */
internal object SmartRowSession {
    val tracker = SmartRowTracker()

    @Volatile var lastParts: List<SmartPart> = emptyList()
}

/**
 * The status row's state, fed while this is in the composition (the Photos grid, or Settings > Privacy) and not otherwise.
 * [onRetry] gets the models to queue again. Progress arrives at most about four times a second ([SmartRowTracker]).
 */
@Composable
fun rememberSmartRow(onRetry: (List<com.markfoundry.gallery.ml.CatalogModel>) -> Unit): SmartRowUi {
    val context = LocalContext.current
    val runtime = remember(context) { ModelRuntime.get(context) }
    val tracker = SmartRowSession.tracker
    val visible = remember { mutableStateOf(tracker.visible) }
    val current = remember { mutableStateOf(tracker.current) }
    fun publish() {
        visible.value = tracker.visible
        current.value = tracker.current
    }
    LaunchedEffect(runtime) {
        SmartRowFeed.looks(context, runtime).collect { look ->
            SmartRowSession.lastParts = look.parts
            tracker.onSnapshot(look.parts, look.batteryLow, SystemClock.elapsedRealtime(), look.connection)
            publish()
        }
    }
    val retryNow = androidx.compose.runtime.rememberUpdatedState(onRetry)
    return remember {
        SmartRowUi(
            visible, current,
            close = { tracker.close(); publish() },
            readyShown = { tracker.readyShown(); publish() },
            retry = {
                val ids = SmartRows.toRetry(SmartRowSession.lastParts).toSet()
                retryNow.value(ModelCatalog.all.filter { it.id in ids })
            },
        )
    }
}
