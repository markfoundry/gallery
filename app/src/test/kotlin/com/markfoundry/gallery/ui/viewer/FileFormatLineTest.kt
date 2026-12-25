package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.domain.FormatSniffer.Sniffed
import com.markfoundry.gallery.domain.FormatSupport
import org.junit.Assert.assertEquals
import org.junit.Test

class FileFormatLineTest {
    private fun line(mime: String, name: String, sniffed: Sniffed? = null, video: Boolean = false) =
        FileFormatLine.of(4000, 3000, 2_400_000, mime, name, video, sniffed)

    @Test
    fun theRealFormatNameEndsTheLine() {
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, HEIC", line("image/heic", "a.heic"))
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, AVIF", line("image/avif", "a.avif"))
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, DNG", line("image/x-adobe-dng", "a.dng"))
        assertEquals("4000 x 3000, 2.4 MB, MKV", line("video/x-matroska", "a.mkv", video = true))
        assertEquals("4000 x 3000, 2.4 MB, MPEG-TS", line("video/mp2t", "a.ts", video = true))
    }

    @Test
    fun animationComesFromTheHeader() {
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, GIF (animated)", line("image/gif", "a.gif", Sniffed(FormatSupport.GIF, true)))
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, WebP (animated)", line("image/webp", "a.webp", Sniffed(FormatSupport.WEBP, true)))
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, GIF", line("image/gif", "a.gif", Sniffed(FormatSupport.GIF, false)))
        // Header not read yet: the plain name.
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, GIF", line("image/gif", "a.gif", null))
    }

    @Test
    fun contentThatIsNotWhatTheFileSaysIsShownHonestly() {
        // PNG bytes in a file Android lists as JPEG (from its .jpg name).
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, PNG (listed as JPEG)", line("image/jpeg", "a.jpg", Sniffed(FormatSupport.PNG, false)))
        // Android's type and the bytes agree, the name does not.
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, JPEG (named .png)", line("image/jpeg", "a.png", Sniffed(FormatSupport.JPEG, false)))
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, JPEG (named .png)", line("image/jpeg", "a.png", null))
        // One container under two names is no disagreement.
        assertEquals("4000 x 3000, 2.4 MB, MOV", line("video/quicktime", "a.mov", Sniffed(FormatSupport.MP4, null), video = true))
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, ARW", line("image/x-sony-arw", "a.arw", Sniffed(FormatSupport.TIFF, false)))
        // Bytes the sniffer does not know say nothing.
        assertEquals("12.0 MP, 4000 x 3000, 2.4 MB, HEIC", line("image/heic", "a.heic", Sniffed(null, null)))
    }

    @Test
    fun partsThatAreUnknownAreLeftOut() {
        assertEquals("", FileFormatLine.of(0, 0, 0, "", "", false, null))
        assertEquals("1.2 MB, XYZ", FileFormatLine.of(0, 0, 1_200_000, "application/octet-stream", "a.xyz", false, null))
    }
}
