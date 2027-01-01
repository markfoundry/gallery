package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * `vectors/restore-queue`: the restore queue and its log as each engine writes them, read by the other. `kotlin/` is what this package writes
 * (made here: `WRITE_VECTORS=1 ./gradlew :core:test --tests '*RestoreQueueFixturesTest*' --rerun`; the JVM's org.json spells it, a phone's
 * differs in the order of the names and in `\/` only). `rust/` is what the Rust engine writes, in a phone's spelling (made by its
 * `st2_restore_queue` test, which holds the same script). Both are one queue: five items, a whole save that names an orphan, then nine steps.
 */
class RestoreQueueFixturesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root = File("../../vectors/restore-queue")
    private val names = listOf(RestoreQueueFile.FILE_NAME, RestoreQueueFile.FILE_NAME + ".log")
    private val stamp = "a".repeat(32)
    private val row = "content://media/external_primary/images/media/"

    private fun id(n: Int) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest("object $n".toByteArray()))

    private fun QueueData.with(index: Int, change: (QueuedItem) -> QueuedItem) = copy(items = items.toMutableList().also { it[index] = change(it[index]) })

    /** The fixture's queue, saved through [q]; answers it as it is at the end. */
    private fun script(q: RestoreQueueFile): QueueData {
        var data = q.begin((1..5).map { id(it) to 100L * it }, allowMetered = true)!!.copy(orphans = listOf(row + 7))
        q.save(data)
        val steps: List<Pair<Int, (QueuedItem) -> QueuedItem>> = listOf(
            0 to { it.copy(step = Step.WRITING, uri = row + 1000, done = 0) },
            0 to { it.copy(done = 100) },
            0 to { it.copy(step = Step.PUBLISHED, done = 100, shown = Shown(1000, 100, 1_700_000_000_000)) },
            0 to { it.copy(step = Step.RESTORED) },
            0 to { it.copy(dateLost = true) },
            1 to { it.copy(step = Step.HERE) },
            2 to { it.copy(step = Step.IN_TRASH) },
            3 to { it.copy(step = Step.FAILED, why = RestoreWhy.DELETED_FROM_BACKUP) },
            4 to { it.copy(step = Step.WRITING, uri = row + 1004, done = 250) },
        )
        for ((index, change) in steps) {
            data = data.with(index, change)
            q.save(data)
        }
        return data
    }

    private fun made(): Pair<File, QueueData> {
        val file = File(tmp.newFolder(), RestoreQueueFile.FILE_NAME)
        return file to script(RestoreQueueFile(file, stamp))
    }

    /** A copy of the kept files of [side] to work on; answers the queue file. */
    private fun copyOf(side: String): File {
        val dir = tmp.newFolder()
        for (n in names) File(root, "$side/$n").copyTo(File(dir, n))
        return File(dir, RestoreQueueFile.FILE_NAME)
    }

    private fun logOf(file: File) = File(file.path + ".log")

    @Test
    fun whatThisPackageWroteIsStillTheQueueItReads() {
        val (file, expected) = made()
        if (System.getenv("WRITE_VECTORS") == "1") for (n in names) File(file.parentFile, n).copyTo(File(root, "kotlin/$n"), overwrite = true)
        // The generation is random, so the kept files are one run's; every run ends with the same queue.
        val kept = copyOf("kotlin")
        assertEquals("missing or not this queue: run this test with WRITE_VECTORS=1, then the Rust engine's st2_restore_queue", expected, RestoreQueueFile(kept, stamp).load())
        assertEquals("a first line and the nine steps", 10, logOf(kept).readLines().size)
    }

    @Test
    fun aQueueAndItsLogWrittenByTheRustEngineAreReadAndGoneOnFrom() {
        val expected = made().second
        val file = copyOf("rust")
        assertEquals("the file and every step of its log", expected, RestoreQueueFile(file, stamp).load())
        assertEquals("whatever its stamp", expected, RestoreQueueFile(file, null).load())
        assertNull("and no other destination's", RestoreQueueFile(file, "b".repeat(32)).load())
        assertEquals("a row named only in the log too", listOf(row + 1000, row + 1004, row + 7), RestoreQueueFile(file, stamp).uris())
        // The run goes on: a whole save first (the log folded in), then steps of this package's own.
        val q = RestoreQueueFile(file, stamp)
        val next = expected.with(4) { it.copy(done = 500) }
        q.save(next)
        assertFalse(logOf(file).exists())
        val last = next.with(4) { it.copy(step = Step.PUBLISHED, shown = Shown(1004, 500, 1_700_000_000_004)) }
        q.save(last)
        assertEquals(2, logOf(file).readLines().size)
        assertEquals(last, RestoreQueueFile(file, stamp).load())
    }
}
