package com.markfoundry.gallery.ml

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WorkManager throws `IllegalArgumentException: Cannot set backoff criteria on an idle mode job` when a request that
 * needs an idle phone also sets a back-off, and only at the moment the request is built on a phone (a unit test never
 * sees it): the release app crashed at start on the emulator. The daily passes need an idle phone, so their requests must
 * never set a back-off (a stopped daily pass starts a catch-up request instead, `WorkerPass.retrySoon`).
 */
class WorkBackoffGuardTest {
    private val files = listOf("ml/ScanWorker.kt", "ml/smart/SmartScanWorker.kt", "ml/ocr/LiveTextWorker.kt").map { File("src/main/kotlin/com/markfoundry/gallery/$it") }

    /** The text of each periodic request chain: from its builder to the `.build()` that ends it. */
    private fun periodicChains(source: String): List<String> =
        Regex("""PeriodicWorkRequestBuilder<[\s\S]*?\.build\(\)""").findAll(source).map { it.value }.toList()

    @Test
    fun aPeriodicRequestNeverSetsABackoff() {
        for (f in files) {
            assertTrue("${f.path} must exist (run from the app module)", f.isFile)
            val chains = periodicChains(f.readText())
            assertEquals("${f.path}: one daily request", 1, chains.size)
            for (c in chains) assertFalse("${f.path}: a periodic (idle) request sets a back-off", "setBackoffCriteria" in c.lines().filterNot { it.trim().startsWith("//") }.joinToString("\n"))
        }
    }

    @Test
    fun theGuardSeesABackoffWhenThereIsOne() {
        val bad = """val r = PeriodicWorkRequestBuilder<W>(1, DAYS).setConstraints(c).setBackoffCriteria(LINEAR, 2, MINUTES).build()"""
        assertTrue("setBackoffCriteria" in periodicChains(bad).single())
    }

    @Test
    fun theIdleWorkAndTheShortRetryWorkAreDifferentRequests() {
        // The one-time catch-up and "Scan now" requests (no idle constraint) are where the short linear back-off lives.
        val sources = files.joinToString("\n") { it.readText() }
        assertTrue(Regex("""OneTimeWorkRequestBuilder<[\s\S]*?setBackoffCriteria""").containsMatchIn(sources))
    }
}
