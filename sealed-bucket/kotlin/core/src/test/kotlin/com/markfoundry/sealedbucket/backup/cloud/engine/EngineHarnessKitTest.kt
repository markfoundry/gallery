package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/** The debug harness's probes on the host library: what the emulator runs (docs/RUST_WIRING.md section 7) works here first. */
class EngineHarnessKitTest {
    private val dir: File = Files.createTempDirectory("engine-harness").toFile()

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    @Test
    fun theRoundtripSetsUpAndBacksUpOneFileIntoTheMemoryBucket() {
        val lines = EngineHarnessKit.firstUse() + EngineHarnessKit.roundtrip(dir, CoreLog.None)
        val text = lines.joinToString("\n")
        assertTrue(text, "setup: probe New, create Done, can start true" in text)
        assertTrue(text, "backup: end Complete, copied 1, ledger 1" in text)
        assertTrue(text, Regex("""bucket: \d+ objects \(.*o=1""").containsMatchIn(text))
    }

    @Test
    fun aThrowingPortEndsTheRunWithoutItsTextAndTheNextRunGoes() {
        val text = EngineHarnessKit.throwingPort(dir, CoreLog.None).joinToString("\n")
        assertTrue(text, "throw: InternalException" in text && "carries the path false, the class false" in text)
        assertTrue(text, "run flag free after it: true" in text)
        assertTrue(text, "next run: end Complete, copied 1" in text)
    }
}
