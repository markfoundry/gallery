package com.markfoundry.sealedbucket.oracle.parsers

import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareLink
import com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.SigV4
import java.security.MessageDigest
import java.util.Base64
import kotlin.random.Random

/** One file's entry, as the app holds it before writing (CloudEntry's fields). */
data class Spec(
    val id: String, val name: String, val folder: String, val mime: String, val size: Long, val mod: Long, val taken: Long, val w: Int, val h: Int,
    val p: Boolean, val sha: String?, val th: Boolean, val at: Long, val rb: Boolean,
) {
    /** The canonical text a reader answers for it (and the spec [KotlinParsers.write] takes). */
    fun canonical(withHash: Boolean = true): String = listOf(
        "E", id, t(name), t(folder), t(mime), size, mod, taken, w, h, bit(p), (if (withHash) sha else null)?.let(::t) ?: "-", bit(th), at, bit(rb),
    ).joinToString(" ")

    /** The fields in [com.markfoundry.sealedbucket.backup.cloud.CloudEntry.toJson]'s order. */
    fun fields(withHash: Boolean = true): List<Field> = listOfNotNull(
        Field("v", JNum("1")), Field("id", JStr(id)), Field("n", JStr(name)), Field("d", JStr(folder)), Field("m", JStr(mime)), Field("s", JNum("$size")),
        Field("mod", JNum("$mod")), Field("t", JNum("$taken")), Field("w", JNum("$w")), Field("h", JNum("$h")), Field("p", JBool(p)),
        sha?.takeIf { withHash }?.let { Field("h256", JStr(it)) }, Field("th", JBool(th)), Field("at", JNum("$at")), if (rb) Field("rb", JBool(true)) else null,
    )

    companion object {
        private val b64 = Base64.getUrlEncoder().withoutPadding()
        fun t(s: String): String = b64.encodeToString(s.toByteArray(Charsets.UTF_8))
        private fun bit(b: Boolean) = if (b) "1" else "0"
    }
}

fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

/**
 * The seeded corpus. Valid inputs come from the app's own writers (the JVM's and Android's org.json through [jvm] and [android], the manifest's
 * and the link's hand writers, the presigner), then go through mutations: key order, unknown and duplicate keys, white space, escapes, numbers,
 * null and missing fields, lengths, cuts, the version.
 */
class Gen(seed: Long, private val jvm: Kotlin, private val android: Kotlin?) {
    private val r = Random(seed)
    private val p = Pieces(r)
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    private fun utf8(s: String) = s.toByteArray(Charsets.UTF_8)

    fun spec(): Spec = Spec(
        id = p.hex(32), name = p.name(), folder = if (p.chance(0.7)) "DCIM/" + p.text(4) + "/" else p.text(), mime = p.pick(listOf("image/jpeg", "video/mp4", "", "image/heic", p.text(3))),
        size = p.size(), mod = p.long(), taken = p.long(), w = p.int(), h = p.int(), p = p.chance(0.2), sha = if (p.chance(0.6)) p.hex(32) else null,
        th = p.chance(0.7), at = p.long(), rb = p.chance(0.1),
    )

    private fun style(newlines: Boolean = true): Style {
        val esc = p.pick(Esc.entries)
        return when (r.nextInt(3)) {
            0 -> Style(esc, r)
            1 -> Style(esc, r, if (newlines) Style.JSON_SPACE_NL else Style.JSON_SPACE, 0.3)
            else -> Style(esc, r, Style.JSON_SPACE, 0.05)
        }
    }

    // ---- object mutations (an entry, a segment's first line, a manifest, an item) -------------------------------------------------------

    private fun numberField(o: List<Field>): Int? = o.indices.filter { o[it].value is JNum }.takeIf { it.isNotEmpty() }?.let(p::pick)

    private fun stringField(o: List<Field>): Int? = o.indices.filter { o[it].value is JStr }.takeIf { it.isNotEmpty() }?.let(p::pick)

