package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.SimulatedKill
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The steps of a going queue (`cloud-restore.json.log`): one line a step instead of the whole list, the same queue after a kill at any point,
 * and no queue at all rather than a guess when the log is not exactly this queue's.
 */
class RestoreQueueLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.newFolder(), RestoreQueueFile.FILE_NAME) }
    private val log get() = File(file.path + ".log")
    private val stamp = "a".repeat(32)
    private val row = "content://media/external_primary/images/media/"

    private fun id(n: Int) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest("object $n".toByteArray()))

    private fun queue(
        writer: (File, ByteArray) -> Unit = RestoreQueueFile::writeSynced,
        appender: (File, ByteArray) -> Unit = RestoreQueueFile::appendSynced,
    ) = RestoreQueueFile(file, stamp, writer, appender)

    private fun QueueData.with(index: Int, change: (QueuedItem) -> QueuedItem) = copy(items = items.toMutableList().also { it[index] = change(it[index]) })

    /** The saves an engine makes for item [i], in its order: the hidden row, its bytes, the publish, the ledger row. */
    private fun stepsOf(i: Int, size: Long): List<(QueuedItem) -> QueuedItem> = listOf(
        { it.copy(step = Step.WRITING, uri = row + (1000 + i), done = 0) },
        { it.copy(done = size) },
        { it.copy(step = Step.PUBLISHED, done = size, shown = Shown(1000L + i, size, 1_700_000_000_000 + i)) },
        { it.copy(step = Step.RESTORED) },
    )

    private fun plainWrite(f: File, bytes: ByteArray) = FileOutputStream(f).use { it.write(bytes) }

    private fun plainAppend(f: File, bytes: ByteArray) = FileOutputStream(f, true).use { it.write(bytes) }

    @Test
    fun aStepOfAGoingQueueIsOneLineInTheLogAndTheFileIsNotWrittenAgain() {
        var wholes = 0
        val q = queue(writer = { f, b -> wholes++; RestoreQueueFile.writeSynced(f, b) })
        var data = q.begin(listOf(id(1) to 100L, id(2) to 200L), allowMetered = false)!!
        val begun = file.readText()
        assertFalse("nothing to log yet", log.exists())
        for (i in 0..1) for (change in stepsOf(i, data.items[i].size)) {
            data = data.with(i, change)
            q.save(data)
            assertEquals("a new object (a new process) reads the queue as saved", data, queue().load())
            assertEquals("the keyless view reads the same", data, RestoreQueueFile(file, null).load())
        }
        assertEquals("the list was written whole once, by begin", 1, wholes)
        assertEquals(begun, file.readText())
        assertEquals("a first line and one line a step", 1 + 8, log.readLines().size)
        assertEquals("a row named only in the log is still the queue's to delete", listOf(row + 1000, row + 1001), q.uris())
        assertFalse("ids, rows and counts only", log.readText().contains("name"))
    }

    @Test
    fun aRestoreOf15000ItemsWritesMegabytesNotTheWholeListAtEveryStep() {
        var wholeBytes = 0L
        var wholes = 0
        var lineBytes = 0L
        var lastWhole = 0L
        // What saving the list whole at every step would have written: the size of the list as last written whole, once a save.
        var asBefore = 0L
        val most = 64L shl 20
        // The test stops at once past the most it allows, so a build that saves whole again fails here without writing gigabytes.
        fun counted() = check(wholeBytes + lineBytes <= most) { "more than $most bytes written after ${wholes} whole saves" }
        val q = queue(
            writer = { f, b -> wholes++; wholeBytes += b.size; lastWhole = b.size.toLong(); counted(); plainWrite(f, b) },
            appender = { f, b -> lineBytes += b.size; counted(); plainAppend(f, b) },
        )
        val n = 15_000
        var data = q.begin((1..n).map { id(it) to 3_000_000L + it }, allowMetered = false)!!
        var saves = 0
        for (i in 0 until n) for (change in stepsOf(i, data.items[i].size)) {
            data = data.with(i, change)
            q.save(data)
            saves++
            asBefore += lastWhole
        }
        assertEquals(data, queue().load())
        val written = wholeBytes + lineBytes
        println("restore queue, $n items, $saves saves: $written bytes written ($wholes whole saves of $wholeBytes bytes, $lineBytes bytes of steps); whole at every save: $asBefore bytes")
        assertTrue("whole saves were about 150 GB: $asBefore", asBefore > 100L shl 30)
        assertTrue("under 64 MiB in all: $written", written <= most)
        assertTrue("the log is folded into the file now and then, not at every step: $wholes", wholes in 2..12)
        assertTrue("the log never outgrows the file", log.length() <= file.length())
    }

    /** A script of saves that crosses the point where the log is folded into the file: the queue after each save. */
    private fun script(begun: QueueData): List<QueueData> {
        val out = ArrayList<QueueData>()
        var d = begun
        var i = 0
        while (out.size < 420) {
            val index = i % d.items.size
            val size = d.items[index].size
            for (change in stepsOf(index, size)) {
                d = d.with(index, change)
                out += d
            }
            for (k in 1..12) {
                d = d.with(index) { it.copy(step = Step.WRITING, uri = row + (5000 + i), done = size * k / 12, shown = null) }
                out += d
            }
            d = d.with(index) { it.copy(step = Step.FAILED, why = RestoreWhy.DAMAGED, uri = null, done = 0) }
            out += d
            i++
        }
        return out
    }

    private fun begin(): QueueData {
        file.delete()
        log.delete()
        return queue(::plainWrite, ::plainAppend).begin((1..5).map { id(it) to 1200L * it }, allowMetered = true)!!
    }

    @Test
    fun aKillAtAnySaveLeavesTheQueueOfBeforeItOrOfAfterItAndTheNextRunGoesOnToTheSameEnd() {
        // Which saves fold the log into the file (whole saves after the run's first): kills around them matter most.
        val folds = ArrayList<Int>()
        run {
            var ops = 0
            val q = queue(writer = { f, b -> folds += ++ops; plainWrite(f, b) }, appender = { f, b -> ops++; plainAppend(f, b) })
            for (s in script(begin())) q.save(s)
        }
        assertEquals("a run's first save is whole", 1, folds.first())
        assertTrue("the script folds the log into the file at least once: $folds", folds.size >= 2)
        val size = script(begin()).size
        val kills = ((1..40) + folds.flatMap { it - 3..it + 3 } + (size - 3..size)).filter { it in 1..size }.toSortedSet()
        for (mode in listOf("before", "half", "whole")) for (k in kills) {
            val begun = begin()
            val states = script(begun)
            var ops = 0
            var inStep = false
            fun dying(real: (File, ByteArray) -> Unit, step: Boolean): (File, ByteArray) -> Unit = { f, b ->
                if (++ops == k) {
                    inStep = step
                    // Half of the bytes reach the disk, or all of them, and the process is gone before it knows.
                    if (mode == "half") real(f, b.copyOf(b.size / 2))
                    if (mode == "whole") real(f, b)
                    throw SimulatedKill()
                }
                real(f, b)
            }
            val q = queue(writer = dying(::plainWrite, step = false), appender = dying(::plainAppend, step = true))
            try {
                for (s in states) q.save(s)
                throw AssertionError("save $k was to die")
            } catch (_: SimulatedKill) {
            }
            val at = "$mode, save $k (${if (inStep) "a step" else "a whole save"})"
            assertEquals("$at: every save is one write", k, ops)
            // A step is there once its line is whole; a whole save only once it is renamed, which the kill came before.
            val there = if (mode == "whole" && inStep) k else k - 1
            assertEquals(at, if (there == 0) begun else states[there - 1], queue().load())
            assertEquals("$at: the keyless view", if (there == 0) begun else states[there - 1], RestoreQueueFile(file, null).load())
            // The next run: a new object, from what the disk says, to the end.
            val next = queue(::plainWrite, ::plainAppend)
            for (s in states.drop(there)) next.save(s)
            assertEquals("$at: the rest", states.last(), queue().load())
        }
    }

    private fun gen() = JSONObject(file.readText()).getString("gen")

    /** A going queue of three items with two steps in its log; answers the queue as saved. */
    private fun twoSteps(): QueueData {
        val q = queue()
        var data = q.begin(listOf(id(1) to 100L, id(2) to 200L, id(3) to 300L), allowMetered = false)!!
        for (change in stepsOf(0, 100).take(2)) {
            data = data.with(0, change)
            q.save(data)
        }
        assertEquals(3, log.readLines().size)
        return data
    }

    @Test
    fun aLastLineCutShortDidNotHappenAndIsNotBuiltOn() {
        val data = twoSteps()
        val whole = log.readText()
        val third = """{"n":3,"i":1,"item":{"id":"${id(2)}","s":200,"step":"HERE","done":0}}"""
        log.writeText(whole + third.dropLast(9))
        assertEquals("a line with no end is a step that was not saved", data, queue().load())
        log.writeText(whole + third + "\n")
        assertEquals("with its end it is one", data.with(1) { it.copy(step = Step.HERE) }, queue().load())
        // A new run after the cut line: its first save is whole, so nothing is ever added after half a line.
        log.writeText(whole + third.dropLast(9))
        val next = data.with(2) { it.copy(step = Step.IN_TRASH) }
        queue().save(next)
        assertFalse(log.exists())
        assertEquals(next, queue().load())
    }

    @Test
    fun aLastLineThatHasItsEndAndIsNoJsonDidNotHappenAndTheNextRunGoesOnFromBeforeIt() {
        val data = twoSteps()
        val lines = log.readLines()
        // A sector torn at power loss: the last step's line is there with its end, and is not what was written.
        for (torn in listOf("{\"n\":2,\"i\":0,\"item\":{\"id\":\"", "\u0000".repeat(40), "}}}}", "x")) {
            log.writeText((lines.dropLast(1) + torn).joinToString("\n", postfix = "\n"))
            val before = queue().load()
            assertEquals("the queue of before that save", data.with(0) { it.copy(done = 0) }, before)
            assertEquals(before, RestoreQueueFile(file, null).load())
        }
        // Only the first line, torn: no step is read.
        log.writeText("{\"jv\":1,\"g\n")
        assertEquals(data.with(0) { QueuedItem(it.id, it.size) }, queue().load())
        // The next run saves whole first, so nothing is ever added after the torn line.
        log.writeText((lines.dropLast(1) + "}}}}").joinToString("\n", postfix = "\n"))
        val q = queue()
        val next = q.load()!!.with(1) { it.copy(step = Step.HERE) }
        q.save(next)
        assertFalse(log.exists())
        assertEquals(next, queue().load())
    }

    @Test
    fun aLogThatIsNotExactlyThisQueuesStepsIsNoQueueNeverAGuess() {
        val data = twoSteps()
        val lines = log.readLines()
        val item = """{"id":"${id(2)}","s":200,"step":"HERE","done":0}"""
        val bad = mapOf(
            "a newer log" to listOf(lines[0].replace("\"jv\":1", "\"jv\":2")) + lines.drop(1),
            "a first line with a name this build does not know" to listOf(lines[0].dropLast(1) + ",\"x\":1}") + lines.drop(1),
            "a step with a name this build does not know" to lines + """{"n":3,"i":1,"item":$item,"then":"RESTORED"}""",
            "a kind of step this build does not know" to lines + """{"n":3,"status":"DONE"}""",
            "a step of the item that this build does not know" to lines + """{"n":3,"i":1,"item":${item.replace("HERE", "MOVED")}}""",
            "a step out of turn" to lines + """{"n":4,"i":1,"item":$item}""",
            "a step missing" to listOf(lines[0], lines[2]),
            "a step twice" to lines + lines[2],
            "a place the queue does not have" to lines + """{"n":3,"i":3,"item":$item}""",
            "another item at that place" to lines + """{"n":3,"i":0,"item":$item}""",
            "another size" to lines + """{"n":3,"i":1,"item":${item.replace("\"s\":200", "\"s\":201")}}""",
            "a row that is not a MediaStore row" to lines + """{"n":3,"i":1,"item":${item.replace("HERE", "WRITING").dropLast(1)},"uri":"file:///sdcard/a.jpg"}}""",
            "a line before the last that does not parse" to listOf(lines[0], lines[1], "{\"n\":2,\u0000\u0000", """{"n":3,"i":1,"item":$item}"""),
            "a first line that does not parse, with steps after it" to listOf(lines[0].dropLast(4)) + lines.drop(1),
            "a last line that parses and is not this queue's step" to lines + """{"n":3,"i":1}""",
            "an empty line between steps" to listOf(lines[0], lines[1], "", lines[2]),
        )
        for ((what, text) in bad) {
            log.writeText(text.joinToString("\n", postfix = "\n"))
            assertNull(what, queue().load())
            assertNull("$what: the keyless view", RestoreQueueFile(file, null).load())
            assertNull("$what: nothing is changed by a Stop", RestoreQueueFile(file, null).stop())
            assertEquals("$what: no row is named", emptyList<String>(), queue().uris())
        }
        log.writeText(lines.joinToString("\n", postfix = "\n"))
        assertEquals(data, queue().load())
    }

    @Test
    fun aLogOfAnotherGenerationIsOneTheFileAlreadyHoldsAndIsNotRead() {
        val data = twoSteps()
        val old = log.readBytes()
        val before = gen()
        // A whole save, then a kill before the old log was removed: the new file holds every step, the log is of the file before it.
        val next = data.with(1) { it.copy(step = Step.HERE) }
        queue().save(next)
        assertTrue("each whole save of a going queue is a new generation", gen() != before)
        log.writeBytes(old)
        assertEquals(next, queue().load())
        // A step is never added to it: the next save is whole and removes it.
        val q = queue()
        val last = next.with(2) { it.copy(step = Step.HERE) }
        q.save(last)
        assertFalse(log.exists())
        assertEquals(last, queue().load())
    }

    @Test
    fun anyOtherChangeFoldsTheLogIntoTheFileAndAnOlderBuildNeverReadsAFileWithoutItsSteps() {
        val data = twoSteps()
        assertEquals("a going queue is of the version an older build reads as no queue", 2, JSONObject(file.readText()).getInt("v"))
        val worker = queue()
        worker.save(data)
        val one = data.with(1) { it.copy(step = Step.HERE) }
        worker.save(one)
        assertTrue(log.isFile)
        // The card's Stop, from another object with no key: whole, the steps in it, the log gone, and the old version again.
        val stopped = RestoreQueueFile(file, null).stop()!!
        assertEquals(one.copy(status = RestoreStatus.STOPPED), stopped)
        assertFalse(log.exists())
        val saved = JSONObject(file.readText())
        assertEquals(1, saved.getInt("v"))
        assertFalse(saved.has("gen"))
        assertEquals(stopped, queue().load())
        // The worker's object knows another save came between: it adds no step to a log that is gone.
        val two = one.with(2) { it.copy(step = Step.HERE) }
        worker.save(two)
        assertEquals(two, queue().load())
        assertFalse("its own save was whole", log.exists())
    }

    @Test
    fun aQueueFileOfAnOlderBuildIsReadAndGoesOn() {
        file.parentFile.mkdirs()
        // As the build before the log wrote a going queue: version 1, no generation, every step in the file.
        file.writeText(
            """{"v":1,"stamp":"$stamp","status":"GOING","metered":true,"need":0,"orphans":["${row}7"],"items":[""" +
                """{"id":"${id(1)}","s":100,"step":"WRITING","done":40,"uri":"${row}8"},{"id":"${id(2)}","s":200,"step":"WAITING","done":0}]}""",
        )
        // A log left beside it is not its own (it names no generation): not read.
        log.writeText("{\"jv\":1,\"g\":\"00\"}\n{\"n\":1,\"i\":1,\"item\":{\"id\":\"${id(2)}\",\"s\":200,\"step\":\"HERE\",\"done\":0}}\n")
        val old = QueueData(
            RestoreStatus.GOING,
            listOf(QueuedItem(id(1), 100, Step.WRITING, row + 8, 40), QueuedItem(id(2), 200)),
            allowMetered = true, orphans = listOf(row + 7),
        )
        assertEquals(old, queue().load())
        val q = queue()
        val next = old.with(0) { it.copy(done = 100) }
        q.save(next)
        assertFalse("the first save is whole and removes what was beside it", log.exists())
        val then = next.with(1) { it.copy(step = Step.HERE) }
        q.save(then)
        assertEquals(2, log.readLines().size)
        assertEquals(then, queue().load())
    }

    @Test
    fun aStepThatCouldNotBeWrittenIsNotBuiltOnAndRemovingTheQueueRemovesItsLog() {
        var full = false
        val q = queue(appender = { f, b ->
            if (full) {
                FileOutputStream(f, true).use { it.write(b, 0, b.size / 3) }
                throw IOException("no room")
            }
            RestoreQueueFile.appendSynced(f, b)
        })
        var data = q.begin(listOf(id(1) to 100L, id(2) to 200L), allowMetered = false)!!
        data = data.with(0) { it.copy(step = Step.HERE) }
        q.save(data)
        full = true
        try {
            q.save(data.with(1) { it.copy(step = Step.HERE) })
            throw AssertionError("the save was to fail")
        } catch (_: IOException) {
        }
        assertEquals("the step did not happen", data, queue().load())
        full = false
        val next = data.with(1) { it.copy(step = Step.IN_TRASH) }
        q.save(next)
        assertFalse("the save after a failed one is whole: nothing follows half a line", log.exists())
        assertEquals(next, queue().load())
        q.save(next.with(0) { it.copy(step = Step.IN_TRASH) })
        assertTrue(log.isFile)
        RestoreQueueFile(file, null).delete()
        assertFalse(file.exists())
        assertFalse("the log goes with its queue", log.exists())
        try {
            q.save(next)
            throw AssertionError("a removed queue must not be made again")
        } catch (_: QueueGone) {
        }
        assertFalse(log.exists())
    }
}
