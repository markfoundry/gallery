package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.RustReaders
import java.io.File
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every case of `vectors/lines2` a reader runs (spec/CLOUD_DELETE.md section 15), through the readers this package reads a bucket with: the line verdicts
 * of section 3.2, the views of sections 3.3 to 3.5 with what a purge may name (6.1, conditions 2 and 3), and the marker of section 4 with its repairs.
 * A failure names its case.
 */
class Lines2VectorsTest {
    private fun cases(file: String, key: String = "cases"): List<JSONObject> =
        JSONObject(File("../../vectors/lines2/$file").readText()).getJSONArray(key).let { a -> List(a.length()) { a.getJSONObject(it) } }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    /** [text] as UTF-8, or null when it has none (a lone surrogate): such a line cannot be in a segment that opens as text. */
    private fun utf8(text: String): ByteArray? = try {
        val out = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
        ByteArray(out.remaining()).also { out.get(it) }
    } catch (_: CharacterCodingException) {
        null
    }

    private fun segment(lines: List<String>): Segment2? = utf8(lines.joinToString("\n"))?.let(IndexView.Companion::parseSegment)

    @Test
    fun everyLineCaseGivesItsVerdict() {
        val cases = cases("lines.json")
        assertEquals("a short file proves nothing", 81, cases.size)
        val failed = ArrayList<String>()
        for (c in cases) {
            val want = when (val v = c.getString("verdict")) {
                "tombstone" -> "tombstone ${c.getString("id")} at=${c.getString("at")} pa=${c.getString("pa")}"
                "entry" -> "entry ${c.getString("id")}"
                "damage" -> if (c.optBoolean("tombstone")) "damaged tombstone" else "damage"
                else -> v
            }
            val seg = segment(listOf("""{"seg":1,"seq":1,"replaces":[]}""", c.getString("line")))
            val got = when {
                seg == null -> "damage"
                seg.tombstones.size == 1 -> seg.tombstones[0].let { "tombstone ${it.id} at=${it.atMs} pa=${it.purgeAfterMs}" }
                seg.entries.size == 1 -> "entry ${seg.entries[0].id}"
                seg.newer == 1 -> "newer"
                seg.damagedTombstones == 1 -> "damaged tombstone"
                seg.malformed == 1 -> "damage"
                else -> "nothing"
            }
            if (want != got) failed += "${c.getString("name")}: expected [$want], got [$got]"
        }
        assertEquals("${failed.size} of ${cases.size} line cases differ", "", failed.joinToString("\n"))
    }

    private fun entryText(at: String, name: String, sha256: String?) = "at=$at n=$name h256=${sha256 ?: "null"}"

    private fun JSONObject.entryText() = entryText(getString("at"), getString("n"), if (isNull("h256")) null else getString("h256"))

    private fun CloudEntry.text() = entryText(atMs.toString(), name, sha256)

    private fun deletedText(ds: List<Deleted>) =
        ds.sortedBy { it.tombstone.id }.joinToString { d -> "${d.tombstone.id} at=${d.tombstone.atMs} pa=${d.tombstone.purgeAfterMs} entry=${d.entry?.text() ?: "null"}" }

