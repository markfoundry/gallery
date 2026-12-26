package com.markfoundry.gallery.ui.models

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelUi
import java.util.Locale

/** What the status row at the top of the Photos grid says about the smart features' download (design onboarding-v2, 5.2). */
enum class SmartRowKind { WAITING, DOWNLOADING, PAUSED, READY, FAILED }

/** What a waiting download waits for, as far as the phone's network says (see [SmartRows.waitFor]). */
enum class SmartWait {
    /** The phone is on mobile data or has no network, and mobile data is not allowed: only Wi-Fi will do. */
    WIFI,

    /** Mobile data is allowed and there is no network at all. */
    CONNECTION,

    /** A usable network is there: the work is queued and has not started yet (just asked for, or the system is slow to start it). */
    START,
}

/** One catalogue model as the row sees it: its size and where its download stands. */
data class SmartPart(val id: String, val total: Long, val ui: ModelUi) {
    constructor(model: CatalogModel, ui: ModelUi) : this(model.id, model.totalBytes, ui)
}

/**
 * The row's content. [percent] and the byte counts count the models of this download only (a model that was already on the
 * phone when it began is left out). [wait] is set for [SmartRowKind.WAITING] only.
 */
data class SmartRowView(
    val kind: SmartRowKind,
    val percent: Int,
    val doneBytes: Long,
    val totalBytes: Long,
    val wait: SmartWait? = null,
) {
    /** Same words on screen: only the progress moved. */
    fun sameKind(other: SmartRowView?): Boolean = other != null && kind == other.kind && wait == other.wait
}

/** The pure part of the aggregate: from the models to what the row would say, with nothing remembered. */
object SmartRows {
    private fun ModelUi.queued() = this is ModelUi.Waiting || this is ModelUi.Retrying
    private fun ModelUi.active() = queued() || this is ModelUi.Downloading

    /**
     * The row for [parts] now, or null when there is nothing to say. [baseline]: models that were already on the phone when
     * this download began, left out of the sums so the percent starts at 0. [worked]: the models that have or had work in this
     * download (null: all of them); a model nobody asked for ("Not now") is not part of the sums. [batteryLow]: the phone says
     * its battery is low (what WorkManager's battery constraint waits for); a queued download is then "paused". [connection]:
     * the network now, to say what a queued download waits for ([waitFor]).
     *
     * Failed only shows when nothing else is still running, so the progress of the others is never hidden by it. All ready
     * is [SmartRowKind.READY]; whether to show it (only after a download was seen running) is the tracker's call.
     */
    fun of(
        parts: List<SmartPart>,
        batteryLow: Boolean,
        baseline: Set<String> = emptySet(),
        worked: Set<String>? = null,
        connection: Connection = Connection.NONE,
    ): SmartRowView? {
        val counted = parts.filter { it.id !in baseline && (worked == null || it.id in worked) }
        if (counted.isEmpty()) return null
        val total = counted.sumOf { it.total }
        val done = counted.sumOf { part ->
            when (val ui = part.ui) {
                ModelUi.Ready -> part.total
                is ModelUi.Downloading -> ui.done.coerceIn(0, part.total)
                else -> 0L
            }
        }
        val percent = ModelsText.percent(done, total)
        fun view(kind: SmartRowKind, wait: SmartWait? = null) = SmartRowView(kind, percent, done, total, wait)
        val active = counted.filter { it.ui.active() }
        return when {
            active.any { it.ui is ModelUi.Downloading } -> view(SmartRowKind.DOWNLOADING)
            active.isNotEmpty() && batteryLow -> view(SmartRowKind.PAUSED)
            // The connection dropped and the worker tries again by itself: the row keeps saying it is getting them.
            active.any { it.ui is ModelUi.Retrying } -> view(SmartRowKind.DOWNLOADING)
            active.isNotEmpty() -> view(SmartRowKind.WAITING, waitFor(connection, mobileAllowed = active.all { (it.ui as? ModelUi.Waiting)?.onMobile == true }))
            counted.any { it.ui is ModelUi.Failed } -> view(SmartRowKind.FAILED)
            counted.all { it.ui == ModelUi.Ready } -> view(SmartRowKind.READY)
            else -> null
        }
    }

