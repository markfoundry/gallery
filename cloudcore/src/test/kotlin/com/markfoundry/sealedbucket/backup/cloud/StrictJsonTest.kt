package com.markfoundry.sealedbucket.backup.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The validator is plain Kotlin, so it is tested **on its own**: what the JVM's `org.json` happens to refuse (a key twice, a leading zero) is not what keeps Android's lenient parser
 * from reading it, so a test through the parser proves nothing about the phone.
 */
class StrictJsonTest {
    private fun valid(vararg texts: String) = texts.forEach { assertTrue("[$it] is strict JSON", StrictJson.isValid(it)) }
    private fun invalid(vararg texts: String) = texts.forEach { assertFalse("[$it] is not", StrictJson.isValid(it)) }

    @Test
    fun strictJsonOfEveryShapeIsValid() {
        valid(
            "{}", "[]", "{\"a\":1}", " { \"a\" : [ 1 , 2 , { \"b\" : null } ] } ", "\t\r\n{\"a\":true,\"b\":false}", "0", "-0", "10", "-12", "1.5", "-0.25", "1e5", "1E+5", "1e-5", "2.5e10",
            "\"\"", "\"a\"", "\"\\\" \\\\ \\/ \\b \\f \\n \\r \\t \\u0041 \\uD83D\\uDE00\"", "true", "false", "null", "[[[]]]", "{\"a\":{\"b\":{\"c\":1}}}", "{\"a\":1,\"b\":2}", "\"é\"",
        )
    }

    @Test
    fun aKeyTwiceInOneObjectIsRefusedEvenWhenSpelledWithAnEscape() {
        invalid("{\"a\":1,\"a\":2}", "{\"a\":1,\"\\u0061\":2}", "{\"a\":{\"b\":1,\"b\":2}}", "[{\"a\":1,\"a\":1}]")
        // The same key in two different objects is not a repeat.
        valid("{\"a\":{\"a\":1},\"b\":{\"a\":2}}", "[{\"a\":1},{\"a\":1}]")
    }

    @Test
    fun numbersAreWrittenAsJsonWritesThemAndNotAsAndroidReadsThem() {
        invalid("010", "00", "-01", "0x10", "0X1F", "+1", ".5", "5.", "1.e3", "1e", "1e+", "-", "--1", "1 2", "0b1", "1_000", "NaN", "Infinity", "-Infinity", "01.5")
    }

    @Test
    fun bareWordsSingleQuotesAndOtherSeparatorsAreRefused() {
        invalid(
            "abc", "{a:1}", "{\"a\":abc}", "{'a':1}", "{\"a\":'x'}", "{\"a\":1;\"b\":2}", "{\"a\"=1}", "{\"a\"=>1}", "{\"a\":1 \"b\":2}", "[1;2]", "[1 2]",
            "True", "NULL", "tru", "nul", "{\"a\":undefined}", "{\"a\"}", "{\"a\":}", "{:1}", "{1:1}", "{\"a\":1,}", "[1,]", "[,1]", "{,}", ",",
        )
    }

    @Test
    fun commentsTrailingTextAndUnfinishedTextAreRefused() {
        invalid(
            "{} // c", "{} # c", "{/* c */}", "/* c */ {}", "{\"a\":1} x", "{}{}", "{} []", "", " ", "{", "[", "{\"a\"", "{\"a\":", "{\"a\":1", "[1", "\"abc", "{\"a\":\"b}",
        )
    }

    @Test
    fun stringsRefuseBadEscapesAndRawControlCharacters() {
        invalid("\"\\q\"", "\"\\u12\"", "\"\\u12G4\"", "\"\\", "\"a\tb\"", "\"a\nb\"", "\"\u0000\"", "\"\\x41\"", "\"\\'\"", "\"\\0\"")
    }

    @Test
    fun nestingDeeperThanTheLimitIsRefused() {
        val ok = StrictJson.MAX_DEPTH
        valid("[".repeat(ok) + "]".repeat(ok), "{\"a\":".repeat(ok) + "1" + "}".repeat(ok))
        // The limit is in levels: 16 are accepted (a scalar inside the sixteenth is fine), 17 and 18 are not.
        assertEquals(16, ok)
        invalid("[".repeat(17) + "]".repeat(17), "{\"a\":".repeat(17) + "1" + "}".repeat(17), "[".repeat(18) + "]".repeat(18), "{\"a\":".repeat(18) + "1" + "}".repeat(18))
        valid("[".repeat(16) + "1" + "]".repeat(16), "[[[[[[[[[[[[[[[{}]]]]]]]]]]]]]]]")
        invalid("[[[[[[[[[[[[[[[[{}]]]]]]]]]]]]]]]]")
        // A hostile depth does not overflow the stack.
        invalid("[".repeat(100_000))
    }
}
