package com.markfoundry.sealedbucket.oracle.diff

import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.oracle.vault.RecoveryCode

/** A case on which the subject and the oracle disagree, with what reproduces it: the seed, the case number and the input (keys left out). */
class Difference(val function: String, val seed: Long, val case: Int, val input: String, val oracle: String, val subject: String) {
    override fun toString() = "$function seed $seed case $case: $input | oracle: $oracle | subject: $subject"
}

class Report(val subject: String, val seeds: List<Long>) {
    val cases = LinkedHashMap<String, Int>()
    val skipped = LinkedHashMap<String, Int>()
    val differences = ArrayList<Difference>()

    /** Differences of a class already reported and waiting for a decision ([Known]), by class, with the first of each: counted, never agreement. */
    val known = LinkedHashMap<String, Int>()
    val knownFirst = LinkedHashMap<String, Difference>()

    fun count(function: String) = cases.merge(function, 1, Int::plus)
    fun skip(function: String) = skipped.merge(function, 1, Int::plus)
    val total get() = cases.values.sum()

    fun summary(): String = buildString {
        append("$subject against the oracle, seeds ${seeds.joinToString(",")}: $total cases, ${differences.size} differences\n")
        for ((f, n) in cases) append("  $f: $n${skipped[f]?.let { ", skipped $it" } ?: ""}\n")
        for ((f, n) in skipped) if (f !in cases) append("  $f: skipped $n\n")
        if (differences.isNotEmpty()) append("  differences by function: ${differences.groupingBy { it.function }.eachCount()}\n")
        for ((k, n) in known) append("  KNOWN $k: $n, first ${knownFirst.getValue(k)}\n")
        for (d in differences.take(60)) append("  DIFF $d\n")
        if (differences.size > 60) append("  ... ${differences.size - 60} more\n")
    }
}

/** Text as ASCII, every other character as \uXXXX: an input can be quoted exactly in a report. */
fun escape(t: String): String = buildString {
    for (ch in t) if (ch.code in 0x20..0x7e && ch != '\\') append(ch) else append("\\u%04x".format(ch.code))
}

private sealed interface Outcome {
    data class Value(val text: String) : Outcome
    data class Refused(val type: String) : Outcome
    data object Skipped : Outcome
}

private fun outcome(f: () -> String): Outcome = try {
    Outcome.Value(f())
} catch (e: Unsupported) {
    Outcome.Skipped
} catch (e: Exception) {
    Outcome.Refused(e.javaClass.simpleName)
}

/**
 * Runs every part of the differential [subject] has, for each seed: [perKind] random objects of each kind besides the sweep of every chunk
 * boundary, the tamper catalogue on the sweep and on every [tamperEvery]th object, ranged windows over the subject's originals, and
 * [perFunction] cases of each key, code and signing function. Agreement is equal bytes or both refusing (a refusal's type is not compared:
 * each side has its own exceptions).
 */
class Differential(private val subject: Subject, private val seeds: List<Long>, private val perKind: Int = 60, private val perFunction: Int = 2000, private val tamperEvery: Int = 8) {
    fun run(): Report {
        val report = Report(subject.name, seeds)
        for (seed in seeds) {
            val g = Gen(seed)
            if (subject is Containers) containers(subject, g, report)
            if (subject is KeyMaker) keys(subject, g, report)
            if (subject is Codes) codes(subject, g, report)
            if (subject is Signer) signing(subject, g, report)
        }
        return report
    }

    private fun compare(report: Report, function: String, seed: Long, case: Int, input: () -> String, oracle: Outcome, got: Outcome, known: (String, String) -> String? = { _, _ -> null }) {
        if (got is Outcome.Skipped || oracle is Outcome.Skipped) {
            report.skip(function)
            return
        }
        report.count(function)
        val same = when {
            oracle is Outcome.Refused && got is Outcome.Refused -> true
            else -> oracle == got
        }
        if (same) return
        val d = Difference(function, seed, case, input(), show(oracle), show(got))
        val k = known(show(oracle), show(got))
        if (k == null) {
            report.differences.add(d)
        } else {
            report.known.merge(k, 1, Int::plus)
            report.knownFirst.putIfAbsent(k, d)
        }
    }