    /** One mutation of [o]'s fields, and its tag. [required] are fields whose loss is damage, [ints] the integer fields, [texts] the string ones. */
    fun mutate(o: List<Field>, depth: Int = 1): Pair<List<Field>, String> {
        val f = o.toMutableList()
        fun at() = r.nextInt(f.size.coerceAtLeast(1))
        return when (r.nextInt(14)) {
            0 -> f.shuffled(r) to "order"
            1 -> f.apply { add(r.nextInt(size + 1), Field(p.pick(p.keys), p.value(3))) } to "unknown"
            2 -> {
                val levels = p.pick(listOf(13, 14, 15, 16, 17))
                f.apply { add(r.nextInt(size + 1), Field("deep", p.nested(levels - depth))) } to "deep$levels"
            }
            3 -> if (f.isEmpty()) f to "none" else f.apply { val x = this[at()]; add(r.nextInt(size + 1), x.copy(value = p.value(1))) } to "dupkey"
            4 -> if (f.isEmpty()) f to "none" else f.apply {
                val i = at()
                val k = this[i].key
                // The same key in another spelling: its first code point as \uXXXX (both halves of a pair).
                if (k.isNotEmpty()) {
                    val head = k.substring(0, k.offsetByCodePoints(0, 1))
                    add(r.nextInt(size + 1), Field(k, p.value(1), "\"" + head.map { "\\u%04x".format(it.code) }.joinToString("") + JsonText.str(k.substring(head.length), Style(Esc.MINIMAL, r)).drop(1)))
                }
            } to "dupescaped"
            5 -> if (f.isEmpty()) f to "none" else f.apply { removeAt(at()) } to "drop"
            6 -> if (f.isEmpty()) f to "none" else f.apply { val i = at(); this[i] = this[i].copy(value = JNull) } to "null"
            7 -> if (f.isEmpty()) f to "none" else f.apply { val i = at(); this[i] = this[i].copy(value = p.pick(listOf(JStr("5"), JBool(true), JArr(emptyList()), JObj(emptyList()), JNum("5"), JStr("")))) } to "retype"
            8 -> numberField(f)?.let { i -> f.apply { this[i] = this[i].copy(value = JNum(p.pick(p.oddNumbers))) } to "number" } ?: (f to "none")
            9 -> numberField(f)?.let { i -> f.apply { this[i] = this[i].copy(value = JNum(p.pick(listOf("0", "-1", "2147483647", "2147483648", "-2147483648", "-2147483649", "9223372036854775807", "-9223372036854775808")))) } to "edge" } ?: (f to "none")
            10 -> stringField(f)?.let { i -> f.apply { this[i] = this[i].copy(value = JRaw("\"" + p.text(2).replace("\\", "").replace("\"", "") + p.pick(p.oddEscapes) + "\"")) } to "escape" } ?: (f to "none")
            11 -> stringField(f)?.let { i -> f.apply { this[i] = this[i].copy(value = JRaw("\"a" + p.pick(p.rawInString) + "b\"")) } to "rawchar" } ?: (f to "none")
            12 -> if (f.isEmpty()) f to "none" else f.apply { val i = at(); this[i] = this[i].copy(rawKey = p.pick(listOf("'${this[i].key}'", this[i].key, "\"${this[i].key} \"", "\"${this[i].key.uppercase()}\""))) } to "key"
            else -> if (f.isEmpty()) f to "none" else f.apply { val i = at(); this[i] = this[i].copy(value = JNum(p.pick(listOf("1e400", "-0", "1.5", "1e2")))) } to "numfield"
        }
    }

    private fun mutations(o: List<Field>, n: Int, tags: MutableList<String>, depth: Int = 1): List<Field> {
        var f = o
        repeat(n) { val (g, tag) = mutate(f, depth); f = g; tags += tag }
        return f
    }

    // ---- entries --------------------------------------------------------------------------------------------------------------------

