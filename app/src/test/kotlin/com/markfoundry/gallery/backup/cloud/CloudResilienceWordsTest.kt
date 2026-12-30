@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.BackupMessage
import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.BucketBackupTarget
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The cases of CloudResilienceTest whose end is the app's words for a run (BackupMessages): the same engine and target against the fake. */
class CloudResilienceWordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val day = 24L * 3_600_000

    @After
    fun stop() = rig.close()

    private fun engine(target: BucketBackupTarget = rig.target()) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    @Test
    fun anEntryWhoseObjectIsGoneIsUploadedAgainWhileTheFileIsStillOnThePhone() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        assertEquals(2, engine().run(listOf(a, b)).copied)
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.nowMs += 8 * day
        val r = engine().run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertEquals("nothing is missing any more", 0, r.lost)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
        assertNull(BackupMessages.finish(r, ""))
        assertTrue("the repair is written down: the phone no longer holds the id as lost", rig.state().lostIds().isEmpty())
        assertEquals("and it stays put on the next run", 0, engine().run(listOf(a, b)).lost)
    }

    @Test
    fun anEntryWhoseObjectIsGoneAndWhoseFileIsGoneTooIsAReportedLossEveryRunUntilACheckSaysOtherwise() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine().run(listOf(a, b))
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.nowMs += 8 * day
        val r = engine().run(listOf(b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.lost)
        val words = BackupMessages.finish(r, "")!!
        assertEquals(BackupMessage.Tone.WARNING, words.tone)
        assertTrue(words.title, "missing" in words.title)
        // Days before the next check the run still says so: the loss is kept on the phone, not found once and forgotten.
        rig.nowMs += day
        assertEquals(1, engine().run(listOf(b)).lost)
        // The file comes back on the phone (restored from somewhere): the next run copies it and the loss is gone.
        val back = engine().run(listOf(a, b))
        assertEquals(1, back.copied)
        assertEquals(0, back.lost)
    }

    @Test
    fun aKeyObjectFarOverTheSizeOfOneIsRefusedInItsOwnWordsAtOnceAndNotAskedForAgain() {
        rig.server.objects["k"] = FakeS3Server.Stored(ByteArray(10_000), emptyMap())
        val r = engine().run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.BAD_REPOSITORY), r.end)
        assertEquals("one read of it, no retries: a bucket that answered is not a bucket that could not be reached", 1, rig.server.requests("GET", "k").size)
        assertTrue("nothing was written", rig.server.requests.none { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" })
        assertEquals("not the words of a connection that failed", "This folder holds something else", BackupMessages.cloud(CloudWhy.BAD_REPOSITORY, r).title)
    }

    @Test
    fun aClockThatStaysWrongEndsTheRunAsTheClock() {
        // A bucket that refuses every request, whatever time it is signed with, and says the time is the phone's own.
        rig.server.inject(times = 1000, fault = Fault.Status(403, "RequestTimeTooSkewed", "too far apart")) { true }
        val r = engine().run(listOf(phone.add(1, size = 300)))
        assertEquals(BackupEnd.Cloud(CloudWhy.CLOCK), r.end)
        val words = BackupMessages.finish(r, "")!!
        assertTrue(words.title, "date and time" in words.title)
    }

    @Test
    fun aSignatureThatDoesNotMatchIsWordedAsKeyOrClockOrAddress() {
        val words = BackupMessages.finish(com.markfoundry.sealedbucket.backup.BackupResult(BackupEnd.Cloud(CloudWhy.WRONG_KEY), 0, 0, 0, 0L, 0), "")!!
        assertTrue(words.body, "key ID" in words.body && "date and time" in words.body && "endpoint" in words.body)
    }

    @Test
    fun aProviderWhoseEtagIsAnotherOneEveryTimeEndsTheRunAtItsFirstFileInsteadOfFailingEveryFileOfTheLibrary() {
        rig.server.randomEtags = true
        val sources = (1L..6L).map { phone.add(it, size = 300) }
        // One file at a time: it counts the tries of one file; with uploads at once each file in flight makes its own (13.11, ParallelUploadsTest).
        val r = engine(rig.target(uploads = 1)).run(sources)
        assertEquals(BackupEnd.Cloud(CloudWhy.UNVERIFIABLE_ETAG), r.end)
        assertEquals(0, r.copied)
        val keys = rig.server.requests("PUT").map { it.key }.filter { it.startsWith("o/") || it.startsWith("t/") }.toSet()
        assertTrue("one file used its tries and the run ended: $keys", keys.size <= 2)
        assertTrue("five tries and not five per file: ${rig.server.requests("PUT").size}", rig.server.requests("PUT").size <= 6)
        val m = BackupMessages.cloud(CloudWhy.UNVERIFIABLE_ETAG, r)
        assertEquals("This bucket's answers cannot be checked", m.title)
        assertTrue(m.body, "ETag" in m.body && "another endpoint or another provider" in m.body && "bills for" in m.body)
    }
}
