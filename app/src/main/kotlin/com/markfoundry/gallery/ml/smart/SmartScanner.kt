package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.perf.LazySession
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Reason
import java.io.IOException
import java.text.NumberFormat
import java.util.Locale

enum class SmartPhase { IDLE, RUNNING, DONE, NOT_ENABLED, NO_ACCESS, MODEL_MISSING, MODEL_FAILED, INDEX_NEWER }

/**
 * Where indexing is: [done] of [total] photos have a vector (or are marked unreadable). [perSecond]: photos per second
 * measured in this pass (0 until known). [manual]: started from "Scan now".
 */
data class SmartProgress(val phase: SmartPhase, val done: Int = 0, val total: Int = 0, val perSecond: Float = 0f, val manual: Boolean = false) {
    val complete: Boolean get() = total > 0 && done >= total
    val fraction: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

    /** Seconds left at the measured speed, or null while unknown. */
    val secondsLeft: Long? get() = if (perSecond > 0f && total > done) ((total - done) / perSecond).toLong() else null

    companion object {
        val IDLE = SmartProgress(SmartPhase.IDLE)
    }
}

/** LIBRARY_UNREADABLE and STOPPED are retried later from the checkpoint; the rest wait for something to change. */
enum class SmartOutcome { NOT_ENABLED, NO_ACCESS, MODEL_MISSING, MODEL_FAILED, INDEX_NEWER, DONE, STOPPED, LIBRARY_UNREADABLE }

/** A photo's thumbnail at about the CLIP size, or null when it cannot be read (corrupt, unsupported, gone). */
fun interface ThumbSource {
    fun load(item: MediaItem): ArgbImage?

    /** [image] is no longer needed: a source that reuses its pixel arrays takes it back. Never call it twice for one image. */
    fun recycle(image: ArgbImage) {}
}

/**
 * One indexing pass, resumable: apply the plan's renames, marks and removals, then embed the photos still to do,
 * newest first, [checkpoint] at a time; each group is appended and fsynced before the next, so a stopped or killed pass
 * loses at most one group. The image model is opened only when there is something to embed and closed when the pass
 * ends, or earlier when the pass has been paused for [idleCloseMs] or for lack of memory (never within [minOpenMs] of
 * opening; it is opened again when the pass goes on): its memory goes back. A model that cannot be opened again after
 * such a close stops the pass (STOPPED: the next pass goes on from the checkpoint); only a model that never opened is
 * MODEL_FAILED. [pacing] is asked after every photo and sleeps, pauses or stops the pass as the
 * phone allows (docs/EFFICIENCY.md); it never changes a vector. Pure: the Android parts come in as functions and
 * interfaces, so it runs on the JVM.
 */
