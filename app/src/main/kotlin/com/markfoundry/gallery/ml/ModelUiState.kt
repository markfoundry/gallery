package com.markfoundry.gallery.ml

import com.markfoundry.gallery.net.DownloadFailure
import com.markfoundry.sealedbucket.net.NetError

/** Where a model's download work stands, as WorkManager reports it (the Android adapter maps its states onto these). */
enum class WorkPhase { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

enum class FailureKind { NO_SPACE, HASH, SIZE, STORAGE, NETWORK, HTTP, HOST, NO_CONSENT, BAD_ANSWER }

/** Why a download failed for good, in the few kinds the screens have words for. Survives WorkManager's data and process death. */
data class WorkFailure(val kind: FailureKind, val needed: Long = 0, val free: Long = 0, val code: Int = 0, val name: String = "") {
    fun toMap(): Map<String, Any> = mapOf("failure" to kind.name, "needed" to needed, "free" to free, "code" to code, "name" to name)

    companion object {
        fun fromMap(m: Map<String, Any?>): WorkFailure? {
            val kind = FailureKind.entries.firstOrNull { it.name == m["failure"] } ?: return null
            return WorkFailure(kind, (m["needed"] as? Long) ?: 0, (m["free"] as? Long) ?: 0, (m["code"] as? Int) ?: 0, (m["name"] as? String).orEmpty())
        }

        fun of(f: DownloadFailure): WorkFailure = when (f) {
            is DownloadFailure.NoSpace -> WorkFailure(FailureKind.NO_SPACE, needed = f.needed, free = f.free)
            is DownloadFailure.HashMismatch -> WorkFailure(FailureKind.HASH, name = f.name)
            is DownloadFailure.SizeMismatch -> WorkFailure(FailureKind.SIZE, name = f.name)
            is DownloadFailure.Storage -> WorkFailure(FailureKind.STORAGE)
            is DownloadFailure.Net -> when (val e = f.error) {
                is NetError.HttpStatus -> WorkFailure(FailureKind.HTTP, code = e.code)
                is NetError.HostNotAllowed, is NetError.InsecureUrl, is NetError.BadUrl, is NetError.TooManyRedirects -> WorkFailure(FailureKind.HOST)
                is NetError.ConsentRequired -> WorkFailure(FailureKind.NO_CONSENT)
                is NetError.BadAnswer, is NetError.BadRequestHeader -> WorkFailure(FailureKind.BAD_ANSWER)
                is NetError.Unreachable, is NetError.CertificateDates -> WorkFailure(FailureKind.NETWORK)
            }
            DownloadFailure.Cancelled, DownloadFailure.Paused -> WorkFailure(FailureKind.NETWORK)
        }
    }
}

/** One model's download work, reduced to what a screen needs. [attempts]: how many runs already failed. [onMobile]: it may use mobile data. */
data class DownloadWork(
    val phase: WorkPhase,
    val done: Long = 0,
    val total: Long = 0,
    val attempts: Int = 0,
    val onMobile: Boolean = false,
    val failure: WorkFailure? = null,
)

/** What a model looks like on screen. */
sealed interface ModelUi {
    data object Ready : ModelUi
    data class Missing(val have: Int, val of: Int) : ModelUi
    data class Corrupt(val names: List<String>) : ModelUi

    /** Queued: waiting for Wi-Fi, or for any network when [onMobile]. */
    data class Waiting(val onMobile: Boolean) : ModelUi
    data class Downloading(val done: Long, val total: Long) : ModelUi

    /** Queued again after a failed attempt (WorkManager's backoff). */
    data class Retrying(val attempt: Int) : ModelUi
    data class Failed(val failure: WorkFailure) : ModelUi
}

object ModelUiStates {
    /** Files in place win; otherwise the work says what is happening; otherwise the disk says what is missing. */
    fun of(disk: ModelDisk, work: DownloadWork?): ModelUi {
        if (disk is ModelDisk.Ready) return ModelUi.Ready
        when (work?.phase) {
            WorkPhase.RUNNING -> return ModelUi.Downloading(work.done, work.total)
            WorkPhase.QUEUED -> return if (work.attempts > 0) ModelUi.Retrying(work.attempts) else ModelUi.Waiting(work.onMobile)
            WorkPhase.FAILED -> work.failure?.let { return ModelUi.Failed(it) }
            WorkPhase.SUCCEEDED, WorkPhase.CANCELLED, null -> Unit
        }
        return when (disk) {
            is ModelDisk.Corrupt -> ModelUi.Corrupt(disk.names)
            is ModelDisk.Missing -> ModelUi.Missing(disk.have, disk.of)
            ModelDisk.Ready -> ModelUi.Ready
        }
    }
}

/** Retry rules: a transient failure is tried again with a growing wait, up to [MAX_ATTEMPTS] runs; anything else is final. */
object ModelRetry {
    enum class Decision { RETRY, GIVE_UP }

    const val MAX_ATTEMPTS = 5
    private const val BASE_SECONDS = 30L

    /** [runAttempt]: how many runs of this work already happened (WorkManager's `runAttemptCount`, 0 on the first). */
    fun decide(f: DownloadFailure, runAttempt: Int): Decision =
        if (f.retryable && runAttempt + 1 < MAX_ATTEMPTS) Decision.RETRY else Decision.GIVE_UP

    /** The wait before attempt [attempt] (1-based): 30 s, 60 s, 120 s... */
    fun backoffSeconds(attempt: Int): Long = BASE_SECONDS shl (attempt - 1).coerceIn(0, 6)
}

/** Smart search's files can also be added from a folder ([com.markfoundry.gallery.ml.smart.SmartRuntime.install]); a download must not start while that copy runs. */
object ModelDownloadGuard {
    fun mayStart(model: CatalogModel, sideloadRunning: Boolean): Boolean = !(sideloadRunning && model === ModelCatalog.CLIP)
}

/** What to do with the work a model already has when it is queued again. */
enum class ExistingWork { KEEP, REPLACE }

object ModelEnqueue {
    /**
     * A running download is left alone when the same thing is asked again (a second tap on Download must not restart it),
     * but it is replaced when [replaceRunning]: the network it may use changed ("Download on mobile data" turned off while
     * it runs on mobile data), and the part it has is kept, so the new work resumes it on the network now allowed.
     * Work that is only queued is always replaced, because its constraints may be the old ones.
     */
    fun existing(running: Boolean, replaceRunning: Boolean): ExistingWork =
        if (running && !replaceRunning) ExistingWork.KEEP else ExistingWork.REPLACE
}

/** Which network a download may use. */
enum class NeededNetwork { WIFI, ANY }

object ModelNetwork {
    /** Wi-Fi (an unmetered network) unless "Download on mobile data" is on or the user tapped "Download now on mobile data". */
    fun needed(mobileDataSwitch: Boolean, mobileOnce: Boolean): NeededNetwork = if (mobileDataSwitch || mobileOnce) NeededNetwork.ANY else NeededNetwork.WIFI
}
