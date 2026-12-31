package com.markfoundry.sealedbucket.oracle.parsers

import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareLink
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * One smallest input per difference class of [ParserKnown], and the inputs on either side of each class's edge, with what each of the three
 * readers says (J: Kotlin on the JVM's org.json, A: Kotlin on Android's, both the oracle's copies of the old readers; R: Rust). The report quotes
 * these; a change in any reader turns one red.
 */
class ParserClassesTest {
    private val work = File(System.getProperty("oracle.work") ?: "build/oracle-work", "parser-classes")
    private val id = "a".repeat(64)

    private fun readers(): Triple<Kotlin, Kotlin, Rust> {
        val gcb = System.getProperty("oracle.gcb")
        assumeTrue("no -Poracle.gcb: build it with kotlin/oracle/build-host.sh", gcb != null)
        val android = AndroidJson.loader(work)
        assumeTrue("no layoutlib.jar", android != null)
        return Triple(Kotlin(javaClass.classLoader), Kotlin(android!!), Rust(File(gcb!!), work))
    }

    /** Each case with its "J A R" verdicts (first tokens). */
    private fun check(rows: List<Pair<Case, String>>) {
        val (jvm, android, rust) = readers()
        val cases = rows.map { it.first }
        val j = jvm.answer(cases)
        val a = android.answer(cases)
        val r = rust.answer(cases)
        val said = cases.indices.map { i -> listOf(j[i], a[i], r[i]).joinToString(" ") { it.substringBefore(' ') } }
        assertEquals(rows.joinToString("\n") { Tally.show(it.first, 120) + "  ->  " + it.second }, rows.map { it.second }, said)
    }

    private fun line(text: String) = Case("line", text.toByteArray())
    private fun json(text: String) = Case("json", text.toByteArray())
    private fun url(u: String, name: String = "o/$id") = Case("url", u.toByteArray(), listOf(name))

    @Test
    fun c1LoneSurrogateEscapesAreDamageOnlyInRust() = check(
        listOf(
            json("\"\\ud800\"") to "T T F",
            json("\"\\udc00\\ud800\"") to "T T F",
            json("\"\\ud83d\\ude00\"") to "T T T",
            line("{\"id\":\"$id\",\"n\":\"\\ud800\",\"s\":1}") to "E E D",
            line("{\"id\":\"$id\",\"n\":\"\\ud83d\\ude00\",\"s\":1}") to "E E E",
            Case("segment", "{\"seg\":1,\"seq\":1,\"x\":\"\\udfff\"}\n{\"id\":\"$id\",\"n\":\"x\",\"s\":1}".toByteArray()) to "S S U",
        ),
    )

    @Test
    fun c2MinusZeroIsDamageOnlyOnTheJvm() = check(
        listOf(
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":-0}") to "D E E",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":0}") to "E E E",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"q\":-0}") to "E E E",
            Case("segment", "{\"seg\":1,\"seq\":-0}".toByteArray()) to "U U U",
        ),
    )

    @Test
    fun c3AnInfiniteNumberInAnObjectIsDamageOnlyOnAndroid() = check(
        listOf(
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"q\":1e400}") to "E D E",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"q\":{\"r\":-1e400}}") to "E D E",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"q\":[1e400]}") to "E E E",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"q\":1e308}") to "E E E",
            Case("segment", "{\"seg\":1,\"seq\":1,\"q\":1e400}".toByteArray()) to "S U S",
        ),
    )

    @Test
    fun c4AnAddressPast4096BytesIsRefusedOnlyByRust() {
        val share = ShareId.parse("b".repeat(32))!!
        fun link(length: Int): Case {
            val base = "https://h.example.org/b/s/${share.hex}?x="
            val text = ShareLink.presigned("https://v.example.org", ByteArray(32) { 7 }, share, base + "y".repeat(length - base.length)).text
            return Case("link", text.substringAfter("/#").toByteArray(), kotlinText = text)
        }
        check(listOf(link(4096) to "L L L", link(4097) to "L L X"))
    }

    /** Before stage 1b Rust took the five refused here (F F T); its check now refuses what java.net.URI refuses. */
    @Test
    fun c5AddressesJavaNetUriRefusesAreRefusedByRustToo() = check(
        listOf(
            url("https://h.example.org/b/o/$id?X-Amz-Signature=00") to "T T T",
            url("https://h_x.example.org/b/o/$id") to "F F F",
            url("https://h.example.org/%zz/o/$id") to "F F F",
            url("https://h.example.org/a|b/o/$id") to "F F F",
            url("https://h\u00e9.org/b/o/$id") to "F F F",
            url("https://h.example.org:abc/b/o/$id") to "F F F",
            url("https://h.example.org/a b/o/$id") to "F F F",
            url("https://h.example.org/b/o/$id#f") to "F F F",
            url("https://u@h.example.org/b/o/$id") to "F F F",
        ),
    )

    /** What is left of C5: the three forms only java.net.URI takes, beside the edges where both agree (an IPv4 host, ports, a last label of a digit). */
    @Test
    fun c5RustIsStricterOnlyOnFormsNoPresignerWrites() = check(
        listOf(
            url("https://[::1]/b/o/$id") to "T T F",
            url("https://h.example.org/b\u00e9/o/$id") to "T T F",
            url("https://h.example.org/b/o/$id?a=[1]") to "T T F",
            url("https://127.0.0.1:4000/b/o/$id") to "T T T",
            url("https://h.example.org:/b/o/$id") to "T T T",
            url("https://h.example.org:2147483647/b/o/$id") to "T T T",
            url("https://h.example.org:2147483648/b/o/$id") to "F F F",
            url("https://x.1y/b/o/$id") to "F F F",
            url("https://1.2.3.256/b/o/$id") to "F F F",
            url("https://h.example.org./b/o/$id") to "T T T",
        ),
    )

    @Test
    fun c6AKindTheFormatDoesNotKnowThrowsAnotherExceptionInKotlin() = check(
        listOf(
            // Kind 6 (a batch of user data) is a kind now: its own header is read by all three, and 7 is the first the format does not know.
            Case("header", byteArrayOf(0x47, 0x43, 0x42, 1, 6, 16, 0, 0) + ByteArray(16), listOf("6")) to "H H H",
            Case("header", byteArrayOf(0x47, 0x43, 0x42, 1, 7, 16, 0, 0) + ByteArray(16), listOf("7")) to "XI XI X",
            Case("header", byteArrayOf(0x47, 0x43, 0x42, 1, 3, 16, 0, 0) + ByteArray(16), listOf("6")) to "X X X",
            Case("header", byteArrayOf(0x47, 0x43, 0x42, 1, 6, 16, 0, 0) + ByteArray(16), listOf("3")) to "X X X",
            Case("header", byteArrayOf(0x47, 0x43, 0x42, 1, 6, 20, 0, 0) + ByteArray(16), listOf("6")) to "X X X",
            Case("header", byteArrayOf(0x47, 0x43, 0x42, 1, 3, 16, 0, 0) + ByteArray(16), listOf("3")) to "H H H",
        ),
    )

    /** What spec/FORMAT.md section 5 promises, read the same by all three. */
    @Test
    fun theDocumentedRulesHoldOnAllThree() = check(
        listOf(
            json("[" .repeat(16) + "]".repeat(16)) to "T T T",
            json("[" .repeat(17) + "]".repeat(17)) to "F F F",
            json("{\"s\":1,\"\\u0073\":2}") to "F F F",
            json("{\"a\":[{\"b\":1,\"\\u0062\":2}]}") to "F F F",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"q\":{\"b\":1,\"b\":2}}") to "D D D",
            json("\ufeff{}") to "F F F",
            json("{\"a\":\"\\/\"}") to "T T T",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"v\":2}") to "N N N",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"h256\":\"\"}") to "D D D",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1,\"h256\":null}") to "E E E",
            line("{\"id\":\"$id\",\"n\":\"x\",\"s\":1e2}") to "D D D",
            Case("segment", "\n \t\r\n{\"seq\":2,\"seg\":1}\r\n{\"id\":\"$id\",\"n\":\"x\",\"s\":1}\r\n".toByteArray()) to "S S S",
            Case("segment", "{\"seg\":1,\"seq\":2147483648}".toByteArray()) to "U U U",
            Case("range", "  BYTES   0-2087/5000 ".toByteArray(), listOf("0", "2087", "5000")) to "T T T",
            Case("range", "bytes\t0-2087/5000".toByteArray(), listOf("0", "2087", "5000")) to "F F F",
            Case("range", "bytes 00-2087/5000".toByteArray(), listOf("0", "2087", "5000")) to "F F F",
            Case("range", "bytes 0-2087/*".toByteArray(), listOf("0", "2087", "5000")) to "F F F",
        ),
    )
}
