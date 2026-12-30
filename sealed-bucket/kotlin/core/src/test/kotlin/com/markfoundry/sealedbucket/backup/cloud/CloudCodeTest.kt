package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.File
import org.json.JSONObject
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

    /** The shared vectors (`vectors/code`): every port writes these texts and gives these verdicts. */
    @Test
    fun theSharedCodeVectorsAreWrittenAndReadAsTheFileSays() {
        val v = JSONObject(File("../../vectors/code/codes.json").readText())
        assertEquals(RecoveryCode.ALPHABET, v.getString("alphabet"))
        val codes = v.getJSONArray("codes")
        for (i in 0 until codes.length()) {
            val c = codes.getJSONObject(i)
            val raw = CloudKeys.fromHex(c.getString("raw"))!!
            assertEquals(c.getString("text"), CloudCode::class.java.getDeclaredConstructor(ByteArray::class.java).also { it.isAccessible = true }.newInstance(raw).text)
            assertEquals(CloudKeys.hex(raw), CloudKeys.hex(ok(c.getString("text")).secret))
            assertEquals(CloudCode.Parsed.VaultCode, CloudCode.parse(c.getString("vault")))
        }
        val typed = v.getJSONArray("typed")
        for (i in 0 until typed.length()) typed.getJSONObject(i).let { assertEquals(it.getString("text"), it.getString("raw"), CloudKeys.hex(ok(it.getString("text")).secret)) }
        val refused = v.getJSONArray("refused")
        for (i in 0 until refused.length()) {
            val r = refused.getJSONObject(i)
            val want = when (r.getString("why")) {
                "checksum" -> CloudCode.Parsed.BadChecksum
                "length" -> CloudCode.Parsed.WrongLength(r.getInt("count"))
                "character" -> CloudCode.Parsed.BadCharacter(r.getString("char").single())
                "vault" -> CloudCode.Parsed.VaultCode
                else -> error(r.getString("why"))
            }
            assertEquals(r.getString("text"), want, CloudCode.parse(r.getString("text")))
        }
    }

    /** A character outside the alphabet is named as it was typed, by its first UTF-16 unit: a lone surrogate (which cannot cross to the core) and an emoji too. */
    @Test
    fun aBadCharacterIsNamedByItsFirstUtf16UnitEvenALoneSurrogateOrAnEmoji() {
        val text = CloudCode.generate().text
        for ((typed, bad) in listOf(
            text.replaceRange(5, 5, "\ud800") to '\ud800', text.replaceRange(5, 5, "\udc00") to '\udc00', text.replaceRange(5, 5, "\ud83d\ude00") to '\ud83d',
            text + "\ud83d" to '\ud83d', text.replaceRange(5, 5, "\u0131") to '\u0131', "u" + text to 'U',
        )) assertEquals(CloudCode.Parsed.BadCharacter(bad), CloudCode.parse(typed))
    }

    /** A Vault code is told apart when typed with plain line ends; pasted with Windows line ends it is a mistyped code, as the Vault's own reading keeps the `\r`. */
    @Test
    fun aVaultCodeWithWindowsLineEndsIsAMistypedCode() {
        val bare = RecoveryCode.generate().text.replace("-", "").lowercase()
        assertEquals(CloudCode.Parsed.VaultCode, CloudCode.parse(" \n$bare\n"))
        assertEquals(CloudCode.Parsed.BadChecksum, CloudCode.parse(" \r\n$bare\r\n"))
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
