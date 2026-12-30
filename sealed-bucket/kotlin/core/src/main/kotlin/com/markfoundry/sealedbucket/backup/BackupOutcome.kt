package com.markfoundry.sealedbucket.backup

import org.json.JSONObject

/**
 * How a run ended, kept past the process: the page shows it again after the app was closed, and the next automatic start
 * reads it (it must not start a run that would only end the same way). [freeAtEnd] is the room the drive had when the run
 * ended, for the "free space grew" rule. [seen]: the user dismissed the message. [target]: the destination it is about.
 */
data class BackupFinish(
    val result: BackupResult,
    val atMs: Long,
    val freeAtEnd: Long? = null,
    val seen: Boolean = false,
    val target: String = "",
)

/** This ending, marked shown, when it is the one written at [atMs]; null when a later ending has taken its place (or it is shown already). */
fun BackupFinish.shownIfWrittenAt(atMs: Long): BackupFinish? = if (this.atMs == atMs && !seen) copy(seen = true) else null

object BackupFinishCodec {
    fun encode(f: BackupFinish): String {
        val r = f.result
        val o = JSONObject()
            .put("end", kindOf(r.end))
            .put("copied", r.copied)
            .put("already", r.alreadyThere)
            .put("failed", r.failed)
            .put("bytes", r.bytes)
            .put("remaining", r.remaining)
            .put("skipped", r.skipped)
            .put("lost", r.lost)
            .put("damaged", r.damaged)
            .put("dups", r.duplicates)
            .put("dupBytes", r.duplicateBytes)
            .put("at", f.atMs)
            .put("seen", f.seen)
        (r.end as? BackupEnd.Refused)?.let { o.put("needed", it.needed).put("free", it.free) }
        f.freeAtEnd?.let { o.put("freeAtEnd", it) }
        return o.toString()
    }

    fun decode(json: String, target: String = ""): BackupFinish? = try {
        val o = JSONObject(json)
        val end = endOf(o.getString("end"), o.optLong("needed"), o.optLong("free")) ?: return null
        BackupFinish(
            BackupResult(
                end, o.getInt("copied"), o.getInt("already"), o.getInt("failed"), o.getLong("bytes"), o.getInt("remaining"), o.optInt("skipped"), o.optInt("lost"), o.optInt("damaged"),
                o.optInt("dups"), o.optLong("dupBytes"),
            ),
            o.getLong("at"),
            if (o.has("freeAtEnd")) o.getLong("freeAtEnd") else null,
            o.optBoolean("seen"),
            target,
        )
    } catch (e: org.json.JSONException) {
        null
    }

    private fun kindOf(end: BackupEnd): String = when (end) {
        BackupEnd.Complete -> "complete"
        BackupEnd.Stopped -> "stopped"
        is BackupEnd.Refused -> "refused"
        BackupEnd.DriveFull -> "drive_full"
        BackupEnd.Unavailable -> "unavailable"
        BackupEnd.NoAccess -> "no_access"
        BackupEnd.Held -> "vault"
        BackupEnd.PhoneFull -> "phone_full"
        BackupEnd.ReadOnly -> "read_only"
        BackupEnd.NoLibraryAccess -> "no_library"
        is BackupEnd.Cloud -> "cloud_" + end.why.name.lowercase()
    }

    private fun endOf(kind: String, needed: Long, free: Long): BackupEnd? = when (kind) {
        "complete" -> BackupEnd.Complete
        "stopped" -> BackupEnd.Stopped
        "refused" -> BackupEnd.Refused(needed, free)
        "drive_full" -> BackupEnd.DriveFull
        "unavailable" -> BackupEnd.Unavailable
        "no_access" -> BackupEnd.NoAccess
        "vault" -> BackupEnd.Held
        "phone_full" -> BackupEnd.PhoneFull
        "read_only" -> BackupEnd.ReadOnly
        "no_library" -> BackupEnd.NoLibraryAccess
        else -> if (kind.startsWith("cloud_")) com.markfoundry.sealedbucket.backup.cloud.CloudWhy.entries.firstOrNull { it.name.lowercase() == kind.removePrefix("cloud_") }?.let { BackupEnd.Cloud(it) } else null
    }
}

