package com.markfoundry.gallery.backup

import android.content.Context
import com.markfoundry.gallery.data.JsonFileState
import java.io.File
import java.util.concurrent.Executor
import org.json.JSONObject

/**
 * What the backup remembers between runs so it can tell the truth later (`files/backup-watch.json`): when each kind of alert was last
 * said ([BackupAlerts]), when Android's daily limit last ended a run's foreground time, and when the automatic backup last started a run. Times
 * and counts only.
 */
internal data class BackupWatchState(
    /** [BackupAlert.Kind] name to the time it was last said (epoch ms). */
    val said: Map<String, Long> = emptyMap(),
    /** When Android's daily limit for a foreground transfer last stopped a run (epoch ms), or 0. */
    val foregroundLimitAtMs: Long = 0,
    /** When the automatic cloud backup last started a run (epoch ms), or 0: the gap that keeps new photos from starting run after run. */
    val lastAutoStartMs: Long = 0,
    /** Since when files have been seen waiting without the count reaching zero (epoch ms), or 0 when nothing waits ([BackupTruth.pendingSince]). */
    val pendingSinceMs: Long = 0,
    /** When a run last copied a file (epoch ms), or 0: a backup that copies every night is going, not stale. */
    val lastCopiedAtMs: Long = 0,
    /** Times in a row the library could not be read at the start of a run ([RunGuard.libraryFailed]). */
    val libraryFails: Int = 0,
    /** Runs in a row that an error ended ([RunGuard.failed]). */
    val errors: Int = 0,
    /** When an error last ended a run (epoch ms), or 0 once a run has ended its own way since. */
    val errorAtMs: Long = 0,
) {
    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("said", JSONObject().also { o -> said.forEach { (k, v) -> o.put(k, v) } })
        .put("limitAt", foregroundLimitAtMs)
        .put("autoAt", lastAutoStartMs)
        .put("pendingSince", pendingSinceMs)
        .put("copiedAt", lastCopiedAtMs)
        .put("libraryFails", libraryFails)
        .put("errors", errors)
        .put("errorAt", errorAtMs)
        .toString()

    companion object {
        const val VERSION = 1

        fun fromJsonObject(o: JSONObject?): BackupWatchState {
            if (o == null) return BackupWatchState()
            val said = o.optJSONObject("said")?.let { s -> s.keys().asSequence().mapNotNull { k -> s.optLong(k, -1).takeIf { it >= 0 }?.let { k to it } }.toMap() }
            return BackupWatchState(said = said ?: emptyMap(), foregroundLimitAtMs = o.optLong("limitAt", 0), lastAutoStartMs = o.optLong("autoAt", 0), pendingSinceMs = o.optLong("pendingSince", 0), lastCopiedAtMs = o.optLong("copiedAt", 0), libraryFails = o.optInt("libraryFails", 0), errors = o.optInt("errors", 0), errorAtMs = o.optLong("errorAt", 0))
        }
    }
}

/** The one [BackupWatchState] store of the process. */
internal object BackupWatch {
    @Volatile private var store: JsonFileState<BackupWatchState>? = null

    fun store(context: Context): JsonFileState<BackupWatchState> = store ?: synchronized(this) {
        store ?: storeAt(File(context.applicationContext.filesDir, "backup-watch.json")).also { store = it }
    }

    fun storeAt(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<BackupWatchState> =
        JsonFileState.ofObject(file, BackupWatchState::fromJsonObject, BackupWatchState::toJson, "version", BackupWatchState.VERSION, writer)
}
