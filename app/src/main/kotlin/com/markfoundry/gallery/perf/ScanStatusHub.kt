package com.markfoundry.gallery.perf

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** The pause a scan was in, for the next run to continue its backoff after a restart. */
data class SavedPause(val reason: Reason, val sinceMs: Long, val backoffMs: Long)

/** The one small file ([SavedPause] or nothing) in `no_backup/perf/`. A file this version cannot read counts as nothing. */
object ScanStateCodec {
    private const val VERSION = 1

    fun encode(p: SavedPause?): String {
        val o = JSONObject().put("version", VERSION)
        if (p != null) o.put("reason", p.reason.name).put("since", p.sinceMs).put("backoff", p.backoffMs)
        return o.toString()
    }

    fun decode(text: String?): SavedPause? {
        if (text == null) return null
        return try {
            val o = JSONObject(text)
            if (o.optInt("version", 0) != VERSION || !o.has("reason")) return null
            val reason = Reason.entries.firstOrNull { it.name == o.getString("reason") } ?: return null
            SavedPause(reason, o.getLong("since"), o.getLong("backoff"))
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * What every heavy scan is doing right now, by name, for the line under its Settings entry ("Paused: phone is warm",
 * "Waiting: Smart search is scanning"). Pure: [persist] saves the pause (the Android side writes a file) and [clock] is
 * wall time in ms.
 *
 * - The saved pause is read through [loadSaved] only when a scan needs it (to continue a backoff, or to clear it), never
 *   while a screen merely shows the lines: the first reader of the hub is on the main thread.
 * - The file holds a pause only while a scan is paused: any report that is not "paused", from any scan, removes it.
 * - A name can be used by two runs at once (an automatic pass making way for "Scan now"). A run takes the line with
 *   [take] and is its owner; reports and clears from a run that is no longer the owner are ignored, so a finishing
 *   automatic pass never wipes the line of the "Scan now" that replaced it.
 */
class ScanStatusHub(private val loadSaved: () -> SavedPause?, private val persist: (SavedPause?) -> Unit, private val clock: () -> Long) {
    constructor(saved: SavedPause?, persist: (SavedPause?) -> Unit, clock: () -> Long) : this({ saved }, persist, clock)

    private val _conditions = MutableStateFlow<Map<String, ScanCondition>>(emptyMap())
    val conditions: StateFlow<Map<String, ScanCondition>> = _conditions.asStateFlow()
    private val owners = HashMap<String, Any?>()

    private val startedWith: SavedPause? by lazy(loadSaved)
    private var pauseLoaded = false
    private var pauseValue: SavedPause? = null
    private var pause: SavedPause?
        get() {
            if (!pauseLoaded) {
                pauseValue = startedWith
                pauseLoaded = true
            }
            return pauseValue
        }
        set(v) {
            pauseValue = v
            pauseLoaded = true
        }

    /** Becomes the owner of [job]'s line with [c] (a run that starts, or queues). */
    @Synchronized
    fun take(job: String, owner: Any?, c: ScanCondition, backoffMs: Long = 0) {
        owners[job] = owner
        apply(job, c, backoffMs)
    }

    /** [c] for [job]. Ignored when [owner] is given and is not the line's owner (a run that was replaced). */
    @Synchronized
    fun report(job: String, c: ScanCondition, backoffMs: Long = 0, owner: Any? = null) {
        if (owner != null && job in owners && owners[job] !== owner) return
        apply(job, c, backoffMs)
    }

    @Synchronized
    fun clear(job: String, owner: Any? = null) {
        if (owner != null && job in owners && owners[job] !== owner) return
        owners.remove(job)
        val old = _conditions.value[job]
        if (old != null) _conditions.value = _conditions.value - job
        if (old is ScanCondition.Paused) clearPause()
    }

    /** Removes [job]'s line only while it still is [c] (a line that has been replaced since is someone else's). */
    @Synchronized
    fun clearIf(job: String, c: ScanCondition) {
        if (_conditions.value[job] == c) clear(job)
    }

    private fun apply(job: String, c: ScanCondition, backoffMs: Long) {
        val old = _conditions.value[job]
        if (c != old) _conditions.value = _conditions.value + (job to c)
        if (c is ScanCondition.Paused) {
            val current = pause
            val since = if (current != null && current.reason == c.reason && clock() - current.sinceMs < RECENT_MS && old is ScanCondition.Paused) current.sinceMs else clock()
            val next = SavedPause(c.reason, since, backoffMs)
            if (next != current) {
                pause = next
                persist(next)
            }
        } else {
            clearPause()
        }
    }

    /**
     * Shows [c] for [job] when it has no line at all: a card opened after the app's process died (the lines live in memory) while the
     * work is still queued. Only the line: no owner, and nothing is saved (the pause file is the next run's backoff, not a line). True when shown.
     */
    @Synchronized
    fun showIfAbsent(job: String, c: ScanCondition): Boolean {
        if (job in _conditions.value) return false
        _conditions.value = _conditions.value + (job to c)
        return true
    }

    fun line(job: String): String? = _conditions.value[job]?.let(ScanStatusText::line)

    /** Where a new run's backoff should start: a pause saved by an earlier run in the last ten minutes, else null. */
    fun resumeBackoffMs(): Long? = startedWith?.takeIf { clock() - it.sinceMs <= RECENT_MS }?.backoffMs

    private fun clearPause() {
        if (pause != null) {
            pause = null
            persist(null)
        }
    }

    companion object {
        const val RECENT_MS = 10 * 60_000L
    }
}
