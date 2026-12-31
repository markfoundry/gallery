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
    /** When the user last stopped the backup (epoch ms), or 0 once they asked for one again ([BackupStops]). */
    val userStopAtMs: Long = 0,
    /** When a slice in the background last ended at Android's time limit with nothing copied (epoch ms), or 0 ([SliceEnd.Next.HOLD]). */
    val noProgressAtMs: Long = 0,
    /** Library id to how often a time limit cut that file's upload in the background ([BigFiles]). Numbers only. */
    val cuts: Map<Long, Int> = emptyMap(),
    /** The size from which files are left to a run with the foreground, learnt at [bigAtMs] ([BigFiles]); 0 for none. */
    val bigFromBytes: Long = 0,
    val bigAtMs: Long = 0,
    /** Library id to when that file was last cut (epoch ms): a file's count is believed as long as the size is ([BigFiles.SIZE_HOLD_MS]). */
    val cutAtMs: Map<Long, Long> = emptyMap(),
    /** Since when files have waited for a run with the foreground (epoch ms), or 0 when none does ([BackupTruth.saw]). */
    val bigSinceMs: Long = 0,
    /**
     * When a selection's work was ended because its files could not finish in a backup in the background, for each kind of its work (the
     * requests that wait for Wi-Fi, those that may use mobile data): the card says so until that kind runs with the foreground, finishes,
     * is stopped or is taken off the list.
     */
    val selectedParked: Map<String, Long> = emptyMap(),
    /** When the user was told that the automatic backup is on (epoch ms), or 0 ([BackupAlerts.autoOn]). */
    val autoToldAtMs: Long = 0,
    /** The local calendar day ([MobileData.dayOf]) that [mobileBytes] were sent over mobile data on: the largest day seen, so a clock set back resets nothing. */
    val mobileDay: Long = 0,
    val mobileBytes: Long = 0,
    /** When the backup that may use mobile data last started a run (epoch ms), or 0: its own gap, apart from the Wi-Fi backup's ([lastAutoStartMs]). */
    val lastMobileStartMs: Long = 0,
    /** Library id to the day ([MobileData.dayOf]) a time limit last cut that file's upload in a mobile run: it is left to Wi-Fi for a while ([MobileCuts]). Numbers only. */
    val mobileCutDay: Map<Long, Long> = emptyMap(),
    /** When a mobile slice in the background last ended at Android's time limit with nothing copied (epoch ms), or 0 ([MobileCuts.held]). It holds the mobile backup only. */
    val mobileNoProgressAtMs: Long = 0,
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
        .put("userStopAt", userStopAtMs)
        .put("noProgressAt", noProgressAtMs)
        .put("cuts", JSONObject().also { o -> cuts.forEach { (k, v) -> o.put(k.toString(), v) } })
        .put("bigFrom", bigFromBytes)
        .put("bigAt", bigAtMs)
        .put("cutAt", JSONObject().also { o -> cutAtMs.forEach { (k, v) -> o.put(k.toString(), v) } })
        .put("bigSince", bigSinceMs)
        .put("pickedParked", JSONObject().also { o -> selectedParked.forEach { (k, v) -> o.put(k, v) } })
        .put("autoToldAt", autoToldAtMs)
        .put("mobileDay", mobileDay)
        .put("mobileBytes", mobileBytes)
        .put("mobileAt", lastMobileStartMs)
        .put("mobileCutDay", JSONObject().also { o -> mobileCutDay.forEach { (k, v) -> o.put(k.toString(), v) } })
        .put("mobileNoProgressAt", mobileNoProgressAtMs)
        .toString()

    companion object {
        const val VERSION = 1

        fun fromJsonObject(o: JSONObject?): BackupWatchState {
            if (o == null) return BackupWatchState()
            val said = o.optJSONObject("said")?.let { s -> s.keys().asSequence().mapNotNull { k -> s.optLong(k, -1).takeIf { it >= 0 }?.let { k to it } }.toMap() }
            val cuts = o.optJSONObject("cuts")?.let { c -> c.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { id -> c.optInt(k, 0).takeIf { it > 0 }?.let { id to it } } }.toMap() }
            val cutAt = o.optJSONObject("cutAt")?.let { c -> c.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { id -> c.optLong(k, 0).takeIf { it > 0 }?.let { id to it } } }.toMap() }
            val mobileCut = o.optJSONObject("mobileCutDay")?.let { c -> c.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { id -> c.optLong(k, 0).takeIf { it > 0 }?.let { id to it } } }.toMap() }
            return BackupWatchState(mobileCutDay = mobileCut ?: emptyMap(), mobileNoProgressAtMs = o.optLong("mobileNoProgressAt", 0), cutAtMs = cutAt ?: emptyMap(), bigSinceMs = o.optLong("bigSince", 0), selectedParked = o.optJSONObject("pickedParked")?.let { p -> p.keys().asSequence().mapNotNull { k -> p.optLong(k, 0).takeIf { it > 0 }?.let { k to it } }.toMap() } ?: emptyMap(), userStopAtMs = o.optLong("userStopAt", 0), noProgressAtMs = o.optLong("noProgressAt", 0), cuts = cuts ?: emptyMap(), bigFromBytes = o.optLong("bigFrom", 0), bigAtMs = o.optLong("bigAt", 0), autoToldAtMs = o.optLong("autoToldAt", 0), mobileDay = o.optLong("mobileDay", 0), mobileBytes = o.optLong("mobileBytes", 0).coerceAtLeast(0), lastMobileStartMs = o.optLong("mobileAt", 0), said = said ?: emptyMap(), foregroundLimitAtMs = o.optLong("limitAt", 0), lastAutoStartMs = o.optLong("autoAt", 0), pendingSinceMs = o.optLong("pendingSince", 0), lastCopiedAtMs = o.optLong("copiedAt", 0), libraryFails = o.optInt("libraryFails", 0), errors = o.optInt("errors", 0), errorAtMs = o.optLong("errorAt", 0))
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