    private fun show(o: Outcome) = when (o) {
        is Outcome.Value -> if (o.text.length > 700) "value of ${o.text.length} characters, sha ${o.text.hashCode()}" else escape(o.text)
        is Outcome.Refused -> "refused (${o.type})"
        Outcome.Skipped -> "skipped"
    }

    private fun digest(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).let(::hex)
    private fun openedText(o: Opened) = (o.meta?.let { "meta ${hex(it)} " } ?: "") + "plain ${digest(o.plain)} (${o.plain.size} bytes)"

    private val drawn = HashSet<String>()

    /** The kinds of the format, 1 to 6 (6: a batch of user data). */
    private val KINDS = CloudFormat.KIND_USER_DATA

    private fun containers(s: Containers, g: Gen, report: Report) {
        val cases = ArrayList<SealCase>()
        for (kind in 1..KINDS) {
            val chunk = CloudFormat.chunkSize(kind)
            for (size in g.boundaries(chunk)) {
                val id = g.idFor(kind)
                val meta = if (kind == CloudFormat.KIND_ORIGINAL) g.entryBlock(id, size) else null
                cases.add(SealCase(kind, g.ikmFor(kind), id, g.bytes(size), meta, g.salt(), g.writes(size, chunk), "kind $kind boundary size $size"))
            }
        }
        val sweep = cases.size
        for (i in 0 until perKind * KINDS) cases.add(g.sealCase(1 + i % KINDS, big = i % 20 == 0))
        // A block of exactly 2,046 bytes and one of 2,047 (refused by both).
        cases.add(g.sealCase(1, false).let { SealCase(1, it.ikm, it.id, it.plain, ByteArray(2046) { 'a'.code.toByte() }, it.salt, it.writes, "kind 1 block of 2046 bytes") })
        cases.add(g.sealCase(1, false).let { SealCase(1, it.ikm, it.id, it.plain, ByteArray(2047) { 'a'.code.toByte() }, it.salt, it.writes, "kind 1 block of 2047 bytes") })

        cases.forEachIndexed { i, c ->
            val input = { "${c.label}, writes ${c.writes.size}" }
            val expected = outcome { hex(Oracle.seal(c, c.salt)) }
            // Byte for byte: with the case's salt when the subject takes one, else the oracle seals again with the salt the subject drew.
            var subjectSealed: ByteArray? = null
            val got = outcome {
                val b = try {
                    s.seal(c, c.salt)
                } catch (_: Unsupported) {
                    s.seal(c, null)
                }
                subjectSealed = b
                hex(b)
            }
            val drew = subjectSealed?.takeIf { it.size >= CloudFormat.HEADER && !it.copyOfRange(8, 24).contentEquals(c.salt) }?.copyOfRange(8, 24)
            val oracleAgain = drew?.let { salt -> outcome { hex(Oracle.seal(c, salt)) } } ?: expected
            // A subject that draws its own salt is held to drawing a new one every time: the same salt twice reuses a key with the same counters.
            if (drew != null) compare(report, "fresh salt never repeats", g.seed, i, input, Outcome.Value("new"), Outcome.Value(if (drawn.add(hex(drew))) "new" else "repeated ${hex(drew)}"))
            compare(report, "seal", g.seed, i, input, oracleAgain, got)
            val mine = (expected as? Outcome.Value)?.let { Oracle.seal(c, c.salt) } ?: return@forEachIndexed
            compare(report, "open what the oracle sealed", g.seed, i, input, outcome { openedText(Oracle.open(c.kind, c.ikm, c.id, mine)) }, outcome { openedText(s.open(c.kind, c.ikm, c.id, mine)) })
            subjectSealed?.let { theirs ->
                // What the subject sealed opens in the oracle to the case's own content (an original whose block is no entry is refused by both readers).
                val want = if (c.kind == 1 && !isEntry(c.meta!!)) Outcome.Refused("not an entry") else Outcome.Value(openedText(Opened(c.meta, c.plain)))
                compare(report, "oracle opens what the subject sealed", g.seed, i, input, want, outcome { openedText(Oracle.open(c.kind, c.ikm, c.id, theirs)) })
                if (c.kind == CloudFormat.KIND_ORIGINAL) {
                    if (s is MetaBlocks) compare(report, "metadata block", g.seed, i, input, outcome { hex(Oracle.openMeta(c.ikm, c.id, theirs)) }, outcome { hex(s.openMeta(c.ikm, c.id, theirs)) })
                    if (c.plain.isNotEmpty() && isEntry(c.meta!!)) ranges(s, c, theirs, g, report, i)
                }
            }
            if ((i < sweep && c.plain.size <= 2 * CloudFormat.chunkSize(c.kind) + 1) || i % tamperEvery == 0) {
                for (t in Tamper.catalogue(c, mine, g)) {
                    val want = if (t.plain != null) outcome { openedText(Opened(null, t.plain)) } else Outcome.Refused("tampered")
                    // The oracle is held to the catalogue too: a tamper it opens is a hole in the catalogue, reported as a difference of the oracle.
                    compare(report, "tamper (oracle)", g.seed, i, { "${input()}: ${t.label}" }, want, outcome { openedText(Oracle.open(t.kind, t.ikm, t.id, t.bytes)) })
                    compare(report, "tamper", g.seed, i, { "${input()}: ${t.label}" }, want, outcome { openedText(s.open(t.kind, t.ikm, t.id, t.bytes)) })
                }
            }
        }
    }

