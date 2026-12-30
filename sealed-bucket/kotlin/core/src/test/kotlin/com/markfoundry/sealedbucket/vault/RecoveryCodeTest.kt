package com.markfoundry.sealedbucket.vault

import java.io.File
import java.security.SecureRandom
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryCodeTest {
    @Test
    fun aCodeIsEightGroupsOfFourFromTheUnambiguousAlphabet() {
        val code = RecoveryCode.generate()
        assertEquals(8, code.groups.size)
        assertTrue(code.groups.all { it.length == 4 })
        assertTrue(code.text.replace("-", "").all { it in RecoveryCode.ALPHABET })
        for (c in "ILOU") assertFalse(RecoveryCode.ALPHABET.contains(c))
        assertEquals(128, RecoveryCode.SECRET_BYTES * 8)
    }

    /** The vault's recovery wrapper is keyed from the code: HKDF-SHA256 as WebCrypto computes it, so a code made before the split still opens it. */
    @Test
    fun aKeyFromTheCodeIsHkdfOfItsBits() {
        val counting = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) = bytes.indices.forEach { bytes[it] = it.toByte() }
        }
        val code = RecoveryCode.generate(counting)
        val salt = ByteArray(16) { (0x10 + it).toByte() }
        val derived = code.deriveKey(salt, "pv1/kek/recovery".toByteArray(), 32)
        assertEquals("79db58e9feaf1e915a2112fe96f16dc5b817087458ce85c27d026731a7390b22", derived.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun theDisplayedTextParsesBackToTheSameSecret() {
        repeat(50) {
            val code = RecoveryCode.generate()
            val parsed = RecoveryCode.parse(code.text) as RecoveryCode.Parsed.Ok
            assertTrue(parsed.code.secret.contentEquals(code.secret))
        }
    }

    @Test
    fun parsingForgivesCaseSpacesAndLookAlikes() {
        repeat(20) {
            val code = RecoveryCode.generate()
            val sloppy = code.groups.joinToString(" ").lowercase().replace('0', 'o').replace('1', 'l')
            assertTrue(RecoveryCode.parse(sloppy) is RecoveryCode.Parsed.Ok)
        }
    }

    @Test
    fun anySingleMistypedCharacterFailsTheChecksum() {
        val text = RecoveryCode.generate().text.replace("-", "")
        for (i in text.indices) {
            val other = RecoveryCode.ALPHABET.first { it != text[i] }
            val typo = text.substring(0, i) + other + text.substring(i + 1)
            assertEquals("position $i", RecoveryCode.Parsed.BadChecksum, RecoveryCode.parse(typo))
        }
    }

    @Test
    fun lengthAndAlphabetProblemsAreNamed() {
        val text = RecoveryCode.generate().text
        assertEquals(RecoveryCode.Parsed.WrongLength(31), RecoveryCode.parse(text.dropLast(1)))
        assertEquals(RecoveryCode.Parsed.BadCharacter('U'), RecoveryCode.parse("U" + text.drop(1)))
        assertEquals(RecoveryCode.Parsed.WrongLength(0), RecoveryCode.parse(""))
    }

    @Test
    fun lastFourConfirmationIgnoresCase() {
        val code = RecoveryCode.generate()
        assertTrue(code.matchesLastFour(code.lastFour.lowercase()))
        assertFalse(code.matchesLastFour(code.groups.first()) && code.groups.first() != code.lastFour)
        assertFalse(code.matchesLastFour(""))
    }

    @Test
    fun theCodeNeverShowsUpInToString() {
        val code = RecoveryCode.generate()
        assertFalse(code.toString().contains(code.groups[0]))
        assertFalse("$code".contains(code.lastFour))
    }

    @Test
    fun partialEntryIsDashedEveryFourCharacters() {
        assertEquals("K7QM-2X", RecoveryCode.formatPartial("k7qm2x"))
        assertEquals("K7QM-2XTD", RecoveryCode.formatPartial("K7QM-2XTD"))
        assertEquals("0011", RecoveryCode.formatPartial("OoIl"))
    }

    @Test
    fun talkBackGetsCharactersOneByOne() {
        val code = RecoveryCode.generate()
        val first = code.forSpeech().first()
        assertEquals(code.groups.first().toList().joinToString(", "), first)
    }

    /** The shared vectors (`vectors/code`): a Vault code there is this secret's text, and reads back to it. */
    @Test
    fun theVaultCodesOfTheSharedVectorsAreTheseSecretsTexts() {
        val codes = JSONObject(File("../../vectors/code/codes.json").readText()).getJSONArray("codes")
        assertEquals(4, codes.length())
        for (i in 0 until codes.length()) {
            val c = codes.getJSONObject(i)
            val raw = c.getString("raw").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val code = RecoveryCode.generate(object : SecureRandom() {
                override fun nextBytes(bytes: ByteArray) {
                    raw.copyInto(bytes)
                }
            })
            assertEquals(c.getString("vault"), code.text)
            assertTrue((RecoveryCode.parse(c.getString("vault")) as RecoveryCode.Parsed.Ok).code.secret.contentEquals(raw))
        }
    }

    @Test
    fun codesAreRandom() {
        assertNotEquals(RecoveryCode.generate().text, RecoveryCode.generate().text)
    }
}
