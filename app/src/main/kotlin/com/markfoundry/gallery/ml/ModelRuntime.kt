package com.markfoundry.gallery.ml

import android.content.Context
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ml.smart.ModelPhase
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.ml.smart.SmartScheduler
import com.markfoundry.gallery.net.ConsentCheck
import com.markfoundry.gallery.net.HostPolicy
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ModelGateway
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The downloadable models for this process: the store (what is on disk), the consent, the one gateway every download goes
 * through, and the calls the screens make (download, cancel, delete). The only place a [ModelGateway] is built, and it is
 * built with [HostPolicy.production] and the HTTPS-only [JdkTransport].
 *
 * Asking for a model: `ModelCatalog.forFeature(...)`, then [ui] for its state, [download] when [consent] allows it (the
 * screens show the consent sheet first when it does not) and [store] for its files once it is ready.
 */
class ModelRuntime private constructor(private val app: Context) {
    val store = ModelStore(app.noBackupFilesDir)
    val consent = ModelConsentStore(File(app.noBackupFilesDir, ModelStore.CONSENT_FILE))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Bumps whenever files appear or go, so [ui] reads the disk again. */
    private val disk = MutableStateFlow(0L)
    private val cancelling = ConcurrentHashMap.newKeySet<String>()

    /** Who downloads next when the setup step queued several models: one at a time, smallest first ([DownloadTurns]). */
    val turns = DownloadTurns()

    init {
        // Turning downloads off (or withdrawing one model) stops what is running for it: no connection outlives its consent.
        scope.launch {
            consent.flow.collect { c ->
                for (m in ModelCatalog.all) if (!c.allows(m.consentKey) && ModelDownloadScheduler.isActive(app, m)) cancel(m)
            }
        }
    }

    /** The gateway for one download: production host list, HTTPS only, and the user's consent asked before every request. */
    fun gateway(): ModelGateway = ModelGateway(HostPolicy.production(), JdkTransport(), ConsentCheck { key -> consent.flow.value.allows(key) })

    /** What [model] looks like now: on disk, queued, downloading, retrying or failed. */
    fun ui(model: CatalogModel): Flow<ModelUi> = combine(ModelDownloadScheduler.work(app, model), disk) { work, _ ->
        ModelUiStates.of(store.diskState(model), work)
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    /** Queues [model]'s download when the user allowed it; false (and nothing queued) when not. [mobileOnce]: this time on mobile data too. */
    fun download(model: CatalogModel, mobileOnce: Boolean = false, replaceRunning: Boolean = false): Boolean {
        val c = consent.flow.value
        if (!c.allows(model.consentKey)) return false
        if (!ModelDownloadGuard.mayStart(model, SmartRuntime.get(app).models.value.phase == ModelPhase.INSTALLING)) return false
        // Someone asked for this model by name (its own sheet, "Download now on mobile data"): it does not wait behind the queue.
        if (mobileOnce) turns.drop(model.id)
        cancelling.remove(model.id)
        ModelDownloadScheduler.enqueue(app, model, ModelNetwork.needed(c.mobileData, mobileOnce), replaceRunning)
        return true
    }

    /** The user said yes on the consent sheet: allow this model, then download it. */
    fun acceptAndDownload(model: CatalogModel, mobileOnce: Boolean = false) {
        consent.update { it.accept(model.consentKey) }
        download(model, mobileOnce)
    }

    /**
     * The setup step's answer (see [SmartSetup.plan]): the consent change first, as each model's own sheet would have written
     * it, then the models that are not on the phone, queued smallest first and downloaded one after another. The settings part
     * of the plan is the caller's (it owns the settings file).
     */
    fun applySetup(plan: SetupPlan) {
        consent.update(plan.consent)
        turns.queue(plan.enqueue.map { it.id })
        for (model in plan.enqueue) if (!download(model)) turns.drop(model.id)
        Log.i(TAG, "applySetup: queued=${plan.enqueue.size}")
    }

    /** Cancel: stops the work and deletes everything unfinished. */
    fun cancel(model: CatalogModel) {
        turns.drop(model.id)
        cancelling.add(model.id)
        ModelDownloadScheduler.cancel(app, model)
        store.clearPartials(model)
        disk.update { it + 1 }
    }

    fun cancelRequested(modelId: String): Boolean = modelId in cancelling

    /** "Allow model downloads". Off withdraws every permission and stops what is running. */
    fun setAllowAll(on: Boolean) = consent.update { it.withAllowAll(on) }

    /**
     * "Download on mobile data". Every queued or running download is queued again on the network the new choice allows, a
     * running one included (turning it off must stop a download that is using mobile data; its part is kept and resumes on Wi-Fi).
     */
    fun setMobileData(on: Boolean) {
        consent.update { it.withMobileData(on) }
        for (m in ModelCatalog.all) if (ModelDownloadScheduler.isActive(app, m)) download(m, replaceRunning = true)
    }

    /** Withdraws the permission for one model (it asks again next time) and stops its download. */
    fun revoke(model: CatalogModel) = consent.update { it.revoke(model.consentKey) }

    /**
     * Deletes [model]'s files (and anything unfinished). Smart search's own state follows. The permission given for the model
     * goes with them ([ModelConsent.afterDelete]), so the next use asks on the sheet again instead of downloading quietly.
     */
    suspend fun delete(model: CatalogModel) = withContext(Dispatchers.IO) {
        cancel(model)
        consent.update { it.afterDelete(model) }
        if (model === ModelCatalog.CLIP) {
            SmartScheduler.stopAll(app)
            SmartRuntime.get(app).removeModels()
        } else {
            store.delete(model)
        }
        disk.update { it + 1 }
    }

    suspend fun deleteAll() {
        for (m in ModelCatalog.all) delete(m)
    }

    /** A download finished or stopped, or files were added another way (a picked folder): readers look again. */
    fun modelsChanged(model: CatalogModel) {
        disk.update { it + 1 }
        if (model === ModelCatalog.CLIP) SmartRuntime.get(app).modelsChanged()
    }

    /** Bumps whenever files appear or go (the screens that show sizes read them again). */
    val diskVersion: StateFlow<Long> = disk.asStateFlow()

    companion object {
        private const val TAG = "ModelRuntime"

        @Volatile
        private var instance: ModelRuntime? = null

        fun get(context: Context): ModelRuntime = instance ?: synchronized(this) {
            instance ?: ModelRuntime(context.applicationContext).also {
                instance = it
                Log.i(TAG, "get: ready")
            }
        }
    }
}
