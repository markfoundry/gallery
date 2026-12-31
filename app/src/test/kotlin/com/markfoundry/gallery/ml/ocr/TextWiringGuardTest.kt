package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The glue between the pure Live Text wiring and Android has no unit test of its own: `LiveTextRuntime`, `LiveTextScanWorker`,
 * `LiveTextScheduler` and `OcrService` need a Context. Twelve removals of such lines once kept every other test green, so each
 * line that the efficiency wiring depends on is pinned here by the text of the source (like `WorkBackoffGuardTest`): remove or
 * rename one and the test that names it fails. When a line is changed on purpose, change it here too.
 */
class TextWiringGuardTest {
    private val root = SourceScan.main

    /** The file's code: no comment lines, so a line that was only commented out does not count. */
    private fun code(rel: String): String {
        val f = File(root, rel)
        assertTrue("$rel not found (run from the app module)", f.isFile)
        return SourceScan.code(f)
    }

    /** From the first `{` after [signature] to its closing brace. */
    private fun body(src: String, signature: String): String {
        val at = src.indexOf(signature)
        assertTrue("$signature not found", at >= 0)
        val open = src.indexOf('{', at)
        return src.substring(open, SourceScan.close(src, open) + 1)
    }

    /** From the `(` that ends [signature] to its closing one. */
    private fun call(src: String, signature: String): String {
        val at = src.indexOf(signature)
        assertTrue("$signature not found", at >= 0)
        val open = at + signature.length - 1
        return src.substring(open, SourceScan.close(src, open) + 1)
    }

    /** The braces of the first [marker] (`finally {`) after [from]: scopes a pin to one block of a long function. */
    private fun blockAfter(src: String, from: String, marker: String): String {
        val at = src.indexOf(from)
        assertTrue("$from not found", at >= 0)
        val m = src.indexOf(marker, at)
        assertTrue("$marker not found after $from", m >= 0)
        val open = m + marker.length - 1
        return src.substring(open, SourceScan.close(src, open) + 1)
    }

    private fun needs(rel: String, vararg snippets: String) = needsIn(code(rel), rel, *snippets)

    private fun needsIn(src: String, where: String, vararg snippets: String) {
        val missing = snippets.filter { it !in src }
        assertEquals("$where lost wiring:", emptyList<String>(), missing)
    }

    // --- LiveTextRuntime.runScan ---

    @Test
    fun theRuntimeRunsThePassThroughTheGateOnTheScanThreadWithThePacerAndTheVaultHold() {
        needs(
            "ml/ocr/LiveTextRuntime.kt",
            "TextPass.run(",
            "control, Perf.runner, job,",
            "scanContext = ScanThreads.dispatcher,",
            "hold = vaultOpen,",
            "val vaultOpen = VaultImportHold.watcher(VaultImportHold.dir(app))",
            "closeModels = ocr::closeNow,",
            "val job = TextPass.job(manual, SettingsStore(app).flow.value.liveTextCharging)",
            "onManualStart = { setPaused(false) },",
            "isStopped = isStopped,",
        )
    }

    @Test
    fun theScannerGetsThePacerTheModelReleaseAndTheCloseCount() {
        val src = code("ml/ocr/LiveTextRuntime.kt")
        val scanner = call(src, "val scanner = TextScanner(")
        needsIn(scanner, "the TextScanner built by LiveTextRuntime", "pacing = pacing,", "releaseModels = ocr::releaseIfIdle,", "modelClosures = ocr::closeCount,", "store = sqlite,")
        needsIn(src, "LiveTextRuntime", "scanner.run(manual, shouldStop = stop)")
    }

    @Test
    fun deleteIndexGoesThroughTheControlsHaltAndLockAndTheNameIsTheProductsOwn() {
        val src = code("ml/ocr/LiveTextRuntime.kt")
        val delete = body(src, "suspend fun deleteIndex()")
        needsIn(delete, "deleteIndex", "control.halt = true", "control.scanLock.withLock {", "control.halt = false")
        needsIn(src, "LiveTextRuntime", "private val control = SmartPassControl()", "const val JOB = \"Live Text\"")
    }

    @Test
    fun theRuntimeRefreshesTheIndexOnlyForAPassThatRan() {
        val src = code("ml/ocr/LiveTextRuntime.kt")
        // (deleteIndex has the same two calls: only the end of runScan is the pin.)
        needsIn(blockAfter(src, "suspend fun runScan(", "finally {"), "the finally of runScan", "if (ran) {", "refreshIndex()", "_version.update { it + 1 }")
        needsIn(src, "LiveTextRuntime", "ran = true")
    }

