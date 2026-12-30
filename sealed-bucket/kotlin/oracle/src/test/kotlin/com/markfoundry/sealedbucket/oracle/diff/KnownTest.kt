package com.markfoundry.sealedbucket.oracle.diff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The known classes are narrow: each named edge case matches its own class, and a plain request, code or key object matches none. */
class KnownTest {
    private val cases = Gen(5).fixedSignCases().associateBy { it.label }

    private fun classOf(label: String) = Known.sign(cases.getValue(label))?.substringBefore(' ')

    @Test
    fun eachSigningEdgeCaseHasItsOwnClassAndAPlainRequestNone() {
        assertNull(classOf("plain"))
        assertNull(classOf("value ends with U+00A0"))
        assertNull(classOf("value ends with U+3000"))
        assertNull(classOf("value ends with a tab"))
        assertNull(classOf("inner spaces"))
        assertNull(classOf("lone surrogate in the path"))
        assertEquals("S1", classOf("value ends with U+001F"))
        assertEquals("S1", classOf("value starts with U+001C"))
        assertEquals("S1", classOf("value starts with U+0085"))
        assertEquals("S2", classOf("non-ASCII capital in a name"))
        assertEquals("S3", classOf("names U+FFFD and U+1F600"))
        assertEquals("S4", classOf("date with a letter"))
    }

    @Test
    fun aRefusalOfADateRustRefusesIsS4EvenWithAnOddNameBesideIt() {
        // Pinned from seed 1798593588939 sign case 1812: a capital Omega in a name (S2's input) and a date with a letter (S4's). The package
        // refused for the date, so the class is S4 and the package's "no S2" holds; the same case signed by both sides is still S2.
        val plain = cases.getValue("plain")
        val both = SignCase(plain.keyId, plain.sk, plain.region, "POST", "/", plain.query, plain.headers + ("X-Amz-Meta-\u03a9" to "v"), plain.payload, "197x0404T162044Z", "S2 and S4")
        assertEquals("S4", Known.sign(both, "refused (IllegalArgumentException)")?.substringBefore(' '))
        assertEquals("S2", Known.sign(both, "Signed(signature=${"a".repeat(64)})")?.substringBefore(' '))
        assertEquals("S2", Known.sign(both)?.substringBefore(' '))
    }

    @Test
    fun presignAndCodeClassesNeedTheirOwnInputAndAnswers() {
        val p = Gen(5).fixedPresignCases().associateBy { it.label }
        val same = "Presigned(url=x, signature=${"a".repeat(64)})"
        val other = "Presigned(url=x, signature=${"b".repeat(64)})"
        assertNull(Known.presign(p.getValue("plain"), same, other))
        assertEquals("S5", Known.presign(p.getValue("host with spaces around"), same, same)?.substringBefore(' '))
        // Another signature for a spaced host is not S5: a signing bug must still show.
        assertNull(Known.presign(p.getValue("host with spaces around"), same, other))
        assertEquals("S4", Known.presign(p.getValue("date with a letter"), same, "refused (Refused)")?.substringBefore(' '))

        // C1 (a Vault code with a CR) is fixed in Rust: the same answers are a difference again.
        assertNull(Known.code("\r\nabc\r\n", Verdict.CHECKSUM, Verdict.VAULT, rawBindings = true))
        assertEquals("C2", Known.code("ab\ud800c", "char:U+D800", "refused (MalformedInputException)", rawBindings = true)?.substringBefore(' '))
        assertNull(Known.code("ab😀c", "char:U+D83D", "refused (MalformedInputException)", rawBindings = true))
        assertEquals("C3", Known.code("ab😀c", "char:U+D83D", "char:U+1F600", rawBindings = true)?.substringBefore(' '))
        assertNull(Known.code("abc", "char:U+0041", "char:U+0042", rawBindings = true))
        // Behind a Kotlin wrapper (the package after the swap) the same answers are differences: a pasted lone surrogate must not throw.
        assertNull(Known.code("ab\ud800c", "char:U+D800", "refused (MalformedInputException)", rawBindings = false))
        assertNull(Known.code("ab😀c", "char:U+D83D", "char:U+1F600", rawBindings = false))
    }
}
