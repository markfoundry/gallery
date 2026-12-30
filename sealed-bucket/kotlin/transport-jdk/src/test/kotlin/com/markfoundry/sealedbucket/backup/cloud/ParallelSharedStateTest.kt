package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.SigV4
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the uploads of one run share (docs/CLOUD_BACKUP.md 13.11): the client's memory of disputed ETags, and the index and its journal. */
class ParallelSharedStateTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun stop() = rig.close()

    private fun await(latch: CountDownLatch) = latch.await(10, TimeUnit.SECONDS)

    @Test
    fun twoWritesAtOnceToAProviderOfAnotherEtagFormAreEachLearntFromTheirOwnSecondAnswer() {
        rig.server.wrongEtags = true
        val s3 = rig.s3()
        val xName = "o/" + "a".repeat(64)
        val yName = "o/" + "b".repeat(64)
        val x = s3.createUpload(xName, emptyMap())
        val y = s3.createUpload(yName, emptyMap())
        val tries = ConcurrentHashMap<String, AtomicInteger>()
        val xAgain = CountDownLatch(1)
        val yAgain = CountDownLatch(1)
        val xDone = CountDownLatch(1)
        // The answers alternate, x, y, x, y, and each client thread has taken in the other's answer before its own second one comes.
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.has("uploadId")) {
                val id = s.param("uploadId")!!
                val n = tries.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
                when {
                    id == y && n == 1 -> await(xAgain)
                    id == x && n == 2 -> {
                        xAgain.countDown()
                        await(yAgain)
                    }
                    id == y && n == 2 -> {
                        yAgain.countDown()
                        await(xDone)
                    }
                    id == x && n == 3 -> xDone.countDown()
                }
            }
        }
        val errors = CopyOnWriteArrayList<Throwable>()
        fun part(name: String, upload: String, fill: Byte, done: CountDownLatch?) = thread {
            val bytes = ByteArray(1000) { fill }
            try {
                s3.uploadPart(name, upload, 1, bytes, bytes.size, SigV4.sha256Hex(bytes, 0, bytes.size))
            } catch (e: Throwable) {
                errors += e
            } finally {
                done?.countDown()
            }
        }
        val a = part(xName, x, 1, xDone)
        val b = part(yName, y, 2, null)
        a.join(30_000)
        b.join(30_000)
        assertEquals(emptyList<Throwable>(), errors)
        assertEquals("x was learnt from its second answer, whatever y said in between", 2, tries.getValue(x).get())
        assertEquals(2, tries.getValue(y).get())
        assertFalse(s3.etagsComparable)
    }

    private fun idOf(n: Int) = "%064x".format(n)

    private fun entry(n: Int) = CloudEntry(idOf(n), "IMG_$n.jpg", "DCIM/Camera/", "image/jpeg", n.toLong(), 1L, 1L, 4, 3, false, null, false, 1L)

    @Test
    fun theJournalLosesAndRepeatsNothingWhenEntriesComeFromSeveralThreadsWhileSegmentsGoUp() {
        val index = rig.index()
        val threads = 8
        val each = 40
        val start = CyclicBarrier(threads)
        val errors = CopyOnWriteArrayList<Throwable>()
        val writers = (0 until threads).map { t ->
            thread {
                try {
                    start.await(10, TimeUnit.SECONDS)
                    repeat(each) { i ->
                        index.add(entry(t * each + i))
                        if (i % 10 == 9) index.flush()
                    }
                } catch (e: Throwable) {
                    errors += e
                }
            }
        }
        writers.forEach { it.join(30_000) }
        assertEquals(emptyList<Throwable>(), errors)
        index.flush()
        assertEquals("every entry once, none lost", (0 until threads * each).map(::idOf).sorted(), rig.segmentEntries().map { it.id }.sorted())
        assertTrue("the journal is empty once its segments are stored", rig.journalEntries().isEmpty())
        assertEquals(0, rig.index().pendingCount())
    }
}
