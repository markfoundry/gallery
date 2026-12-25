package com.markfoundry.gallery.ml

import com.markfoundry.gallery.perf.LazySession
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Reason

/** The photos a scan may look at. Android: [MediaStoreScanLibrary]. */
interface ScanLibrary {
    fun hasAccess(): Boolean

    /** What can be seen and scanned now ([ScanRules.view]); null when the library could not be read (never an empty view). */
    fun view(): LibraryView?
}

/** Decodes one photo, orientation applied, at analysis size. Null when it cannot be read. */
fun interface PhotoDecoder {
    fun decode(photoId: Long): ArgbImage?

    /** [image] is no longer needed: a decoder that reuses its pixel arrays takes it back. Never call it twice for one image. */
    fun recycle(image: ArgbImage) {}
}

/** LIBRARY_UNREADABLE: MediaStore gave no answer; nothing was forgotten or scanned, try again later. */
enum class ScanOutcome { NOT_ENABLED, NO_ACCESS, MODEL_MISSING, MODEL_FAILED, DONE, STOPPED, WIPED, LIBRARY_UNREADABLE }

/**
 * One scan pass, resumable: forget photos that left the scannable set, then scan new and changed photos in
 * batches of [batchSize]. Each batch is one transaction with its markers (the checkpoint), so a stopped or
 * killed worker loses at most the photos of the batch in progress. [pacing] is asked after every photo and sleeps,
 * pauses or stops the pass as the phone allows (docs/EFFICIENCY.md); the two models are closed when it has been
 * paused for [idleCloseMs] or for lack of memory (never within [minOpenMs] of opening), and opened again when it goes
 * on; models that cannot be opened again stop the pass (STOPPED, tried again next time) and only models that never
 * opened are MODEL_FAILED. When a pass first pauses, the photos analysed in the batch so far are saved, so a pause the
 * system ends with a kill loses nothing. Pure: Android parts come in
 * through the interfaces, so all of it runs on the JVM against fakes.
 */
class Scanner(
    private val enabled: () -> Boolean,
    private val library: ScanLibrary,
    private val decoder: PhotoDecoder,
    private val models: ModelProvider,
    private val engine: PeopleEngine,
    private val batchSize: Int = ScanPolicy.BATCH_SIZE,
    private val mergeEvery: Int = ScanPolicy.MERGE_EVERY_BATCHES,
    private val pacing: Pacing = Pacing.NONE,
    private val idleCloseMs: Long = ScanPolicy.MODEL_IDLE_MS,
    private val minOpenMs: Long = ScanPolicy.MODEL_MIN_OPEN_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun run(manual: Boolean = false, shouldStop: () -> Boolean = { false }, onProgress: (ScanProgress) -> Unit = {}): ScanOutcome {
        fun report(p: ScanProgress) {
            engine.publish(p)
            onProgress(p)
        }

        // Consent first: before this, nothing touches the library, the models or the face store.
        if (!enabled()) {
            report(ScanProgress(ScanPhase.NOT_ENABLED))
            return ScanOutcome.NOT_ENABLED
        }
        if (!library.hasAccess()) {
            report(ScanProgress(ScanPhase.NO_ACCESS))
            return ScanOutcome.NO_ACCESS
        }
        when (models.status()) {
            ModelStatus.MISSING -> {
                report(ScanProgress(ScanPhase.MODEL_MISSING))
                return ScanOutcome.MODEL_MISSING
            }
            ModelStatus.BROKEN -> {
                report(ScanProgress(ScanPhase.MODEL_FAILED))
                return ScanOutcome.MODEL_FAILED
            }
            ModelStatus.READY -> Unit
        }
        val epoch = engine.epoch
        if (!engine.ensureModel(epoch, models.fingerprint())) return wiped(::report)
        val view = library.view()
        if (view == null) {
            report(ScanProgress(ScanPhase.IDLE, manual = manual))
            return ScanOutcome.LIBRARY_UNREADABLE
        }
        val plan = engine.reconcile(epoch, view) ?: return wiped(::report)
        var done = plan.done
        if (plan.toScan.isEmpty()) {
            if (plan.toForget.isNotEmpty()) engine.mergePass(epoch)
            report(ScanProgress(ScanPhase.DONE, done, plan.total, manual))
            return ScanOutcome.DONE
        }
        report(ScanProgress(ScanPhase.RUNNING, done, plan.total, manual))
        // Both models open now (a bad file shows at once) and again after a long pause; see [idleCloseMs].
        var openedOnce = false
        var reopenFailed = false
        val session = LazySession(idleCloseMs, now, minOpenMs) {
            try {
                models.open()
            } catch (e: Exception) {
                if (openedOnce) reopenFailed = true
                throw e as? ModelLoadException ?: ModelLoadException("Scanner: the models could not be opened: ${e.message}", e)
            }
        }
        try {
            session.use { }
            openedOnce = true
        } catch (_: Exception) {
            report(ScanProgress(ScanPhase.MODEL_FAILED, done, plan.total, manual))
            return ScanOutcome.MODEL_FAILED
        }
        try {
            var batches = 0
            for (batch in plan.toScan.chunked(batchSize)) {
                val results = ArrayList<PhotoOutcome>(batch.size)
                var stopped = false
                var failed = false
                var gone = false
                for (item in batch) {
                    if (shouldStop() || !enabled()) {
                        stopped = true
                        break
                    }
                    try {
                        results += session.use { analyze(it, item) }
                    } catch (_: ModelLoadException) {
                        failed = true
                        break
                    }
                    val goOn = pacing.between { reason, pausedMs ->
                        // First round of a pause: what the batch holds is saved now, not when the wait is over.
                        if (pausedMs == 0L && results.isNotEmpty()) {
                            if (engine.applyBatch(epoch, results)) {
                                done += results.size
                                results.clear()
                            } else {
                                gone = true
                            }
                        }
                        if (reason == Reason.LOW_MEMORY || pausedMs >= idleCloseMs) session.closeIfIdle(0)
                    }
                    if (gone) return wiped(::report)
                    if (!goOn) {
                        stopped = true
                        break
                    }
                }
                if (results.isNotEmpty() && !engine.applyBatch(epoch, results)) return wiped(::report)
                done += results.size
                batches++
                when {
                    !enabled() -> return wiped(::report)
                    failed && !reopenFailed -> {
                        report(ScanProgress(ScanPhase.MODEL_FAILED, done, plan.total, manual))
                        return ScanOutcome.MODEL_FAILED
                    }
                    stopped || failed -> {
                        report(ScanProgress(ScanPhase.IDLE, done, plan.total, manual))
                        return ScanOutcome.STOPPED
                    }
                }
                report(ScanProgress(ScanPhase.RUNNING, done, plan.total, manual))
                if (batches % mergeEvery == 0) engine.mergePass(epoch)
            }
            engine.mergePass(epoch)
        } finally {
            session.closeNow()
        }
        report(ScanProgress(ScanPhase.DONE, done, plan.total, manual))
        return ScanOutcome.DONE
    }

    private fun analyze(pipeline: FacePipeline, item: ScanItem): PhotoOutcome {
        val image = try {
            decoder.decode(item.photoId)
        } catch (_: Exception) {
            null
        } ?: return PhotoOutcome(item, null)
        try {
            return PhotoOutcome(item, pipeline.analyze(image).faces)
        } finally {
            decoder.recycle(image)
        }
    }

    private fun wiped(report: (ScanProgress) -> Unit): ScanOutcome {
        report(ScanProgress(ScanPhase.NOT_ENABLED))
        return ScanOutcome.WIPED
    }
}
