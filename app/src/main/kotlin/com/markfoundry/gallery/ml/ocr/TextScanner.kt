package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.data.TextIndexStore
import com.markfoundry.gallery.data.TextRecord
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.PhotoDecoder
import com.markfoundry.gallery.ml.ScanLibrary
import com.markfoundry.gallery.ml.ScanPlanner
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Reason
import java.text.NumberFormat
import java.util.Locale

/** Live Text's index constants, in one place (docs/LIVE-TEXT.md). */
object TextIndexTuning {
    /** At most this many characters of one photo's text are kept (a page of dense print is about 3,000). */
    const val MAX_CHARS = 4000

    /** Photos per checkpoint: each group is written to the index before the next starts (the resume point). */
    const val CHECKPOINT = 5

    /** A pass paused this long lets go of the models (the check is made at the start of a pause round, so in practice a little later). */
    const val PAUSE_CLOSE_MS = 45_000L

    /** The first-scan estimate on the Live Text page, in photos a second; both are guesses until a phone has measured its own. */
    const val SCAN_RATE_SLOW = 0.4f
    const val SCAN_RATE_FAST = 1.5f

    /** [text] cut to [MAX_CHARS], at the last line break that leaves most of it. */
    fun cap(text: String): String {
        if (text.length <= MAX_CHARS) return text
        val cut = text.lastIndexOf('\n', MAX_CHARS)
        return if (cut > MAX_CHARS / 2) text.substring(0, cut) else text.substring(0, MAX_CHARS)
    }
}

enum class TextPhase { IDLE, RUNNING, DONE, NOT_ENABLED, NO_ACCESS, MODEL_FAILED }

/** Where the index pass is: [done] of [total] photos have a current entry. [perSecond] is measured in this pass (0 until known). */
data class TextProgress(val phase: TextPhase, val done: Int = 0, val total: Int = 0, val perSecond: Float = 0f, val manual: Boolean = false) {
    val complete: Boolean get() = total > 0 && done >= total
    val fraction: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

    /** Seconds left at the measured speed, or null while unknown. */
    val secondsLeft: Long? get() = if (perSecond > 0f && total > done) ((total - done) / perSecond).toLong() else null

    companion object {
        val IDLE = TextProgress(TextPhase.IDLE)
    }
}

/**
 * LIBRARY_UNREADABLE and STOPPED are retried later from the checkpoint; the rest wait for something to change.
 * VAULT_IMPORT_OPEN: photos are being added to the Vault, nothing was read; the daily pass or the next new-photos pass goes on after it.
 */
enum class TextOutcome { NOT_ENABLED, NO_ACCESS, MODEL_FAILED, DONE, STOPPED, LIBRARY_UNREADABLE, VAULT_IMPORT_OPEN }

/**
 * One indexing pass, resumable (the shape of People's [com.markfoundry.gallery.ml.Scanner]): forget what left the scannable
 * set, then read the photos still to do, newest first, [checkpoint] at a time, each group written before the next starts, so
 * a stopped or killed pass loses at most one group. The recogniser is opened only when there is something to read and closed
 * when the pass ends. [pacing] is asked after every photo but the last and sleeps, pauses or stops the pass as the phone allows
 * (docs/EFFICIENCY.md): a stop saves what the group holds and ends as STOPPED; a pass that waits in the process lets go of the
 * models ([releaseModels]) when it has been paused [pauseCloseMs] or memory is short, and they open again on the next photo; a
 * photo that then cannot be read because the models cannot be opened again (they were closed since the last photo that was read:
 * [modelClosures] grew, or this pass asked for it) ends the pass as STOPPED (tried again next time), not as broken models. Pure: the Android parts come in as functions and interfaces, so it runs on the JVM.
 */