    private fun isEntry(meta: ByteArray): Boolean = try {
        com.markfoundry.sealedbucket.oracle.backup.cloud.Utf8.strict(meta)?.let(com.markfoundry.sealedbucket.oracle.backup.cloud.CloudEntry::fromJson) != null
    } catch (_: Exception) {
        false
    }

    /** Windows at the chunk edges and anywhere: the oracle's ranged read over the subject's object, and the subject's own ranged parts. */
    private fun ranges(s: Containers, c: SealCase, sealed: ByteArray, g: Gen, report: Report, i: Int) {
        val size = c.plain.size.toLong()
        val chunk = CloudFormat.chunkSize(1).toLong()
        val edges = listOf(0L, 1L, chunk - 1, chunk, chunk + 1, 2 * chunk - 1, 2 * chunk, size - 2, size - 1).filter { it in 0 until size }
        val windows = ArrayList<Pair<Long, Long>>()
        for (a in edges) windows.add(a to minOf(size - 1, a + g.int(3).toLong()))
        windows.add(0L to size - 1)
        repeat(3) { val a = g.r.nextLong(size); windows.add(a to a + g.r.nextLong(size - a)) }
        windows.add(size - 1 to size)
        val head = sealed.copyOf(CloudFormat.dataStart(1))
        val length = sealed.size.toLong()
        for ((a, b) in windows) {
            val input = { "${c.label}: window $a to $b" }
            val want = if (b >= size) Outcome.Refused("outside") else Outcome.Value(hex(c.plain.copyOfRange(a.toInt(), b.toInt() + 1)))
            compare(report, "oracle ranged read of the subject's original", g.seed, i, input, want, outcome { hex(Oracle.rangedRead(c.ikm, c.id, head, length, a, b) { f, t -> sealed.copyOfRange(f.toInt(), t.toInt() + 1) }) })
            if (s is Ranges) {
                compare(report, "range plan", g.seed, i, input, outcome { Oracle.plan(size, a, b).joinToString("-") }, outcome { s.plan(size, a, b).joinToString("-") })
                val p = runCatching { Oracle.plan(size, a, b) }.getOrNull() ?: continue
                val answer = sealed.copyOfRange(p[0].toInt(), p[1].toInt() + 1)
                compare(report, "range decrypt", g.seed, i, input, want, outcome { hex(s.decrypt(c.ikm, head.copyOf(CloudFormat.HEADER), c.id, size, a, b, answer)) })
            }
        }
        if (s is Ranges) {
            val n = CloudFormat.chunkCount(size, chunk.toInt())
            for (k in listOf(0L, 1L, n - 2, n - 1, n).filter { it >= 0 }.distinct()) {
                val from = CloudFormat.chunkStart(1, k)
                val bytes = if (k < n) sealed.copyOfRange(from.toInt(), minOf(length, from + chunk + CloudFormat.TAG).toInt()) else ByteArray(CloudFormat.TAG)
                val header = sealed.copyOf(CloudFormat.HEADER)
                compare(report, "chunk", g.seed, i, { "${c.label}: chunk $k" }, outcome { hex(Oracle.openChunk(c.ikm, header, c.id, size, k, bytes)) }, outcome { hex(s.openChunk(c.ikm, header, c.id, size, k, bytes)) })
                // The same chunk asked as another index, or of an object one byte longer: its counter or last flag is then wrong.
                compare(report, "chunk at a wrong index", g.seed, i, { "${c.label}: chunk $k as ${k + 1}" }, outcome { hex(Oracle.openChunk(c.ikm, header, c.id, size, k + 1, bytes)) }, outcome { hex(s.openChunk(c.ikm, header, c.id, size, k + 1, bytes)) })
                compare(report, "chunk with a wrong size", g.seed, i, { "${c.label}: chunk $k of size ${size + chunk}" }, outcome { hex(Oracle.openChunk(c.ikm, header, c.id, size + chunk, k, bytes)) }, outcome { hex(s.openChunk(c.ikm, header, c.id, size + chunk, k, bytes)) })
            }
        }
    }

