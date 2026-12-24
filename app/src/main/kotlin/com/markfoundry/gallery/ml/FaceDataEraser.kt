package com.markfoundry.gallery.ml

/**
 * "Delete all face data" (also what turning People off does), in an order that is safe if the process
 * dies half way:
 * 1. consent off, on disk first, so nothing can open or recreate the store again;
 * 2. scans cancelled, so no new batch starts;
 * 3. the engine moves to a new epoch (late batches are refused) and closes the database;
 * 4. the database files go (with their -wal, -shm and -journal files);
 * 5. the wrapped data key and the Keystore key go.
 * If it dies after step 1, [healIfNeeded] at the next start finishes the job: People is off, so any face
 * file still on disk is a leftover.
 */
class FaceDataEraser(
    private val prefs: PeoplePrefsFile,
    private val engine: PeopleEngine,
    private val keys: DataKeyFile,
    private val cancelScans: () -> Unit,
    private val deleteDatabase: () -> Unit,
    private val databaseExists: () -> Boolean,
) {
    fun eraseAll() {
        prefs.update(Consent::turnedOff)
        cancelScans()
        engine.wipe {
            deleteDatabase()
            keys.destroy()
        }
    }

    /** True when it found and removed leftovers. */
    fun healIfNeeded(): Boolean {
        if (prefs.value.enabled || !(databaseExists() || keys.exists())) return false
        cancelScans()
        engine.wipe {
            deleteDatabase()
            keys.destroy()
        }
        return true
    }
}
