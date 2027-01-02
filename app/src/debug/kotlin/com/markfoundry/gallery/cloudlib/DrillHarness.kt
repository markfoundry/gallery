package com.markfoundry.gallery.cloudlib

import android.content.Context
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudForm
import com.markfoundry.gallery.backup.cloud.CloudFormCheck
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudSetupFlow
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.RestoreDidNotStop
import com.markfoundry.gallery.backup.cloud.restore.PhoneRestoreQueue
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.DateKey
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.TagStore
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.domain.VirtualAlbum
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.cloudlib.phoneLibraryVisit
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

/**
 * The rebuild drill (docs/REBUILD_DRILL.md): the app's **own** setup flow, backup worker, ledger, journal and cloud library against a bucket that
 * is not on the phone, so it is still there after `pm clear`. The bucket is the package's fake S3 server run on the computer
 * (`tools/drill/DrillBucket.java`), reached from an emulator at 10.0.2.2 over plain http, which the debug network config allows for that one
 * address. While its port file is there, [CloudSession.harnessTransports] sends every request for [HOST] to it; nothing else is reachable
 * over it, and without the file the app's own network answers. Debug builds only, started over adb (the activity needs DUMP).
 */
object DrillHarness {
    private const val TAG = "DrillHarness"

    /** The destination as the form takes it (a name that never resolves); the requests really go to [EMULATOR_HOST]. */
    const val HOST = "s3.drill.invalid"
    private const val EMULATOR_HOST = "10.0.2.2"
    const val FOLDER = "Pictures/Drill/"

    private fun dir(c: Context) = File(c.applicationContext.noBackupFilesDir, "drill")
    private fun portFile(c: Context) = File(dir(c), "port")

    /** The new repository's recovery code, kept as text for the drill only (a throwaway bucket of the computer's): `run-as` reads it before `pm clear`. */
    private fun codeFile(c: Context) = File(dir(c), "code")

    /** At every start of the process: the drill's network while its port file is there (a worker that Android runs again after a kill needs it too). */
    fun install(c: Context) {
        val port = portFile(c).takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
        CloudSession.harnessTransports = port?.let { p -> { DrillTransport(p) } }
    }

    /**
     * The engine's network in the drill: its `https://`[HOST]`/...` sent as plain http to the computer, with [HOST] as the `Host` it signed for (Android
     * sends the header it is given, where the JDK drops it). Any other host is refused.
     */
    private class DrillTransport(private val port: Int) : BucketTransport {
        private val net = LoopbackNet.transport()

        override fun send(request: BucketRequest): HttpResponse {
            val own = "https://$HOST/"
            if (!request.url.startsWith(own)) throw NetError.HostNotAllowed("the drill's own")
            return net.send(BucketRequest(request.method, "http://$EMULATOR_HOST:$port/" + request.url.removePrefix(own), request.headers + ("Host" to HOST), request.body))
        }

        override fun cancelAll() = net.cancelAll()
    }

    /** The fake bucket listens on [port] of the computer (0: the drill is over, the app's own network again). */
    fun arm(c: Context, port: Int) {
        if (port > 0) {
            dir(c).mkdirs()
            portFile(c).writeText(port.toString())
        } else {
            portFile(c).delete()
        }
        install(c)
        Log.i(TAG, "arm: port $port, network ${if (CloudSession.harnessTransports != null) "the drill's" else "the app's"}")
    }