    private fun sourceKey(g: Gen): String = when (g.int(20)) {
        0 -> "a".repeat(65_535)
        1 -> "a".repeat(65_536)
        2 -> "é".repeat(32_767) + "a"
        3 -> "\ud800" + "a".repeat(65_533)
        4 -> ""
        else -> g.text(40)
    }

    private fun keys(s: KeyMaker, g: Gen, report: Report) {
        for (i in 0 until perFunction) {
            val m = g.ikmFor(1)
            val src = sourceKey(g)
            val (size, mod) = g.long() to g.long()
            val q = { "source key ${escape(src.take(60))}${if (src.length > 60) "... (${src.length} chars)" else ""}, size $size, mod $mod" }
            compare(report, "id", g.seed, i, q, outcome { hex(Oracle.id(m, src, size, mod)) }, outcome { hex(s.id(m, src, size, mod)) })
            val id = g.bytes(32)
            compare(report, "tag", g.seed, i, { "size $size, mod $mod" }, outcome { Oracle.tag(m, id, size, mod) }, outcome { s.tag(m, id, size, mod) })
            val target = if (g.chance(0.5)) "bucket:" + g.text(20) else g.text(30)
            compare(report, "stamp", g.seed, i, { "target ${escape(target)}" }, outcome { Oracle.stamp(m, target) }, outcome { s.stamp(m, target) })
            if (i % 10 == 0) {
                compare(report, "journal key", g.seed, i, { "M" }, outcome { hex(Oracle.journalKey(m)) }, outcome { hex(s.journalKey(m)) })
                compare(report, "shares key", g.seed, i, { "M" }, outcome { hex(Oracle.sharesKey(m)) }, outcome { hex(s.sharesKey(m)) })
            }
            val kind = 1 + g.int(5)
            val oid = g.idFor(kind)
            val header = CloudFormat.header(kind, g.salt()).also { if (g.chance(0.1)) it[g.int(8)] = (it[g.int(8)].toInt() xor 4).toByte() }
            compare(report, "object key", g.seed, i, { "kind $kind header ${hex(header.copyOf(8))}" }, outcome { hex(Oracle.objectKey(m, kind, oid, header)) }, outcome { hex(s.objectKey(m, kind, oid, header)) })
            val thumb = if (g.chance(0.3)) null else CloudFormat.header(CloudFormat.KIND_THUMB, g.salt())
            val original = CloudFormat.header(CloudFormat.KIND_ORIGINAL, g.salt())
            compare(report, "item keys", g.seed, i, { "thumb ${thumb != null}" }, outcome { Oracle.itemKeys(m, id, original, thumb).joinToString { it?.let(::hex) ?: "none" } }, outcome { s.itemKeys(m, id, original, thumb).joinToString { it?.let(::hex) ?: "none" } })
            val code = g.bytes(16)
            compare(report, "repo check", g.seed, i, { "code" }, outcome { Oracle.repoCheck(code) }, outcome { s.repoCheck(code) })
            if (i % 4 == 0) {
                val plain = when (g.int(8)) {
                    0 -> byteArrayOf(2) + g.bytes(32)
                    1 -> byteArrayOf(1) + g.bytes(31)
                    2 -> byteArrayOf(1) + g.bytes(33)
                    3 -> byteArrayOf(1) + ByteArray(32)
                    else -> byteArrayOf(1) + g.bytes(32)
                }
                val k = Oracle.seal(SealCase(4, code, ByteArray(32), plain, null, g.salt(), intArrayOf(plain.size), ""), null)
                val zeroM = plain.size == 33 && plain.drop(1).all { it == 0.toByte() }
                compare(report, "key object", g.seed, i, { "key object of ${plain.size} bytes, version ${plain[0]}, zero M $zeroM" }, outcome { hex(Oracle.openKeyObject(code, k)) }, outcome { hex(s.openKeyObject(code, k)) })
            }
        }
    }

