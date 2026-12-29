package com.markfoundry.gallery.log

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The log file (`gallery-log-0.txt`, the current one, and `gallery-log-1.txt`, the one before it): a line of text for each
 * [append], written by one thread of its own, so a caller only ever puts a small object in a bounded queue. Pure Java, no Android:
 * the folder, the switch and the failure notice come in as functions ([LogFile] is the app's wiring).
 *
 * - **Never hurts the app.** [append] never blocks, never throws and never touches the disk. When the queue is full the line is
 *   dropped and counted, and "N lines dropped" is written once the queue has drained. Any failure on the writer thread (no folder,
 *   a full disk, a rename that fails) turns the file off for the rest of the process and tells [onFailure] once.
 * - **Rolls.** The current file is closed and becomes the previous one when the next line would take it past [maxBytes], so the
 *   last two files hold between one and two times [maxBytes] of the newest lines, oldest first in `-1` then `-0`.
 * - **Ordered.** [flush], [clear] and [exportTo] are commands in the same queue as the lines, so each sees exactly the lines
 *   that were appended before it. [enabled] is asked at write time: a line queued before the switch went off is not written, and
 *   nothing that exists is removed.
 * - **Flushed** after [flushEveryMs] of writing or of quiet, and on request ([flushAsync], [flush]). With nothing waiting to be flushed the
 *   thread sleeps until the next line: it never wakes on a timer for nothing.
 * - **Survives its files going.** A file or folder removed from outside (`adb shell rm`) is made again at the next flush or roll.
 */
class LogFileWriter(
    /** The folder of the files, asked on the writer thread the first time it is needed (it can create the folder). Null: there is none. */
    private val directory: () -> File?,
    /** Asked on the writer thread for each line: false drops it. */
    private val enabled: () -> Boolean,
    /** Told once, on the writer thread, when the file was turned off after a failure. */
    private val onFailure: () -> Unit,
    private val pid: Int,
    /** Every folder the log may be in, made or not (no folder is made by asking): [clear] empties them all, and [exportTo] reads the first with a file when this process has written nothing yet. */
    private val existing: () -> List<File> = { emptyList() },
    private val zone: ZoneId? = null,
    private val maxBytes: Long = MAX_FILE_BYTES,
    capacity: Int = QUEUE_CAPACITY,
    private val flushEveryMs: Long = FLUSH_EVERY_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Line(val timeMs: Long, val level: Char, val tag: String, val message: String)

    private enum class Kind { FLUSH, CLEAR, EXPORT }

    private class Command(val kind: Kind, val target: File?, val done: CountDownLatch?) {
        @Volatile var ok = false

        /** The caller gave up waiting: the command is skipped if it has not started (a Clear that said "could not" must not clear later). */
        @Volatile var cancelled = false
    }

    private val queue = ArrayBlockingQueue<Any>(capacity)
    private val dropped = AtomicLong()

    // Made on the writer thread, on the first line: the app's start does none of this.
    private val stamp by lazy(LazyThreadSafetyMode.NONE) { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS").withZone(zone ?: ZoneId.systemDefault()) }

    /** True once a failure turned the file off: no more lines are taken and no command waits. */
    @Volatile private var off = false

    // Used by the writer thread only.
    private var folder: File? = null
    private var out: BufferedOutputStream? = null
    private var size = 0L
    private var lastFlush = clock()

    /** Bytes are in the buffer that no flush has reached yet. */
    private var dirty = false
    private val thread = Thread({ loop() }, THREAD_NAME).apply {
        isDaemon = true
        priority = Thread.MIN_PRIORITY
        start()
    }

    /** One line for the file: [timeMs] is when it happened (the caller's clock), the rest is what logcat gets. Never blocks, never throws. */
    fun append(level: Char, tag: String, message: String, timeMs: Long = clock()) {
        if (off) return
        try {
            if (!queue.offer(Line(timeMs, level, tag, message))) dropped.incrementAndGet()
        } catch (_: Throwable) {
            // A log line must never be the reason for a crash.
        }
    }

    /** Asks for a flush and does not wait: for the app leaving the screen. */
    fun flushAsync() {
        if (off) return
        try {
            queue.offer(Command(Kind.FLUSH, null, null))
        } catch (_: Throwable) {
        }
    }

    /** Everything appended before this is on its way to the disk when this returns true; false after [timeoutMs], or when the file is off. */
    fun flush(timeoutMs: Long): Boolean = request(Kind.FLUSH, null, timeoutMs)

    /** Deletes both files; lines appended before this are written first and go with them. False when the file is off or a file would not go. */
    fun clear(timeoutMs: Long): Boolean = request(Kind.CLEAR, null, timeoutMs)

    /** Copies the previous file and then the current one into [target] (the oldest line first). False when it could not be done in time. */
    fun exportTo(target: File, timeoutMs: Long): Boolean = request(Kind.EXPORT, target, timeoutMs)

    /** Whether a failure turned the file off. */
    val isOff: Boolean get() = off

    /** Ends the thread after the lines already queued: for tests and for a process that is going. */
    fun stop(timeoutMs: Long) {
        thread.interrupt()
        thread.join(timeoutMs)
    }

    private fun request(kind: Kind, target: File?, timeoutMs: Long): Boolean {
        // Waiting for itself would never end: a caller on the writer thread (a crash on it) gets no answer.
        if (off || Thread.currentThread() === thread) return false
        val command = Command(kind, target, CountDownLatch(1))
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var answered = false
        try {
            // One deadline for both the room in the queue and the answer, so the wait is at most [timeoutMs] and not twice that.
            answered = queue.offer(command, timeoutMs, TimeUnit.MILLISECONDS) && command.done!!.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (!answered) command.cancelled = true
        }
        return answered && command.ok
    }

    private fun loop() {
        try {
            while (!off) {
                // Something to flush (or a drop to tell): wake in time for it. Nothing: sleep until the next line.
                val item = if (dirty || dropped.get() > 0) queue.poll(flushEveryMs, TimeUnit.MILLISECONDS) else queue.take()
                guarded { handle(item) }
            }
        } catch (_: InterruptedException) {
            // Asked to end ([stop]): what is already queued is dealt with first.
            finish()
        } finally {
            closeOut()
        }
    }

    private fun handle(item: Any?) {
        when (item) {
            null -> {
                writeDropped()
                flushOut()
            }
            is Line -> {
                write(item)
                if (queue.isEmpty()) writeDropped()
                if (clock() - lastFlush >= flushEveryMs) flushOut()
            }
            is Command -> execute(item)
        }
    }

    private fun finish() {
        guarded {
            while (!off) handle(queue.poll() ?: break)
            writeDropped()
            flushOut()
        }
    }

    /** Whatever goes wrong here (a full disk, a memory error while a line is made) turns the file off; it never reaches the app's crash handler. */
    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Throwable) {
            fail()
        }
    }

    /** The file is off for good: no waiter is left waiting for a command that will never run. */
    private fun fail() {
        off = true
        closeOut()
        while (true) (queue.poll() ?: break).let { (it as? Command)?.done?.countDown() }
        try {
            onFailure()
        } catch (_: Throwable) {
        }
    }

    private fun write(line: Line) {
        if (!enabled()) {
            // Switched off: nothing is written, nothing is removed, and the file is let go until it is switched on again.
            closeOut()
            return
        }
        val bytes = (format(line) + "\n").toByteArray(Charsets.UTF_8)
        open()
        if (size > 0 && size + bytes.size > maxBytes) {
            roll()
            open()
        }
        out!!.write(bytes)
        size += bytes.size
        dirty = true
    }

    private fun writeDropped() {
        val n = dropped.getAndSet(0)
        if (n > 0) write(Line(clock(), 'W', TAG, "$n lines dropped"))
    }

    private fun format(line: Line): String {
        val text = if (line.message.length > MAX_LINE_CHARS) line.message.take(MAX_LINE_CHARS) + "..." else line.message
        return "${stamp.format(Instant.ofEpochMilli(line.timeMs))} ${line.level}/${line.tag}($pid): ${BREAKS.replace(text, " | ")}"
    }

    private fun folder(): File {
        folder?.takeIf { it.isDirectory }?.let { return it }
        val dir = directory() ?: throw IOException("no folder for the log")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("the log folder cannot be made")
        folder = dir
        return dir
    }

    private fun open() {
        if (out != null) return
        val file = File(folder(), CURRENT)
        size = file.length()
        val stream = BufferedOutputStream(FileOutputStream(file, true), BUFFER)
        out = stream
        // A process that was killed in the middle of a line left it without its end: the next line must not join it.
        if (size > 0 && !endsWithBreak(file)) {
            stream.write('\n'.code)
            size++
        }
    }

    private fun endsWithBreak(file: File): Boolean = RandomAccessFile(file, "r").use {
        it.seek(it.length() - 1)
        it.read() == '\n'.code
    }

    /** The current file becomes the previous one (the one before that goes). */
    private fun roll() {
        closeOut()
        val dir = folder()
        val current = File(dir, CURRENT)
        // Removed from outside while it was open: there is nothing to keep, and the next line starts a new one.
        if (!current.exists()) {
            size = 0
            return
        }
        val previous = File(dir, PREVIOUS)
        if (previous.exists() && !previous.delete()) throw IOException("the old log file cannot be removed")
        if (!current.renameTo(previous)) throw IOException("the log file cannot be rolled")
        size = 0
    }

    private fun flushOut() {
        out?.flush()
        lastFlush = clock()
        dirty = false
        // The file was removed from outside (an `adb shell rm` after a pull): let go of it, so the next line makes a new one and no
        // line goes into a file nobody can see until the next roll.
        if (out != null && folder?.let { File(it, CURRENT).isFile } != true) closeOut()
    }

    private fun closeOut() {
        val stream = out ?: return
        out = null
        dirty = false
        try {
            stream.close()
        } catch (_: IOException) {
        }
    }

    private fun execute(c: Command) {
        try {
            if (c.cancelled) return
            when (c.kind) {
                Kind.FLUSH -> {
                    writeDropped()
                    flushOut()
                    c.ok = true
                }
                Kind.CLEAR -> {
                    closeOut()
                    size = 0
                    dropped.set(0)
                    // Every folder the log may be in: files left in the one this process did not use would stay, and still be counted.
                    c.ok = (listOfNotNull(folder) + existing()).distinct().all { dir ->
                        listOf(PREVIOUS, CURRENT).map { File(dir, it) }.all { !it.exists() || it.delete() }
                    }
                }
                Kind.EXPORT -> {
                    writeDropped()
                    flushOut()
                    // A target that cannot be written (the cache is full) is the caller's problem, not a reason to turn the log off.
                    c.ok = try {
                        export(c.target!!)
                        true
                    } catch (_: IOException) {
                        false
                    }
                }
            }
        } finally {
            c.done?.countDown()
        }
    }

    private fun export(target: File) {
        // Nothing was written by this process and no folder has a file: there is nothing to copy (and no folder is made to say so).
        val dir = folder ?: existing().firstOrNull { d -> listOf(PREVIOUS, CURRENT).any { File(d, it).isFile } } ?: return
        target.parentFile?.mkdirs()
        target.outputStream().use { all ->
            for (name in listOf(PREVIOUS, CURRENT)) {
                val file = File(dir, name)
                if (file.isFile) file.inputStream().use { it.copyTo(all) }
            }
        }
    }

    companion object {
        const val CURRENT = "gallery-log-0.txt"
        const val PREVIOUS = "gallery-log-1.txt"

        /** The two files hold about 2 MiB together. */
        const val MAX_FILE_BYTES = 1L shl 20
        const val QUEUE_CAPACITY = 4096
        const val FLUSH_EVERY_MS = 2_000L

        /** A line is cut here: one runaway message must not fill a file. */
        const val MAX_LINE_CHARS = 4_000
        private const val BUFFER = 8 * 1024
        private const val THREAD_NAME = "gallery-log"
        private const val TAG = "LogFile"
        private val BREAKS = Regex("""\s*[\r\n]+\s*""")
    }
}