    /**
     * The setup as the page runs it ([CloudSetupFlow] with the page's own parts): Test connection, then a new repository (no [code]; the code
     * it makes is kept in [codeFile]) or the one that is there, opened with the typed [code]. Then the two choices the drill needs: its own
     * folder as what is backed up, and no wait for a charger.
     */
    fun setup(c: Context, bucket: String, region: String, keyId: String, secret: String, code: String?) {
        val app = c.applicationContext
        val flow = CloudSetupFlow(
            setupFor = { consent -> CloudSession.setup(app, consent) },
            forgetLocal = { CloudStores.forgetLocal(app) },
            forgetLedger = { id -> CloudStores.forgetLedger(app, id) },
            stopRun = {
                if (!RestoreScheduler.stopAndWait(app)) throw RestoreDidNotStop()
                BackupScheduler.stopAndWait(app)
            },
            currentBucket = { CloudStores.currentBucket(app) },
            keepChoices = { done -> CloudStores.keepNewDestination(app, done) },
        )
        val form = when (val check = CloudFormCheck.check(CloudForm(CloudProvider.CUSTOM, HOST, region, bucket, keyId, secret, ""))) {
            is CloudFormCheck.Ok -> check
            is CloudFormCheck.Problems -> {
                Log.w(TAG, "setup: the form has problems in ${check.byField.keys}")
                return
            }
        }
        val finished = when (val look = flow.look(form, consent = true)) {
            is CloudSetupFlow.Look.NewRepository -> {
                if (code != null) {
                    Log.w(TAG, "setup: a code was given, but the folder is empty (a new repository)")
                    return
                }
                val pending = flow.newCode(look)
                dir(app).mkdirs()
                codeFile(app).writeText(pending.code.text)
                Log.i(TAG, "setup: the folder is empty, making a new repository")
                flow.finishNew(pending, pending.code.lastFour)
            }
            is CloudSetupFlow.Look.ExistingRepository -> {
                Log.i(TAG, "setup: a backup is there (marker check ${if (look.check != null) "present" else "absent"}), ${if (code == null) "no code given" else "opening it with the code"}")
                flow.finishExisting(look, code ?: return)
            }
            is CloudSetupFlow.Look.Stop -> {
                Log.w(TAG, "setup: stopped, \"${look.title}\": ${look.body}")
                return
            }
        }
        when (finished) {
            is CloudSetupFlow.Finished.Done -> {
                CloudStores.config(app).update { it.copy(chargingOnly = false) }
                BackupStores.config(app).update { it.copy(albums = setOf(FOLDER)) }
                Log.i(TAG, "setup: done, the destination is kept (cloud ${BackupStores.config(app).flow.value.isCloud}, key ${secretsFileOf(app).exists()})")
            }
            is CloudSetupFlow.Finished.Problem -> Log.w(TAG, "setup: problem, \"${finished.title}\": ${finished.body}")
            is CloudSetupFlow.Finished.WrongCode -> Log.w(TAG, "setup: wrong code, ${finished.message}")
            CloudSetupFlow.Finished.WrongLastFour -> Log.w(TAG, "setup: wrong last four")
            CloudSetupFlow.Finished.Cancelled -> Log.w(TAG, "setup: cancelled")
        }
    }

    /** "Back up now", as the page's button starts it: the real worker under WorkManager. */
    fun backup(c: Context) {
        BackupScheduler.start(c.applicationContext)
        Log.i(TAG, "backup: started")
    }

    /** The cloud library's own read of the bucket's list (the phone's visit, as the screen opens it): how many items, and the list's health. */
    fun library(c: Context) = withLibrary(c) { _, state ->
        when (state) {
            is LibraryState.Ready -> Log.i(TAG, "library: ready, ${state.rows.size} items shown, ${state.rows.entryCount} entries, ${state.rows.entryBytes} bytes, fresh ${state.fresh}, ${state.health}")
            is LibraryState.Refused -> Log.w(TAG, "library: refused, ${state.why}")
            else -> Log.w(TAG, "library: ${state.javaClass.simpleName}, ${state.rows?.size ?: -1} items")
        }
    }

    /** One thumbnail and one photo opened, then Restore for everything the library shows, as its sheet starts it: the real queue and worker. */
    fun restore(c: Context) = withLibrary(c) { visit, state ->
        val rows = state.rows ?: return@withLibrary Unit.also { Log.w(TAG, "restore: no list") }
        val ids = (0 until rows.size).map(rows::id)
        val opened = runBlocking {
            val first = ids.first()
            "thumb ${visit.thumbs.jpeg(first, true).javaClass.simpleName}, photo ${visit.originals.photo(first, true) { _, _ -> }.javaClass.simpleName}"
        }
        val queue = PhoneRestoreQueue(c.applicationContext, { null }, { rows })
        val check = runBlocking { queue.check(ids) }
        Log.i(TAG, "restore: $opened; ${check.count} chosen, ${check.alreadyHere} here, refusals ${check.refusals}, started ${queue.start(ids, allowMetered = true)}")
    }