    @Test
    fun everyMergeCaseGivesItsViewAtItsClock() {
        val cases = cases("merge.json")
        assertEquals("a short file proves nothing", 50, cases.size)
        val failed = ArrayList<String>()
        for (c in cases) {
            val now = c.getString("now").toLong()
            val segments = c.getJSONArray("segments").let { a -> List(a.length()) { i -> if (a.isNull(i)) null else a.getJSONArray(i).let { l -> segment(List(l.length()) { l.getString(it) }) } } }
            val v = IndexView.of(segments)
            val wantDeleted = { key: String ->
                c.getJSONArray(key).objects().joinToString { t ->
                    "${t.getString("id")} at=${t.getString("at")} pa=${t.getString("pa")} entry=${if (t.isNull("entry")) "null" else t.getJSONObject("entry").entryText()}"
                }
            }
            val d = c.getJSONObject("damage")
            val want = linkedMapOf(
                "live" to c.getJSONArray("live").objects().joinToString { "${it.getString("id")} ${it.entryText()}" },
                "held" to wantDeleted("held"),
                "due" to wantDeleted("due"),
                "damage" to listOf("unreadable", "gaps", "badLines", "damagedTombstones", "newer").joinToString(" ") { "$it=${d.get(it)}" },
                "purgeable" to c.getJSONArray("purgeable").let { a -> List(a.length()) { a.getString(it) } }.joinToString(),
                "raisesMarker" to c.getBoolean("raisesMarker").toString(),
            )
            val got = linkedMapOf(
                "live" to v.live.sortedBy { it.id }.joinToString { "${it.id} ${it.text()}" },
                "held" to deletedText(v.held(now)),
                "due" to deletedText(v.due(now)),
                "damage" to "unreadable=${v.unreadable} gaps=${v.gaps} badLines=${v.badLines} damagedTombstones=${v.damagedTombstones} newer=${v.newer}",
                "purgeable" to v.purgeable(now).sorted().joinToString(),
                "raisesMarker" to v.raisesMarker.toString(),
            )
            c.optJSONObject("holders")?.let { h ->
                want["holders"] = h.keys().asSequence().sorted().joinToString { hash -> "$hash: " + h.getJSONArray(hash).let { a -> List(a.length()) { a.getString(it) } }.joinToString(" ") }
                got["holders"] = h.keys().asSequence().sorted().joinToString { hash -> "$hash: " + v.holders(hash).sorted().joinToString(" ") }
            }
            for ((field, w) in want) if (w != got[field]) failed += "${c.getString("name")}: $field: expected [$w], got [${got[field]}]"
        }
        assertEquals("${failed.size} differences in ${cases.size} merge cases", "", failed.joinToString("\n"))
    }

    @Test
    fun everyMarkerCaseGivesItsVerdict() {
        val cases = cases("markers.json")
        assertEquals("a short file proves nothing", 26, cases.size)
        val failed = ArrayList<String>()
        for (c in cases) {
            val want = when (val v = c.getString("verdict")) {
                "accepted" -> "accepted ${c.getInt("version")} r=${if (c.isNull("r")) "null" else c.get("r").toString()}"
                "damaged" -> "damaged says=${if (c.isNull("says")) "null" else c.getInt("says").toString()}"
                else -> v
            }
            val bytes = if (c.has("hex")) CloudKeys.fromHex(c.getString("hex"))!! else c.getString("text").toByteArray()
            val got = when (val m = RustReaders.readMarker(bytes)) {
                is RustReaders.Marker.Accepted -> "accepted ${m.version} r=${m.raisedMs}"
                is RustReaders.Marker.Damaged -> "damaged says=${m.says}"
                RustReaders.Marker.Newer -> "newer"
            }
            if (want != got) failed += "${c.getString("name")}: expected [$want], got [$got]"
        }
        assertEquals("${failed.size} of ${cases.size} marker cases differ", "", failed.joinToString("\n"))
    }

    @Test
    fun everyRepairWritesTheHighestVersionSeen() {
        val cases = cases("markers.json", "repairs")
        assertEquals(7, cases.size)
        for (c in cases) {
            val int = { k: String -> if (c.isNull(k)) null else c.getInt(k) }
            assertEquals(c.getString("name"), c.getInt("write"), RustReaders.repairVersion(int("says"), int("saved"), c.getBoolean("raises")))
        }
    }

    /** The same cases through [CloudRepo], which is what a run, a setup and a reader call: the verdict they act on, and the version a repair of each would write. */
    @Test
    fun everyMarkerCaseGivesItsVerdictThroughTheReaderARunUses() {
        val cases = cases("markers.json")
        val failed = ArrayList<String>()
        for (c in cases) {
            val bytes = if (c.has("hex")) CloudKeys.fromHex(c.getString("hex"))!! else c.getString("text").toByteArray()
            val repo = CloudRepo.parseRepo(bytes)
            val got = when {
                CloudRepo.isNewer(bytes) -> "newer"
                repo?.accepted == true -> "accepted ${repo.version}"
                else -> "damaged repaired to ${CloudRepo.repairVersion(bytes, raises = false)}"
            }
            val want = when (val v = c.getString("verdict")) {
                "accepted" -> "accepted ${c.getInt("version")}"
                "damaged" -> "damaged repaired to ${if (c.isNull("says")) 1 else c.getInt("says")}"
                else -> v
            }
            if (want != got) failed += "${c.getString("name")}: expected [$want], got [$got]"
        }
        assertEquals("${failed.size} of ${cases.size} marker cases differ", "", failed.joinToString("\n"))
    }