    private fun recovery(code: ByteArray): RecoveryCode = RecoveryCode::class.java.getDeclaredConstructor(ByteArray::class.java).apply { isAccessible = true }.newInstance(code)

    private fun codes(s: Codes, g: Gen, report: Report) {
        g.fixedTypedCodes(Oracle.format(g.bytes(16)), recovery(g.bytes(16)).text).forEachIndexed { i, typed ->
            compare(report, "code parse (fixed)", g.seed, i, { "typed ${escape(typed)}" }, outcome { Oracle.parse(typed) }, outcome { s.parse(typed) }) { o, t -> Known.code(typed, o, t, s.rawBindings) }
        }
        for (i in 0 until perFunction) {
            val code = g.bytes(16)
            val text = Oracle.format(code)
            compare(report, "code format", g.seed, i, { "code" }, Outcome.Value(text), outcome { s.format(code) })
            val typed = g.typedCode(text, recovery(g.bytes(16)).text)
            compare(report, "code parse", g.seed, i, { "typed ${escape(typed)}" }, outcome { Oracle.parse(typed) }, outcome { s.parse(typed) }) { o, t -> Known.code(typed, o, t, s.rawBindings) }
        }
    }

    private fun signing(s: Signer, g: Gen, report: Report) {
        val cases = g.fixedSignCases() + (0 until perFunction).map { g.signCase(it) }
        val got = s.signAll(cases)
        cases.forEachIndexed { i, c ->
            val input = { "${c.label}: ${c.method} path ${escape(c.path)} query ${c.query.joinToString { escape(it.first) + "=" + escape(it.second) }} headers ${c.headers.joinToString { escape(it.first) + ": " + escape(it.second) }} region ${escape(c.region)} date ${c.date} payload ${c.payload.take(8)}" }
            compare(report, "sign", g.seed, i, input, outcome { Oracle.sign(c).toString() }, outcome { got[i].getOrThrow().toString() }) { _, t -> Known.sign(c, t) }
        }
        val pre = g.fixedPresignCases() + (0 until perFunction / 4).map { g.presignCase(it) }
        val gotPre = s.presignAll(pre)
        pre.forEachIndexed { i, c ->
            val input = { "${c.label}: host ${escape(c.host)} path ${escape(c.path)} region ${escape(c.region)} date ${c.date} expires ${c.expires}" }
            compare(report, "presign", g.seed, i, input, outcome { Oracle.presign(c).toString() }, outcome { gotPre[i].getOrThrow().toString() }) { o, t -> Known.presign(c, o, t) }
        }
    }
}