    /** "Stop using" as the page ends it: the records, the saved lists and copies and the key of this destination go; the bucket is not touched. */
    fun forget(c: Context) {
        val app = c.applicationContext
        val target = BackupStores.config(app).flow.value.cloudTarget
        Log.i(TAG, "forget: ${CloudStores.forgetNow(app, target)}, key file ${secretsFileOf(app).exists()}, saved list ${File(app.noBackupFilesDir, CloudStores.LIBRARY_DIR).exists()}")
    }

    private fun withLibrary(c: Context, then: (LibraryVisit, LibraryState) -> Unit) {
        val visit = phoneLibraryVisit(c.applicationContext)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            visit.screenStarted()
            visit.read(scope, allowMetered = true)
            val until = System.currentTimeMillis() + 90_000
            var state = visit.state.value
            while (System.currentTimeMillis() < until && (state is LibraryState.Idle || state is LibraryState.Reading)) {
                Thread.sleep(250)
                state = visit.state.value
            }
            then(visit, state)
        } finally {
            visit.screenStopped()
            visit.end()
            scope.cancel()
        }
    }

    /**
     * A little of what only the user can make, written through the app's own stores: a tag, a date set in the app, an album of the user's own,
     * a hidden album and a blurred folder. The drill then looks at what each step leaves of them (docs/DATA_LOCATIONS.md, category C).
     */
    fun userData(c: Context) {
        val app = c.applicationContext
        val tags = TagStore.get(app)
        tags.create("drill")
        tags.flush()
        DateOverrideStore.get(app).setKeys(listOf(DateKey(1L, FOLDER, "drill_001.jpg", 1L) to 1_700_000_000_000L))
        OrganizeStores.virtualAlbums(app).update { it.copy(albums = it.albums + VirtualAlbum("drill", "Drill album", 1_700_000_000_000L, 1_700_000_000_000L)) }
        OrganizeStores.albumPrefs(app).update { it.copy(hidden = it.hidden + "Pictures/DrillHidden/") }
        PrivateBlur.init(app)
        PrivateBlur.global.setBlurred(FOLDER, true)
        Log.i(TAG, "userData: a tag, a date, an album, a hidden album and a blurred folder are written")
    }

    /**
     * The phone's own key for the secrets file is gone and the file is still there: what a copy of the app's storage on another phone would be
     * (the key never leaves the secure hardware it was made in). The file itself is not touched.
     */
    fun dropDeviceKey(c: Context) {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val had = store.containsAlias(CloudStores.KEY_ALIAS)
        if (had) store.deleteEntry(CloudStores.KEY_ALIAS)
        Log.i(TAG, "dropDeviceKey: the key was ${if (had) "there and is deleted" else "not there"}, the secrets file ${if (secretsFileOf(c.applicationContext).exists()) "is still there" else "is not there"}")
    }

    /** What is on the phone now, counts and sizes only. */
    fun report(c: Context) {
        val app = c.applicationContext
        fun size(f: File) = if (f.exists()) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else -1L
        val keep = app.noBackupFilesDir
        val config = BackupStores.config(app).flow.value
        val cloud = CloudStores.config(app).flow.value
        val target = config.cloudTarget
        Log.i(TAG, "report: armed ${CloudSession.harnessTransports != null}, cloud ${config.isCloud}, the drill's ${target == BackupTargetIds.cloud(HOST, cloud.bucket, cloud.prefix)}, key file ${secretsFileOf(app).exists()}")
        if (target != null) {
            val ledger = BackupStores.ledger(app)
            Log.i(TAG, "report: ledger ${ledger.records(target).size} rows, ${ledger.skipped(target).size} skipped, last run ${ledger.lastRun(target) != null}")
        }
        Log.i(TAG, "report: journal ${size(File(keep, "cloud-index.journal"))} B, state ${size(File(keep, CloudStores.STATE_FILE))} B, saved list ${size(File(keep, CloudStores.LIBRARY_DIR))} B, thumbs ${size(File(app.cacheDir, "cloud-thumbs"))} B")
        val files = app.filesDir
        Log.i(
            TAG,
            "report: user data, tags.db ${size(app.getDatabasePath("tags.db"))} B, dates ${size(File(files, DateOverrideStore.FILE_NAME))} B, albums ${size(File(files, "virtual_albums.json"))} B, " +
                "album prefs ${size(File(files, "album_prefs.json"))} B, blurred folders ${size(File(files, "private_folders.json"))} B, settings ${size(File(files, "settings.json"))} B",
        )
    }
}
