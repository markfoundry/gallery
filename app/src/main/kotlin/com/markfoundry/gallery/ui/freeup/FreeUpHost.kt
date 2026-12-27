package com.markfoundry.gallery.ui.freeup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.freeup.FreeUp
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.TrashRequests
import com.markfoundry.gallery.freeup.freeUpRequests
import com.markfoundry.gallery.log.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext

/**
 * The screens' [FreeUpController], kept with the activity (not with one screen): leaving Free up space while photos are moving does not
 * cut the move off, and a rotation or a second visit finds the same state. It is rebuilt from the engine's journal when the process
 * is new. [requests] is whatever the shell holds now; a move that has no request to send them through sends nothing.
 */
class FreeUpHost internal constructor(engine: FreeUpEngine, app: Context) : ViewModel() {
    // The controller catches what its engine calls throw; this is for anything it did not think of: logged by class only, never a crash.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.w(TAG, "uncaught: ${e.javaClass.simpleName}") })

    @Volatile
    internal var requests: TrashRequests = NoRequests
        private set

    @Volatile
    private var requestsFrom: Any? = null

    /** The shell's requests, handed over by the screen that holds [from]. */
    internal fun takeRequests(from: MediaActions) {
        requests = from.freeUpRequests()
        requestsFrom = from
    }

    /** The screen that handed them over is gone: its activity must not be kept alive by them. Another screen's requests stay. */
    internal fun releaseRequests(from: Any) {
        if (requestsFrom === from) {
            requests = NoRequests
            requestsFrom = null
        }
    }

    val controller = FreeUpController(
        engine = engine,
        requests = { requests },
        scope = scope,
        driveName = { withContext(Dispatchers.IO) { BackupStores.config(app).flow.value.destName } },
        manage = { MediaManage.status(MediaManage.isGranted(app)) },
    )

    override fun onCleared() {
        scope.cancel()
    }

    private companion object {
        const val TAG = "FreeUpHost"
    }

    /** Nothing to send a request through (no screen yet): a move waits for none and the journal says what happened. */
    private object NoRequests : TrashRequests {
        override val answered: Int get() = 0

        override fun trash(items: List<MediaItem>): Job? = null

        override fun restore(items: List<MediaItem>): Job? = null
    }
}

internal tailrec fun Context.activity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * The activity's [FreeUpHost], with the shell's [actions] as the requests it sends Trash and Restore through. [engine] is the phone's
 * Free up space unless a debug harness gives another one.
 */
@Composable
fun rememberFreeUpHost(actions: MediaActions?, engine: FreeUpEngine? = null): FreeUpHost {
    val context = LocalContext.current
    val owner = remember(context) { context.activity() } ?: error("Free up space needs an activity")
    val host: FreeUpHost = viewModel(
        viewModelStoreOwner = owner,
        factory = viewModelFactory {
            initializer {
                val app = context.applicationContext as Application
                FreeUpHost(engine ?: FreeUp.engine(app), app)
            }
        },
    )
    // The shell's requests, handed over while this composes and not in a side effect after it: the screen's first read (in an effect of
    // its own) asks for them at once, and it must not find none. An activity made again has other actions, so hands its new ones over here.
    remember(host, actions) { if (actions != null) host.takeRequests(actions) }
    DisposableEffect(host, actions) { onDispose { if (actions != null) host.releaseRequests(actions) } }
    return host
}