    /** One entry line as text, the tags it went through, and its expected answer when it is a writer's own output. */
    fun lineText(allowNewlines: Boolean = true): Triple<String, List<String>, String?> {
        val s = spec()
        val withHash = p.chance(0.85)
        val tags = mutableListOf<String>()
        if (p.chance(0.4)) {
            val kt = if (android != null && r.nextBoolean()) android.also { tags += "android-writer" } else jvm.also { tags += "jvm-writer" }
            val text = kt.write(s.canonical(), withHash)
            if (p.chance(0.75)) return Triple(text, tags, s.canonical(withHash))
            val (d, tag) = Damage.text(text, p)
            return Triple(d, tags + tag, null)
        }
        val st = style(allowNewlines)
        tags += "esc-" + st.esc.name.lowercase()
        if (p.chance(0.3)) return Triple(JsonText.write(JObj(if (p.chance(0.3)) s.fields(withHash).shuffled(r) else s.fields(withHash)), st), tags, s.canonical(withHash))
        var fields = s.fields(withHash)
        when (r.nextInt(7)) {
            // Found by the planted-bug run: without this a reader that takes a negative size was not caught.
            4 -> fields = fields.map { if (it.key == "s") it.copy(value = JNum(p.pick(listOf("-1", "-9223372036854775808", "0", "9223372036854775807", "9223372036854775808", "-0")))) else it }.also { tags += "sizevalue" }
            0 -> fields = fields.map { if (it.key == "v") it.copy(value = p.pick(listOf(JNum("0"), JNum("2"), JNum("3"), JNum("-1"), JStr("1"), JNum("1.0"), JNull, JNum("9223372036854775808"), JNum("1e2"), JNum("-0")))) else it }.also { tags += "version" }
            1 -> fields = fields.filterNot { it.key == "v" }.also { tags += "nov" }
            2 -> fields = fields.map { if (it.key == "id") it.copy(value = JStr(p.pick(listOf(s.id.dropLast(1), s.id + "0", s.id.uppercase(), "", s.id.replaceRange(3, 4, "g"), " " + s.id.drop(1))))) else it }.also { tags += "idform" }
            3 -> fields = fields.filterNot { it.key == "h256" } + Field("h256", p.pick(listOf(JStr(""), JNull, JStr("x"), JNum("0"), JStr(p.hex(32))))).also { tags += "hash" }
            else -> {}
        }
        fields = mutations(fields, 1 + r.nextInt(3), tags)
        var text = JsonText.write(JObj(fields), st)
        if (p.chance(0.2)) Damage.text(text, p).let { (d, tag) -> text = d; tags += tag }
        return Triple(text, tags, null)
    }

    fun line(): Case {
        val (text, tags, want) = lineText()
        return Case("line", utf8(text), tags = tags, expected = want)
    }

    // ---- segments -------------------------------------------------------------------------------------------------------------------

    private fun seq(): Int = if (p.chance(0.2)) p.pick(listOf(1, Int.MAX_VALUE, 2)) else 1 + r.nextInt(100_000)

    fun segment(): Case {
        val tags = mutableListOf<String>()
        if (p.chance(0.35)) {
            // The app's own segment: CloudEntry.segment, through one of the two org.json writers.
            val specs = List(r.nextInt(20)) { spec() }
            val replaces = if (p.chance(0.15)) List(1 + r.nextInt(3)) { 1 + r.nextInt(1000) } else emptyList()
            val n = seq()
            val kt = if (android != null && r.nextBoolean()) android.also { tags += "android-writer" } else jvm.also { tags += "jvm-writer" }
            val bytes = kt.writeSegment(n, specs.map { it.canonical() }, replaces)
            val want = "S $n ${replaces.joinToString(",").ifEmpty { "-" }} 0 ${specs.size} ${sha256Hex(specs.joinToString("\n") { it.canonical() })}"
            if (p.chance(0.8)) return Case("segment", bytes, tags = tags, expected = want)
            val (d, tag) = Damage.bytes(bytes, p)
            return Case("segment", d, tags = tags + tag)
        }
        // A hand-made first line, mutated, and lines from the line corpus.
        var head = listOf(Field("seg", JNum("1")), Field("seq", JNum("${seq()}")), Field("replaces", JArr(List(r.nextInt(3)) { JNum("${1 + r.nextInt(50)}") })))
        when (r.nextInt(8)) {
            0 -> head = head.map { if (it.key == "seg") it.copy(value = p.pick(listOf(JNum("0"), JNum("2"), JStr("1"), JNum("1.0"), JBool(true), JNull, JNum("-0"), JNum("1e0")))) else it }.also { tags += "segvalue" }
            1 -> head = head.map { if (it.key == "seq") it.copy(value = JNum(p.pick(listOf("0", "-1", "2147483647", "2147483648", "1e2", "-0", "1.0", "4294967297", "9223372036854775808")))) else it }.also { tags += "seqvalue" }
            2 -> head = head.map { if (it.key == "replaces") it.copy(value = p.pick(listOf(JNull, JStr("1"), JArr(listOf(JNum("0"))), JArr(listOf(JNum("2147483648"))), JArr(listOf(JNum("1.0"))), JArr(listOf(JStr("1"))), JObj(emptyList()), JArr(listOf(JNum("-0")))))) else it }.also { tags += "replacesvalue" }
            3 -> head = head.filterNot { it.key == "replaces" }.also { tags += "noreplaces" }
            4 -> head = mutations(head, 1 + r.nextInt(2), tags)
            else -> {}
        }
        val st = style(newlines = false)
        val lines = mutableListOf(JsonText.write(JObj(head), st))
        repeat(r.nextInt(16)) { lines += lineText(allowNewlines = false).first.replace("\n", " ") }
        val seps = listOf("\n", "\n", "\n", "\r\n", "\n\n", "\n \t\r\n", "\r", "\u2028", "\u0085", "\n\u00a0\n", "\n\u3000\n", "\n\u000b\n")
        val sb = StringBuilder(p.pick(listOf("", "", "", "\n", " \n", "\r\n\n", "\ufeff", "\u00a0\n")))
        for ((i, l) in lines.withIndex()) {
            if (i > 0) sb.append(if (p.chance(0.85)) "\n" else p.pick(seps).also { tags += "sep" })
            sb.append(l)
        }
        sb.append(p.pick(listOf("", "", "\n", "\n\n", " ", "\n\u00a0")))
        var bytes = utf8(sb.toString())
        if (p.chance(0.12)) Damage.bytes(bytes, p).let { (b, tag) -> bytes = b; tags += tag }
        return Case("segment", bytes, tags = tags)
    }