class SmartScanner(
    private val enabled: () -> Boolean,
    private val hasAccess: () -> Boolean,
    private val modelsReady: () -> Boolean,
    private val store: () -> EmbeddingStore?,
    private val library: () -> SmartLibrary?,
    private val thumbs: ThumbSource,
    private val openModel: () -> ImageModel,
    private val now: () -> Long = System::currentTimeMillis,
    private val nanos: () -> Long = System::nanoTime,
    private val checkpoint: Int = SmartTuning.BATCH,
    private val modelBatch: Int = SmartTuning.MODEL_BATCH,
    private val pacing: Pacing = Pacing.NONE,
    private val idleCloseMs: Long = SmartTuning.MODEL_IDLE_MS,
    private val minOpenMs: Long = SmartTuning.MODEL_MIN_OPEN_MS,
) {
    fun run(manual: Boolean = false, shouldStop: () -> Boolean = { false }, onProgress: (SmartProgress) -> Unit = {}): SmartOutcome {
        if (!enabled()) return end(onProgress, SmartPhase.NOT_ENABLED, SmartOutcome.NOT_ENABLED)
        if (!hasAccess()) return end(onProgress, SmartPhase.NO_ACCESS, SmartOutcome.NO_ACCESS)
        if (!modelsReady()) return end(onProgress, SmartPhase.MODEL_MISSING, SmartOutcome.MODEL_MISSING)
        val index = store() ?: return end(onProgress, SmartPhase.INDEX_NEWER, SmartOutcome.INDEX_NEWER)
        val lib = library()
        if (lib == null) {
            onProgress(SmartProgress(SmartPhase.IDLE, manual = manual))
            return SmartOutcome.LIBRARY_UNREADABLE
        }
        val plan = SmartPlanner.plan(lib, index.meta(), now())
        try {
            index.rekey(plan.rekey)
            index.setMissing(plan.missing)
            index.forget(plan.forget)
        } catch (_: IOException) {
            return SmartOutcome.STOPPED
        }
        var done = plan.done
        if (plan.toEmbed.isEmpty()) {
            compact(index)
            onProgress(SmartProgress(SmartPhase.DONE, done, plan.total, manual = manual))
            return SmartOutcome.DONE
        }
        onProgress(SmartProgress(SmartPhase.RUNNING, done, plan.total, manual = manual))
        var openedOnce = false
        var reopenFailed = false
        val session = LazySession(idleCloseMs, now, minOpenMs) {
            try {
                ImageEncoder(openModel(), modelBatch)
            } catch (e: Exception) {
                if (openedOnce) reopenFailed = true
                throw e
            }
        }
        try {
            session.use { }
            openedOnce = true
        } catch (_: Exception) {
            onProgress(SmartProgress(SmartPhase.MODEL_FAILED, done, plan.total, manual = manual))
            return SmartOutcome.MODEL_FAILED
        }
        var rate = 0f
        try {
            for (group in plan.toEmbed.chunked(checkpoint.coerceAtLeast(1))) {
                if (shouldStop() || !enabled()) {
                    onProgress(SmartProgress(SmartPhase.IDLE, done, plan.total, rate, manual))
                    return SmartOutcome.STOPPED
                }
                val t0 = nanos()
                val paused0 = pacing.pausedMs
                val good = ArrayList<Pair<PhotoKey, FloatArray>>(group.size)
                val unreadable = ArrayList<PhotoKey>()
                var processed = 0
                var halted = false
                var failed = false
                // One model run (modelBatch photos) at a time: the photos are loaded, embedded, and the pass then waits
                // as long as the phone says before the next, so the CPU average stays under the budget.
                for (chunk in group.chunked(modelBatch.coerceAtLeast(1))) {
                    val read = ArrayList<Pair<MediaItem, ArgbImage>>(chunk.size)
                    for (item in chunk) {
                        val img = try {
                            thumbs.load(item)
                        } catch (_: Exception) {
                            null
                        } catch (_: OutOfMemoryError) {
                            null
                        }
                        if (img == null) unreadable += SmartPlanner.key(item) else read += item to img
                    }
                    val vectors = try {
                        if (read.isEmpty()) emptyList() else session.use { it.encode(read.map { r -> r.second }) }
                    } catch (_: Exception) {
                        failed = true
                        emptyList()
                    } finally {
                        read.forEach { (_, img) -> thumbs.recycle(img) }
                    }
                    if (failed || reopenFailed) break
                    read.forEachIndexed { i, (item, _) ->
                        val v = vectors[i]
                        if (v == null) unreadable += SmartPlanner.key(item) else good += SmartPlanner.key(item) to v
                    }
                    processed += chunk.size
                    if (!pacing.between { reason, pausedMs -> if (reason == Reason.LOW_MEMORY || pausedMs >= idleCloseMs) session.closeIfIdle(0) }) {
                        halted = true
                        break
                    }
                }
                try {
                    index.put(good)
                    index.markUnreadable(unreadable, now())
                } catch (_: IOException) {
                    return SmartOutcome.STOPPED
                }
                done += processed
                // Time spent paused is not time spent working: it must not make the speed (and "time left") look slow.
                val seconds = (nanos() - t0) / 1e9f - (pacing.pausedMs - paused0) / 1000f
                if (seconds > 0f && processed > 0) {
                    val r = processed / seconds
                    rate = if (rate == 0f) r else rate * (1 - RATE_WEIGHT) + r * RATE_WEIGHT
                }
                if (failed && !reopenFailed) {
                    onProgress(SmartProgress(SmartPhase.MODEL_FAILED, done, plan.total, rate, manual))
                    return SmartOutcome.MODEL_FAILED
                }
                if (halted || reopenFailed) {
                    onProgress(SmartProgress(SmartPhase.IDLE, done, plan.total, rate, manual))
                    return SmartOutcome.STOPPED
                }
                onProgress(SmartProgress(SmartPhase.RUNNING, done, plan.total, rate, manual))
            }
        } finally {
            session.closeNow()
        }
        compact(index)
        onProgress(SmartProgress(SmartPhase.DONE, done, plan.total, rate, manual))
        return SmartOutcome.DONE
    }

    private fun compact(index: EmbeddingStore) {
        try {
            index.compactIfWorthIt()
        } catch (_: IOException) {
            // The appended file stays valid; compaction is tried again at the end of the next pass.
        }
    }

    private fun end(onProgress: (SmartProgress) -> Unit, phase: SmartPhase, outcome: SmartOutcome): SmartOutcome {
        onProgress(SmartProgress(phase))
        return outcome
    }

    private companion object {
        /** How much each new group moves the measured speed. */
        const val RATE_WEIGHT = 0.3f
    }
}

