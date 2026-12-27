package com.markfoundry.gallery.ui.models

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.ModelUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What a screen does with a downloadable model: ask for it, cancel it, delete it. Asking ([request]) queues the download
 * at once when the user already allowed that model (or all of them), and otherwise raises the consent sheet first
 * ([asking]); nothing is queued, and so no connection can open, until the user taps Download on that sheet. The disk and
 * WorkManager calls run on the IO dispatcher. Get one with [rememberModelDownloads], which also shows the sheet.
 */
@Stable
class ModelDownloads internal constructor(private val runtime: ModelRuntime, private val scope: CoroutineScope) {
    /**
     * The model whose consent sheet is up, and whether the user tapped "Download now on mobile data" to get there. [onNotNow] runs when
     * the sheet ends without Download ("Not now", Back, a tap outside), for a feature that remembers a refusal.
     */
    data class Ask(val model: CatalogModel, val mobileOnce: Boolean, val onNotNow: (() -> Unit)? = null)

    var asking by mutableStateOf<Ask?>(null)
        private set

    /** A feature or a button needs [model]. [mobileOnce]: this one time on mobile data too. [onNotNow]: see [Ask]. */
    fun request(model: CatalogModel, mobileOnce: Boolean = false, onNotNow: (() -> Unit)? = null) {
        if (runtime.consent.flow.value.allows(model.consentKey)) {
            scope.launch(Dispatchers.IO) { runtime.download(model, mobileOnce) }
        } else {
            asking = Ask(model, mobileOnce, onNotNow)
        }
    }

    /** "Download" on the sheet: allows this model only, then queues it. */
    fun accept() {
        val ask = asking ?: return
        asking = null
        scope.launch(Dispatchers.IO) { runtime.acceptAndDownload(ask.model, ask.mobileOnce) }
    }

    /** "Not now", Back or a tap outside the sheet: nothing is allowed, nothing is queued. */
    fun notNow() {
        val ask = asking
        asking = null
        ask?.onNotNow?.invoke()
    }

    fun cancel(model: CatalogModel) {
        scope.launch(Dispatchers.IO) { runtime.cancel(model) }
    }

    fun delete(model: CatalogModel) {
        scope.launch { runtime.delete(model) }
    }

    fun deleteAll() {
        scope.launch { runtime.deleteAll() }
    }

    /** "Ask first again": the permission given for [model] on its sheet is withdrawn. */
    fun askFirstAgain(model: CatalogModel) {
        scope.launch(Dispatchers.IO) { runtime.revoke(model) }
    }

    fun setAllowAll(on: Boolean) {
        scope.launch(Dispatchers.IO) { runtime.setAllowAll(on) }
    }

    fun setMobileData(on: Boolean) {
        scope.launch(Dispatchers.IO) { runtime.setMobileData(on) }
    }
}

/** The downloads for this screen; the consent sheet is shown by this call while one is being asked. */
@Composable
fun rememberModelDownloads(): ModelDownloads {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runtime = remember(context) { ModelRuntime.get(context) }
    val downloads = remember(runtime, scope) { ModelDownloads(runtime, scope) }
    val consent by runtime.consent.flow.collectAsStateWithLifecycle()
    downloads.asking?.let { ask ->
        ModelConsentSheet(ask.model, consent.mobileData, onDownload = downloads::accept, onNotNow = downloads::notNow)
    }
    return downloads
}

/** Where [model] stands: on disk, queued, downloading, retrying or failed. */
@Composable
fun rememberModelUi(model: CatalogModel): State<ModelUi> {
    val context = LocalContext.current
    val runtime = remember(context) { ModelRuntime.get(context) }
    return remember(runtime, model) { runtime.ui(model) }.collectAsStateWithLifecycle(ModelUi.Missing(0, model.files.size))
}

/**
 * [rememberModelUi] without the made-up first value: null until the work data has loaded. For a line that must not show a state
 * it has not read (Settings home would say "Needs a download" for a moment on every open).
 */
@Composable
fun rememberModelUiOrNull(model: CatalogModel): State<ModelUi?> {
    val context = LocalContext.current
    val runtime = remember(context) { ModelRuntime.get(context) }
    return remember(runtime, model) { runtime.ui(model) }.collectAsStateWithLifecycle<ModelUi?>(null)
}

/** What [model] holds on this phone: its finished files ([onDisk]), and an unfinished download ([partial]). */
data class ModelSizes(val onDisk: Long, val partial: Long) {
    val total: Long get() = onDisk + partial
}

/** The sizes read again when files appear or go, and when the state changes kind (not at every progress step). */
@Composable
fun rememberModelSizes(model: CatalogModel, ui: ModelUi): State<ModelSizes> {
    val context = LocalContext.current
    val runtime = remember(context) { ModelRuntime.get(context) }
    val version by runtime.diskVersion.collectAsStateWithLifecycle()
    return produceState(ModelSizes(0, 0), model, version, ui::class) {
        value = withContext(Dispatchers.IO) {
            val partial = runtime.store.partialBytes(model)
            ModelSizes((runtime.store.bytesOnDisk(model) - partial).coerceAtLeast(0), partial)
        }
    }
}