    // ---- addresses ------------------------------------------------------------------------------------------------------------------

    private val hosts = listOf("s3.us-west-004.backblazeb2.com", "s3.eu-central-003.backblazeb2.com", "photos.s3.amazonaws.com", "abc123.r2.cloudflarestorage.com", "minio.example.org", "a.b")
    private val prefixBits = listOf("phone", "Pics", " ", "\u00e9", "\ud83d\ude00", "?", "#", "%", "+", "&", "=", "a b", "~", "'", "[x]", "{y}", "|", "^", "`", "<", ">", "\"")

    private fun prefix(): String = if (p.chance(0.4)) "" else List(1 + r.nextInt(3)) { List(1 + r.nextInt(3)) { p.pick(prefixBits) }.joinToString("").trim().ifEmpty { "p" } }.joinToString("/").take(100).trim('/') + "/"

    /** A presigned address of [name] as the app makes it ([SigV4.presign]). */
    fun presigned(name: String): String {
        val kid = "00" + p.hex(6)
        val sk = "K" + p.hex(15)
        val date = "2026%02d%02dT%02d%02d%02dZ".format(1 + r.nextInt(12), 1 + r.nextInt(28), r.nextInt(24), r.nextInt(60), r.nextInt(60))
        return SigV4.presign(BucketCredentials(kid, sk), p.pick(listOf("us-west-004", "eu-central-003", "auto")), p.pick(hosts), p.pick(listOf("photos", "my-bucket-01", "a.b.c")), prefix() + name, date, 1L + r.nextInt(604_800)).url
    }

    private val urlChars = listOf(" ", "\t", "\"", "<", ">", "[", "]", "{", "}", "|", "\\", "^", "`", "%", "%zz", "%4", "%41", "\u00e9", "\u0085", "\u00a0", "\u2028", "\u007f", "\u0000", "#", "@", "?", ";", ":", "\ud83d\ude00")

    /** [url] after one change a parser of addresses must have a view on, and its tag. */
    fun mutateUrl(url: String, name: String): Pair<String, String> {
        val rest = url.removePrefix("https://")
        val host = rest.substringBefore('/')
        val after = rest.substring(host.length)
        val path = after.substringBefore('?')
        val query = after.substring(path.length)
        return when (r.nextInt(12)) {
            0 -> p.pick(listOf("http://", "HTTPS://", "Https://", "https:/", "https:", "https:///", "", "ftp://")) + rest to "scheme"
            1 -> "https://" + p.pick(listOf("$host:443", "$host:", "$host:abc", "$host:99999", "u@$host", "u:pw@$host", host.replace('.', '_'), "h\u00e9.com", "[::1]", "[::1", "1.2.3.4", "", "$host.", "-$host", "%41$host", host.uppercase(), "$host\\", "$host?")) + after to "authority"
            2 -> "https://$host" + p.pick(listOf("$path/", path.replace("/$name", name), path.replace("/$name", "//$name"), path.replace("/$name", "/./$name"), path.replace("/$name", "/x/../$name"), "$path;p", path.replace("/$name", "/" + name.replace("/", "%2F")), "/", "", path.uppercase())) + query to "path"
            3 -> "https://$host$path" + p.pick(listOf("?", "?&", "?a=b#c", "??", "#f", "?x=/$name", "?$name")) to "query"
            4, 5, 6 -> {
                val at = 8 + r.nextInt(url.length - 7)
                url.substring(0, at) + p.pick(urlChars) + url.substring(at) to "char"
            }
            7 -> "https://$host" + "/b/$name" + query to "short"
            8 -> url.replace(name, name.dropLast(1)) to "othername"
            9 -> "https://$host?x$path" to "queryfirst"
            else -> url to "same"
        }
    }