    /**
     * What a queued download waits for. "Wi-Fi" only when the phone really lacks it (on mobile data, or no network, with mobile
     * data not allowed); "a connection" only with no network at all; otherwise the network is fine and the work has simply not
     * started (right after the tap, in Doze, between retries), which says so instead of blaming the network.
     */
    fun waitFor(connection: Connection, mobileAllowed: Boolean): SmartWait = when {
        mobileAllowed -> if (connection == Connection.NONE) SmartWait.CONNECTION else SmartWait.START
        connection == Connection.WIFI -> SmartWait.START
        else -> SmartWait.WIFI
    }

    /** The models "Try again" queues again: only the ones that failed, the finished ones stay as they are. */
    fun toRetry(parts: List<SmartPart>): List<String> = parts.filter { it.ui is ModelUi.Failed }.map { it.id }

    /** Whether [part] has or had work in a download: queued, running or retrying, or failed. */
    fun hasWork(part: SmartPart): Boolean = part.ui.active() || part.ui is ModelUi.Failed

    /** Whether a download is under way at all (a queued, running or retrying model). */
    fun running(parts: List<SmartPart>): Boolean = parts.any { it.ui.active() }

    /** The models that need the battery state to tell "waiting for Wi-Fi" from "paused": only queued ones. */
    fun needsBattery(parts: List<SmartPart>): Boolean = parts.any { it.ui.queued() }
}

/**
 * What the row remembers between looks at the models. No timers: it is moved by [onSnapshot] and by the person, and only
 * while something is downloading does anything arrive. Progress that only moved (same words) is passed on at most
 * [MIN_PROGRESS_INTERVAL_MS] apart and only when the whole percent changed (about four a second at most, so the row does not
 * recompose for every WorkManager update); a change of state is always passed on at once.
 *
 * The row appears only for a download seen running here (a phone where everything is already on it shows nothing, also not
 * "ready"), or a download that failed (it shows after a relaunch, with Try again), and counts only the models that have or had
 * work in it. "Ready" holds until [readyShown] (the screen's four seconds) or [close]: an empty look at the models, as the data
 * source sends once the work is over, does not take it away. Closing it hides it until the state changes (waiting,
 * downloading, paused, ready, failed), not for every percent; it is not kept across launches, so it comes back on the next
 * launch while a download is unfinished.
 */
class SmartRowTracker {
    private var baseline: Set<String>? = null
    private val worked = mutableSetOf<String>()
    private var passed: SmartRowView? = null
    private var passedAtMs = Long.MIN_VALUE
    private var closedIn: SmartRowKind? = null

    /** What the row shows now, or null: nothing to say, or the person closed it in this state. */
    val visible: SmartRowView? get() = passed?.takeIf { it.kind != closedIn }

    /** What the download is doing, closed or not (the Settings line under "Downloaded models" reads this). */
    val current: SmartRowView? get() = passed

