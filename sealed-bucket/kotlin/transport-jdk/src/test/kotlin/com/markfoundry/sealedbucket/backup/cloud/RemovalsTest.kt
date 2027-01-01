package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Versioning
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The writer of deletions and the purge, against a bucket that checks every request (spec/CLOUD_DELETE.md sections 5 and 6): what is written and in which
 * order, what is refused, what a kill at any request leaves, and that nothing is ever erased but the two objects of an id that was chosen and has been due
 * for a day.
 */
class RemovalsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val worlds = ArrayList<World>()
    private var n = 0L

    @After
    fun stop() = worlds.forEach { it.rig.close() }

    /** One phone and its bucket, with a clock each. */
    private inner class World(versioning: Versioning = Versioning.OFF) {
        val rig = CloudRig(tmp.newFolder()).also { it.writeRepo() }
        val server: FakeS3Server get() = rig.server
        val ledger = MemoryLedger()
        val phone = MemoryPhone()
        val running = BackupRunning()
        var bucketNow = T0
        var phoneNow = T0
        val sources = HashMap<String, BackupSource>()
        val gone = ArrayList<String>()
        val deleted = ArrayList<String>()
        val settled = object : RemovalSettled {
            override fun deleted(ids: Set<String>) {
                deleted += ids
            }

            override fun gone(ids: Set<String>) {
                gone += ids
            }
        }

        init {
            worlds += this
            server.versioning = versioning
            server.clockMs = { bucketNow }
        }

        fun engine() = BackupEngine(rig.target(), ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { phoneNow }

        fun backup(count: Int): List<String> {
            val made = (1..count).map { phone.add(++n, size = 200) }
            assertEquals(BackupEnd.Complete, engine().run(made).end)
            return made.map { s -> rig.idOf(s).also { sources[it] = s } }
        }

        fun removals(place: String = rig.targetId) = rig.removals(ledger, { phoneNow }, running, settled, place = place)

        fun view(): IndexView = rig.index().read().view!!

        fun pass(ms: Long) {
            bucketNow += ms
            phoneNow += ms
        }

        fun has(name: String) = server.objects.containsKey(name)

        fun both(id: String) = has("o/$id") && has("t/$id")

        fun neither(id: String) = !has("o/$id") && !has("t/$id")

        fun writes(from: Int = 0) = server.requests.drop(from).filter { it.method != "GET" && it.method != "HEAD" }.map { "${it.method} ${it.key.take(2)}" }

        /** The marker as it is in the bucket: this code's, with its version and its raise time. */
        fun marker(): Marker {
            val bytes = rig.objectBytes("repo.json")
            val repo = CloudRepo.parseRepo(bytes)!!
            assertTrue(repo.isFor(rig.code))
            return Marker(repo.version, Regex(""""r":(\d+)""").find(String(bytes))?.groupValues?.get(1)?.toLong())
        }

        fun removedPlaces() = ledger.removed(rig.targetId).values.map { it.destPath }.toSet()

        /** Deletes [ids] with [hold] days and applies it. */
        fun delete(ids: List<String>, hold: Int = 30): RemovalRun {
            assertTrue(removals().request(ids, RemovalMode.Delete(hold)) is Asked.Queued)
            return removals().run().also { assertEquals(RemovalEnd.DONE, it.end) }
        }

        fun winner(id: String): Tombstone = view().of(id).tombstone!!

        /** A run with nothing queued that got as far as the purge: what the purge did. */
        fun purged(): PurgeResult {
            val run = removals().run()
            assertEquals("${run.why}", RemovalEnd.DONE, run.end)
            return run.purge!!
        }

        /**
         * [act] is killed at its [at]th request: the phone's files are as they were when that request arrived (which was answered when [landed], or never
         * arrived), and nothing after it reached the bucket. False: [act] made fewer requests, and ended by itself.
         */
        fun killedAt(at: Int, landed: Boolean, act: () -> Unit): Boolean {
            val files = listOf(rig.removalsFile, rig.removedFile, rig.journal, rig.stateFile)
            var snap: List<ByteArray?>? = null
            var ledgerThen: Map<String, Long>? = null
            val count = java.util.concurrent.atomic.AtomicInteger()
            val dead = java.util.concurrent.atomic.AtomicBoolean()
            server.onRequest = {
                if (count.incrementAndGet() == at) {
                    snap = files.map { f -> if (f.isFile) f.readBytes() else null }
                    ledgerThen = ledger.removed(rig.targetId).values.associate { it.destPath to it.atMs }
                    rig.stopped = true
                    dead.set(true)
                }
            }
            server.inject(Int.MAX_VALUE, FakeS3Server.Fault.Drop) { dead.get() && (!landed || count.get() > at) }
            try {
                act()
            } finally {
                server.onRequest = null
                server.clearFaults()
                rig.stopped = false
            }
            val then = snap ?: return false
            // What the run did after its last request (it made no other) did not happen either: the ledger is as it was then.
            for (place in removedPlaces() - ledgerThen!!.keys) ledger.unremove(rig.targetId, place)
            for ((place, at) in ledgerThen!!) if (place !in removedPlaces()) ledger.markRemoved(rig.targetId, place, at)
            assertEquals(ledgerThen!!.keys, removedPlaces())
            files.zip(then).forEach { (f, bytes) -> if (bytes == null) f.delete() else f.writeBytes(bytes) }
            return true
        }
    }

    /** Runs [scene] killed at every request in turn, each in a world of its own made by [given], and [then] looks at what a run after the restart left. */
    private fun atEveryRequest(versioning: Versioning = Versioning.OFF, given: (World) -> List<String>, scene: (World) -> Unit, then: (World, List<String>, String) -> Unit) {
        var at = 1
        while (true) {
            for (landed in listOf(false, true)) {
                val w = World(versioning)
                val ids = given(w)
                val killed = w.killedAt(at, landed) { scene(w) }
                val said = "killed at request $at, ${if (landed) "answered" else "not sent"}"
                if (killed) {
                    val again = w.removals().run()
                    assertEquals(said, RemovalEnd.DONE, again.end)
                    assertEquals(said, 0, again.waiting)
                }
                then(w, ids, if (killed) said else "not killed")
                w.rig.close()
                if (!killed) {
                    assertTrue("the scene makes requests", at > 3)
                    return
                }
            }
            at++
        }
    }

    // ------------------------------------------------------------------------------------------------ a delete

    @Test
    fun aRequestReachesNothingAndARunWritesTheMarkerThenTheTombstonesThenTheLedger() {
        val w = World()
        val ids = w.backup(3)
        w.pass(HOUR)
        val from = w.server.requests.size
        val asked = w.removals().request(ids.take(2), RemovalMode.Delete(30))
        assertTrue(asked is Asked.Queued)
        assertEquals("a tap reaches no bucket", from, w.server.requests.size)
        assertEquals(setOf<String>(), w.removedPlaces())
        assertEquals(1, w.removals().pending().size)

        // What the phone had saved when each write arrived.
        val queuedAtMarker = ArrayList<Int>()
        val wroteAtSegment = ArrayList<Int>()
        val markerAtSegment = ArrayList<Int>()
        w.server.onRequest = { r ->
            if (r.method == "PUT" && r.key == "repo.json") queuedAtMarker += w.removals().pending().sumOf { it.items.size }
            if (r.method == "PUT" && r.key.startsWith("x/")) {
                wroteAtSegment += w.removals().pending().sumOf { row -> row.items.count { it.wrote != null } }
                markerAtSegment += w.marker().version
            }
        }
        val run = w.removals().run()
        w.server.onRequest = null
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals(2, run.marked)
        assertEquals(0, run.waiting)
        assertEquals("the marker, then one segment, and nothing else", listOf("PUT re", "PUT x/"), w.writes(from))
        assertEquals("the request was saved before the marker was raised", listOf(2), queuedAtMarker)
        assertEquals("each line was recorded before its segment was sent", listOf(2), wroteAtSegment)
        assertEquals("and the marker said 2 by then", listOf(2), markerAtSegment)
        val mine = w.server.requests.drop(from)
        val raise = mine.indexOfFirst { it.method == "PUT" && it.key == "repo.json" }
        val segment = mine.indexOfFirst { it.method == "PUT" && it.key.startsWith("x/") }
        assertTrue("the list was read before the marker", mine.take(raise).any { it.method == "GET" && it.key.startsWith("x/") })
        assertTrue("the marker was read back before the tombstone", mine.subList(raise, segment).any { it.method == "GET" && it.key == "repo.json" })

        val view = w.view()
        for (id in ids.take(2)) {
            val t = view.of(id).tombstone!!
            assertTrue(view.of(id).deleted)
            assertTrue("by the bucket's clock", t.atMs in w.bucketNow until w.bucketNow + MINUTE)
            assertEquals(30 * DAY, t.purgeAfterMs - t.atMs)
            assertTrue("nothing of it is erased", w.both(id))
        }
        assertFalse(view.of(ids[2]).deleted)
        assertEquals(ids.take(2).map { "o/$it" }.toSet(), w.removedPlaces())
        assertEquals(ids.take(2), w.deleted)
        assertEquals(2, w.marker().version)
        assertTrue("raised at the bucket's time", w.marker().raisedMs!! in w.bucketNow until w.bucketNow + MINUTE)
        assertTrue(w.removals().pending().isEmpty())
        assertTrue(w.rig.index().graves().isEmpty())
        assertFalse(w.rig.removalsFile.exists())

        // The file is on the phone still: no run uploads it again, on this phone or one with an empty ledger.
        val before = w.server.requests("PUT", "o/").size
        assertEquals(BackupEnd.Complete, w.engine().run(w.sources.values.toList()).end)
        assertEquals(BackupEnd.Complete, BackupEngine(w.rig.target(), MemoryLedger(), w.phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { w.phoneNow }.run(w.sources.values.toList()).end)
        assertEquals(before, w.server.requests("PUT", "o/").size)
        assertTrue(w.view().of(ids[0]).deleted)
    }

    @Test
    fun aTombstoneTakesTheBucketsTimeWhateverThePhoneSays() {
        for (off in listOf(-400 * DAY, 400 * DAY)) {
            val w = World()
            val ids = w.backup(1)
            w.pass(HOUR)
            w.phoneNow += off
            w.delete(ids)
            assertTrue(w.winner(ids[0]).atMs in w.bucketNow until w.bucketNow + MINUTE)
        }
    }

    @Test
    fun aTombstoneIsLaterThanAnEntryFromAPhoneWhoseClockIsAhead() {
        val w = World()
        w.rig.nowMs = T0 + 900 * DAY
        val ids = w.backup(1)
        val entryAt = w.view().of(ids[0]).latestEntryAt!!
        assertTrue(entryAt > w.bucketNow + 800 * DAY)
        w.pass(HOUR)
        w.delete(ids, hold = 7)
        val t = w.winner(ids[0])
        assertEquals(entryAt + 1, t.atMs)
        assertEquals(7 * DAY, t.purgeAfterMs - t.atMs)
        assertTrue(w.view().of(ids[0]).deleted)
    }

    @Test
    fun withNoTimeFromTheBucketNothingIsWrittenOrErased() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.delete(ids.take(1), hold = 0)
        w.pass(3 * DAY)
        w.server.answersDate = false
        val from = w.server.requests.size
        assertTrue(w.removals().request(ids.drop(1), RemovalMode.Delete(30)) is Asked.Queued)
        val run = w.removals().run()
        assertEquals(RemovalEnd.WAITING_FOR_TIME, run.end)
        assertEquals(emptyList<String>(), w.writes(from))
        assertEquals(1, w.removals().pending().size)
        assertTrue(w.both(ids[0]))
        // A run with nothing queued: the purge waits too.
        val alone = World()
        val its = alone.backup(1)
        alone.pass(HOUR)
        alone.delete(its, hold = 0)
        alone.pass(3 * DAY)
        alone.server.answersDate = false
        val at = alone.server.requests.size
        assertEquals(RemovalEnd.WAITING_FOR_TIME, alone.removals().run().end)
        assertEquals(emptyList<String>(), alone.writes(at))
        assertTrue(alone.both(its[0]))
    }

    @Test
    fun aMarkerThatDoesNotReadBackAsTwoWritesNoTombstone() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.removals().request(ids, RemovalMode.Delete(30))
        val one = w.rig.objectBytes("repo.json")
        // A proxy, or a bucket that answers with an older copy: the write is taken, the read after it says 1.
        w.server.onStored = { name -> if (name == "repo.json") w.server.objects["repo.json"] = FakeS3Server.Stored(one, emptyMap()) }
        val from = w.server.requests.size
        val run = w.removals().run()
        assertEquals(RemovalEnd.WAITING_FOR_MARKER, run.end)
        assertEquals(listOf("PUT re"), w.writes(from))
        assertTrue(w.rig.index().graves().isEmpty())
        assertFalse(w.view().of(ids[0]).deleted)
        assertEquals(setOf<String>(), w.removedPlaces())
        assertEquals("the request waits", 1, w.removals().pending().size)
        w.server.onStored = null
        assertEquals(1, w.removals().run().marked)
        assertTrue(w.view().of(ids[0]).deleted)
    }

    @Test
    fun aMarkerAnotherDeviceWroteWhileTheListWasReadIsNotWrittenOver() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.removals().request(ids, RemovalMode.Delete(30))
        val other = """{"gcb":1,"check":"${CloudRepo.check(w.rig.code)}","x":1}""".toByteArray()
        var done = false
        w.server.onRequest = { r ->
            if (!done && r.method == "GET" && r.key.startsWith("x/")) {
                done = true
                w.server.objects["repo.json"] = FakeS3Server.Stored(other, emptyMap())
            }
        }
        val from = w.server.requests.size
        assertEquals(RemovalEnd.WAITING_FOR_MARKER, w.removals().run().end)
        assertEquals(emptyList<String>(), w.writes(from))
        assertEquals(1, w.removals().pending().size)
    }

    @Test
    fun besideABackupOrARestoreNothingIsReadOrWritten() {
        val w = World()
        val ids = w.backup(1)
        w.removals().request(ids, RemovalMode.Delete(30))
        val from = w.server.requests.size
        w.running.enter()
        assertEquals(RemovalEnd.BUSY, w.removals().run().end)
        assertEquals(from, w.server.requests.size)
        w.running.exit()
        assertEquals(RemovalEnd.DONE, w.removals().run().end)
        assertTrue("and the flag is given back", w.running.tryEnter())
    }

    @Test
    fun aNewerFormatOrAnotherBackupsKeyWritesNothing() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.removals().request(ids, RemovalMode.Delete(30))
        val marker = w.rig.objectBytes("repo.json")
        w.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":3,"check":"${CloudRepo.check(w.rig.code)}"}""".toByteArray(), emptyMap())
        var from = w.server.requests.size
        var run = w.removals().run()
        assertEquals(RemovalEnd.CANNOT, run.end)
        assertEquals(CloudWhy.NEWER_FORMAT, run.why)
        assertEquals(emptyList<String>(), w.writes(from))

        w.server.objects["repo.json"] = FakeS3Server.Stored(marker, emptyMap())
        val key = w.rig.objectBytes("k")
        w.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(w.rig.code, CloudRepo.newMaster()), emptyMap())
        from = w.server.requests.size
        run = w.removals().run()
        assertEquals(RemovalEnd.CANNOT, run.end)
        assertEquals(CloudWhy.WRONG_CODE, run.why)
        assertEquals(emptyList<String>(), w.writes(from))
        w.server.objects.remove("k")
        assertEquals(RemovalEnd.CANNOT, w.removals().run().end)
        assertEquals("a missing key object is not made again here", emptyList<String>(), w.writes(from))

        w.server.objects["k"] = FakeS3Server.Stored(key, emptyMap())
        assertEquals(1, w.removals().pending().size)
        assertEquals(1, w.removals().run().marked)
    }

    @Test
    fun aRequestMadeForAnotherPlaceIsForgottenAndNeverApplied() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        assertTrue(w.removals(place = "another place").request(ids, RemovalMode.Delete(30)) is Asked.Queued)
        assertTrue(w.rig.removalsFile.isFile)
        val from = w.server.requests.size
        assertTrue(w.removals().pending().isEmpty())
        assertEquals(RemovalEnd.DONE, w.removals().run().end)
        assertEquals(emptyList<String>(), w.writes(from))
        assertFalse(w.view().of(ids[0]).deleted)
        // And a file that was changed opens to nothing.
        w.removals().request(ids, RemovalMode.Delete(30))
        val bytes = w.rig.removalsFile.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        w.rig.removalsFile.writeBytes(bytes)
        assertTrue(w.removals().pending().isEmpty())
    }

    @Test
    fun onlyWhatCanBeAskedIsQueued() {
        val w = World()
        val ids = w.backup(1)
        val r = w.removals()
        assertTrue(r.request(emptyList(), RemovalMode.Delete(30)) is Asked.Refused)
        assertTrue(r.request(listOf("repo.json"), RemovalMode.Delete(30)) is Asked.Refused)
        assertTrue(r.request(listOf("../" + "a".repeat(61)), RemovalMode.Delete(30)) is Asked.Refused)
        assertTrue(r.request(listOf("AB".repeat(32)), RemovalMode.Delete(30)) is Asked.Refused)
        assertTrue(r.request(ids, RemovalMode.Delete(5)) is Asked.Refused)
        assertTrue("Erase now only over the tombstone that was seen", r.request(ids, RemovalMode.EraseNow) is Asked.Refused)
        assertTrue(r.request(ids, RemovalMode.PutBack) is Asked.Refused)
        assertTrue(r.request(ids, RemovalMode.EraseNow, mapOf(ids[0] to Tombstone("ab".repeat(32), 1, 2))) is Asked.Refused)
        assertFalse(w.rig.removalsFile.exists())
    }

    @Test
    fun aCancelTakesOutWhatHasNotReachedTheBucket() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        val asked = w.removals().request(ids, RemovalMode.Delete(30)) as Asked.Queued
        assertEquals(2, w.removals().cancel(asked.rowId))
        assertEquals(0, w.removals().cancel(asked.rowId))
        val from = w.server.requests.size
        assertEquals(RemovalEnd.DONE, w.removals().run().end)
        assertEquals(emptyList<String>(), w.writes(from))
        assertFalse(w.view().of(ids[0]).deleted)
    }

    @Test
    fun aListThatCannotBeFetchedWritesNothingAndDamageStopsOnlyThePurge() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.removals().request(ids.take(1), RemovalMode.Delete(0))
        w.server.inject(Int.MAX_VALUE, FakeS3Server.Fault.Status(500, "InternalError")) { it.method == "GET" && it.key.startsWith("x/") }
        val from = w.server.requests.size
        assertEquals(RemovalEnd.UNREACHABLE, w.removals().run().end)
        assertEquals(emptyList<String>(), w.writes(from))
        assertEquals(1, w.removals().pending().size)
        w.server.clearFaults()
        // A segment with a line that cannot be read: the delete is written (it only hides), and nothing is erased while the damage is there.
        val bad = w.rig.putSegment("""{"v":2,"k":"del","id":"zz"}""")
        assertEquals(1, w.removals().run().marked)
        w.pass(3 * DAY)
        assertEquals(PurgePause.INDEX, w.purged().paused)
        assertTrue(w.both(ids[0]))
        assertTrue(w.server.requests("DELETE").isEmpty())
        w.server.objects.remove(bad)
    }

    @Test
    fun aDeleteKilledAtAnyRequestEndsTheSameAfterTheNextRun() = atEveryRequest(
        given = { w ->
            val ids = w.backup(3)
            w.pass(HOUR)
            assertTrue(w.removals().request(ids.take(2), RemovalMode.Delete(30)) is Asked.Queued)
            ids
        },
        scene = { w -> w.removals().run() },
        then = { w, ids, said ->
            val view = w.view()
            for (id in ids.take(2)) {
                val x = view.of(id)
                assertTrue(said, x.deleted)
                assertEquals("$said: one tombstone, however often its line was stored", 1, x.tombstones.toSet().size)
                assertEquals(said, 30 * DAY, x.tombstone!!.purgeAfterMs - x.tombstone!!.atMs)
            }
            assertFalse("$said: what was not chosen is live", view.of(ids[2]).deleted)
            assertTrue(said, view.of(ids[2]).tombstones.isEmpty())
            assertTrue("$said: nothing is erased", ids.all(w::both))
            assertTrue(said, w.server.requests("DELETE").isEmpty())
            assertEquals(said, ids.take(2).map { "o/$it" }.toSet(), w.removedPlaces())
            assertTrue(said, w.removals().pending().isEmpty())
            assertTrue(said, w.rig.index().graves().isEmpty())
            assertEquals(said, 2, w.marker().version)
            assertNotNull(said, w.marker().raisedMs)
        },
    )

    // ------------------------------------------------------------------------------------------------ a put back

    @Test
    fun aPutBackLooksAtBothObjectsWritesTheThumbnailAndThenAnEntryLaterThanTheTombstone() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.delete(ids.take(1))
        val t = w.winner(ids[0])
        val thumb = w.rig.objectBytes("t/${ids[0]}")
        w.pass(HOUR)
        val from = w.server.requests.size
        assertTrue(w.removals().request(ids.take(1), RemovalMode.PutBack, mapOf(ids[0] to t)) is Asked.Queued)
        assertEquals(from, w.server.requests.size)
        val run = w.removals().run()
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals(1, run.putBack)
        assertEquals(listOf("PUT t/", "PUT x/"), w.writes(from))
        val mine = w.server.requests.drop(from)
        val put = mine.indexOfFirst { it.method == "PUT" }
        assertTrue(mine.take(put).any { it.method == "HEAD" && it.key == "o/${ids[0]}" })
        assertTrue(mine.take(put).any { it.method == "HEAD" && it.key == "t/${ids[0]}" })
        val x = w.view().of(ids[0])
        assertFalse(x.deleted)
        assertTrue(x.latestEntryAt!! > t.atMs)
        assertTrue(x.latestEntryAt!! in w.bucketNow until w.bucketNow + MINUTE)
        assertTrue(thumb.contentEquals(w.rig.objectBytes("t/${ids[0]}")))
        assertEquals(setOf<String>(), w.removedPlaces())
        assertTrue(w.removals().pending().isEmpty())
        // Nothing of it is ever erased, however long after.
        w.pass(100 * DAY)
        w.removals().run()
        w.removals().run()
        assertTrue(w.both(ids[0]))
        assertTrue(w.server.requests("DELETE").isEmpty())
    }

    @Test
    fun aPutBackOfAnOriginalThatIsGoneWritesNothing() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        val t = w.winner(ids[0])
        w.server.objects.remove("o/${ids[0]}")
        val from = w.server.requests.size
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to t))
        val run = w.removals().run(purge = false)
        assertEquals(1, run.erasedBefore)
        assertEquals(0, run.putBack)
        assertEquals(emptyList<String>(), w.writes(from))
        assertTrue(w.view().of(ids[0]).deleted)
        assertEquals(setOf("o/${ids[0]}"), w.removedPlaces())
        assertTrue(w.removals().pending().isEmpty())
    }

    @Test
    fun aPutBackWhoseThumbnailIsGoneWritesAnEmptyOne() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        w.server.objects.remove("t/${ids[0]}")
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0])))
        assertEquals(1, w.removals().run().putBack)
        assertEquals(0, w.rig.openThumb(ids[0]).size)
        val entry = w.view().of(ids[0]).entry!!
        assertFalse(entry.thumbnail)
    }

    @Test
    fun aPutBackWhileTheBucketDoesNotAnswerForAnObjectWaits() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0])))
        w.server.inject(Int.MAX_VALUE, FakeS3Server.Fault.Status(500, "InternalError")) { it.method == "HEAD" && it.key.startsWith("o/") }
        val from = w.server.requests.size
        val run = w.removals().run(purge = false)
        assertEquals(0, run.putBack)
        assertEquals(1, run.waiting)
        assertEquals(emptyList<String>(), w.writes(from))
        w.server.clearFaults()
        assertEquals(1, w.removals().run().putBack)
    }

    @Test
    fun aPutBackCopiesBackAnOriginalThatWasOnlyHidden() {
        val w = World(Versioning.ON)
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        val bytes = w.rig.objectBytes("o/${ids[0]}")
        // Another purger whose key could not erase hid the name: the bytes are a version still.
        w.server.versionsOf("o/${ids[0]}") += FakeS3Server.Ver("hidden", null, w.bucketNow)
        w.server.objects.remove("o/${ids[0]}")
        w.pass(HOUR)
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0])))
        assertEquals(1, w.removals().run().putBack)
        assertTrue(bytes.contentEquals(w.rig.objectBytes("o/${ids[0]}")))
        assertFalse(w.view().of(ids[0]).deleted)
    }

    @Test
    fun aPutBackOverATombstoneThatIsNotTheOneSeenWritesNothing() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        val seen = w.winner(ids[0])
        // Erased now on another device meanwhile.
        w.rig.putSegment(w.rig.tombstone(ids[0], seen.atMs + 5, seen.atMs + 5))
        val from = w.server.requests.size
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to seen))
        val run = w.removals().run(purge = false)
        assertEquals(1, run.erasedElsewhere)
        assertEquals(emptyList<String>(), w.writes(from))
        assertTrue(w.view().of(ids[0]).deleted)
    }

    @Test
    fun aPutBackADayPastItsTimeIsTooLate() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids, hold = 7)
        val seen = w.winner(ids[0])
        w.pass(8 * DAY + 2 * HOUR)
        val from = w.server.requests.size
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to seen))
        val run = w.removals().run(purge = false)
        assertEquals(1, run.tooLate)
        assertEquals(emptyList<String>(), w.writes(from))
        assertTrue(w.view().of(ids[0]).deleted)
    }

    @Test
    fun anItemPutBackWhoseOriginalIsGoneAtTheNextLookIsHiddenAgain() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0])))
        assertEquals(1, w.removals().run().putBack)
        assertFalse(w.view().of(ids[0]).deleted)
        // A purge elsewhere was at its erase while the entry was written.
        w.server.objects.remove("o/${ids[0]}")
        w.pass(HOUR)
        val run = w.removals().run()
        assertEquals(1, run.erasedBefore)
        val x = w.view().of(ids[0])
        assertTrue(x.deleted)
        assertEquals("due at once", x.tombstone!!.atMs, x.tombstone!!.purgeAfterMs)
        assertEquals(setOf("o/${ids[0]}"), w.removedPlaces())
        // Looked at and done with: a later run asks nothing more about it.
        val from = w.server.requests.size
        w.removals().run(purge = false)
        assertEquals(from, w.server.requests.size)
    }

    @Test
    fun aPutBackKilledAtAnyRequestEndsTheSameAfterTheNextRun() = atEveryRequest(
        given = { w ->
            val ids = w.backup(2)
            w.pass(HOUR)
            w.delete(ids.take(1))
            w.pass(HOUR)
            assertTrue(w.removals().request(ids.take(1), RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0]))) is Asked.Queued)
            ids
        },
        scene = { w -> w.removals().run() },
        then = { w, ids, said ->
            val x = w.view().of(ids[0])
            assertFalse(said, x.deleted)
            assertTrue(said, x.latestEntryAt!! > x.tombstone!!.atMs)
            assertTrue(said, ids.all(w::both))
            assertEquals(said, setOf<String>(), w.removedPlaces())
            assertTrue(said, w.removals().pending().isEmpty())
            assertTrue(said, w.server.requests("DELETE").isEmpty())
        },
    )

    @Test
    fun oneWrongNotFoundNeverHidesAnItemOrEmptiesItsThumbnail() {
        val w = World()
        val ids = w.backup(1)
        val (o, t) = listOf("o/${ids[0]}", "t/${ids[0]}")
        val thumb = w.rig.objectBytes(t)
        w.pass(HOUR)
        w.delete(ids)
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0])))
        fun notFoundOnce(name: String) = w.server.inject(1, FakeS3Server.Fault.Status(404, "NoSuchKey")) { it.method == "HEAD" && it.key == name }
        // Before the put back: the original, then the thumbnail, each answered "not found" once while the listing still shows it.
        for (name in listOf(o, t)) {
            notFoundOnce(name)
            val from = w.server.requests.size
            val run = w.removals().run(purge = false)
            assertEquals("$name: not taken for erased", 0, run.erasedBefore)
            assertEquals("$name: it waits for a run that gets an answer", 1, run.waiting)
            assertEquals("$name: nothing was written", emptyList<String>(), w.writes(from))
        }
        assertEquals(1, w.removals().run().putBack)
        assertTrue(thumb.contentEquals(w.rig.objectBytes(t)))
        assertTrue(w.view().of(ids[0]).entry!!.thumbnail)
        // After it, at the second look: the same wrong answer hides nothing, and the look is made again by the next run.
        for (name in listOf(o, t)) {
            w.pass(HOUR)
            notFoundOnce(name)
            val from = w.server.requests.size
            val run = w.removals().run()
            assertEquals(name, 0, run.erasedBefore)
            assertEquals("$name: no tombstone, no empty thumbnail", emptyList<String>(), w.writes(from))
            assertFalse(name, w.view().of(ids[0]).deleted)
        }
        assertTrue(thumb.contentEquals(w.rig.objectBytes(t)))
        assertEquals(setOf<String>(), w.removedPlaces())
        w.pass(100 * DAY)
        w.removals().run()
        assertTrue(w.both(ids[0]))
    }

    @Test
    fun aPutBackInTheLastHourOfItsDayIsTooLate() {
        // The purge of any device may start a whole day after the purge time: a put back is not begun so close to it that its thumbnail could land
        // between that purge's last look and its erase of the original.
        for ((past, allowed) in listOf(DAY - HOUR - MINUTE to true, DAY - HOUR + MINUTE to false)) {
            val w = World()
            val ids = w.backup(1)
            w.pass(HOUR)
            w.delete(ids, hold = 7)
            val seen = w.winner(ids[0])
            w.pass(seen.purgeAfterMs - w.bucketNow + past)
            val from = w.server.requests.size
            w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to seen))
            val run = w.removals().run(purge = false)
            assertEquals("$past", if (allowed) 1 else 0, run.putBack)
            assertEquals("$past", if (allowed) 0 else 1, run.tooLate)
            assertEquals("$past", !allowed, w.view().of(ids[0]).deleted)
            if (!allowed) assertEquals(emptyList<String>(), w.writes(from))
        }
    }

    @Test
    fun aPutBackAskedInTimeHoldsTheItemOnThisPhoneUntilItIsWritten() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.delete(ids, hold = 7)
        val seen = w.winner(ids[0])
        // Asked for on the last held day, with no network: it waits in the queue.
        w.pass(6 * DAY)
        val asked = w.removals().request(ids.take(1), RemovalMode.PutBack, mapOf(ids[0] to seen))
        assertTrue(asked is Asked.Queued)
        assertEquals("a screen shows it as waiting, not as back", setOf(ids[0]), w.removals().pendingPutBacks())
        // Three days on the phone is online again, and the bucket does not answer for the original at first.
        w.pass(3 * DAY)
        w.server.inject(Int.MAX_VALUE, FakeS3Server.Fault.Status(500, "InternalError")) { it.method == "HEAD" && it.key == "o/${ids[0]}" }
        val first = w.removals().run()
        assertEquals(RemovalEnd.DONE, first.end)
        assertEquals("the other one, due for a day, is erased", listOf(ids[1]), first.purge!!.erased)
        assertTrue("the one the user asked to keep is not: its put back still waits", w.both(ids[0]))
        assertEquals(1, first.waiting)
        assertEquals(0, first.tooLate)
        w.server.clearFaults()
        val second = w.removals().run()
        assertEquals("written late, because it was asked for in time and its objects are still there", 1, second.putBack)
        assertEquals(setOf<String>(), w.removals().pendingPutBacks())
        assertFalse(w.view().of(ids[0]).deleted)
        assertTrue(w.both(ids[0]))
        assertEquals(setOf("o/${ids[1]}"), w.removedPlaces())
        w.pass(100 * DAY)
        w.removals().run()
        assertTrue(w.both(ids[0]))
    }

    @Test
    fun aPutBackAskedInTimeWhoseObjectsAnotherPhoneErasedSaysSo() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids, hold = 7)
        val seen = w.winner(ids[0])
        w.pass(6 * DAY)
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to seen))
        w.pass(3 * DAY)
        // Another phone's purge got there first.
        w.server.objects.remove("o/${ids[0]}")
        w.server.objects.remove("t/${ids[0]}")
        val from = w.server.requests.size
        val run = w.removals().run()
        assertEquals(1, run.erasedBefore)
        assertEquals(0, run.putBack)
        assertEquals(emptyList<String>(), w.writes(from))
        assertTrue(w.view().of(ids[0]).deleted)
        assertTrue(w.removals().pending().isEmpty())
    }

    @Test
    fun aSecondRequestForAnIdThatStillWaitsIsRefused() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.delete(ids.take(1))
        val seen = w.winner(ids[0])
        val back = w.removals().request(ids.take(1), RemovalMode.PutBack, mapOf(ids[0] to seen)) as Asked.Queued
        // A delete of the same id before the put back was applied: both would be judged against one reading of the list.
        assertEquals("the screen is told which ids wait", Asked.Refused(null, setOf(ids[0])), w.removals().request(ids, RemovalMode.Delete(30)))
        assertTrue(w.removals().request(ids.take(1), RemovalMode.EraseNow, mapOf(ids[0] to seen)) is Asked.Refused)
        assertEquals("nothing of the refused requests was saved", listOf(ids[0]), w.removals().pending().flatMap { row -> row.items.map { it.id } })
        // The way to change one's mind is the cancel, and then the new request.
        assertEquals(1, w.removals().cancel(back.rowId))
        assertTrue(w.removals().request(ids, RemovalMode.Delete(30)) is Asked.Queued)
        assertTrue("the same again is refused too", w.removals().request(ids.drop(1), RemovalMode.Delete(7)) is Asked.Refused)
        val run = w.removals().run()
        assertEquals("the one deleted now, and the one deleted before whose put back was cancelled", 2, run.marked)
        assertTrue(w.view().of(ids[0]).deleted && w.view().of(ids[1]).deleted)
        // Once a run has settled an id it can be asked about again.
        assertTrue(w.removals().request(ids.drop(1), RemovalMode.PutBack, mapOf(ids[1] to w.winner(ids[1]))) is Asked.Queued)
    }

    // ------------------------------------------------------------------------------------------------ erase now

    @Test
    fun eraseNowMakesAnItemDueAndItsObjectsGoADayLaterAndNeverInTheTap() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.delete(ids)
        val seen = w.winner(ids[0])
        w.pass(2 * DAY)
        val from = w.server.requests.size
        assertTrue(w.removals().request(ids.take(1), RemovalMode.EraseNow, mapOf(ids[0] to seen)) is Asked.Queued)
        assertEquals(from, w.server.requests.size)
        val run = w.removals().run()
        assertEquals(1, run.marked)
        val t = w.winner(ids[0])
        assertEquals(t.atMs, t.purgeAfterMs)
        assertTrue(t.atMs > seen.atMs)
        assertTrue("not in the run that wrote it", w.both(ids[0]))
        w.pass(23 * HOUR)
        w.removals().run()
        assertTrue("not within the day", w.both(ids[0]))
        w.pass(2 * HOUR)
        val purge = w.purged()
        assertEquals(listOf(ids[0]), purge.erased)
        assertTrue(w.neither(ids[0]))
        assertTrue("the other waits for its thirty days", w.both(ids[1]))
        assertEquals(listOf("t/${ids[0]}", "o/${ids[0]}"), w.server.requests("DELETE").map { it.key })
        assertTrue(ids[0] in w.gone)
    }

    @Test
    fun eraseNowOverATombstoneThatIsNotTheOneSeenWritesNothing() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        val seen = w.winner(ids[0])
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to seen))
        assertEquals(1, w.removals().run().putBack)
        // Put back meanwhile: the Erase now of the old screen does nothing.
        val from = w.server.requests.size
        w.removals().request(ids, RemovalMode.EraseNow, mapOf(ids[0] to seen))
        val run = w.removals().run()
        assertEquals(0, run.marked)
        assertEquals(1, run.putBackElsewhere)
        assertEquals(emptyList<String>(), w.writes(from))
        assertFalse(w.view().of(ids[0]).deleted)
    }

    // ------------------------------------------------------------------------------------------------ the purge

    @Test
    fun thePurgeErasesExactlyWhatHasBeenDueForADayHoweverTheBucketKeepsVersions() {
        for (mode in Versioning.entries) {
            val w = World(mode)
            val ids = w.backup(5)
            val (week, month, live, back, now) = ids
            w.pass(HOUR)
            w.delete(listOf(week, back), hold = 7)
            w.delete(listOf(month), hold = 30)
            w.delete(listOf(now), hold = 0)
            w.removals().request(listOf(back), RemovalMode.PutBack, mapOf(back to w.winner(back)))
            assertEquals(1, w.removals().run().putBack)
            assertTrue("$mode: nothing yet", ids.all(w::both))
            w.pass(DAY + HOUR)
            assertEquals("$mode", listOf(now), w.purged().erased)
            w.pass(7 * DAY - HOUR - MINUTE)
            assertEquals("$mode: a week and a day, less a minute", emptyList<String>(), w.purged().erased)
            w.pass(2 * MINUTE)
            val purge = w.purged()
            assertEquals("$mode", listOf(week), purge.erased)
            assertFalse(purge.cannotErase)
            assertTrue("$mode", w.neither(week) && w.neither(now))
            assertTrue("$mode", w.both(month) && w.both(live) && w.both(back))
            val erased = w.server.requests("DELETE").map { it.key }
            assertEquals("$mode: the thumbnail before the original, and no other name", listOf("t/$now", "o/$now", "t/$week", "o/$week"), erased)
            if (mode == Versioning.ON) {
                assertTrue("every erase names its version", w.server.requests("DELETE").all { it.has("versionId") })
                assertTrue("no version is left", w.server.versionsOf("o/$week").isEmpty() && w.server.versionsOf("t/$week").isEmpty())
            }
            // Asked again: nothing more to do, and nothing more is asked about what is gone.
            val from = w.server.requests.size
            assertEquals(emptyList<String>(), w.purged().erased)
            assertTrue(w.server.requests.drop(from).none { it.key.endsWith(week) || it.method == "DELETE" })
            // The copy on the phone is not sent again by a later run.
            val puts = w.server.requests("PUT", "o/").size
            assertEquals(BackupEnd.Complete, w.engine().run(w.sources.values.toList()).end)
            assertEquals(puts, w.server.requests("PUT", "o/").size)
        }
    }

    @Test
    fun nothingIsErasedWithinADayOfTheMarkersRaise() {
        val w = World()
        val ids = w.backup(1)
        // Due long ago by its own line, written by another device, under a marker this run raises.
        w.server.modified[w.rig.putSegment(w.rig.tombstone(ids[0], T0 + 10 * DAY, T0 + 10 * DAY))] = T0 + HOUR
        w.pass(100 * DAY)
        assertEquals(PurgePause.MARKER, w.purged().paused)
        assertEquals(2, w.marker().version)
        w.pass(23 * HOUR)
        assertEquals(PurgePause.MARKER, w.purged().paused)
        assertTrue(w.both(ids[0]))
        w.pass(2 * HOUR)
        assertEquals(listOf(ids[0]), w.purged().erased)
    }

    @Test
    fun aMarkerThatSaysTwoWithNoRaiseTimeIsGivenOneAndThePurgeWaitsADayFromThen() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids, hold = 0)
        w.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":2,"check":"${CloudRepo.check(w.rig.code)}"}""".toByteArray(), emptyMap())
        w.pass(50 * DAY)
        assertEquals(PurgePause.MARKER, w.purged().paused)
        assertTrue(w.marker().raisedMs!! in w.bucketNow until w.bucketNow + MINUTE)
        assertTrue(w.both(ids[0]))
        w.pass(DAY + HOUR)
        assertEquals(listOf(ids[0]), w.purged().erased)
    }

    @Test
    fun aLineOfALaterFormatOrASegmentThatDoesNotOpenStopsThePurge() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids, hold = 0)
        w.pass(3 * DAY)
        val later = w.rig.putSegment("""{"v":3,"k":"later"}""")
        assertEquals(PurgePause.INDEX, w.purged().paused)
        w.server.objects.remove(later)
        // A segment that does not open.
        val name = w.rig.segments().first()
        val whole = w.rig.objectBytes(name)
        w.server.objects[name] = FakeS3Server.Stored(whole.copyOf(whole.size - 1), emptyMap())
        assertEquals(PurgePause.INDEX, w.purged().paused)
        assertTrue(w.both(ids[0]))
        assertTrue(w.server.requests("DELETE").isEmpty())
    }

    @Test
    fun thePurgeGoesByTheEarlierOfTheTwoClocks() {
        for (behind in listOf("phone", "bucket")) {
            val w = World()
            val ids = w.backup(1)
            w.pass(HOUR)
            w.delete(ids, hold = 7)
            // One clock says nine days on, the other only two.
            if (behind == "phone") {
                w.bucketNow += 9 * DAY
                w.phoneNow += 2 * DAY
            } else {
                w.bucketNow += 2 * DAY
                w.phoneNow += 9 * DAY
            }
            assertEquals(behind, emptyList<String>(), w.purged().erased)
            assertTrue(behind, w.both(ids[0]))
            assertTrue(w.server.requests("DELETE").isEmpty())
        }
    }

    @Test
    fun anObjectWrittenAsLateAsTheTombstonesSegmentIsKept() {
        for (mode in Versioning.entries) {
            val w = World(mode)
            val ids = w.backup(2)
            w.pass(HOUR)
            w.delete(ids, hold = 0)
            // Something wrote the first one's thumbnail after the deletion (a put back whose entry was lost).
            w.pass(HOUR)
            w.rig.s3().put("t/${ids[0]}", w.rig.sealThumb(ids[0], byteArrayOf(9)))
            w.pass(3 * DAY)
            val purge = w.purged()
            assertEquals("$mode", listOf(ids[1]), purge.erased)
            assertEquals("$mode", setOf(ids[0]), purge.kept.keys)
            assertTrue("$mode", w.both(ids[0]))
            assertEquals("$mode", listOf("t/${ids[1]}", "o/${ids[1]}"), w.server.requests("DELETE").map { it.key })
            // Kept is on record: it can be put back however long after, over the tombstone it was kept under.
            w.pass(30 * DAY)
            w.removals().request(ids.take(1), RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0])))
            assertEquals("$mode", 1, w.removals().run().putBack)
            assertFalse(w.view().of(ids[0]).deleted)
        }
    }

    @Test
    fun anOriginalWrittenAfterTheDeletionIsKeptWithItsOldThumbnail() {
        for (mode in Versioning.entries) {
            val w = World(mode)
            val ids = w.backup(2)
            w.pass(HOUR)
            w.delete(ids, hold = 0)
            // An upload of the same file whose entry never reached the list: only the original is new.
            w.pass(HOUR)
            w.rig.s3().put("o/${ids[0]}", w.rig.objectBytes("o/${ids[0]}"))
            w.pass(3 * DAY)
            val purge = w.purged()
            assertEquals("$mode", listOf(ids[1]), purge.erased)
            assertEquals("$mode", setOf(ids[0]), purge.kept.keys)
            assertTrue("$mode: nothing of it goes, the thumbnail neither", w.both(ids[0]))
        }
    }

    @Test
    fun aPurgeOfManyIdsListsTheVersionsWholeAndErasesTheSame() {
        for (mode in Versioning.entries) {
            val w = World(mode)
            val ids = w.backup(54)
            val chosen = ids.take(52)
            w.pass(HOUR)
            w.delete(chosen + ids[53], hold = 0)
            // One of them is written again after the deletion: the listing made at the start must not be the last word on it.
            w.pass(HOUR)
            w.rig.s3().put("t/${ids[53]}", w.rig.sealThumb(ids[53], byteArrayOf(3)))
            w.pass(3 * DAY)
            val from = w.server.requests.size
            val purge = w.purged()
            assertEquals("$mode", chosen.sorted(), purge.erased.sorted())
            assertEquals("$mode", setOf(ids[53]), purge.kept.keys)
            assertTrue("$mode", chosen.all(w::neither))
            assertTrue("$mode", w.both(ids[52]) && w.both(ids[53]))
            val names = chosen.flatMap { listOf("o/$it", "t/$it") }
            assertEquals("$mode", names.sorted(), w.server.requests("DELETE").map { it.key }.sorted())
            val listings = w.server.requests.drop(from).count { it.method == "GET" && it.has("versions") }
            if (mode != Versioning.NOT_IMPLEMENTED) assertTrue("$mode: two listings of everything and two looks an id, not four ($listings)", listings <= 2 * 53 + 4)
        }
    }

    @Test
    fun aThumbnailWrittenBetweenItsEraseAndTheOriginalsKeepsTheOriginal() {
        for (mode in Versioning.entries) {
            val w = World(mode)
            val ids = w.backup(1)
            w.pass(HOUR)
            w.delete(ids, hold = 0)
            w.pass(3 * DAY)
            // A put back on another device writes its thumbnail just as this purge erases the old one.
            var erasing = false
            var done = false
            w.server.onRequest = { r ->
                if (r.method == "DELETE" && r.key.startsWith("t/")) erasing = true
                if (erasing && !done && r.method == "GET") {
                    done = true
                    w.server.onRequest = null
                    w.rig.s3().put("t/${ids[0]}", w.rig.sealThumb(ids[0], byteArrayOf(7)))
                }
            }
            val purge = w.purged()
            assertTrue("$mode", done)
            assertEquals("$mode", emptyList<String>(), purge.erased)
            assertEquals("$mode", setOf(ids[0]), purge.kept.keys)
            assertTrue("$mode: the original stays", w.has("o/${ids[0]}"))
            assertTrue("$mode", w.server.requests("DELETE").none { it.key.startsWith("o/") })
        }
    }

    @Test
    fun aBucketThatBeganToKeepVersionsLaterIsErasedByItsNullVersions() {
        val w = World(Versioning.OFF)
        val ids = w.backup(3)
        val (both, onlyOriginal, live) = ids
        // Versioning is turned on after the first backups: what is there is listed as the version "null" from now on.
        w.server.versioning = Versioning.ON
        w.pass(HOUR)
        // One of them had its thumbnail written again since (a version with an id of its own over the null one), then both are deleted.
        w.rig.s3().put("t/$onlyOriginal", w.rig.objectBytes("t/$onlyOriginal"))
        w.pass(HOUR)
        w.delete(listOf(both, onlyOriginal), hold = 0)
        w.pass(3 * DAY)
        val purge = w.purged()
        assertEquals(listOf(both, onlyOriginal).sorted(), purge.erased.sorted())
        assertEquals(0, purge.hidden)
        assertFalse(purge.cannotErase)
        for (id in listOf(both, onlyOriginal)) {
            assertTrue("$id: not readable", w.neither(id))
            assertEquals("$id: no version of the original is stored, and no delete marker was left over it", emptyList<String>(), w.server.versionsOf("o/$id").map { it.id })
            assertEquals("$id: nor of the thumbnail", emptyList<String>(), w.server.versionsOf("t/$id").map { it.id })
        }
        val erases = w.server.requests("DELETE")
        assertTrue("every erase names a version, the null one by its name", erases.all { it.has("versionId") })
        assertEquals(setOf("o/$both", "t/$both", "o/$onlyOriginal", "t/$onlyOriginal"), erases.filter { it.param("versionId") == "null" }.map { it.key }.toSet())
        assertTrue(w.both(live))
        // Run after run: nothing more is asked of what is gone, and no marker is added.
        val from = w.server.requests.size
        repeat(2) { assertEquals(emptyList<String>(), w.purged().erased) }
        assertTrue(w.server.requests.drop(from).none { it.method == "DELETE" })
        assertTrue(w.removals().pending().isEmpty())
    }

    @Test
    fun aKeyThatMayNotEraseAVersionHidesTheNameAndSaysSoOnce() {
        val w = World(Versioning.ON)
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids, hold = 0)
        w.pass(3 * DAY)
        w.server.canEraseVersions = false
        val purge = w.purged()
        assertTrue(purge.cannotErase)
        assertEquals(emptyList<String>(), purge.erased)
        assertEquals(1, purge.hidden)
        assertTrue("hidden", w.neither(ids[0]))
        assertTrue("and still stored", w.server.versionsOf("o/${ids[0]}").any { it.stored != null })
        assertFalse(ids[0] in w.gone && purge.erased.isNotEmpty())
        // The next run does not try again with this key.
        val from = w.server.requests("DELETE").size
        val next = w.purged()
        assertTrue(next.cannotErase)
        assertEquals(from, w.server.requests("DELETE").size)
        assertEquals(emptyList<String>(), next.erased)
    }

    @Test
    fun aSecondPurgerFindsNothingLeftAndErasesNothingElse() {
        val w = World(Versioning.ON)
        val ids = w.backup(2)
        w.pass(HOUR)
        w.delete(ids.take(1), hold = 0)
        w.pass(3 * DAY)
        assertEquals(listOf(ids[0]), w.purged().erased)
        // Another phone (no record of what is gone) purges the same bucket.
        w.rig.removedFile.delete()
        val from = w.server.requests("DELETE").size
        val run = w.removals().run()
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals(from, w.server.requests("DELETE").size)
        assertTrue(w.both(ids[1]))
    }

    @Test
    fun aPurgeKilledAtAnyRequestErasesExactlyWhatWasDueInTheEnd() {
        for (mode in listOf(Versioning.OFF, Versioning.ON)) atEveryRequest(
            mode,
            given = { w ->
                val ids = w.backup(3)
                w.pass(HOUR)
                w.delete(ids.take(2), hold = 7)
                w.pass(9 * DAY)
                ids
            },
            scene = { w -> w.removals().run() },
            then = { w, ids, said ->
                assertTrue("$mode $said", w.neither(ids[0]) && w.neither(ids[1]))
                assertTrue("$mode $said: what was not chosen stays", w.both(ids[2]))
                val names = ids.take(2).flatMap { listOf("o/$it", "t/$it") }.toSet()
                assertTrue("$mode $said", w.server.requests("DELETE").all { it.key in names })
                assertTrue("$mode $said", w.view().of(ids[0]).deleted && !w.view().of(ids[2]).deleted)
                assertEquals("$mode $said", ids.take(2).map { "o/$it" }.toSet(), w.removedPlaces())
            },
        )
    }

    // ------------------------------------------------------------------------------------------------ back up again

    @Test
    fun backUpAgainSendsANewCopyLaterThanTheTombstoneAtOnce() {
        val w = World()
        val ids = w.backup(2)
        val source = w.sources.getValue(ids[0])
        w.pass(HOUR)
        w.delete(ids.take(1), hold = 0)
        w.pass(3 * DAY)
        assertEquals(listOf(ids[0]), w.purged().erased)
        val t = w.winner(ids[0])
        assertFalse("a key the ledger has no removed row of", w.removals().backUpAgain("no such file"))
        assertTrue(w.removals().backUpAgain(source.key))
        // The phone's clock is far behind: the entry is later than the tombstone all the same.
        w.phoneNow -= 300 * DAY
        w.rig.nowMs = T0 - 300 * DAY
        val from = w.server.requests.size
        assertEquals(BackupEnd.Complete, w.engine().run(listOf(source)).end)
        val mine = w.server.requests.drop(from).filter { it.method == "PUT" }.map { it.key.take(2) }
        assertEquals("the thumbnail, the original, and its segment at once", listOf("t/", "o/", "x/"), mine)
        val x = w.view().of(ids[0])
        assertFalse(x.deleted)
        assertTrue(x.latestEntryAt!! > t.atMs)
        assertTrue(w.both(ids[0]))
        assertEquals(setOf<String>(), w.removedPlaces())
        // And the purge leaves the new copy alone, now and later.
        w.phoneNow += 300 * DAY
        w.pass(40 * DAY)
        w.removals().run()
        assertTrue(w.both(ids[0]))
    }

    // ------------------------------------------------------------------------------------------------ the journal

    @Test
    fun aBackupNeverStoresATombstoneThatWaitsInTheJournal() {
        val w = World()
        val ids = w.backup(1)
        // What a removal killed before its segment leaves.
        val t = Tombstone(ids[0], w.bucketNow + 5, w.bucketNow + 5)
        w.rig.index().bury(t)
        assertEquals("it is there after a restart", listOf(t), w.rig.index().graves())
        w.backup(1)
        assertFalse("a run's own segment does not carry it", w.view().of(ids[0]).deleted)
        assertEquals(listOf(t), w.rig.index().graves())
        assertEquals(1, w.marker().version)
        // The writer's next run stores it, under a marker it raised first.
        val from = w.server.requests.size
        assertEquals(RemovalEnd.DONE, w.removals().run(purge = false).end)
        assertEquals(listOf("PUT re", "PUT x/"), w.writes(from))
        assertEquals(t, w.winner(ids[0]))
        assertTrue(w.rig.index().graves().isEmpty())
    }

    @Test
    fun whatAPhoneSawAsTwoItNeverWritesAsLess() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        assertEquals(2, w.rig.state().format())
        w.server.objects.remove("repo.json")
        w.server.objects.keys.filter { it.startsWith("x/") }.forEach { w.server.objects.remove(it) }
        w.backup(1)
        assertEquals(2, w.marker().version)
    }

    // ------------------------------------------------------------------------------------------------ a screen and a run at once

    @Test
    fun anUndoWhileARunIsGoingIsNeverAppliedByThatRun() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        val asked = w.removals().request(ids, RemovalMode.Delete(0)) as Asked.Queued
        // The screen's writer and the worker's are two objects over the same files; the Undo lands after the run read its queue.
        val screen = w.removals()
        var undone = -1
        w.server.onRequest = { r -> if (undone < 0 && r.method == "PUT" && r.key == "repo.json") undone = screen.cancel(asked.rowId) }
        val run = w.removals().run()
        w.server.onRequest = null
        assertEquals("the Undo was told it took both out", 2, undone)
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals(0, run.marked)
        assertTrue("no tombstone was written", ids.none { w.view().of(it).deleted })
        assertTrue(w.rig.index().graves().isEmpty())
        assertEquals(setOf<String>(), w.removedPlaces())
        assertTrue("and the run did not put the row back", w.removals().pending().isEmpty())
        // However long after: nothing of them is erased.
        w.pass(40 * DAY)
        w.removals().run()
        assertTrue(ids.all(w::both))
        assertTrue(w.server.requests("DELETE").isEmpty())
    }

    @Test
    fun aRequestMadeWhileARunIsGoingIsKeptForTheNextRun() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.removals().request(ids.take(1), RemovalMode.Delete(30))
        val screen = w.removals()
        var asked: Asked? = null
        w.server.onRequest = { r -> if (asked == null && r.method == "PUT" && r.key == "repo.json") asked = screen.request(ids.drop(1), RemovalMode.Delete(30)) }
        assertEquals(1, w.removals().run().marked)
        w.server.onRequest = null
        assertTrue(asked is Asked.Queued)
        assertEquals("the second request is still there", listOf(ids[1]), w.removals().pending().flatMap { row -> row.items.map { it.id } })
        assertFalse(w.view().of(ids[1]).deleted)
        assertEquals(1, w.removals().run().marked)
        assertTrue(w.view().of(ids[1]).deleted)
    }

    @Test
    fun anUndoAfterTheLineWasRecordedTakesNothingOutAndSaysSo() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        val asked = w.removals().request(ids, RemovalMode.Delete(30)) as Asked.Queued
        val screen = w.removals()
        var undone = -1
        w.server.onRequest = { r -> if (undone < 0 && r.method == "PUT" && r.key.startsWith("x/")) undone = screen.cancel(asked.rowId) }
        assertEquals(1, w.removals().run().marked)
        w.server.onRequest = null
        assertEquals("too late for a cancel: the screen asks for a put back", 0, undone)
        assertTrue(w.view().of(ids[0]).deleted)
        assertEquals(setOf("o/${ids[0]}"), w.removedPlaces())
    }

    @Test
    fun anUndoOfAPutBackThatHasStartedTakesNothingOut() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        val asked = w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0]))) as Asked.Queued
        val screen = w.removals()
        var undone = -1
        w.server.onRequest = { r -> if (undone < 0 && r.method == "PUT" && r.key.startsWith("t/")) undone = screen.cancel(asked.rowId) }
        assertEquals(1, w.removals().run().putBack)
        w.server.onRequest = null
        assertEquals("its thumbnail was being written: it is put back, and the cancel says it took nothing out", 0, undone)
        assertFalse(w.view().of(ids[0]).deleted)
        assertTrue(w.removals().pending().isEmpty())
    }

    @Test
    fun anUndoKeptOnAScreenNeverNamesALaterRequest() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        val first = w.removals().request(ids.take(1), RemovalMode.Delete(30)) as Asked.Queued
        assertEquals(1, w.removals().cancel(first.rowId))
        assertFalse("the queue is empty, and its file gone", w.rig.removalsFile.exists())
        val second = w.removals().request(ids.drop(1), RemovalMode.Delete(30)) as Asked.Queued
        assertTrue(second.rowId != first.rowId)
        assertEquals("the old Undo takes nothing of the new request", 0, w.removals().cancel(first.rowId))
        assertEquals(1, w.removals().pending().size)
    }

    // ------------------------------------------------------------------------------------------------ a writer kept across other work

    @Test
    fun aWriterKeptAcrossABackupReadsItsFilesAgainAtEachRun() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        val kept = w.removals()
        // Its first run reads the journal, the state and the records as they are now.
        assertEquals(RemovalEnd.DONE, kept.run().end)
        // A backup since: one more segment (the next number is spent), and an entry that waits in the journal for its flush.
        w.backup(1)
        val waiting = w.view().of(ids[1]).entry!!.copy(atMs = w.phoneNow + 1)
        w.rig.index().add(waiting)
        assertTrue(kept.request(ids.take(1), RemovalMode.Delete(30)) is Asked.Queued)
        assertEquals(1, kept.run().marked)
        assertEquals("the backup's waiting entry is still in the journal", 1, w.rig.index().pendingCount())
        val read = w.rig.index().read()
        assertEquals("and no segment number was used twice", 0, read.duplicateSeqs)
        assertEquals(emptyList<Int>(), read.gaps)
    }

    @Test
    fun aWriterKeptAcrossAnotherWritersPutBackStillLooksAtItAgain() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        val kept = w.removals()
        assertEquals(RemovalEnd.DONE, kept.run().end)
        w.delete(ids)
        w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0])))
        assertEquals(1, w.removals().run().putBack)
        // A purge elsewhere was at its erase while the entry was written.
        w.server.objects.remove("o/${ids[0]}")
        w.pass(HOUR)
        assertEquals("the record of the put back is read at this run, not when the writer was made", 1, kept.run().erasedBefore)
        assertTrue(w.view().of(ids[0]).deleted)
    }

    @Test
    fun aPutBackKilledRightAfterItsSegmentWasStoredIsStillLookedAtAgain() {
        fun given(w: World): List<String> {
            val ids = w.backup(1)
            w.pass(HOUR)
            w.delete(ids)
            w.pass(HOUR)
            assertTrue(w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0]))) is Asked.Queued)
            return ids
        }
        // Which request of the run stores the segment.
        val rehearsal = World()
        given(rehearsal)
        var count = 0
        var segmentAt = 0
        rehearsal.server.onRequest = { r ->
            count++
            if (r.method == "PUT" && r.key.startsWith("x/")) segmentAt = count
        }
        rehearsal.removals().run()
        rehearsal.server.onRequest = null
        assertTrue(segmentAt > 0)

        val w = World()
        val ids = given(w)
        assertTrue(w.killedAt(segmentAt, landed = true) { w.removals().run() })
        assertFalse("the entry reached the bucket", w.view().of(ids[0]).deleted)
        // The purge it raced took the original.
        w.server.objects.remove("o/${ids[0]}")
        val run = w.removals().run()
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals("an entry with no object does not stay live", 1, run.erasedBefore)
        assertTrue(w.view().of(ids[0]).deleted)
        assertEquals(setOf("o/${ids[0]}"), w.removedPlaces())
    }

    // ------------------------------------------------------------------------------------------------ a run that does not look for items to erase

    // A host looks for items to erase at most once a day, and never before a cloud held a delete: most runs that apply a request are run(purge = false).
    // What such a run stored is settled against the list read again after it, as in any other run.

    @Test
    fun theFirstDeleteEverIsSettledByARunThatDoesNotPurge() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        assertTrue(w.removals().request(ids.take(1), RemovalMode.Delete(30)) is Asked.Queued)
        val run = w.removals().run(purge = false)
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals("it is deleted and held, and said so", 1, run.marked)
        assertEquals("nobody put it back", 0, run.putBackElsewhere)
        assertEquals(0, run.waiting)
        assertTrue(w.view().of(ids[0]).deleted)
        assertEquals("the phone's file is never sent again", setOf("o/${ids[0]}"), w.removedPlaces())
        assertEquals("a restore that waits for it is told", listOf(ids[0]), w.deleted)
        assertEquals("held: its saved copies stay", emptyList<String>(), w.gone)
        assertEquals(emptyList<RemovalRow>(), w.removals().pending())
    }

    @Test
    fun aDeleteWithinADayOfALookIsSettledByARunThatDoesNotPurge() {
        val w = World()
        val ids = w.backup(3)
        w.pass(HOUR)
        // The cloud holds deletes already, and was looked at for items to erase a moment ago.
        w.delete(ids.take(1))
        w.deleted.clear()
        w.pass(HOUR)
        assertTrue(w.removals().request(listOf(ids[1]), RemovalMode.Delete(30)) is Asked.Queued)
        val run = w.removals().run(purge = false)
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals(1, run.marked)
        assertEquals(0, run.putBackElsewhere)
        assertEquals(setOf("o/${ids[0]}", "o/${ids[1]}"), w.removedPlaces())
        assertEquals(listOf(ids[1]), w.deleted)
        assertEquals(w.winner(ids[1]).atMs, w.ledger.removed(w.rig.targetId).values.single { it.destPath == "o/${ids[1]}" }.atMs)
        assertEquals(emptyList<RemovalRow>(), w.removals().pending())
    }

    @Test
    fun anEraseNowWithinADayOfALookIsSettledByItsOwnTombstone() {
        val w = World()
        val ids = w.backup(2)
        w.pass(HOUR)
        w.delete(ids.take(1))
        val seen = w.winner(ids[0])
        w.deleted.clear()
        w.pass(HOUR)
        assertTrue(w.removals().request(ids.take(1), RemovalMode.EraseNow, mapOf(ids[0] to seen)) is Asked.Queued)
        val run = w.removals().run(purge = false)
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals(1, run.marked)
        val now = w.winner(ids[0])
        assertTrue("its own line won", now.atMs > seen.atMs && now.purgeAfterMs == now.atMs)
        assertEquals(listOf(ids[0]), w.deleted)
        assertEquals("its time has come: it is said to be going, and its saved copies go", listOf(ids[0]), w.gone)
        assertTrue("nothing is erased by this run", w.both(ids[0]))
    }

    /** `Date` has whole seconds: the answer to the list read again sets the bucket clock back behind the line this run wrote a moment into that second. */
    @Test
    fun anEraseNowIsDueInItsOwnRunThoughALaterAnswerSetsTheClockBack() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        val seen = w.winner(ids[0])
        w.pass(HOUR)
        assertTrue(w.removals().request(ids, RemovalMode.EraseNow, mapOf(ids[0] to seen)) is Asked.Queued)
        // 300 ms pass before each queued id (where a run asks whether to stop), and none between the last answer and the settling.
        var elapsed = 0L
        val removals = w.rig.removals(w.ledger, { w.phoneNow }, w.running, w.settled, s3 = w.rig.s3(clock = BucketClock { elapsed }))
        val run = removals.run(purge = false) {
            elapsed += 300
            false
        }
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals("written 300 ms after the answer it took the time from", w.bucketNow + 300, w.winner(ids[0]).atMs)
        assertEquals("due by the clock it was written by", ids, w.gone)
    }

    @Test
    fun aPutBackIsSettledByARunThatDoesNotPurge() {
        val w = World()
        val ids = w.backup(1)
        w.pass(HOUR)
        w.delete(ids)
        w.pass(HOUR)
        assertTrue(w.removals().request(ids, RemovalMode.PutBack, mapOf(ids[0] to w.winner(ids[0]))) is Asked.Queued)
        val run = w.removals().run(purge = false)
        assertEquals(RemovalEnd.DONE, run.end)
        assertEquals(1, run.putBack)
        assertFalse(w.view().of(ids[0]).deleted)
        assertEquals("the phone's file counts as backed up again", emptySet<String>(), w.removedPlaces())
    }

    private class Marker(val version: Int, val raisedMs: Long?)

    private companion object {
        const val T0 = 1_800_000_000_000L
        const val MINUTE = 60_000L
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L
    }
}