    fun url(): Case {
        val name = p.pick(listOf("o/", "t/")) + p.hex(32)
        val url = presigned(name)
        val tags = mutableListOf<String>()
        val (u, tag) = if (p.chance(0.75)) mutateUrl(url, name) else url to "presigned"
        tags += tag
        val asked = if (p.chance(0.1)) (if (name.startsWith("o")) "t" else "o") + name.drop(1) else name
        if (asked != name) tags += "askedother"
        return Case("url", utf8(u), args = listOf(asked), tags = tags, expected = if (tag == "presigned" && asked == name) "T" else null)
    }

    // ---- share manifests ------------------------------------------------------------------------------------------------------------

    private fun key32() = p.bytes(32)

    private fun items(n: Int, tier: Int): List<ShareManifest.Item> = List(n) {
        val id = p.hex(32)
        val thumb = if (p.chance(0.6)) key32() else null
        val urls = if (tier == 1) ShareManifest.Urls(presigned("o/$id"), thumb?.let { presigned("t/$id") }) else null
        ShareManifest.Item(id, p.name().take(500), p.pick(listOf("image/jpeg", "video/mp4", "", p.text(2))), p.size(), p.int(), p.int(), p.long(), key32(), thumb, urls)
    }

    private fun canonical(m: ShareManifest): String {
        fun d(s: String?) = s?.let(Spec::t) ?: "-"
        val items = m.items.map { i ->
            listOf("I", i.id, Spec.t(i.name), Spec.t(i.mime), i.size, i.width, i.height, i.takenMs, b64.encodeToString(i.original), i.thumb?.let(b64::encodeToString) ?: "-", d(i.urls?.original), d(i.urls?.thumb)).joinToString(" ")
        }
        return "M ${m.createdMs} ${m.endMs} ${d(m.title)} ${items.size} ${sha256Hex(items.joinToString("\n"))}"
    }

    /** The manifest as fields, in toBytes's order, for the mutations. */
    private fun fields(m: ShareManifest): List<Field> = listOfNotNull(
        Field("sv", JNum("1")), Field("c", JNum("${m.createdMs}")), Field("e", JNum("${m.endMs}")), m.title?.let { Field("title", JStr(it)) },
        Field("i", JArr(m.items.map { JObj(itemFields(it)) })),
    )

    private fun itemFields(i: ShareManifest.Item): List<Field> = listOfNotNull(
        Field("id", JStr(i.id)), Field("n", JStr(i.name)), Field("m", JStr(i.mime)), Field("s", JNum("${i.size}")), Field("w", JNum("${i.width}")), Field("h", JNum("${i.height}")),
        Field("dt", JNum("${i.takenMs}")), Field("k", JStr(b64.encodeToString(i.original))), i.thumb?.let { Field("tk", JStr(b64.encodeToString(it))) },
        i.urls?.let { u -> Field("u", JObj(listOfNotNull(Field("o", JStr(u.original)), u.thumb?.let { Field("th", JStr(it)) }))) },
    )

    private val oddKeys = listOf("", "AAAA", "A".repeat(42), "A".repeat(43) + "=", "A".repeat(44), "A".repeat(42) + "B", "A".repeat(42) + "+", "A".repeat(42) + "/", " " + "A".repeat(43), "A".repeat(43))

