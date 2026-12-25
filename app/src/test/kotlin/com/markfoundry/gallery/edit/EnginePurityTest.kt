package com.markfoundry.gallery.edit

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests return 0 / null for any Android call (isReturnDefaultValues), so a stray android.* use in
 * the pixel maths would make tests pass on garbage. These files must stay pure Kotlin.
 */
class EnginePurityTest {
    private val root = File("src/main/kotlin/com/markfoundry/gallery")

    private val pure = listOf(
        "edit/Raster.kt", "edit/EditStack.kt", "edit/Geometry.kt", "edit/ColorOps.kt", "edit/Filters.kt",
        "edit/Renderer.kt", "edit/JpegEncoder.kt", "edit/MediaFeatures.kt", "edit/SaveRules.kt", "edit/Markup.kt",
        "edit/DecodeBudget.kt", "edit/ReplaceRules.kt",
        "actions/ReplaceEngine.kt", "actions/OriginalBackups.kt", "actions/ExifDatePatch.kt", "actions/FileDates.kt",
        "data/Hashing.kt", "data/CleanupScanner.kt",
        "domain/BlurScore.kt", "domain/Duplicates.kt", "domain/Similar.kt", "domain/CleanupLists.kt",
    )

    @Test
    fun engineFilesImportNoAndroidClasses() {
        for (path in pure) {
            val file = File(root, path)
            assertTrue("$path missing", file.isFile)
            val bad = file.readLines().filter { it.startsWith("import android") || it.startsWith("import androidx") }
            assertTrue("$path imports $bad", bad.isEmpty())
        }
    }
}
