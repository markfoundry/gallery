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
 */
class ScanStatusHub(saved: SavedPause?, private val persist: (SavedPause?) -> Unit, private val clock: () -> Long) {
    private val _conditions = MutableStateFlow<Map<String, ScanCondition>>(emptyMap())
    val conditions: StateFlow<Map<String, ScanCondition>> = _conditions.asStateFlow()

    private var pause: SavedPause? = saved
    private val startedWith = saved

    @Synchronized
    fun report(job: String, c: ScanCondition, backoffMs: Long = 0) {
        val old = _conditions.value[job]
        if (c != old) _conditions.value = _conditions.value + (job to c)
        when (c) {
            is ScanCondition.Paused -> {
                val current = pause
                val since = if (current != null && current.reason == c.reason && clock() - current.sinceMs < RECENT_MS && old is ScanCondition.Paused) current.sinceMs else clock()
                val next = SavedPause(c.reason, since, backoffMs)
                if (next != current) {
                    pause = next
                    persist(next)
                }
            }
            ScanCondition.Running, ScanCondition.Idle -> if (old is ScanCondition.Paused) clearPause()
            else -> Unit
        }
    }

    @Synchronized
    fun clear(job: String) {
        val old = _conditions.value[job]
        if (old != null) _conditions.value = _conditions.value - job
        if (old is ScanCondition.Paused) clearPause()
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
