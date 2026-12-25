package com.markfoundry.gallery.perf

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `MlPurityTest` for `perf/`: unit tests run with `isReturnDefaultValues`, so an Android call in "pure" code would quietly
 * return 0 and the policy tests would pass without testing anything. Only the named adapters may import Android, AndroidX
 * or ONNX Runtime; every rule (budget, gate, pacer, memory policy, sessions) lives in the pure files.
 */
class PerfPurityTest {
    private val dir = File("src/main/kotlin/com/markfoundry/gallery/perf")

    private val adapters = setOf("MemoryGuard.kt", "OrtTuning.kt", "Perf.kt", "ScanStatusUi.kt", "ScanThreads.kt", "ThermalMonitor.kt")

    @Test
    fun pureFilesImportNoAndroidOrOnnx() {
        val files = dir.listFiles { f -> f.extension == "kt" }.orEmpty()
        assertTrue("perf sources not found from ${File(".").absolutePath}", files.size > 8)
        val offenders = files.filter { it.name !in adapters }.flatMap { f ->
            f.readLines().filter { line ->
                val t = line.trim()
                t.startsWith("import android.") || t.startsWith("import androidx.") || t.startsWith("import ai.onnxruntime")
            }.map { "${f.name}: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun everyAdapterNamedHereExists() {
        val names = dir.listFiles().orEmpty().map { it.name }.toSet()
        assertEquals(emptySet<String>(), adapters - names)
    }
}