class TextScanner(
    private val enabled: () -> Boolean,
    private val library: ScanLibrary,
    private val decoder: PhotoDecoder,
    private val openRecognizer: () -> TextRecognizer,
    private val store: TextIndexStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val nanos: () -> Long = System::nanoTime,
    private val checkpoint: Int = TextIndexTuning.CHECKPOINT,
    private val pacing: Pacing = Pacing.NONE,
    private val releaseModels: () -> Unit = {},
    private val pauseCloseMs: Long = TextIndexTuning.PAUSE_CLOSE_MS,
    /** How many times the models have been closed so far (by a pause, a memory trim, the idle timer): a photo that fails after it grew had to reopen them. */
    private val modelClosures: () -> Long = { 0L },
) {
    fun run(manual: Boolean = false, shouldStop: () -> Boolean = { false }, onProgress: (TextProgress) -> Unit = {}): TextOutcome {
        if (!enabled()) return end(onProgress, TextPhase.NOT_ENABLED, TextOutcome.NOT_ENABLED)
        if (!library.hasAccess()) return end(onProgress, TextPhase.NO_ACCESS, TextOutcome.NO_ACCESS)
        val view = library.view()
        if (view == null) {
            onProgress(TextProgress(TextPhase.IDLE, manual = manual))
            return TextOutcome.LIBRARY_UNREADABLE
        }
        val plan = ScanPlanner.plan(view, store.markers(), store.missingSince(), now())
        store.forget(plan.toForget)
        store.setMissing(plan.missingSince)
        var done = plan.done
        val total = plan.total
        if (plan.toScan.isEmpty()) {
            onProgress(TextProgress(TextPhase.DONE, done, total, manual = manual))
            return TextOutcome.DONE
        }
        onProgress(TextProgress(TextPhase.RUNNING, done, total, manual = manual))
        val recognizer = try {
            openRecognizer()
        } catch (_: Exception) {
            onProgress(TextProgress(TextPhase.MODEL_FAILED, done, total, manual = manual))
            return TextOutcome.MODEL_FAILED
        }
        var rate = 0f
        // The models were let go (by this pass's pause, a memory trim, a long idle) since the last photo was read: a model error now is a failed reopen.
        var released = false
        var closuresAtRead = modelClosures()
        val groups = plan.toScan.chunked(checkpoint.coerceAtLeast(1))
        try {
            for ((g, group) in groups.withIndex()) {
                val t0 = nanos()
                val paused0 = pacing.pausedMs
                val records = ArrayList<TextRecord>(group.size)
                for ((i, item) in group.withIndex()) {
                    if (shouldStop() || !enabled()) {
                        store.put(records)
                        onProgress(TextProgress(TextPhase.IDLE, done + records.size, total, rate, manual))
                        return TextOutcome.STOPPED
                    }
                    // Counted BEFORE the read: a memory trim that lands during it closes the models once the read in progress ends, and that
                    // close must count as one the next photo has to reopen after (taking the count after the read would hide it).
                    val closuresBefore = modelClosures()
                    when (val read = read(recognizer, item.photoId, item.version, shouldStop)) {
                        is Read.Done -> {
                            records += read.record
                            released = false
                            closuresAtRead = closuresBefore
                        }
                        Read.Cancelled, Read.ModelFailed -> {
                            store.put(records)
                            // Models that opened before and will not open again are tried again next time; only models that never
                            // opened are broken.
                            val broken = read == Read.ModelFailed && !released && modelClosures() == closuresAtRead
                            onProgress(TextProgress(if (broken) TextPhase.MODEL_FAILED else TextPhase.IDLE, done + records.size, total, rate, manual))
                            return if (broken) TextOutcome.MODEL_FAILED else TextOutcome.STOPPED
                        }
                    }
                    // Nothing is left to wait for after the last photo: a deferral there would only end a finished pass as stopped.
                    val last = g == groups.lastIndex && i == group.lastIndex
                    val goOn = last || pacing.between { reason, pausedMs ->
                        if (reason == Reason.LOW_MEMORY || pausedMs >= pauseCloseMs) {
                            releaseModels()
                            released = true
                        }
                    }
                    if (!goOn) {
                        store.put(records)
                        onProgress(TextProgress(TextPhase.IDLE, done + records.size, total, rate, manual))
                        return TextOutcome.STOPPED
                    }
                }
                store.put(records)
                done += group.size
                // Time spent paused in the process is not work: it must not drag the speed (and "time left") down.
                val seconds = (nanos() - t0) / 1e9f - (pacing.pausedMs - paused0) / 1000f
                if (seconds > 0f) {
                    val r = group.size / seconds
                    rate = if (rate == 0f) r else rate * (1 - RATE_WEIGHT) + r * RATE_WEIGHT
                }
                onProgress(TextProgress(TextPhase.RUNNING, done, total, rate, manual))
            }
        } finally {
            recognizer.close()
        }
        onProgress(TextProgress(TextPhase.DONE, done, total, rate, manual))
        return TextOutcome.DONE
    }

    private sealed interface Read {
        class Done(val record: TextRecord) : Read
        data object Cancelled : Read
        data object ModelFailed : Read
    }

    /** One photo's record. A photo that cannot be decoded or read is a failed record; a cancelled read or a broken model ends the pass. */
    private fun read(recognizer: TextRecognizer, id: Long, version: Long, shouldStop: () -> Boolean): Read {
        val failed = Read.Done(TextRecord(id, version, "", 0, failed = true))
        val image = try {
            decoder.decode(id)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } ?: return failed
        val result = try {
            recognizer.recognize(image, shouldStop) ?: return Read.Cancelled
        } catch (_: ModelLoadException) {
            return Read.ModelFailed
        } catch (_: Exception) {
            return failed
        } catch (_: OutOfMemoryError) {
            return failed
        } finally {
            // The decoder's pixel arrays are reused (a 1600 px photo is 7.7 MB): give this one back, whatever happened.
            decoder.recycle(image)
        }
        if (result.isEmpty) return Read.Done(TextRecord(id, version, "", 0))
        val raw = TextIndexTuning.cap(result.text)
        return Read.Done(TextRecord(id, version, raw, raw.count { it == '\n' } + 1))
    }

    private fun end(onProgress: (TextProgress) -> Unit, phase: TextPhase, outcome: TextOutcome): TextOutcome {
        onProgress(TextProgress(phase))
        return outcome
    }

    private companion object {
        /** How much each new group moves the measured speed. */
        const val RATE_WEIGHT = 0.3f
    }
}