object BackupEndings {
    /**
     * What the screen is told when a run ends. A run the system stopped (the battery, a time limit, a constraint)
     * is run again by WorkManager, so it says nothing: "Stopped" is only for a run the user stopped ([cancelledByUser]).
     */
    fun toShow(result: BackupResult, cancelledByUser: Boolean): BackupResult? =
        if (result.end == BackupEnd.Stopped && !cancelledByUser) null else result

    /**
     * How long a cloud run that could not reach the bucket (and copied nothing since the last time it could) waits before the system runs it
     * again, in minutes, for the first, second ... retry: short, because a blip of the connection must not stop a first backup of many hours,
     * and bounded, because a bucket that stays out of reach is told to the user. The waits are the app's own (a fresh request with an initial
     * delay), not WorkManager's back-off, which grows with every start of the work whatever ended it.
     */
    val CLOUD_RETRY_MINUTES: List<Long> = listOf(2, 4, 8, 15, 15, 15)

    /** How many times a cloud run that lost its connection is run again before it says so. */
    val CLOUD_RETRIES: Int get() = CLOUD_RETRY_MINUTES.size

    /**
     * How many runs in a row have ended without reaching the bucket, this one included, given [before] (the count the destination kept).
     * A run that copied a file started the series again (it was reached a moment ago), one that ended any other way ended it, and a run
     * that was only stopped before it learned anything leaves the count as it was.
     */
    fun unreachableAfter(before: Int, result: BackupResult): Int = when {
        result.end == BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION) -> if (result.copied > 0) 1 else before + 1
        result.end == BackupEnd.Stopped && result.copied == 0 -> before
        else -> 0
    }

    /** What a worker does when its run has ended ([afterRun]). */
    enum class RunAfter {
        /** Stopped (by the user, by a change of destination, or by the system): nothing is queued. */
        STOPPED,

        /** The run ended for want of the bucket and the next try is queued: nothing is shown yet. */
        RETRY_QUEUED,

        /** A try was asked for and refused (a Stop or a change of destination came first): ends as a stop the user asked for. */
        RETRY_REFUSED,

        /** The ending is shown to the user. */
        SHOW,
    }

    /**
     * What a worker does after a run that ended as [result] and for which [cloudRetryMinutes] said [retryIn]. [changed]: the destination was changed under the run.
     * [stopped]: the work was stopped (a Stop, or the system ending it, which WorkManager then runs again by itself). **A stopped worker queues nothing and shows no error**: a run that was
     * ending without the bucket (its journal flush waits up to a minute offline) and was stopped meanwhile would otherwise queue a new one after the Stop had already
     * cancelled everything, and it would start minutes later, unasked. [queue] asks for the next try and says whether it was accepted ([RetryGate]).
     */
    fun afterRun(result: BackupResult, retryIn: Long?, changed: Boolean, stopped: Boolean, queue: (Long) -> Boolean): RunAfter = when {
        result.end == BackupEnd.Stopped -> RunAfter.STOPPED
        // Whatever the count says (the first try of a series has no retry to ask for): a run that was stopped while it ended without the bucket was stopped. The user's Stop shows
        // "Stopped"; a stop by the system (a lost network or charger) is run again by WorkManager and shows nothing.
        stopped && result.end == BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION) -> RunAfter.STOPPED
        retryIn != null && !changed -> if (queue(retryIn)) RunAfter.RETRY_QUEUED else RunAfter.RETRY_REFUSED
        else -> RunAfter.SHOW
    }

    /**
     * The count to keep after a run that ended as [result] with [count] runs in a row that could not reach the bucket ([unreachableAfter]): **zero when the series
     * is over** (the last retry has been used and the page says so), so the next press starts a series again and does not find the count already spent.
     */
    fun unreachableToKeep(result: BackupResult, count: Int): Int =
        if (result.end == BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION) && cloudRetryMinutes(result, count) == null) 0 else count

    /**
     * Minutes until a cloud run that ended as [result] is run again, or null when it is not (it did not end for want of the bucket, or it has been
     * tried [CLOUD_RETRIES] times without reaching it, and says so). [unreachable] is [unreachableAfter] for this ending.
     */
    fun cloudRetryMinutes(result: BackupResult, unreachable: Int): Long? =
        if (result.end == BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION)) CLOUD_RETRY_MINUTES.getOrNull(unreachable - 1) else null
}
