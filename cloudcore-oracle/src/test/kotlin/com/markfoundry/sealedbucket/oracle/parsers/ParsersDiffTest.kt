package com.markfoundry.sealedbucket.oracle.parsers

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Stage 1b's evidence (tmp/rust-wiring-plan.md section 1.1, change 1): the Rust core's text readers against the Kotlin ones, on a seeded corpus,
 * for the index (an entry line, a segment), the share manifest and link, a presigned address, Content-Range and the object header. Three readers
 * answer each case: Kotlin with the JVM's org.json (what the unit tests see), Kotlin with Android's org.json (what the phone ran), and Rust
 * through the gcb host. Every difference must be one of [ParserKnown]'s classes; a writer's own output must read back as written on all three.
 * The readers are switched to Rust now, so [KotlinParsers] reads through the oracle's copies of the old Kotlin. A fourth, P, is the package as the
 * app calls it ([PackageParsers]: the wrappers and the bindings over the same core): it must equal R on every case, and no class explains a
 * difference of P from R.
 *
 *   cloudcore-oracle/build-host.sh, then ./gradlew :cloudcore-oracle:test --tests '*ParsersDiffTest*' -Poracle.gcb=<path> -Poracle.seeds=1,2,3 -Poracle.cases=2500
 */
class ParsersDiffTest {
    private val seeds: List<Long> = System.getProperty("oracle.seeds")?.split(",")?.map { it.trim().toLong() } ?: listOf(1L)
    private val perParser = System.getProperty("oracle.cases")?.toInt() ?: 2500
    private val work = File(System.getProperty("oracle.work") ?: "build/oracle-work", "parsers")
    private val out = File(System.getProperty("oracle.root") ?: ".", "../tmp/p1-out")

    private val parsers: List<Pair<String, (Gen) -> Case>> = listOf(
        "line" to Gen::line, "segment" to Gen::segment, "manifest" to Gen::manifest, "link" to Gen::link, "url" to Gen::url,
        "range" to Gen::range, "starts" to Gen::starts, "header" to Gen::header, "json" to Gen::json,
    )

    @Test
    fun theRustReadersAgreeWithTheKotlinOnes() {
        val gcb = System.getProperty("oracle.gcb")
        assumeTrue("no -Poracle.gcb: build it with cloudcore-oracle/build-host.sh", gcb != null)
        val jvm = Kotlin(javaClass.classLoader)
        val androidLoader = AndroidJson.loader(work)
        assertNotNull("Android's org.json (layoutlib.jar) is needed: the phone parses with it", androidLoader)
        // The two Kotlin copies must really differ in their org.json: org.json.JSON is Android's own class.
        androidLoader!!.loadClass("org.json.JSON")
        check(runCatching { javaClass.classLoader.loadClass("org.json.JSON") }.isFailure) { "the tests' org.json is Android's" }
        val android = Kotlin(androidLoader)
        val rust = Rust(File(gcb!!), work)
        val pkg = PackageParsers()
        val tally = Tally()
        for (seed in seeds) {
            val gen = Gen(seed, jvm, android)
            for ((name, make) in parsers) {
                var left = perParser
                while (left > 0) {
                    val chunk = List(minOf(100, left)) { make(gen) }
                    left -= chunk.size
                    val j = jvm.answer(chunk)
                    val a = android.answer(chunk)
                    val twins = chunk.filter { it.rustTwin }
                    val rs = rust.answer(twins).iterator()
                    for ((i, c) in chunk.withIndex()) tally.add(name, seed, c, j[i], a[i], if (c.rustTwin) rs.next() else null, pkg.answer(c))
                }
            }
        }
        out.mkdirs()
        val report = tally.report(seeds, perParser)
        File(out, "diff-" + seeds.joinToString("-") + ".txt").writeText(report)
        println(report)
        assertEquals("unexplained differences or misread writer output (see ${out.path})", 0, tally.unexplained)
    }
}

/** What one reader said of one case: the first token of its answer (the verdict). */
private fun verdict(answer: String?): String = answer?.substringBefore(' ') ?: "~"

/** Counts and groups: per parser, verdicts, differences by class, and the shortest example of each. */
class Tally {
    private class Group(var count: Int = 0, var example: Case? = null, var answers: String = "", val seeds: MutableSet<Long> = sortedSetOf())

    private val cases = LinkedHashMap<String, Int>()
    private val twinless = LinkedHashMap<String, Int>()
    private val packaged = LinkedHashMap<String, Int>()
    private val written = LinkedHashMap<String, Int>()
    private val verdicts = LinkedHashMap<String, MutableMap<String, Int>>()
    private val groups = LinkedHashMap<String, Group>()
    var unexplained = 0
        private set

    private val styleTags = Regex("""^(esc-.*|tier[12]|.*-writer|spelling|header|presigned|line|value)$""")