    @Test
    fun everyRepairARunCanMakeWritesTheHighestVersionSeen() {
        // A format saved on this phone is not kept yet (it comes with the writers): those cases are the Rust reader's alone.
        val cases = cases("markers.json", "repairs").filter { it.isNull("saved") }
        assertEquals(4, cases.size)
        for (c in cases) {
            val marker = if (c.isNull("says")) null else """{"gcb":"${c.getInt("says")}"}""".toByteArray()
            assertEquals(c.getString("name"), c.getInt("write"), CloudRepo.repairVersion(marker, c.getBoolean("raises")))
        }
    }

    private fun tombstoneOf(c: JSONObject, key: String, id: String): Tombstone? = c.optJSONObject(key)?.let { Tombstone(id, it.getString("at").toLong(), it.getString("pa").toLong()) }

    private fun viewOf(segments: JSONArray): IndexView = IndexView.of(List(segments.length()) { i -> if (segments.isNull(i)) null else segment(segments.getJSONArray(i).let { a -> List(a.length()) { a.getString(it) } }) })

    @Test
    fun everyWriteCaseWritesWhatTheRulesSay() {
        val cases = cases("writes.json")
        assertEquals("a short file proves nothing", 40, cases.size)
        val failed = ArrayList<String>()
        for (c in cases) {
            val id = c.getString("id")
            val clock = c.getString("bucket").toLong()
            val x = viewOf(c.getJSONArray("segments")).of(id)
            val kept = c.optBoolean("kept")
            val got: String = when (val action = c.getString("action")) {
                "delete" -> said(RemovalRules.delete(x, id, clock, c.getInt("hold"), tombstoneOf(c, "wrote", id)))
                "eraseNow" -> said(RemovalRules.eraseNow(x, id, clock, tombstoneOf(c, "seen", id), kept))
                "putBack" -> said(RemovalRules.putBack(x, clock, tombstoneOf(c, "seen", id), kept))
                "upload" -> RemovalRules.uploadAt(x, c.getString("phone").toLong(), clock)?.let { "entry at=$it" } ?: "skip atMax"
                else -> "unknown $action"
            }
            val e = c.getJSONObject("expect")
            val want = if (e.has("skip")) {
                "skip ${e.getString("skip")}"
            } else {
                val w = e.getJSONObject("write")
                when {
                    w.getString("kind") == "tombstone" -> "tombstone at=${w.getString("at")} pa=${w.getString("pa")}"
                    w.has("n") -> "entry at=${w.getString("at")} n=${w.getString("n")} h256=${if (w.isNull("h256")) "null" else w.getString("h256")} rb=${w.getBoolean("rb")}"
                    else -> "entry at=${w.getString("at")}"
                }
            }
            if (want != got) failed += "${c.getString("name")}: expected [$want], got [$got]"
        }
        assertEquals("${failed.size} of ${cases.size} write cases differ", "", failed.joinToString("\n"))
    }

