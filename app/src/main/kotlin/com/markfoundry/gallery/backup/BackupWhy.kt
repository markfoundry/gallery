package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import java.util.Locale

/**
 * The words the log uses for why a run paused or ended (docs/CLOUD_BACKUP.md 13.15): `battery`, `heat`, `memory`, `stop` (the user, or a
 * change of destination), `vault_hold`, `network_lost`, `time_limit` (Android ended the work for its time: the ten minutes of plain work, or the
 * six hours a day of a foreground transfer), and `other` for what none of them says (a full drive, ...), where the line's other fields and
 * [stopReasonName] say more. Pure, so each word is a unit test.
 */
internal object BackupWhy {
    const val DONE = "none"
    const val BATTERY = "battery"
    const val HEAT = "heat"
    const val MEMORY = "memory"
    const val STOP = "stop"
    const val VAULT_HOLD = "vault_hold"
    const val NETWORK_LOST = "network_lost"
    const val TIME_LIMIT = "time_limit"
    const val OTHER = "other"

    /** An error nobody expected ended the run ([RunGuard.failed]). */
    const val ERROR = "error"

    /** The phone said to leave it alone ([Reason]). */
    fun of(reason: Reason): String = when (reason) {
        Reason.THERMAL -> HEAT
        Reason.LOW_MEMORY -> MEMORY
        Reason.BATTERY_SAVER, Reason.LOW_BATTERY, Reason.NOT_CHARGING -> BATTERY
        Reason.USING_APP -> OTHER
    }

    /**
     * The words of a pause: `why=` and one of the words above, the pacer's own name for a pause for the phone's state, and for a pause for memory the
     * numbers it was decided on ([memory], read only then). [held]: the Vault hold ended the run, when the phone said nothing; else [systemStop] is
     * WorkManager's stop reason when it was the one that stopped the work.
     */
    fun pauseText(reason: Reason?, held: Boolean, systemStop: Int? = null, memory: () -> String?): String = when {
        reason == null && held -> "why=$VAULT_HOLD"
        // A stop that WorkManager asked for (its time limit, a constraint that no longer holds) says so, the way the closing line will.
        reason == null && systemStop != null -> "why=${ofStop(systemStop)} systemStop=${stopReasonName(systemStop)}"
        reason == null -> "why=$STOP"
        reason == Reason.LOW_MEMORY -> "why=${of(reason)} detail=${detail(reason)}${memory()?.let { " $it" }.orEmpty()}"
        else -> "why=${of(reason)} detail=${detail(reason)}"
    }

    /** The pacer's own name for [reason] (`not_charging`, `battery_saver`, `low_battery`, ...), under the one word of [of]. */
    fun detail(reason: Reason): String = reason.name.lowercase(Locale.ROOT)

    /**
     * Why a run ended. [pause] is what the pacer last said (a pause for the phone's state), [stopCode] is WorkManager's stop reason when it
     * stopped the work (null when it did not), [byUser] that a Stop or a change of destination ended it.
     */
    fun ending(end: BackupEnd, pause: Reason?, stopCode: Int?, byUser: Boolean): String = when {
        end == BackupEnd.Complete -> DONE
        end == BackupEnd.Held -> VAULT_HOLD
        end is BackupEnd.Cloud && end.why == CloudWhy.NO_CONNECTION -> NETWORK_LOST
        end == BackupEnd.Stopped -> when {
            pause != null -> of(pause)
            stopCode != null -> ofStop(stopCode)
            byUser -> STOP
            else -> OTHER
        }
        else -> OTHER
    }

    /** What WorkManager's stop reason says about a run it stopped. */
    internal fun ofStop(code: Int): String = when (code) {
        WorkInfo.STOP_REASON_CANCELLED_BY_APP, WorkInfo.STOP_REASON_USER -> STOP
        WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> NETWORK_LOST
        WorkInfo.STOP_REASON_CONSTRAINT_CHARGING, WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> BATTERY
        WorkInfo.STOP_REASON_TIMEOUT, WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> TIME_LIMIT
        else -> OTHER
    }

    /** Android ended the work for its time ([code]: the stop reason, null when nothing stopped it): the run goes on in a new piece of work. */
    fun isTimeLimit(code: Int?): Boolean = code != null && ofStop(code) == TIME_LIMIT

    /**
     * The day's limit for a foreground transfer was reached (Android 15 and later: six hours in twenty-four for the dataSync type). WorkManager's
     * foreground service gets `onTimeout` and stops the work with this reason; the run goes on as plain work, and this is worth telling the user once.
     */
    fun isForegroundLimit(code: Int?): Boolean = code == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT

    /** WorkManager's stop reason in words, for the closing line (`timeout` is Android's time limit for plain work, `foreground_timeout` its daily limit for a foreground transfer). */
    fun stopReasonName(code: Int): String = when (code) {
        WorkInfo.STOP_REASON_NOT_STOPPED -> "not_stopped"
        WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> "foreground_timeout"
        WorkInfo.STOP_REASON_CANCELLED_BY_APP -> "cancelled_by_app"
        WorkInfo.STOP_REASON_PREEMPT -> "preempt"
        WorkInfo.STOP_REASON_TIMEOUT -> "timeout"
        WorkInfo.STOP_REASON_DEVICE_STATE -> "device_state"
        WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "battery_not_low"
        WorkInfo.STOP_REASON_CONSTRAINT_CHARGING -> "charging"
        WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "connectivity"
        WorkInfo.STOP_REASON_CONSTRAINT_DEVICE_IDLE -> "device_idle"
        WorkInfo.STOP_REASON_CONSTRAINT_STORAGE_NOT_LOW -> "storage_not_low"
        WorkInfo.STOP_REASON_QUOTA -> "quota"
        WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> "background_restriction"
        WorkInfo.STOP_REASON_APP_STANDBY -> "app_standby"
        WorkInfo.STOP_REASON_USER -> "user"
        WorkInfo.STOP_REASON_SYSTEM_PROCESSING -> "system_processing"
        WorkInfo.STOP_REASON_ESTIMATED_APP_LAUNCH_TIME_CHANGED -> "launch_time_changed"
        else -> "unknown"
    }
}