    fun add(parser: String, seed: Long, c: Case, j: String, a: String, r: String?, p: String? = null) {
        cases.merge(parser, 1, Int::plus)
        if (r == null) twinless.merge(parser, 1, Int::plus)
        if (p != null && r != null) packaged.merge(parser, 1, Int::plus)
        // The package (wrappers and bindings) over the same core as the host: any difference is theirs, and nothing explains it.
        if (p != null && r != null && p != r) {
            unexplained++
            val g = groups.getOrPut("$parser | UNEXPLAINED | P != R: the package's wrappers or bindings | ") { Group() }
            g.count++
            g.seeds += seed
            if (g.example == null || size(c) < size(g.example!!)) {
                g.example = c
                g.answers = "P: ${p.take(200)}\n      R: ${r.take(200)}"
            }
        }
        if (c.expected != null) written.merge(parser, 1, Int::plus)
        verdicts.getOrPut(parser) { sortedMapOf() }.merge(verdict(a), 1, Int::plus)
        // The url corpus also holds ParserKnown's copy of the Rust check to the real one, so class C5 is told by what Rust really does.
        val model = parser == "url" && r != null && ParserKnown.rustIsObjectUrl(String(c.input, Charsets.UTF_8), c.args[0]) != (r == "T")
        val misread = model || c.expected != null && (j != c.expected || a != c.expected || (r != null && r != c.expected))
        val differ = j != a || (r != null && (r != a || r != j))
        if (!misread && !differ) return
        val known = if (model) null else ParserKnown.classOf(parser, c, j, a, r)
        if (known == null) unexplained++
        val relation = "J=${verdict(j)} A=${verdict(a)} R=${verdict(r)}" + (if (model) " MODEL" else if (misread) " MISREAD" else "") + (if (verdict(j) == verdict(a) && j != a) " (fields J/A)" else "") +
            (if (r != null && verdict(r) == verdict(a) && r != a) " (fields R/A)" else "")
        val tags = c.tags.filterNot { styleTags.matches(it) }.distinct().sorted().joinToString(",")
        val key = "$parser | ${known?.id ?: "UNEXPLAINED"} | $relation | $tags"
        val g = groups.getOrPut(key) { Group() }
        g.count++
        g.seeds += seed
        if (g.example == null || size(c) < size(g.example!!)) {
            g.example = c
            g.answers = "J: ${j.take(200)}\n      A: ${a.take(200)}\n      R: ${r?.take(200)}"
        }
    }

    private fun size(c: Case) = c.kotlinText?.length ?: c.input.size

    fun report(seeds: List<Long>, perParser: Int): String = buildString {
        appendLine("Parsers differential, seeds ${seeds.joinToString(",")}, $perParser cases a parser a seed")
        for ((p, n) in cases) {
            val v = verdicts.getValue(p).entries.joinToString(" ") { "${it.key}=${it.value}" }
            appendLine("$p: $n cases (no Rust twin: ${twinless[p] ?: 0}, a writer's own output: ${written[p] ?: 0}, package against Rust: ${packaged[p] ?: 0}); Android verdicts $v")
        }
        appendLine("unexplained: $unexplained")
        for (k in ParserKnown.all) appendLine("  ${k.id} (${k.parsers.joinToString(",")}): ${k.why}")
        appendLine()
        for ((key, g) in groups.entries.sortedWith(compareBy({ it.key.substringBefore(" |") }, { -it.value.count }))) {
            val c = g.example!!
            appendLine("[${g.count}] $key  (seeds ${g.seeds.joinToString(",")})")
            appendLine("      in: ${show(c)}" + (if (c.args.isNotEmpty()) "  args ${c.args}" else ""))
            appendLine("      ${g.answers}")
        }
    }

    companion object {
        /** An input for the eye: text with its invisible characters as \u{..}, bytes that are not UTF-8 as hex. */
        fun show(c: Case, max: Int = 400): String {
            val text = c.kotlinText ?: com.markfoundry.sealedbucket.oracle.diff.GcbHost.strictUtf8(c.input) ?: return "hex " + c.input.take(max / 2).joinToString("") { "%02x".format(it.toInt() and 0xFF) } + if (c.input.size > max / 2) "... (${c.input.size} bytes)" else ""
            val s = StringBuilder()
            for (ch in text.take(max)) {
                if (ch < ' ' || ch in '\u007f'..'\u00a0' || ch == '\u2028' || ch == '\u2029' || ch == '\ufeff' || ch.isSurrogate() || ch == '\u3000' || ch == '\u0085') s.append("\\u{%04x}".format(ch.code)) else s.append(ch)
            }
            if (text.length > max) s.append("... (${text.length} chars)")
            return s.toString()
        }
    }
}
