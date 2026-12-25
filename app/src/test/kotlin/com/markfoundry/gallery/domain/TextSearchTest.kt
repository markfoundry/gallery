package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSearchTest {
    // --- folding: case, diacritics, width, whitespace ---

    @Test
    fun foldingIgnoresCaseAndDiacritics() {
        assertEquals("cafe resume", TextNorm.fold("Café RÉSUMÉ"))
        assertEquals("zoe", TextNorm.fold("Zoë"))
        assertEquals("e", TextNorm.fold("é"))
        assertEquals("strasse", TextNorm.fold("STRASSE"))
    }

    @Test
    fun foldingMakesFullWidthAndLigaturesPlain() {
        assertEquals("abc123", TextNorm.fold("ＡＢＣ１２３"))
        assertEquals("file", TextNorm.fold("ﬁle"))
        assertEquals("你好,世界", TextNorm.fold("你好，世界"))
    }

    @Test
    fun whitespaceBecomesOneSpaceAndTheEndsAreTrimmed() {
        assertEquals("a b c", TextNorm.fold("  a \n\t b　c  "))
        assertEquals("", TextNorm.fold(" \n "))
        assertEquals("", TextNorm.fold(""))
    }

    @Test
    fun everyFoldedCharacterKnowsItsPlaceInTheOriginal() {
        val n = TextNorm.normalize("Café Zoë")
        assertEquals("cafe zoe", n.text)
        // 'e' of "Café" came from the accented é at index 3; the space and Z follow at 4 and 5.
        assertEquals(3, n.start[3])
        assertEquals(4, n.end[3])
        assertEquals(5, n.start[5])
        // 'e' of "Zoë" came from ë at the last index; no combining mark leaves a gap.
        assertEquals(7, n.start[7])
        assertEquals(8, n.end[7])
        assertEquals(n.text.length, n.start.size)
        assertEquals(n.text.length, n.end.size)
    }

    // --- query tokens ---

    @Test
    fun aQueryIsFoldedAndSplitIntoWords() {
        assertEquals(listOf("wi-fi", "password"), TextSearch.tokens("  Wi-Fi   PASSWORD "))
        assertEquals(listOf("cafe"), TextSearch.tokens("Café"))
    }

    @Test
    fun tooShortOrSymbolOnlyQueriesSearchNothing() {
        assertTrue(TextSearch.tokens("").isEmpty())
        assertTrue(TextSearch.tokens("a").isEmpty())
        assertTrue(TextSearch.tokens("!!").isEmpty())
        assertTrue(TextSearch.tokens("# -").isEmpty())
        // One Han character is a word; one Latin letter is not.
        assertEquals(listOf("水"), TextSearch.tokens("水"))
        // A short word beside a longer one is kept.
        assertEquals(listOf("a", "bank"), TextSearch.tokens("a bank"))
        assertEquals(8, TextSearch.tokens("a1 b2 c3 d4 e5 f6 g7 h8 i9 j0").size)
    }

    // --- matching ---

    @Test
    fun latinWordsMatchByPrefix() {
        val text = TextNorm.fold("Wi-Fi password: hunter2")
        assertEquals(1, TextSearch.match(text, listOf("pass"))!!.startWords)
        assertEquals(1, TextSearch.match(text, listOf("hunter"))!!.startWords)
        assertEquals(1, TextSearch.match(text, listOf("wi-fi"))!!.startWords)
    }

    /** PP-OCRv4 often drops the spaces of small English print ("Thankyouforyourbusiness"), so a word is also found inside a run-on. */
    @Test
    fun aWordInsideARunOnStillMatchesButRanksBelowAWordStart() {
        val runOn = TextSearch.match(TextNorm.fold("Thankyouforyourbusiness"), listOf("business"))!!
        val spaced = TextSearch.match(TextNorm.fold("Thank you for your business"), listOf("business"))!!
        assertEquals(0, runOn.startWords)
        assertEquals(1, spaced.startWords)
        assertTrue(spaced.rank > runOn.rank)
        assertNotNull(TextSearch.match(TextNorm.fold("Wi-Fi password: hunter2"), listOf("word")))
    }

    @Test
    fun twoLetterWordsNeedAWordStart() {
        assertNotNull(TextSearch.match(TextNorm.fold("No entry"), listOf("no")))
        assertNull(TextSearch.match(TextNorm.fold("I know"), listOf("no")))
    }

    @Test
    fun everyWordOfTheQueryMustBeThere() {
        val text = TextNorm.fold("Gate B12 closes at 18:40")
        assertNotNull(TextSearch.match(text, listOf("gate", "18:40")))
        assertNull(TextSearch.match(text, listOf("gate", "boarding")))
    }

    @Test
    fun digitsMatchInsideAnIdButRankBelowTheStartOfANumber() {
        val number = TextSearch.match(TextNorm.fold("Order 12345 shipped"), listOf("123"))!!
        val id = TextSearch.match(TextNorm.fold("Ref A12345"), listOf("123"))!!
        assertEquals(1, number.startWords)
        assertEquals(0, id.startWords)
        assertTrue(number.rank > id.rank)
    }

    @Test
    fun chineseMatchesAnywhereInAPhrase() {
        val text = TextNorm.fold("请输入您的密码")
        assertNotNull(TextSearch.match(text, listOf("密码")))
        assertNotNull(TextSearch.match(text, listOf("输入")))
        assertNull(TextSearch.match(text, listOf("账号")))
    }

    @Test
    fun aLatinWordRightAfterChineseCountsAsAWordStart() {
        val text = TextNorm.fold("你好wifi密码")
        assertNotNull(TextSearch.match(text, listOf("wifi")))
        assertNotNull(TextSearch.match(text, listOf("密码")))
    }

    @Test
    fun wholeWordsRankAbovePrefixes() {
        val whole = TextSearch.match(TextNorm.fold("the pass is open"), listOf("pass"))!!
        val prefix = TextSearch.match(TextNorm.fold("the password is open"), listOf("pass"))!!
        assertEquals(1, whole.exactWords)
        assertEquals(0, prefix.exactWords)
        assertEquals(4, whole.firstPos)
        assertTrue(whole.rank > prefix.rank)
    }

    // --- snippets ---

    @Test
    fun theSnippetMarksAWordInsideARunOn() {
        val s = TextSearch.snippet("Thankyouforyourbusiness", listOf("business"))!!
        assertEquals("business", s.text.substring(s.highlights[0].first, s.highlights[0].last + 1))
    }

    @Test
    fun theSnippetHighlightsWhatMatchedInTheOriginalSpelling() {
        val s = TextSearch.snippet("Résumé of Zoë\nSkills: Kotlin", listOf("resume"))!!
        assertEquals("Résumé of Zoë Skills: Kotlin", s.text)
        assertEquals(listOf(0 until 6), s.highlights)
        assertEquals("Résumé", s.text.substring(s.highlights[0].first, s.highlights[0].last + 1))
    }

    @Test
    fun aLongTextIsCutAroundTheMatchWithEllipses() {
        val raw = "x".repeat(50) + " The Wi-Fi password is Hunter2 " + "y".repeat(80)
        val s = TextSearch.snippet(raw, listOf("password"), maxChars = 40)!!
        assertTrue(s.text.startsWith("…"))
        assertTrue(s.text.endsWith("…"))
        assertTrue(s.text.length <= 42)
        val h = s.highlights.single()
        assertEquals("password", s.text.substring(h.first, h.last + 1))
    }

    @Test
    fun everyOccurrenceInTheWindowIsHighlighted() {
        val s = TextSearch.snippet("pass the password, pass it on", listOf("pass"))!!
        assertEquals(3, s.highlights.size)
        assertEquals(listOf("pass", "pass", "pass"), s.highlights.map { s.text.substring(it.first, it.last + 1) })
    }

    @Test
    fun noMatchGivesNoSnippet() {
        assertNull(TextSearch.snippet("nothing here", listOf("password")))
        assertFalse(TextSearch.snippet("password here", listOf("pass"))!!.text.isEmpty())
    }
}