    private fun said(w: Written): String = when (w) {
        is Written.Del -> "tombstone at=${w.tombstone.atMs} pa=${w.tombstone.purgeAfterMs}"
        is Written.Entry -> "entry at=${w.entry.atMs} n=${w.entry.name} h256=${w.entry.sha256} rb=${w.entry.rebuilt}"
        is Written.Skip -> "skip " + w.why.name.lowercase().split('_').let { p -> p.first() + p.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercase) } }
    }

    @Test
    fun everyPutBackCheckSaysWhatToDo() {
        val cases = cases("putback.json")
        assertEquals(15, cases.size)
        val failed = ArrayList<String>()
        for (c in cases) {
            fun status(k: String) = c.getString(k).toIntOrNull() ?: 0
            val got = RemovalRules.check(c.getString("when") == "before", status("o"), status("t"), c.getBoolean("left")).name.lowercase().split('_').let { p -> p.first() + p.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercase) } }
            val want = c.getJSONObject("expect").getString("check")
            if (want != got) failed += "${c.getString("name")}: expected [$want], got [$got]"
        }
        assertEquals("", failed.joinToString("\n"))
    }

    /** What a listing would say, from a case: the first listing, then the look just before the erase (`recheck`), then the one after it (`relist`). */
    private class ListedBucket(private val c: JSONObject) : PurgeBucket {
        val erased = ArrayList<String>()
        private val asked = HashMap<String, Int>()

        private fun versions(o: JSONObject?, name: String): List<ObjectVersion>? = o?.optJSONArray(name)?.let { a ->
            List(a.length()) { i -> a.getJSONObject(i).let { v -> ObjectVersion(if (v.isNull("id")) null else v.getString("id"), v.getString("modified").toLong(), v.getBoolean("marker")) } }
        }

        override fun listed(kind: ErasableKind, id: String) = versions(c.getJSONObject("versions"), Purge.name(kind, id)).orEmpty()

        override fun now(kind: ErasableKind, id: String): List<ObjectVersion> {
            val name = Purge.name(kind, id)
            val n = asked.merge(name, 1, Int::plus)
            return if (n == 1) versions(c.optJSONObject("recheck"), name) ?: listed(kind, id) else versions(c.optJSONObject("relist"), name).orEmpty()
        }

        /** The case's key may not erase a version: as the phone's bucket does, the name is hidden in its place. */
        private val refuses = c.has("refuses")

        override fun erase(kind: ErasableKind, id: String, version: String?): Erased {
            if (refuses && version != null) return hide(kind, id)
            erased += Purge.name(kind, id) + " " + version
            return Erased.GONE
        }

        override fun hide(kind: ErasableKind, id: String): Erased {
            if (!refuses) throw AssertionError("this case hides nothing")
            erased += Purge.name(kind, id) + " hide"
            return Erased.HIDDEN
        }
    }

    @Test
    fun everyPurgeCaseErasesExactlyWhatTheRulesSay() {
        val cases = cases("purge.json")
        assertEquals("a short file proves nothing", 36, cases.size)
        assertEquals("the cases of a key that cannot erase", 3, cases.count { it.has("refuses") })
        val failed = ArrayList<String>()
        for (c in cases) {
            val clock = minOf(c.getString("phone").toLong(), c.getString("bucket").toLong())
            val raw = c.getJSONArray("segments").objects()
            val parsed = raw.map { s -> segment(s.getJSONArray("lines").let { a -> List(a.length()) { a.getString(it) } }) }
            val at = raw.zip(parsed).mapNotNull { (s, p) -> p?.let { SegmentAt(it, s.getString("modified").toLong()) } }
            val bucket = ListedBucket(c)
            val r = Purge.run(clock, RustReaders.readMarker(c.getString("marker").toByteArray()), IndexView.of(parsed), at, bucket, cannotErase = c.optString("refuses") == "known")
            val e = c.getJSONObject("expect")
            fun list(k: String) = e.getJSONArray(k).let { a -> List(a.length()) { a.getString(it) } }
            val want = listOf(
                e.getJSONArray("erase").objects().map { it.getString("name") + " " + (if (it.optBoolean("hide")) "hide" else if (it.isNull("version")) null else it.getString("version")) },
                list("kept"), list("gone"), if (e.isNull("paused")) null else e.getString("paused"),
                // What a key that cannot erase leaves: hidden, still stored, and said so.
                if (c.has("refuses")) listOf(e.getInt("hidden"), true) else listOf(0, false),
            ).toString()
            val got = listOf(bucket.erased, r.kept.keys.toList(), r.erased, r.paused?.name?.lowercase(), listOf(r.hidden, r.cannotErase)).toString()
            if (want != got) failed += "${c.getString("name")}:\n  expected $want\n  got      $got"
        }
        assertEquals("${failed.size} of ${cases.size} purge cases differ", "", failed.joinToString("\n"))
    }
}
