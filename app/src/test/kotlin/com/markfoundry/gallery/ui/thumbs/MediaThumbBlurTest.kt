package com.markfoundry.gallery.ui.thumbs

import com.markfoundry.gallery.SourceScan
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
        for (version in listOf(0L, 2L)) {
            for (size in listOf(96, 320, 1280)) {
                val sharp = ThumbVersions.key(uri, size, version)
                val blurred = ThumbVersions.key(uri, size, version, blurred = true)
                assertNotEquals("$size#$version", sharp, blurred)
                assertTrue("a blurred key starts with the sharp one, so replacing the file drops both", blurred.startsWith(sharp))
            }
        }
    }

    @Test
    fun aReplacedFileDropsItsBlurredPicturesToo() {
        val blurred = ThumbVersions.key(uri, 320, 0L, blurred = true)
        assertTrue(ThumbVersions.isKeyOf(blurred, uri))
        assertTrue(ThumbVersions.isKeyOf(ThumbVersions.key(uri, 320, 3L, blurred = true), uri))
        assertFalse(ThumbVersions.isKeyOf(ThumbVersions.key("${uri}7", 320, 0L, blurred = true), uri))
    }

    /**
     * A request cannot be built here (Android's `Uri` is a stub in unit tests), so the link between a request and its key is
     * read from the source: the key of a thumbnail is made from its own blurred flag, never left out or defaulted.
     */
    @Test
    fun aThumbnailRequestsCacheKeyIsMadeFromItsOwnBlurredFlag() {
        val text = SourceScan.code(SourceScan.files().first { it.first == "ui/thumbs/MediaThumb.kt" }.second)
        val keyCalls = SourceScan.calls(text, "ThumbVersions.key")
        assertEquals("MediaThumb.cacheKey is the only caller", 1, keyCalls.size)
        assertEquals(listOf("uri.toString()", "sizePx", "version", "blurred"), keyCalls.single().second)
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
        // Full-size pictures by uri belong to the viewer's photo page and the editor. Anything else that shows a photo uses a thumbnail.
        val direct = Regex("""(model\s*=\s*|\.data\()\s*(\w+\.)*uri\b""")
        val allowedRoots = listOf("ui/editor/", "ui/vault/", "ui/open/", "ml/", "actions/", "data/", "vault/")
        // The compare view of Cleanup draws the full photo only when the folder is not blurred (it asks the rule first).
        // The viewer's photo page is reached only for a page the veil does not cover (ViewerScreen asks it first).
        val allowedFiles = setOf("ui/cleanup/ComparePager.kt", "ui/viewer/ZoomableImage.kt")
        val offenders = SourceScan.files()
            .filter { (rel, _) -> allowedRoots.none { rel.startsWith(it) } && rel !in allowedFiles }
            .flatMap { (rel, f) -> f.readLines().withIndex().filter { (_, l) -> direct.containsMatchIn(l.substringBefore("//")) }.map { "$rel:${it.index + 1}" } }
        assertTrue("Show a thumbnail through MediaThumb.of, not the photo's uri:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    /**
     * A picture decoded by hand skips the Coil fetcher, so it skips the blur too. Outside the editor and the Vault only
     * these files do it: the fetcher and the face crops draw blurred pictures for blurred folders (their sources say so),
     * the viewer's print and zoom detail run for a photo the user opened, and the audio screen reads covers of audio files.
     */
    @Test
    fun everyScreenFileThatDecodesAPictureByHandIsOnTheListWithItsReason() {
        val decode = Regex("""ImageDecoder\.(decodeBitmap|decodeDrawable)|BitmapFactory\.decode|BitmapRegionDecoder|loadThumbnail|MediaMetadataRetriever|ThumbnailUtils""")
        val listed = mapOf(
            "ui/thumbs/MediaThumb.kt" to "the fetcher: blurred requests are blurred here",
            "ui/people/FaceCrop.kt" to "face crops: blurred for a blurred folder",
            "ui/drives/DriveThumb.kt" to "pictures of files on a card or drive: blurred for a blurred folder (DriveBlurGuardTest)",
            "ui/viewer/ViewerPrint.kt" to "prints the photo the user opened",
            "ui/viewer/DetailLayer.kt" to "sharp zoom detail of the photo the user opened (a covered page is never a photo page)",
            "ui/audio/AudioDetails.kt" to "an audio file's own cover art, not a library photo",
            "ui/components/AppMark.kt" to "the app's own launcher icon layers (resources inside the app), not a library photo",
            "ui/cloudlib/CloudThumbFetcher.kt" to "the Cloud library's fetcher: an entry of a private folder is decoded straight to the blurred tile, the sharp picture never reaches a cache or the screen",
            "ui/cloudlib/CloudViewer.kt" to "the Cloud viewer's photo, decoded in memory only for a page the veil (CloudVeil) does not cover: the item opened by a tap, or a page shown by a tap and the Vault's lock; a covered page decodes nothing, and a private entry holds the secure window (VaultSecureWindow) and shows only the blurred poster until its photo opens",
        )
        val found = SourceScan.files()
            .filter { (rel, _) -> listOf("ui/editor/", "ui/vault/").none { rel.startsWith(it) } && rel.startsWith("ui/") }
            .filter { (_, f) -> decode.containsMatchIn(SourceScan.code(f)) }
            .map { it.first }.toSet()
        assertEquals("A screen file decodes pictures by hand: apply the private-folder rule and list it here", listed.keys, found)
        for (blurring in listOf("ui/thumbs/MediaThumb.kt", "ui/people/FaceCrop.kt")) {
            val text = SourceScan.code(SourceScan.files().first { it.first == blurring }.second)
            assertTrue("$blurring must blur what it decodes for a blurred folder", text.contains("ThumbBlur.blurred"))
        }
    }

    /**
     * The editor and Cut out decode and draw the photo they work on at full detail, outside the Coil fetcher, so the blur
     * rule cannot apply to them: they are opened only on a page that shows the photo, and while their photo is in a marked
     * folder they hold the secure window themselves (`SecureViewerPage`), as a viewer page does. The lift reads its preview with
     * Cut out's decoder too, on a page of the viewer, which holds the window for every page it shows (`SecureViewerPages`).
     */
    @Test
    fun theEditorAndCutOutDecodeByHandAndHoldTheSecureWindowForAMarkedFolder() {
        val decode = Regex("""ImageDecoder\.(decodeBitmap|decodeDrawable)|BitmapFactory\.decode|BitmapRegionDecoder|loadThumbnail""")
        val decoders = mapOf(
            "edit/EditSource.kt" to listOf("ui/editor/EditorScreen.kt" to "SecureViewerPage("),
            "ml/cutout/CutoutAndroid.kt" to listOf("ui/viewer/cutout/CutoutScreen.kt" to "SecureViewerPage(", "ui/viewer/ViewerScreen.kt" to "SecureViewerPages("),
        )
        val files = SourceScan.files().toMap()
        val found = SourceScan.files()
            .filter { (rel, _) -> rel.startsWith("edit/") || rel.startsWith("ml/cutout/") }
            .filter { (_, f) -> decode.containsMatchIn(SourceScan.code(f)) }
            .map { it.first }.toSet()
        assertEquals("Another file in the editor or Cut out decodes a photo by hand: list it with the screen that holds the window", decoders.keys, found)
        for ((decoder, screens) in decoders) {
            for ((screen, hold) in screens) {
                val text = SourceScan.code(files.getValue(screen))
                assertTrue("$screen shows what $decoder decodes, so it must hold the secure window for a marked folder", text.contains(hold))
            }
        }
    }

    /** A photo drawn from a bitmap (not through Coil) skips the blur rule: every such screen file is listed with its reason. */
    @Test
    fun everyScreenFileThatDrawsADecodedBitmapIsOnTheListWithItsReason() {
        val drawn = Regex("""asImageBitmap|BitmapPainter|Image\(\s*bitmap""")
        val listed = mapOf(
            "ui/people/FaceCrop.kt" to "face crops: blurred for a blurred folder",
            "ui/viewer/cutout/CutoutScreen.kt" to "Cut out: holds the secure window for a marked folder",
            "ui/editor/PreviewRender.kt" to "the editor preview: the editor holds the secure window for a marked folder",
            "ui/editor/MarkupTool.kt" to "drawn text labels, not a photo",
            "ui/components/AppMark.kt" to "the app's own launcher icon layers (resources inside the app), not a photo",
            "ui/viewer/lift/LiftArt.kt" to "the lifted subject, drawn on the page of its own photo: any uncovered page the viewer shows holds the secure window for a marked folder, and a covered page never reaches the decoder or the model",
            "ui/cloudlib/CloudViewer.kt" to "the Cloud viewer: a photo is drawn only on a page the veil (CloudVeil) does not cover (the item opened by a tap, or a page shown by a tap and the Vault's lock); a private entry holds the secure window (VaultSecureWindow) while its page is on screen, and before its photo opens only the blurred poster is drawn",
        )
        val found = SourceScan.files()
            .filter { (rel, _) -> rel.startsWith("ui/") && !rel.startsWith("ui/vault/") }
            .filter { (_, f) -> drawn.containsMatchIn(SourceScan.code(f)) }
            .map { it.first }.toSet()
        assertEquals("A screen file draws a decoded bitmap: apply the private-folder rule or the hold, and list it here", listed.keys, found)
    }

    @Test
    fun nothingPassesALiteralAsTheBlurredFlag() {
        val offenders = SourceScan.files().filter { it.first != "ui/thumbs/MediaThumb.kt" }.flatMap { (rel, f) ->
            SourceScan.calls(SourceScan.code(f), "MediaThumb.of").filter { (_, a) -> a.size == 3 && a[2] in listOf("true", "false") }.map { "$rel:${it.first}" }
        }
        assertTrue("The blurred flag is the folders' answer for the item, never a literal:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    /**
     * Compose state read inside `remember { }` is read once: a request built there keeps its blur state when the folders
     * change. So the viewer's strip decides it in the composition and passes it in (the three-argument `of`), and any
     * `remember` that builds a request lists that decision among its keys.
     */
    @Test
    fun theViewerDecidesTheBlurInTheCompositionAndPassesItIn() {
        val offenders = SourceScan.files().filter { it.first.startsWith("ui/viewer/") }.flatMap { (rel, f) ->
            SourceScan.calls(SourceScan.code(f), "MediaThumb.of").filter { (_, a) -> a.size != 3 }.map { "$rel:${it.first}" }
        }
        assertTrue("Pass the blurred flag explicitly:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun noRememberReadsThePrivateFoldersInsideItsBodyAndARequestBuildingOneIsKeyedByTheBlurState() {
        val reads = Regex("""PrivateBlur\.(current|global)""")
        val builds = Regex("""MediaThumb\.of\(|thumbRequest\(|thumbFor\(""")
        val offenders = SourceScan.files().flatMap { (rel, f) ->
            SourceScan.remembers(SourceScan.code(f)).mapNotNull { (line, keys, body) ->
                when {
                    reads.containsMatchIn(body) -> "$rel:$line reads the folders inside remember"
                    SourceScan.calls(body, "MediaThumb.of").any { it.second.size < 3 } -> "$rel:$line asks MediaThumb.of(item, px) inside remember"
                    builds.containsMatchIn(body) && keys.none { it.contains("blurred") || it.contains("folders") } -> "$rel:$line builds a request without the blur state in its keys"
                    else -> null
                }
            }
        }
        assertTrue(offenders.joinToString("\n"), offenders.isEmpty())
    }
}
