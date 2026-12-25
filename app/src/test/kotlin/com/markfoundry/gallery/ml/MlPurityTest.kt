package com.markfoundry.gallery.ml

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests run with `isReturnDefaultValues`, so an Android call in "pure" code would quietly return 0
 * and the tests would pass without testing anything. This keeps Android and ONNX out of the files the
 * tests cover; only the named adapters may use them.
 */
class MlPurityTest {
    private val dir = File("src/main/kotlin/com/markfoundry/gallery/ml")

    /** Thin adapters over Android, WorkManager and ONNX Runtime. Everything else in ml/ is pure Kotlin. */
    private val adapters = setOf(
        "AndroidPhotos.kt", "AssetModelProvider.kt", "KeystoreKeyWrapper.kt", "OrtTensorRunner.kt",
        "PeopleRuntime.kt", "ScanWorker.kt", "SqliteFaceTables.kt",
        // Model downloads: WorkManager, notifications and the process-wide objects. The catalogue, store, consent and state are pure.
        "ModelDownloadWorker.kt", "ModelRuntime.kt",
    )

    @Test
    fun pureFilesImportNoAndroidOrOnnx() {
        val files = dir.listFiles { f -> f.extension == "kt" }.orEmpty()
        assertTrue("ml sources not found from ${File(".").absolutePath}", files.size > 10)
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
