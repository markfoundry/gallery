@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.BackupNotices
import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupProgress
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.UploadSlots
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The cases of ParallelUploadsTest that end in the app's words and notification for a run (BackupMessages, BackupNotices). */
class ParallelUploadsWordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()

    /** The phone's files, opened from the uploads' threads ([MemoryPhone] counts its opens in a plain list). */
    private val reader = SourceReader { s -> synchronized(phone) { phone.open(s) } }
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val mib = 1024 * 1024

    @After
    fun stop() = rig.close()

    private fun engine(target: KeyedTarget, ledger: BackupLedger = this.ledger, reader: SourceReader = this.reader) =
        BackupEngine(target, ledger, reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    private fun video(id: Long, size: Int = 9 * mib) = phone.add(id, name = "VID_$id.mp4", size = size)

    @Test
    fun aFileThatFailsFailsAloneAndTheRunEndsInTheWordsOfOneAtATime() {
        fun scenario(n: Int): Pair<BackupResult, Any?> = CloudRig(tmp.newFolder()).use { rig ->
            rig.writeRepo()
            val phone = MemoryPhone()
            val sources = (1L..9L).map { phone.add(it, size = 600 + it.toInt()) } + phone.add(10, size = 100).copy(sizeBytes = 600L * 1024 * 1024 * 1024)
            // The library cannot open one file now, and the bucket stores another at a length it was not sent: its HEAD says so every time.
            phone.unreadable = setOf(4L)
            rig.server.inject(times = 100, fault = Fault.Status(200, declaredLength = 7)) { it.method == "HEAD" && it.key == "o/" + rig.idOf(sources[6]) }
            val r = BackupEngine(rig.target(uploads = n), MemoryLedger(), { s -> synchronized(phone) { phone.open(s) } }, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources)
            r to BackupMessages.finish(r, "photos-test on 127.0.0.1", Locale.UK, cloud = true)
        }
        val (one, oneWords) = scenario(1)
        assertEquals(BackupEnd.Complete, one.end)
        assertEquals(7, one.copied)
        assertEquals(2, one.failed)
        assertEquals(1, one.skipped)
        for (n in 2..UploadSlots.MAX) {
            val (many, words) = scenario(n)
            assertEquals("$n at once", one, many)
            assertEquals("$n at once", oneWords, words)
        }
    }

    @Test
    fun countsAndProgressAreExactAndComeFromTheRunsOwnThread() {
        val sources = listOf(video(1), video(2, 10 * mib)) + (3L..20L).map { phone.add(it, size = 2000 + 37 * it.toInt()) }
        phone.unreadable = setOf(5L, 11L)
        val runThread = Thread.currentThread()
        val seen = ArrayList<BackupProgress>()
        val elsewhere = AtomicInteger()
        val inside = AtomicInteger()
        val overlap = AtomicBoolean(false)
        val control = BackupControl(progress = { p ->
            if (Thread.currentThread() !== runThread) elsewhere.incrementAndGet()
            if (inside.incrementAndGet() > 1) overlap.set(true)
            seen += p
            inside.decrementAndGet()
        })
        val r = engine(rig.target(uploads = 4)).run(sources, control)
        assertEquals(0, elsewhere.get())
        assertFalse(overlap.get())
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(18, r.copied)
        assertEquals(2, r.failed)
        val copiedBytes = sources.filterNot { it.mediaId in phone.unreadable }.sumOf { it.sizeBytes }
        assertEquals(copiedBytes, r.bytes)
        // Files done go up one by one to all of them, and the bytes never pass the total.
        val dones = seen.map { it.done }
        assertEquals((1..20).toList(), dones.distinct())
        assertTrue(dones.zipWithNext().all { (a, b) -> b >= a })
        val total = sources.sumOf { it.sizeBytes }
        assertTrue(seen.all { it.total == 20 && it.bytesTotal == total && it.bytesDone <= total })
        assertEquals(copiedBytes, seen.last().bytesDone)
        // The notification is counts only: no name of a file.
        val notice = BackupNotices.of(seen.last(), Locale.UK)
        for (s in sources) assertFalse(s.name in notice.title + notice.text)
    }
}
