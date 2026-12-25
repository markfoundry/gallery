package com.markfoundry.gallery.ui.thumbs

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaThumbBlurTest {
    private val uri = "content://media/external/images/media/77"

    @Test
    fun aBlurredThumbnailHasItsOwnCacheKeySoTheSharpOneIsNeverServed() {
        val sharp = ThumbVersions.key(uri, 320, 0L)
        val blurred = ThumbVersions.key(uri, 320, 0L, blurred = true)
        assertEquals("$uri@320", sharp)
        assertNotEquals(sharp, blurred)
        assertEquals("$uri@320~blur", blurred)
        assertEquals("$uri@320#2~blur", ThumbVersions.key(uri, 320, 2L, blurred = true))
    }

    @Test
    fun aReplacedFileDropsItsBlurredPicturesToo() {
        assertTrue(ThumbVersions.isKeyOf("$uri@320~blur", uri))
        assertFalse(ThumbVersions.isKeyOf("${uri}7@320~blur", uri))
    }

    /**
     * The one rule behind every surface: a thumbnail request is made with `MediaThumb.of(item, px)`, which asks the
     * private folders, so no screen decides for itself. A direct `MediaThumb(uri, px)` would skip the rule, so none
     * may exist outside the class itself. Viewer pages use `MediaThumb.revealed` (the viewer is where a photo is
     * opened on purpose) and list it here.
     */
    @Test
    fun noScreenBuildsAThumbnailRequestWithoutAskingThePrivateFolders() {
        val main = File("src/main/kotlin/com/markfoundry/gallery")
        assertTrue("run from the app module: ${main.absolutePath}", main.isDirectory)
        val raw = Regex("""(?<![\w.])MediaThumb\(""")
        val offenders = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.relativeTo(main).invariantSeparatorsPath != "ui/thumbs/MediaThumb.kt" }
            .flatMap { f -> f.readLines().withIndex().filter { (_, l) -> raw.containsMatchIn(l.substringBefore("//")) && !l.trim().startsWith("*") }.map { "${f.name}:${it.index + 1}" } }
            .toList()
        assertTrue("Use MediaThumb.of(item, px) (or MediaThumb.revealed in the viewer) so private folders blur:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun revealedThumbnailsAreOnlyAskedForInTheViewerAndTheEditor() {
        val main = File("src/main/kotlin/com/markfoundry/gallery")
        val allowedRoots = listOf("ui/viewer/", "ui/editor/", "ui/thumbs/", "ui/privacy/")
        val offenders = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> allowedRoots.none { f.relativeTo(main).invariantSeparatorsPath.startsWith(it) } }
            .filter { f -> f.readLines().any { l -> l.substringBefore("//").contains("MediaThumb.revealed(") } }
            .map { it.name }.toList()
        assertTrue("MediaThumb.revealed skips the blur; only the viewer may use it: $offenders", offenders.isEmpty())
    }

    @Test
    fun noDisplaySurfaceLoadsALibraryPhotoByItsUriWithoutTheBlurRule() {
        // Full-size pictures by uri belong to the viewer and the editor. Anything else that shows a photo uses a thumbnail.
        val main = File("src/main/kotlin/com/markfoundry/gallery")
        val direct = Regex("""(model\s*=\s*|\.data\()\s*(\w+\.)*uri\b""")
        val allowedRoots = listOf("ui/viewer/", "ui/editor/", "ui/vault/", "ui/open/", "ml/", "actions/", "data/", "vault/")
        // The compare view of Cleanup draws the full photo only when the folder is not blurred (it asks the rule first).
        val allowedFiles = setOf("ui/cleanup/ComparePager.kt")
        val offenders = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(main).invariantSeparatorsPath to it }
            .filter { (rel, _) -> allowedRoots.none { rel.startsWith(it) } && rel !in allowedFiles }
            .flatMap { (rel, f) -> f.readLines().withIndex().filter { (_, l) -> direct.containsMatchIn(l.substringBefore("//")) }.map { "$rel:${it.index + 1}" } }
            .toList()
        assertTrue("Show a thumbnail through MediaThumb.of, not the photo's uri:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
