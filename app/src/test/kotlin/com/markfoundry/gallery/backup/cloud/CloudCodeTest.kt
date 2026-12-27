package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.RecoveryCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudCodeTest {
    private fun ok(text: String) = (CloudCode.parse(text) as CloudCode.Parsed.Ok).code

    @Test
    fun aCodeRoundTripsThroughItsTextAndForgivesCaseDashesSpacesAndLookAlikes() {
        val code = CloudCode.generate()
        assertEquals(8, code.groups.size)
        assertEquals(39, code.text.length)
        assertArrayEquals(code.secret, ok(code.text).secret)
        assertArrayEquals(code.secret, ok(code.text.lowercase().replace('-', ' ')).secret)
        // The Crockford look-alikes: O is 0, I and L are 1.
        val typed = code.text.replace('0', 'O').replace('1', 'I')
        assertArrayEquals(code.secret, ok(typed).secret)
    }

    @Test
    fun aPasteFromAWindowsDocumentWithReturnsIsTheSameCodeAndNoLetterIsUpperCasedByTheLanguage() {
        val code = CloudCode.generate()
        val lines = code.text.split("-").chunked(2).joinToString("\r\n") { it.joinToString("-") }
        assertTrue(lines.contains("\r\n"))
        assertArrayEquals("a paste with CRLF line ends", code.secret, ok(lines).secret)
        assertArrayEquals(code.secret, ok("\r" + code.text + "\r").secret)
        assertEquals(code.lastFour, CloudCode.normalizeTyped(code.lastFour + "\r\n"))
        assertTrue(code.matchesLastFour("\r\n${code.lastFour.lowercase()}\r\n"))
        // The language's own upper case: a dotless i is an I (so a 1), a long s an S, a ligature two letters. None of them is a letter of the code.
        for (c in listOf('\u0131', '\u017F', '\uFB01', '\uFB00', '\u00DF')) {
            assertEquals("[${c.code.toString(16)}] stays itself", c.toString(), CloudCode.normalizeTyped(c.toString()))
            val typed = code.text.replaceFirst(code.text[0], c)
            assertEquals(CloudCode.Parsed.BadCharacter(c), CloudCode.parse(typed))
        }
        assertEquals("only ASCII letters are made upper case", "AB0 1".replace(" ", ""), CloudCode.normalizeTyped("a-b o\tl"))
        assertEquals("ABCD-EFGH-J", CloudCode.formatPartial("abcd efgh\r\nj"))
        assertEquals(CloudCode.formatPartial("\u0131"), "\u0131")
    }

    @Test
    fun aWipedCodeIsZerosAndACopyOfItIsUntouched() {
        val code = CloudCode.generate()
        val copy = code.copy()
        val text = code.text
        code.wipe()
        assertTrue(code.secret.all { it == 0.toByte() })
        assertEquals("the copy is another array", text, copy.text)
    }

    @Test
    fun aMistypedCodeIsABadChecksumAndAShortOneIsToldItsLength() {
        val code = CloudCode.generate()
        val chars = code.text.replace("-", "").toCharArray()
        chars[3] = if (chars[3] == 'A') 'B' else 'A'
        assertEquals(CloudCode.Parsed.BadChecksum, CloudCode.parse(String(chars)))
        assertEquals(CloudCode.Parsed.WrongLength(5), CloudCode.parse("ABCDE"))
        assertEquals(CloudCode.Parsed.BadCharacter('!'), CloudCode.parse("!" + code.text))
    }

    @Test
    fun aVaultCodeTypedHereIsToldApartAndACloudCodeIsNeverAVaultCode() {
        val vault = RecoveryCode.generate()
        assertEquals(CloudCode.Parsed.VaultCode, CloudCode.parse(vault.text))
        val cloud = CloudCode.generate()
        // The checksum has its own label, so neither code passes for the other and the Vault says it is a mistyped code.
        assertTrue(RecoveryCode.parse(cloud.text) !is RecoveryCode.Parsed.Ok)
    }

    @Test
    fun theLastFourAreTheConfirmationAndAreCheckedForgivingly() {
        val code = CloudCode.generate()
        assertEquals(4, code.lastFour.length)
        assertTrue(code.matchesLastFour(code.lastFour.lowercase()))
        assertTrue(code.matchesLastFour(" " + code.lastFour.chunked(2).joinToString("-")))
        assertFalse(code.matchesLastFour(code.groups.first()))
        assertFalse(code.matchesLastFour(""))
    }

    @Test
    fun twoCodesAreNeverTheSameAndTheCodeNeverPrintsItself() {
        val a = CloudCode.generate()
        assertNotEquals(a.text, CloudCode.generate().text)
        assertFalse(a.toString().contains(a.groups.first()))
        assertEquals("CloudCode(hidden)", a.toString())
        assertEquals(8, a.forSpeech().size)
        assertTrue(a.forSpeech().first().contains(", "))
    }
}