/** The copy of the indexing notification and progress lines. Counts only, never a photo. */
object SmartNotices {
    const val CHANNEL_ID = "smart_search_index"
    const val CHANNEL_NAME = "Smart search indexing"
    const val CHANNEL_DESCRIPTION = "Progress of Smart search indexing you started. Shown only while it runs."
    const val NOTIFICATION_ID = 4108
    const val TITLE = "Indexing photos for Smart search"

    private fun nf(locale: Locale) = NumberFormat.getIntegerInstance(locale)

    /** "Indexed 1,240 of 6,252". */
    fun counted(p: SmartProgress, locale: Locale = Locale.getDefault()): String =
        "Indexed ${nf(locale).format(p.done.coerceIn(0, p.total))} of ${nf(locale).format(p.total)}"

    /** "About 12 minutes left", "Less than a minute left", or null while the speed is unknown. */
    fun timeLeft(p: SmartProgress): String? {
        val s = p.secondsLeft ?: return null
        val min = (s + 59) / 60
        return when {
            s < 60 -> "Less than a minute left"
            min < 90 -> "About $min minutes left"
            else -> "About ${(min + 30) / 60} hours left"
        }
    }

    fun notice(p: SmartProgress, locale: Locale = Locale.getDefault()): com.markfoundry.gallery.ml.ScanNotice {
        if (p.total <= 0) return com.markfoundry.gallery.ml.ScanNotice(TITLE, "Getting ready", 0, 0)
        val text = listOfNotNull(counted(p, locale), timeLeft(p)).joinToString(". ")
        return com.markfoundry.gallery.ml.ScanNotice(TITLE, text, p.done.coerceIn(0, p.total), p.total)
    }

    /**
     * How long a first scan of [photos] takes at [slow] to [fast] photos a second, as "about 10 to 25 minutes" (the
     * Smart search page uses the speed measured on the emulator as an honest range until this phone has measured its own).
     */
    fun estimate(photos: Int, slow: Float, fast: Float): String {
        fun minutes(rate: Float) = maxOf(1, ((photos / rate) / 60f + 0.5f).toInt())
        val a = minutes(fast)
        val b = minutes(slow)
        return when {
            photos <= 0 -> "no time"
            b <= 1 -> "about a minute"
            a == b -> "about $a minutes"
            b >= 120 && a >= 60 -> "about ${(a + 30) / 60} to ${(b + 30) / 60} hours"
            b >= 120 -> "about $a minutes to ${(b + 30) / 60} hours"
            else -> "about $a to $b minutes"
        }
    }
}