    fun manifest(): Case {
        val tags = mutableListOf<String>()
        val tier = if (r.nextBoolean()) 1 else 2
        tags += "tier$tier"
        val n = when {
            p.chance(0.02) -> 500
            p.chance(0.01) -> 501
            p.chance(0.01) -> 0
            p.chance(0.05) -> 20 + r.nextInt(40)
            else -> 1 + r.nextInt(5)
        }
        val m = ShareManifest(p.long(), if (p.chance(0.3)) 0L else r.nextLong(0, Long.MAX_VALUE), if (p.chance(0.5)) p.text() else null, items(n, tier))
        if (n in 1..500 && m.endMs >= 0 && p.chance(0.3)) {
            val bytes = m.toBytes()
            // The generator's own writer must spell a manifest exactly as the app's does, or its mutations test another text.
            check(utf8(JsonText.write(JObj(fields(m)), Style(Esc.MINIMAL, r))).contentEquals(bytes)) { "the generator writes manifests differently from ShareManifest.toBytes" }
            return Case("manifest", bytes, listOf("$tier"), tags + "app-writer", expected = canonical(m))
        }
        if (n == 0 || n == 501) tags += "count$n"
        var top = fields(m)
        val st = style()
        tags += "esc-" + st.esc.name.lowercase()
        when (r.nextInt(10)) {
            0 -> top = top.map { if (it.key == "sv") it.copy(value = p.pick(listOf(JNum("0"), JNum("2"), JNum("3"), JStr("1"), JNum("1.0"), JNull, JNum("-0"), JNum("9223372036854775808")))) else it }.also { tags += "sv" }
            1 -> top = mutations(top, 1 + r.nextInt(2), tags)
            2, 3, 4 -> top = top.map { f ->
                if (f.key != "i") f else {
                    val list = (f.value as JArr).xs.toMutableList()
                    if (list.isEmpty()) f else {
                        val at = r.nextInt(list.size)
                        val item = (list[at] as JObj).fields
                        list[at] = when (r.nextInt(7)) {
                            5 -> JObj(item.map { if (it.key in setOf("s", "w", "h", "dt")) it.copy(value = JNum(p.pick(listOf("-1", "-9223372036854775808", "2147483648", "-2147483649", "0", "-0")))) else it }).also { tags += "itemnumbers" }
                            0 -> JObj(item.map { if (it.key == "k" || it.key == "tk") it.copy(value = JStr(p.pick(oddKeys))) else it }).also { tags += "itemkey" }
                            1 -> JObj(item.map { x ->
                                if (x.key != "u") x else JObj((x.value as JObj).fields.map { u -> u.copy(value = JStr(mutateUrl((u.value as JStr).s, (if (u.key == "o") "o/" else "t/") + item[0].let { (it.value as JStr).s }).first)) }).let { Field("u", it) }
                            }).also { tags += "itemurl" }
                            2 -> JObj(item.filterNot { it.key == p.pick(listOf("u", "tk", "k", "id", "n", "s")) }).also { tags += "itemdrop" }
                            3 -> (if (list.size > 1) list[(at + 1) % list.size] else list[at]).also { tags += "itemdup" }
                            4 -> p.pick(listOf(JNull, JArr(emptyList()), JStr("x"), JNum("1"))).also { tags += "itemnotobject" }
                            else -> JObj(mutations(item, 1 + r.nextInt(2), tags, depth = 3))
                        }
                        Field("i", JArr(list))
                    }
                }
            }
            5 -> top = top.map { if (it.key == "i") it.copy(value = p.pick(listOf(JNull, JObj(emptyList()), JStr("[]"), JArr(emptyList())))) else it }.also { tags += "list" }
            6 -> top = top.map { if (it.key == "e") it.copy(value = JNum(p.pick(listOf("-1", "-0", "0", "9223372036854775807", "1e2")))) else it }.also { tags += "end" }
            7 -> top = top.filterNot { it.key == p.pick(listOf("c", "e", "sv", "i")) }.also { tags += "topdrop" }
            // Rare: each is 8 MiB.
            8 -> if (p.chance(0.05)) top = (top.filterNot { it.key == "title" } + Field("title", JStr("t".repeat(8 * 1024 * 1024 - 8 + r.nextInt(-200, 200))))).also { tags += "huge" }
            else -> {}
        }
        var bytes = utf8(JsonText.write(JObj(top), st))
        if (p.chance(0.1)) Damage.bytes(bytes, p).let { (b, tag) -> bytes = b; tags += tag }
        return Case("manifest", bytes, listOf("$tier"), tags)
    }

    // ---- share links ----------------------------------------------------------------------------------------------------------------

    private val viewers = listOf("https://view.example.org", "https://share.markfoundry.app", "https://a.b")