    @Test
    fun aPassThatFindsAVaultImportOpenEndsWithAResultThatIsNotRetried() {
        needs("ml/ocr/LiveTextRuntime.kt", "heldByVault = {", "TextOutcome.VAULT_IMPORT_OPEN")
    }

    // --- LiveTextScanWorker and LiveTextScheduler ---

    @Test
    fun theWorkerGoesForegroundOnlyAfterTheGateAndAnswersByWhetherItIsTheDailyPass() {
        needs(
            "ml/ocr/LiveTextWorker.kt",
            "waitMs = if (manual) ScanRunner.MANUAL_WORKER_WAIT_MS else ScanRunner.BY_PRIORITY,",
            "onStart = { foreground = manual && goForeground() },",
            "TextPass.verdict(outcome, periodic = LiveTextScheduler.DAILY in tags)",
            "WorkerVerdict.RETRY -> Result.retry()",
            "WorkerVerdict.CATCH_UP -> {",
            "LiveTextScheduler.catchUp(applicationContext, LiveTextScheduler.settings(applicationContext).liveTextCharging)",
            "WorkerVerdict.SUCCESS -> Result.success()",
        )
    }

    @Test
    fun theStatusLineIsClearedWherePassesAreCancelledAndTheRetryRequestsCarryTheBackoff() {
        val src = code("ml/ocr/LiveTextWorker.kt")
        needsIn(body(src, "fun pause(context: Context)"), "LiveTextScheduler.pause", "Perf.status.clear(LiveTextRuntime.JOB)")
        needsIn(body(src, "fun stopAll(context: Context)"), "LiveTextScheduler.stopAll", "Perf.status.clear(LiveTextRuntime.JOB)")
        val backoff = "setBackoffCriteria(BackoffPolicy.LINEAR, ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)"
        needsIn(src.substringAfter("internal fun nowRequest(onlyWhileCharging: Boolean)").substringBefore(".build()"), "nowRequest", backoff)
        needsIn(body(src, "fun catchUp(context: Context, onlyWhileCharging: Boolean, delayed: Boolean = true)"), "catchUp", backoff, "setInitialDelay(ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)", "ExistingWorkPolicy.KEEP")
        needsIn(body(src, "fun sync(context: Context, s: AppSettings, newPhotos: Boolean = false)"), "sync", "if (newPhotos) catchUp(context, s.liveTextCharging, delayed = false)")
    }

    // --- OcrService ---

    @Test
    fun theOcrServiceHoldsTheModelsInALazySessionClosedOnAShortageOffTheMainThreadAndPoolsTheDetectorInput() {
        needs(
            "ml/ocr/OcrService.kt",
            "LazySession(OcrTuning.SESSION_KEEP_MS, SystemClock::elapsedRealtime, OcrTuning.SESSION_MIN_OPEN_MS) { Counted(open(), closes) }",
            "Perf.onShortage { scope.launch { session.closeIfIdle(0) } }",
            "Perf.onShortage(detInputs::clear)",
            "return OcrEngine(det, rec, alphabet, detInputs = detInputs)",
            "OrtOcrRunner.create(detector, OrtTuning.BACKGROUND_THREADS)",
            "OrtOcrRunner.create(recognizerBytes, OrtTuning.BACKGROUND_THREADS)",
            "closes.incrementAndGet()",
            "session.use(block)",
        )
        val src = code("ml/ocr/OcrService.kt")
        // The bodies, not only the signatures: a close that does nothing is a leak.
        needsIn(body(src, "fun closeNow()"), "closeNow", "session.closeNow()")
        needsIn(body(src, "fun releaseIfIdle()"), "releaseIfIdle", "session.closeIfIdle(0)")
    }

    @Test
    fun theOcrRunnerIsConfiguredLikeEveryOtherSession() {
        needs("ml/ocr/OrtOcrRunner.kt", "OrtTuning.configure(opts, threads)")
    }

    // --- The page ---

    @Test
    fun theLiveTextPageShowsTheScanStatusLineAndNeverWaitsForTheChargerWhenHeldBack() {
        needs(
            "ui/settings/LiveTextPage.kt",
            "rememberScanStatusLine(LiveTextRuntime.JOB)",
            "val held = rememberScanHeldBack(LiveTextRuntime.JOB)",
            "retrying = held",
            // The Vault line goes once the import is over.
            "val vaultHeld = rememberScanCondition(LiveTextRuntime.JOB) == ScanCondition.VaultImport",
            "VaultImportHold.isOpen(context)",
            "Perf.status.clearIf(LiveTextRuntime.JOB, ScanCondition.VaultImport)",
        )
    }
}
