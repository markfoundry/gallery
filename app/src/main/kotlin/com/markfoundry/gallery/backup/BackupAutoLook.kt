package com.markfoundry.gallery.backup

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.engine.planOnEngine
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the look at the drive reads from the phone, one to one: the seam where tests stand in for the phone. */
internal interface AutoEnv {
    fun config(): BackupConfig
    fun reachable(tree: String): Boolean
    fun canWrite(tree: String): Boolean
    fun libraryAllowed(): Boolean

    /** The files a run would take now, or null while a Vault import holds the backup ([BackupPreflight.sources]). */
    fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>?
    fun ledger(): BackupLedger
    fun running(): Boolean
    fun freeBytes(tree: String): Long?

    /** The drive's root says it takes new files now (a write-protected card is not asked to take any). */
    fun takesNewFiles(tree: String): Boolean

    /** Starts the automatic run for the destination [forTarget] (the ledger id of the drive that was looked at): a start that finds another destination chosen does nothing. */
    fun startAuto(forTarget: String)
}

/**
 * The look the app takes at the destination when it comes to the front, if "Back up when I open the app" is on
 * ([BackupAutoRule]): the library comes from the screen that already has it, never read a second time, and nothing the
 * ledger or the system says can end the app: a look that fails is no look.
 */
internal class BackupAutoLook(private val env: AutoEnv, private val libraryWaitMs: Long = LIBRARY_WAIT_MS) {
    @Volatile private var lastLookMs = 0L

    /** True when it started a run. [library]: the screen's list, null until it is read. */
    suspend fun look(nowMs: Long, library: Flow<List<MediaItem>?>): Boolean {
        try {
            val config = env.config()
            if (!BackupAutoRule.shouldLook(config.autoOnOpen, config.hasDestination, lastLookMs, nowMs)) return false
            lastLookMs = nowMs
            val tree = config.treeUri ?: return false
            val reachable = env.reachable(tree)
            val canWrite = env.canWrite(tree)
            if (!reachable || !canWrite || !env.libraryAllowed()) return false
            val items = withTimeoutOrNull(libraryWaitMs) { library.filterNotNull().first() }
            if (items == null) {
                // Not read yet: the next opening looks again, instead of waiting a quarter of an hour for nothing.
                lastLookMs = 0L
                return false
            }
            val ledger = env.ledger()
            val id = BackupTargetIds.saf(tree)
            val sources = env.sources(config, items)
            val pending = if (sources == null) 0 else LedgerFacts.of(ledger, id).planOnEngine(sources)?.pending?.size ?: run {
                Log.w(TAG, "look: the backup engine cannot be used, no look this time")
                return false
            }
            val last = ledger.lastFinish(id)
            val free = if (last != null) env.freeBytes(tree) else null
            // Asked only when it decides: after a run that ended write-protected.
            val takes = last?.result?.end == BackupEnd.ReadOnly && pending > 0 && env.takesNewFiles(tree)
            if (BackupAutoRule.shouldStart(reachable, canWrite, pending, env.running(), held = sources == null, last = last, freeNow = free, nowMs = nowMs, takesNewFiles = takes)) {
                Log.i(TAG, "look: the drive is here and $pending files are new, starting a backup")
                env.startAuto(id)
                return true
            }
        } catch (e: LedgerFull) {
            Log.w(TAG, "look: the backup's list could not be read, no look this time")
        } catch (e: SQLiteException) {
            Log.w(TAG, "look: the backup's list could not be read, ${e.javaClass.simpleName}")
        }
        return false
    }

    companion object {
        private const val TAG = "PhotoBackup"

        /** The library is read once at the start; a look that finds it still unread this long after gives up. */
        const val LIBRARY_WAIT_MS = 30_000L
    }
}

/**
 * The library list the open-time look reads: the confirmed one (a sync with MediaStore has finished), never the saved copy
 * the screen shows first, which can still hold a photo that was deleted or lack one that was added. Only [of] makes one,
 * from the library screen's own model, so nothing else can be handed to the look.
 */
class BackupLibrary private constructor(internal val items: Flow<List<MediaItem>?>) {
    companion object {
        fun of(vm: LibraryViewModel): BackupLibrary = BackupLibrary(vm.confirmedItems)
    }
}

/** What the app looks at when it comes to the front, if "Back up when I open the app" is on. */
object BackupAuto {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var look: BackupAutoLook? = null

    /**
     * Off the main thread, everything, even reading the choices: this runs each time the app comes to the front.
     * [library] is the screen's own confirmed list (null until it is read): the look does not read the library again.
     */
    fun onAppOpened(context: Context, library: BackupLibrary, nowMs: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val taking = synchronized(this) { look ?: BackupAutoLook(DeviceAutoEnv(app)).also { look = it } }
        scope.launch { taking.look(nowMs, library.items) }
    }
}

/** [AutoEnv] on this phone. */
private class DeviceAutoEnv(private val app: Context) : AutoEnv {
    override fun config(): BackupConfig = BackupStores.config(app).flow.value
    override fun reachable(tree: String): Boolean = DriveSource.isReachable(app, tree)
    override fun canWrite(tree: String): Boolean = SafGrants.canWrite(app, tree)
    override fun libraryAllowed(): Boolean = MediaAccess.current(app) != Access.NONE
    override fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>? =
        BackupPreflight.sources(config, items, VaultImportHold.dir(app))

    override fun ledger(): BackupLedger = BackupStores.ledger(app)
    override fun running(): Boolean = BackupScheduler.runningNow(app)

    override fun freeBytes(tree: String): Long? = SafBackupTarget.freeBytesOf(app, tree)

    override fun takesNewFiles(tree: String): Boolean = try {
        SafBackupTarget(app, Uri.parse(tree)).preflight()
        true
    } catch (e: IOException) {
        false
    } catch (e: RuntimeException) {
        false
    }

    override fun startAuto(forTarget: String) = BackupScheduler.start(app, auto = true, forTarget = forTarget)
}