    fun link(): Case {
        val tags = mutableListOf<String>()
        val viewer = p.pick(viewers)
        val s = key32()
        val id = ShareId.parse(p.hex(16))!!
        val link = if (r.nextBoolean()) ShareLink.presigned(viewer, s, id, presigned(id.objectName)).also { tags += "tier1" } else ShareLink.service(viewer, s, id).also { tags += "tier2" }
        var fragment = link.text.substringAfter("/#")
        val parts = fragment.split('.').toMutableList()
        val untouched = p.chance(0.25)
        if (!untouched) {
            when (r.nextInt(9)) {
                0 -> parts[0] = p.pick(listOf("0", "3", "01", "+1", " 1", "1 ", "\u0661", "", "1x", "2", "1")).also { tags += "tier" }
                1 -> {
                    when (r.nextInt(3)) {
                        0 -> parts.removeAt(parts.size - 1)
                        1 -> parts += p.pick(listOf("", "x", parts.last()))
                        else -> parts[r.nextInt(parts.size)] = ""
                    }
                    tags += "parts"
                }
                2 -> parts[1] = p.pick(listOf(b64.encodeToString(p.bytes(31)), b64.encodeToString(p.bytes(33)), parts[1] + "=", parts[1].dropLast(1) + "B", parts[1].replace('-', '+').replace('_', '/'), " " + parts[1], parts[1].dropLast(1) + "R")).also { tags += "s" }
                3 -> parts[2] = p.pick(listOf(parts[2].dropLast(1), parts[2] + "0", parts[2].uppercase(), parts[2].replaceRange(0, 1, "g"), "%41" + parts[2].drop(2))).also { tags += "id" }
                4, 5 -> if (parts.size == 4) {
                    val url = String(Base64.getUrlDecoder().decode(parts[3]), Charsets.UTF_8)
                    parts[3] = b64.encodeToString(utf8(mutateUrl(url, id.objectName).first)).also { tags += "address" }
                } else parts[0] = "1".also { tags += "tier2as1" }
                6 -> if (parts.size == 4) {
                    val url = String(Base64.getUrlDecoder().decode(parts[3]), Charsets.UTF_8)
                    // A long address: the query made longer, the path still ending with the manifest's name.
                    val pad = p.pick(listOf(4096, 4097, 4095, 5000, 6200, 3000)) - utf8(url).size - 3
                    parts[3] = b64.encodeToString(utf8(url + "&p=" + "x".repeat(pad.coerceAtLeast(0)))).also { tags += "long" }
                } else parts[2] = parts[2].also { tags += "nop" }
                7 -> if (parts.size == 4) parts[3] = p.pick(listOf("", b64.encodeToString(byteArrayOf(0xC0.toByte(), 0x80.toByte())), parts[3] + "=", parts[3].dropLast(1) + "_", parts[3].replace('-', '+'))).also { tags += "addressform" }
                else -> fragment = fragment.also { tags += "same" }
            }
            fragment = parts.joinToString(".")
            if (p.chance(0.1)) fragment = p.pick(listOf("$fragment.", ".$fragment", "$fragment ", fragment.replace(".", ".."))).also { tags += "dots" }
        }
        val rust = (if (r.nextBoolean()) "#" else "") + fragment
        val want = if (untouched) "L ${link.tier.number} ${b64.encodeToString(s)} ${id.hex} ${link.manifestUrl?.let(Spec::t) ?: "-"}" else null
        return Case("link", utf8(rust), kotlinText = "$viewer/#$fragment", tags = tags, expected = want)
    }

    // ---- Content-Range --------------------------------------------------------------------------------------------------------------

    private fun spell(a: String, b: String, n: String): Pair<String, String> {
        val unit = p.pick(listOf("bytes", "bytes", "BYTES", "Bytes", "bYtEs"))
        val gap = " ".repeat(1 + r.nextInt(3))
        val text = " ".repeat(if (p.chance(0.2)) r.nextInt(3) else 0) + unit + gap + "$a-$b/$n" + " ".repeat(if (p.chance(0.2)) r.nextInt(3) else 0)
        if (p.chance(0.5)) return text to "spelling"
        return when (r.nextInt(14)) {
            0 -> text.replaceFirst(" ", "\t") to "tab"
            1 -> text.replaceFirst(" ", "\u00a0") to "nbsp"
            2 -> text.replace("$a-", "0$a-") to "zero"
            3 -> text.replace("-$b", "-+$b") to "sign"
            4 -> text.replace("/$n", "/*") to "star"
            5 -> p.pick(listOf("bytes=$a-$b/$n", "bytes $a-$b", "bytes $a-$b/", "bytes -$b/$n", "$a-$b/$n", "bytesx $a-$b/$n", "bytes $a -$b/$n", "bytes $a- $b/$n", "byte $a-$b/$n", "bytes $a-$b/$n,1-2")) to "form"
            6 -> text.replace(unit, p.pick(listOf("byte\u017f", "BYTE\u017f", "bytes", "b\u0443tes"))) to "unicodeunit"
            7 -> text.replace(n, n.map { if (it in '0'..'9') '\u0660' + (it - '0') else it }.joinToString("")) to "arabicdigits"
            8 -> text.replace(b, b.map { if (it in '0'..'9') '\uff10' + (it - '0') else it }.joinToString("")) to "fullwidth"
            9 -> text + p.pick(listOf("\t", "\r", "\n", "\u0000", "x")) to "tail"
            10 -> p.pick(listOf("", " ", "bytes", "bytes  ")) to "empty"
            11 -> "\t" + text to "tablead"
            12 -> text.replace(unit, unit + "\u00a0") to "nbspunit"
            else -> text to "spelling"
        }
    }

