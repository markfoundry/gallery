package com.markfoundry.gallery

import java.io.File
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The site page draws the mark inline (its content policy allows no file), so it is a copy of the brand kit's `docs/brand/mark.svg` that
 * `tools/icon3d/site_inline.py` makes. A page that keeps an older mark after the kit is rebuilt fails here.
 */
class SiteMarkTest {
    private val repo = File("..")
    private val page = File(repo, "site/index.html").readText()
    private val kit = File(repo, "docs/brand/mark.svg").readText()

    /** What a symbol or an svg holds: from its first `<defs>` to the end of the clipped group. */
    private fun inner(text: String): String = Regex("""(<defs>.*</g>)""", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1) ?: error("no defs and group")

    @Test
    fun theHeaderMarkIsTheKitsMark() {
        val symbol = Regex("""<symbol id="mark" viewBox="18 18 72 72">(.*?)</symbol>""", RegexOption.DOT_MATCHES_ALL).find(page)?.groupValues?.get(1) ?: error("no mark symbol in site/index.html")
        assertEquals("site/index.html carries an older mark than docs/brand/mark.svg: run tools/icon3d/round5.sh", inner(kit), symbol)
    }

    @Test
    fun theMarkIsTheFinalIconNotTheLeafBloom() {
        // Bloom sunrise: an ink tile, a hill and five leaves each with its own gradient (the Leaf bloom was white leaves on a persimmon tile).
        for (id in listOf("mark-tile", "mark-hill", "mark-leaf-0", "mark-leaf-4")) assertTrue("the mark has $id", page.contains("id=\"$id\""))
        assertFalse("no white leaves", page.contains("<path fill=\"#FFFFFF\""))
        assertTrue("the figure's label describes the final icon", page.contains("a bloom of five coloured leaves over an orange hill"))
    }

    @Test
    fun theFaviconIsAnInlineImageOfTheSameTile() {
        val links = Regex("""<link rel="icon" type="image/png" href="data:image/png;base64,([A-Za-z0-9+/=]{500,})"""").findAll(page).toList()
        assertEquals("one inline favicon, and no file to load", 1, links.size)
        // The bytes of site/favicon.png, which round5.sh writes and site_inline.py puts inline: a page left with an older favicon fails here.
        val inline = Base64.getDecoder().decode(links.single().groupValues[1])
        assertArrayEquals("site/index.html carries another favicon than site/favicon.png: run tools/icon3d/site_inline.py", File(repo, "site/favicon.png").readBytes(), inline)
    }
}