    /** The latest look at the models ([nowMs]: any steady clock; [connection]: the network now). Returns [visible]. */
    fun onSnapshot(parts: List<SmartPart>, batteryLow: Boolean, nowMs: Long, connection: Connection = Connection.NONE): SmartRowView? {
        if (passed?.kind == SmartRowKind.READY) {
            // The work is over, so the data source says "nothing": the ready row stays for its hold. A new download starts a new count.
            if (parts.isEmpty()) return visible
            if (SmartRows.running(parts)) endCount()
        }
        if (baseline == null && parts.any(SmartRows::hasWork)) baseline = parts.filter { it.ui == ModelUi.Ready }.map { it.id }.toSet()
        val started = baseline != null
        if (started) {
            // A model that was cancelled (back to missing) is no longer part of this download: the others can still reach ready.
            worked.retainAll { id -> parts.any { it.id == id && (it.ui == ModelUi.Ready || SmartRows.hasWork(it)) } }
            parts.filter(SmartRows::hasWork).mapTo(worked) { it.id }
        }
        val view = if (started) SmartRows.of(parts, batteryLow, baseline.orEmpty(), worked, connection) else null
        val shown = passed
        when {
            view == null -> endCount()
            shown == null || !view.sameKind(shown) -> pass(view, nowMs)
            view.percent != shown.percent && nowMs - passedAtMs >= MIN_PROGRESS_INTERVAL_MS -> pass(view, nowMs)
            else -> Unit
        }
        return visible
    }

    private fun pass(view: SmartRowView, nowMs: Long) {
        if (passed?.kind != view.kind) closedIn = null
        passed = view
        passedAtMs = nowMs
    }

    /** The X: the row is hidden until the state changes. Closing "ready" ends this download's count, as the hold running out does. */
    fun close() {
        if (passed?.kind == SmartRowKind.READY) readyShown() else closedIn = passed?.kind
    }

    /** "Smart features are ready" was on screen long enough: it goes, and a later download starts a new count. */
    fun readyShown() {
        if (passed?.kind == SmartRowKind.READY) endCount()
    }

    private fun endCount() {
        passed = null
        closedIn = null
        baseline = null
        worked.clear()
    }

    companion object {
        /** Progress is passed on at most four times a second. */
        const val MIN_PROGRESS_INTERVAL_MS = 250L

        /** "Smart features are ready" stays this long, then fades. */
        const val READY_HOLD_MS = 4_000L
    }
}

/** Every word of the row and the Settings line, as plain functions of the state (unit tested). */
object SmartRowText {
    const val DOWNLOADING = "Getting smart features"
    const val WAITING_WIFI = "Smart features wait for Wi-Fi"
    const val WAITING_NETWORK = "Smart features wait for a connection"
    const val WAITING_START = "Smart features wait to start"
    const val PAUSED = "Paused while the battery is low"
    const val READY = "Smart features are ready"
    const val FAILED = "Could not get smart features"
    const val RETRY = ModelsText.RETRY
    const val HIDE = "Hide"

    /** Read out once for the row's click: it opens Settings > Privacy > Downloaded models. */
    const val OPENS = "Opens Downloaded models"

    fun label(view: SmartRowView): String = when (view.kind) {
        SmartRowKind.WAITING -> when (view.wait) {
            SmartWait.CONNECTION -> WAITING_NETWORK
            SmartWait.START -> WAITING_START
            else -> WAITING_WIFI
        }
        SmartRowKind.DOWNLOADING -> DOWNLOADING
        SmartRowKind.PAUSED -> PAUSED
        SmartRowKind.READY -> READY
        SmartRowKind.FAILED -> FAILED
    }

    /** "43%" for the states that have progress to show. */
    fun percent(view: SmartRowView): String? = when (view.kind) {
        SmartRowKind.DOWNLOADING, SmartRowKind.PAUSED -> "${view.percent}%"
        else -> null
    }

    /** What TalkBack says: the state, and while downloading the percent in steps of 10 (as [ModelsText.spoken]). */
    fun spoken(view: SmartRowView): String = when (view.kind) {
        SmartRowKind.DOWNLOADING -> "$DOWNLOADING, ${view.percent / 10 * 10} percent. $OPENS."
        else -> "${label(view)}. $OPENS."
    }

    /** The line under "Downloaded models" while the queue runs: "75 MB of about 175 MB". */
    fun groupLine(view: SmartRowView, locale: Locale): String =
        "${SizeFormat.bytes(view.doneBytes, locale)} of about ${SizeFormat.bytes(view.totalBytes, locale)}"
}