    private fun total(): Long = when (r.nextInt(5)) {
        0 -> p.pick(listOf(1L, 2088L, 2089L, Long.MAX_VALUE, 1L shl 53, 1L shl 32))
        else -> 1 + r.nextLong(0, 1L shl 40)
    }

    fun range(): Case {
        val tags = mutableListOf<String>()
        val n = total()
        val a = r.nextLong(0, n)
        val b = a + r.nextLong(0, n - a)
        var (sa, sb, sn) = Triple("$a", "$b", "$n")
        when (r.nextInt(8)) {
            0 -> sn = p.pick(listOf("9223372036854775808", "18446744073709551615", "18446744073709551616", "99999999999999999999")).also { tags += "bignum" }
            1 -> sa = p.pick(listOf("${a + 1}", "${a - 1}")).also { tags += "offbyone" }
            2 -> sb = p.pick(listOf("${b + 1}", "${b - 1}")).also { tags += "offbyone" }
            3 -> sn = "${n + 1}".also { tags += "othertotal" }
            else -> {}
        }
        val (text, tag) = spell(sa, sb, sn)
        tags += tag
        return Case("range", utf8(text), listOf("$a", "$b", "$n"), tags)
    }

    /** contentRangeStarts: `bytes 0-(count-1)/total`, against gcb_core's content_range_starts (a null total, any, is `-` for the host; a count of 0 is a twin too). */
    fun starts(): Case {
        val tags = mutableListOf<String>()
        val count = p.pick(listOf(1, 24, 2088, 64, 1 + r.nextInt(5000), 0))
        val known = p.chance(0.7)
        val n = if (count > 0) count + r.nextLong(0, 1L shl 33) else 1 + r.nextLong(0, 100)
        val (text, tag) = spell("0", "${count - 1}", if (p.chance(0.8)) "$n" else "${n + 1}")
        tags += tag
        if (count == 0) tags += "count0" else if (!known) tags += "anytotal"
        return Case("starts", utf8(text), listOf("$count", if (known) "$n" else "-1"), tags, rustArgs = listOf("$count", if (known) "$n" else "-"))
    }

    // ---- object headers -------------------------------------------------------------------------------------------------------------

    fun header(): Case {
        val tags = mutableListOf<String>()
        val kind = 1 + r.nextInt(5)
        val salt = p.bytes(16)
        var h = CloudFormat.header(kind, salt)
        var expect = if (p.chance(0.8)) kind else 1 + r.nextInt(5)
        when (r.nextInt(8)) {
            0 -> {
                val i = r.nextInt(8)
                h[i] = p.pick(listOf(0, 1, 2, 3, 5, 6, 16, 20, 0x47, 0x67, 0x80, 0x81, 0xFF, 0x83, 0x94)).toByte()
                tags += "byte$i"
            }
            1 -> h = h.copyOf(r.nextInt(24)).also { tags += "short" }
            2 -> h = (h + p.bytes(1 + r.nextInt(40))).also { tags += "long" }
            3 -> h = p.bytes(24).also { tags += "random" }
            4 -> expect = p.pick(listOf(0, 6, -1, 255)).also { tags += "unknownkind" }
            else -> tags += "header"
        }
        val want = if (tags == listOf("header") && expect == kind) "H " + b64.encodeToString(salt) else null
        return Case("header", h, listOf("$expect"), tags, rustArgs = listOf("${expect and 0xFF}"), expected = want, rustTwin = expect in 0..255)
    }

    // ---- strict JSON alone ----------------------------------------------------------------------------------------------------------

    fun json(): Case {
        val tags = mutableListOf<String>()
        val text = when (r.nextInt(4)) {
            0 -> lineText().first.also { tags += "line" }
            1 -> JsonText.write(p.value(4), style()).also { tags += "value" }
            2 -> JsonText.write(p.nested(14 + r.nextInt(5)), style()).also { tags += "nested" }
            else -> JsonText.write(JObj(listOf(Field("a", JRaw("\"" + p.pick(p.oddEscapes) + "\"")), Field("b", JNum(p.pick(p.oddNumbers))))), style()).also { tags += "oddities" }
        }
        var bytes = utf8(if (p.chance(0.3)) Damage.text(text, p).also { tags += it.second }.first else text)
        if (p.chance(0.1)) Damage.bytes(bytes, p).let { (b, tag) -> bytes = b; tags += tag }
        return Case("json", bytes, tags = tags)
    }
}
