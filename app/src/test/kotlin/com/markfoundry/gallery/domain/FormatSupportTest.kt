package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatSupportTest {
    @Test
    fun theOwnersExtensionsAreAllKnownWithTheirKind() {
        val images = listOf("a.jpg", "a.jpeg", "a.png", "a.webp", "a.gif", "a.bmp", "a.heic", "a.heif", "a.avif", "a.jxl", "a.tif", "a.tiff", "a.ico", "a.dng", "a.arw", "a.cr2", "a.nef")
        val videos = listOf("a.mp4", "a.m4v", "a.mov", "a.3gp", "a.mkv", "a.webm", "a.ts", "a.avi")
        val audio = listOf("a.mp3", "a.m4a", "a.aac", "a.flac", "a.wav", "a.ogg", "a.opus")
        for (n in images) assertEquals(n, FormatKind.IMAGE, FormatSupport.byExtension(n)?.kind)
        for (n in videos) assertEquals(n, FormatKind.VIDEO, FormatSupport.byExtension(n)?.kind)
        for (n in audio) assertEquals(n, FormatKind.AUDIO, FormatSupport.byExtension(n)?.kind)
    }

    @Test
    fun everyMimeAndExtensionBelongsToOneFormat() {
        val mimes = FormatSupport.formats.flatMap { it.mimes }
        val exts = FormatSupport.formats.flatMap { it.extensions }
        assertEquals(mimes.size, mimes.toSet().size)
        assertEquals(exts.size, exts.toSet().size)
        for (f in FormatSupport.formats) {
            assertTrue(f.name, f.mimes.all { it == it.lowercase() && '/' in it })
            assertTrue(f.name, f.extensions.all { it == it.lowercase() && '.' !in it })
            // A MIME type of the wrong family would put audio in Photos.
            val family = when (f.kind) {
                FormatKind.IMAGE -> "image/"
                FormatKind.VIDEO -> "video/"
                FormatKind.AUDIO -> "audio/"
            }
            assertTrue(f.name, f.mimes.all { it.startsWith(family) || it == "application/ogg" })
        }
    }

    @Test
    fun theMimeTypeWinsUnlessItIsVague() {
        assertEquals("image/heic", FormatSupport.mimeOf("image/HEIC; q=1", "x.jpg"))
        assertEquals("image/heic", FormatSupport.mimeOf("application/octet-stream", "IMG_1.HEIC"))
        assertEquals("video/x-matroska", FormatSupport.mimeOf(null, "clip.mkv"))
        assertEquals("image/avif", FormatSupport.mimeOf("", "a.avif"))
        assertEquals("image/jxl", FormatSupport.mimeOf("*/*", "a.jxl"))
        // A vague type with an unknown extension stays as it was.
        assertEquals("application/octet-stream", FormatSupport.mimeOf("application/octet-stream", "notes.xyz"))
        assertEquals("", FormatSupport.mimeOf(null, null))
    }

    @Test
    fun kindsComeFromTheMimeFamilyThenTheExtension() {
        assertEquals(FormatKind.IMAGE, FormatSupport.kindOf("image/x-made-up", "a.bin"))
        assertEquals(FormatKind.VIDEO, FormatSupport.kindOf("video/mp4", "a.m4a"))
        assertEquals(FormatKind.AUDIO, FormatSupport.kindOf("audio/mpeg", "song.mp3"))
        assertEquals(FormatKind.AUDIO, FormatSupport.kindOf("application/ogg", "a.ogg"))
        assertEquals(FormatKind.IMAGE, FormatSupport.kindOf("application/octet-stream", "a.dng"))
        // Documents, apps and unknown files are none of them.
        assertNull(FormatSupport.kindOf("application/pdf", "a.pdf"))
        assertNull(FormatSupport.kindOf("application/vnd.android.package-archive", "a.apk"))
        assertNull(FormatSupport.kindOf("application/octet-stream", "a.bin"))
        assertNull(FormatSupport.kindOf(null, null))
    }

    @Test
    fun decodeSupportFollowsTheApiLevel() {
        assertTrue(FormatSupport.canDecode("image/jpeg", null, 30))
        assertFalse(FormatSupport.canDecode("image/avif", null, 30))
        assertTrue(FormatSupport.canDecode("image/avif", null, 31))
        assertTrue(FormatSupport.canDecode("image/heic", null, 30))
        assertTrue(FormatSupport.canDecode(null, "a.dng", 30))
        for (sdk in 30..37) {
            assertFalse(FormatSupport.canDecode("image/tiff", null, sdk))
            assertFalse(FormatSupport.canDecode("image/jxl", null, sdk))
        }
        assertFalse(FormatSupport.canDecode("application/pdf", "a.pdf", 35))
    }

    @Test
    fun onlyJpegPngAndWebpCanBeSavedBack() {
        for (m in listOf("image/jpeg", "image/png", "image/webp")) assertTrue(m, FormatSupport.canSaveBack(m))
        for (m in listOf("image/heic", "image/heif", "image/avif", "image/gif", "image/x-adobe-dng", "image/x-sony-arw", "image/bmp", "image/tiff", "image/jxl", null)) {
            assertFalse(m, FormatSupport.canSaveBack(m))
            assertFalse(m, FormatSupport.canWriteExif(m))
        }
        assertEquals(listOf("JPEG", "PNG", "WebP"), FormatSupport.copyTargets.map { it.name })
        assertEquals("image/jpeg", FormatSupport.copyTargets.first().mimes.first())
    }

    @Test
    fun animationIsAContainerFactAndAPlatformFact() {
        assertTrue(FormatSupport.mayAnimate("image/gif"))
        assertTrue(FormatSupport.mayAnimate("image/webp"))
        assertTrue(FormatSupport.mayAnimate(null, "a.avif"))
        assertFalse(FormatSupport.mayAnimate("image/jpeg"))
        assertTrue(FormatSupport.animates("image/gif", null, 30))
        // AVIF and HEIF sequences are tried at run time: no API level is claimed for them.
        assertFalse(FormatSupport.animates("image/avif", null, 37))
    }

    @Test
    fun labelsSayTheFormatPeopleKnow() {
        assertEquals("HEIC", FormatSupport.label("image/heic", "a.heic"))
        assertEquals("HEIF", FormatSupport.label("image/heif", "a.heif"))
        assertEquals("AVIF", FormatSupport.label("image/avif", null))
        assertEquals("GIF (animated)", FormatSupport.label("image/gif", "a.gif", animated = true))
        assertEquals("GIF", FormatSupport.label("image/gif", "a.gif", animated = false))
        assertEquals("DNG", FormatSupport.label("image/x-adobe-dng", null))
        assertEquals("ARW", FormatSupport.label("image/x-sony-arw", null))
        assertEquals("MP3", FormatSupport.label("audio/mpeg", null))
        assertEquals("MPEG-TS", FormatSupport.label("video/mp2t", null))
        assertEquals("SVG", FormatSupport.label("image/svg+xml", null))
        assertEquals("MOV", FormatSupport.label(null, "clip.MOV"))
        // Unknown: the MIME subtype, then the extension, never a blank for a file that has either.
        assertEquals("FOO", FormatSupport.label("image/x-foo", null))
        assertEquals("XYZ", FormatSupport.label(null, "a.xyz"))
        assertEquals("XYZ", FormatSupport.label("application/octet-stream", "a.xyz"))
        assertEquals("", FormatSupport.label(null, null))
    }

    @Test
    fun anExtensionNamingAnotherFormatIsADisagreement() {
        assertEquals(".png", FormatSupport.mismatchedExtension("image/jpeg", "photo.png"))
        assertNull(FormatSupport.mismatchedExtension("image/jpeg", "photo.JPG"))
        assertNull(FormatSupport.mismatchedExtension("image/jpeg", "photo.jpeg"))
        assertNull(FormatSupport.mismatchedExtension("image/jpeg", "photo"))
        assertNull(FormatSupport.mismatchedExtension("image/jpeg", "photo.xyz"))
        assertNull(FormatSupport.mismatchedExtension(null, "photo.png"))
    }

    @Test
    fun extensionsIgnoreCaseAndHiddenNames() {
        assertEquals("heic", FormatSupport.extension("IMG.HEIC"))
        assertEquals("", FormatSupport.extension(".nomedia"))
        assertEquals("", FormatSupport.extension("name."))
        assertEquals("", FormatSupport.extension(null))
        assertSame(FormatSupport.HEIC, FormatSupport.byExtension("x.HeIc"))
    }
}