/** The indexing notification and progress lines. Counts only, never a photo or its text. */
object TextNotices {
    const val CHANNEL_ID = "live_text_index"
    const val CHANNEL_NAME = "Live Text indexing"
    const val CHANNEL_DESCRIPTION = "Progress of Live Text indexing you started. Shown only while it runs."
    const val NOTIFICATION_ID = 4110
    const val TITLE = "Indexing text in photos"

    private fun nf(locale: Locale) = NumberFormat.getIntegerInstance(locale)

    /** "Indexed 1,240 of 6,252". */
    fun counted(p: TextProgress, locale: Locale = Locale.getDefault()): String =
        "Indexed ${nf(locale).format(p.done.coerceIn(0, p.total))} of ${nf(locale).format(p.total)}"

    /** "About 12 minutes left", "Less than a minute left", or null while the speed is unknown. */
    fun timeLeft(p: TextProgress): String? {
        val s = p.secondsLeft ?: return null
        val min = (s + 59) / 60
        return when {
            s < 60 -> "Less than a minute left"
            min < 90 -> "About $min minutes left"
            else -> "About ${(min + 30) / 60} hours left"
        }
    }

    fun notice(p: TextProgress, locale: Locale = Locale.getDefault()): com.markfoundry.gallery.ml.ScanNotice {
        if (p.total <= 0) return com.markfoundry.gallery.ml.ScanNotice(TITLE, "Getting ready", 0, 0)
        val text = listOfNotNull(counted(p, locale), timeLeft(p)).joinToString(". ")
        return com.markfoundry.gallery.ml.ScanNotice(TITLE, text, p.done.coerceIn(0, p.total), p.total)
    }
}
