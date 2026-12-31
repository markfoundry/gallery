package com.markfoundry.gallery.ml

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Perf
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * People's objects for this process, wired once. Everything lives in `noBackupFilesDir/people/` (never
 * backed up, never in device transfer): `people.json` (consent and the charging switch), `faces.db`, and
 * `face.key` (the data key, wrapped by a Keystore key). The scan worker and the screens share [engine].
 */
class PeopleRuntime private constructor(private val app: Context) {
    val dir = File(app.noBackupFilesDir, "people")
    private val dbFile = File(dir, "faces.db")
    val prefs = PeoplePrefsFile(File(dir, "people.json"))
    private val keys = DataKeyFile(File(dir, "face.key"), KeystoreKeyWrapper())
    val models: ModelProvider = debugModels() ?: AssetModelProvider(app)

    /**
     * Open only with consent AND usable models: with the models missing (this build) or broken nothing can be
     * scanned, so no face database or key is created just by looking at the People screens.
     */
    val engine = PeopleEngine(
        enabled = { prefs.value.enabled && models.status() == ModelStatus.READY },
        openStore = ::openStore,
        log = { Log.w(TAG, it) },
        onLoaded = ::releaseWhenIdle,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // Memory short, or the app left the screen: the faces go from memory now. Off the trimming thread: the engine's lock may be held.
        Perf.onShortage { scope.launch { engine.release() } }
    }

    /**
     * What a pass or a library change loaded with no screen showing would otherwise stay for the life of the process (no trim
     * comes for an app that is already in the background): it goes once nothing used it for [IDLE_MS]. Never under a screen
     * that is showing, which would only load it again.
     */
    private fun releaseWhenIdle() {
        scope.launch {
            do {
                delay(IDLE_MS)
            } while (Perf.appVisible || !engine.release(IDLE_MS))
        }
    }

    private val eraser = FaceDataEraser(
        prefs, engine, keys,
        cancelScans = { ScanScheduler.cancelAll(app) },
        deleteDatabase = { SQLiteDatabase.deleteDatabase(dbFile) },
        databaseExists = { dbFile.exists() },
    )

    fun scanner(pacing: Pacing = Pacing.NONE) =
        Scanner({ prefs.value.enabled }, MediaStoreScanLibrary(app), ImageDecoderPhotoDecoder(app), models, engine, pacing = pacing)

    /** "Turn on People": consent, then the background pass is scheduled. No face code runs before this. */
    fun turnOn() {
        prefs.update(Consent::turnOn)
        ScanScheduler.scheduleBackground(app, prefs.value.onlyWhileCharging)
    }

    fun notNow() {
        prefs.update(Consent::notNow)
    }

    fun setOnlyWhileCharging(on: Boolean) {
        val p = prefs.update { it.copy(onlyWhileCharging = on) }
        if (p.enabled) ScanScheduler.scheduleBackground(app, on)
    }

    fun scanNow() {
        if (prefs.value.enabled) ScanScheduler.scanNow(app)
    }

    fun pause() = ScanScheduler.pause(app)

    /** "Delete all face data" and turning People off: see [FaceDataEraser] for the order. */
    fun deleteAll() = eraser.eraseAll()

    /** Bytes of face data on this phone (database, its journal, the wrapped key). */
    fun storageBytes(): Long = listOf(dbFile, File("${dbFile.path}-wal"), File("${dbFile.path}-journal"), File(dir, "face.key"))
        .sumOf { if (it.isFile) it.length() else 0L }

    /**
     * Debug builds may carry fake models in `src/debug` (`DebugFaceModels`) for emulator checks of the People
     * screens; they turn on only when a flag file is present. A release build has no such class, and a build that
     * is not debuggable never looks for it.
     */
    private fun debugModels(): ModelProvider? {
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
        return try {
            Class.forName(DEBUG_MODELS).getMethod("create", Context::class.java).invoke(null, app) as? ModelProvider
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    private fun openStore(): FaceStore {
        val key = try {
            keys.loadOrCreate()
        } catch (e: Exception) {
            // The Keystore key is gone (cleared by the system): the old data can never be read. Start over.
            Log.w(TAG, "openStore: face key unreadable, starting over", e)
            SQLiteDatabase.deleteDatabase(dbFile)
            keys.destroy()
            keys.loadOrCreate()
        }
        return FaceStore(SqliteFaceTables(app, dbFile), FaceCipher(key))
    }

    companion object {
        private const val TAG = "People"
        private const val IDLE_MS = 60_000L
        private const val DEBUG_MODELS = "com.markfoundry.gallery.ml.DebugFaceModels"

        @Suppress("StaticFieldLeak") // holds the application context only, never an Activity
        @Volatile
        private var instance: PeopleRuntime? = null

        fun get(context: Context): PeopleRuntime = instance ?: synchronized(this) {
            instance ?: PeopleRuntime(context.applicationContext).also {
                instance = it
                // A delete that was cut short (People off, files still there) is finished now.
                if (it.eraser.healIfNeeded()) Log.i(TAG, "get: removed face data left by an interrupted delete")
            }
        }
    }
}
