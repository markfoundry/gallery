package com.markfoundry.gallery.ui.models

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelUi
import java.util.Locale

/** What the status row at the top of the Photos grid says about the smart features' download (design onboarding-v2, 5.2). */
enum class SmartRowKind { WAITING, DOWNLOADING, PAUSED, READY, FAILED }

/** One catalogue model as the row sees it: its size and where its download stands. */
data class SmartPart(val id: String, val total: Long, val ui: ModelUi) {
    constructor(model: CatalogModel, ui: ModelUi) : this(model.id, model.totalBytes, ui)
}

/**
 * The row's content. [percent] and the byte counts count the models of this download only (a model that was already on the
 * phone when it began is left out). [onMobile]: a waiting download waits for any connection, not for Wi-Fi (the person
 * allowed mobile data).
 */
data class SmartRowView(
    val kind: SmartRowKind,
    val percent: Int,
    val doneBytes: Long,
    val totalBytes: Long,
    val onMobile: Boolean = false,
) {
    /** Same words on screen: only the progress moved. */
    fun sameKind(other: SmartRowView?): Boolean = other != null && kind == other.kind && onMobile == other.onMobile
}

/** The pure part of the aggregate: from the models to what the row would say, with nothing remembered. */
object SmartRows {
    private fun ModelUi.queued() = this is ModelUi.Waiting || this is ModelUi.Retrying
    private fun ModelUi.active() = queued() || this is ModelUi.Downloading

    /**
     * The row for [parts] now, or null when there is nothing to say. [baseline]: models that were already on the phone when
     * this download began, left out of the sums so the percent starts at 0. [batteryLow]: the phone says its battery is low
     * (what WorkManager's battery constraint waits for); a queued download is then "paused", not "waiting for Wi-Fi".
     *
     * Failed only shows when nothing else is still running, so the progress of the others is never hidden by it. All ready
     * is [SmartRowKind.READY]; whether to show it (only after a download was seen running) is the tracker's call.
     */
    fun of(parts: List<SmartPart>, batteryLow: Boolean, baseline: Set<String> = emptySet()): SmartRowView? {
        val counted = parts.filter { it.id !in baseline }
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
        fun view(kind: SmartRowKind, onMobile: Boolean = false) = SmartRowView(kind, percent, done, total, onMobile)
        val active = counted.filter { it.ui.active() }
        return when {
            active.any { it.ui is ModelUi.Downloading } -> view(SmartRowKind.DOWNLOADING)
            active.isNotEmpty() && batteryLow -> view(SmartRowKind.PAUSED)
            // The connection dropped and the worker tries again by itself: the row keeps saying it is getting them.
            active.any { it.ui is ModelUi.Retrying } -> view(SmartRowKind.DOWNLOADING)
            active.isNotEmpty() -> view(SmartRowKind.WAITING, onMobile = active.all { (it.ui as? ModelUi.Waiting)?.onMobile == true })
            counted.any { it.ui is ModelUi.Failed } -> view(SmartRowKind.FAILED)
            counted.all { it.ui == ModelUi.Ready } -> view(SmartRowKind.READY)
            else -> null
        }
    }

    /** The models "Try again" queues again: only the ones that failed, the finished ones stay as they are. */
    fun toRetry(parts: List<SmartPart>): List<String> = parts.filter { it.ui is ModelUi.Failed }.map { it.id }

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
 * "ready"). Closing it hides it until the state changes (waiting, downloading, paused, ready, failed), not for every percent;
 * it is not kept across launches, so it comes back on the next launch while a download is unfinished.
 */
class SmartRowTracker {
    private var baseline: Set<String>? = null
    private var passed: SmartRowView? = null
    private var passedAtMs = Long.MIN_VALUE
    private var closedIn: SmartRowKind? = null

    /** What the row shows now, or null: nothing to say, or the person closed it in this state. */
    val visible: SmartRowView? get() = passed?.takeIf { it.kind != closedIn }

    /** What the download is doing, closed or not (the Settings line under "Downloaded models" reads this). */
    val current: SmartRowView? get() = passed

    /** The latest look at the models ([nowMs]: any steady clock). Returns [visible]. */
    fun onSnapshot(parts: List<SmartPart>, batteryLow: Boolean, nowMs: Long): SmartRowView? {
        if (baseline == null && SmartRows.running(parts)) baseline = parts.filter { it.ui == ModelUi.Ready }.map { it.id }.toSet()
        val seenRunning = baseline != null
        val view = if (seenRunning) SmartRows.of(parts, batteryLow, baseline.orEmpty()) else null
        val before = passed
        when {
            view == null -> {
                passed = null
                if (before != null) closedIn = null
            }
            before == null || !view.sameKind(before) -> pass(view, nowMs)
            view.percent != before.percent && nowMs - passedAtMs >= MIN_PROGRESS_INTERVAL_MS -> pass(view, nowMs)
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
        if (passed?.kind != SmartRowKind.READY) return
        passed = null
        closedIn = null
        baseline = null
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
    const val PAUSED = "Paused while the battery is low"
    const val READY = "Smart features are ready"
    const val FAILED = "Could not get smart features"
    const val RETRY = ModelsText.RETRY
    const val HIDE = "Hide"

    /** Read out once for the row's click: it opens Settings > Privacy > Downloaded models. */
    const val OPENS = "Opens Downloaded models"

    fun label(view: SmartRowView): String = when (view.kind) {
        SmartRowKind.WAITING -> if (view.onMobile) WAITING_NETWORK else WAITING_WIFI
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
