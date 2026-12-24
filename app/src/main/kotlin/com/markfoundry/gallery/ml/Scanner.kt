package com.markfoundry.gallery.ml

/** The photos a scan may look at. Android: [MediaStoreScanLibrary]. */
interface ScanLibrary {
    fun hasAccess(): Boolean

    /** What can be seen and scanned now ([ScanRules.view]); null when the library could not be read (never an empty view). */
    fun view(): LibraryView?
}

/** Decodes one photo, orientation applied, at analysis size. Null when it cannot be read. */
fun interface PhotoDecoder {
    fun decode(photoId: Long): ArgbImage?
}

/** LIBRARY_UNREADABLE: MediaStore gave no answer; nothing was forgotten or scanned, try again later. */
enum class ScanOutcome { NOT_ENABLED, NO_ACCESS, MODEL_MISSING, MODEL_FAILED, DONE, STOPPED, WIPED, LIBRARY_UNREADABLE }

/**
 * One scan pass, resumable: forget photos that left the scannable set, then scan new and changed photos in
 * batches of [batchSize]. Each batch is one transaction with its markers (the checkpoint), so a stopped or
 * killed worker loses at most the photos of the batch in progress. Pure: Android parts come in through the
 * interfaces, so all of it runs on the JVM against fakes.
 */
class Scanner(
    private val enabled: () -> Boolean,
    private val library: ScanLibrary,
    private val decoder: PhotoDecoder,
    private val models: ModelProvider,
    private val engine: PeopleEngine,
    private val batchSize: Int = ScanPolicy.BATCH_SIZE,
    private val mergeEvery: Int = ScanPolicy.MERGE_EVERY_BATCHES,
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
        val pipeline = try {
            models.open()
        } catch (_: Exception) {
            report(ScanProgress(ScanPhase.MODEL_FAILED, done, plan.total, manual))
            return ScanOutcome.MODEL_FAILED
        }
        pipeline.use {
            var batches = 0
            for (batch in plan.toScan.chunked(batchSize)) {
                val results = ArrayList<PhotoOutcome>(batch.size)
                var stopped = false
                var failed = false
                for (item in batch) {
                    if (shouldStop() || !enabled()) {
                        stopped = true
                        break
                    }
                    try {
                        results += analyze(pipeline, item)
                    } catch (_: ModelLoadException) {
                        failed = true
                        break
                    }
                }
                if (results.isNotEmpty() && !engine.applyBatch(epoch, results)) return wiped(::report)
                done += results.size
                batches++
                when {
                    !enabled() -> return wiped(::report)
                    failed -> {
                        report(ScanProgress(ScanPhase.MODEL_FAILED, done, plan.total, manual))
                        return ScanOutcome.MODEL_FAILED
                    }
                    stopped -> {
                        report(ScanProgress(ScanPhase.IDLE, done, plan.total, manual))
                        return ScanOutcome.STOPPED
                    }
                }
                report(ScanProgress(ScanPhase.RUNNING, done, plan.total, manual))
                if (batches % mergeEvery == 0) engine.mergePass(epoch)
            }
            engine.mergePass(epoch)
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
        return PhotoOutcome(item, pipeline.analyze(image).faces)
    }

    private fun wiped(report: (ScanProgress) -> Unit): ScanOutcome {
        report(ScanProgress(ScanPhase.NOT_ENABLED))
        return ScanOutcome.WIPED
    }
}
