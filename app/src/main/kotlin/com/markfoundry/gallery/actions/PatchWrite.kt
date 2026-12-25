package com.markfoundry.gallery.actions

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean

/** Positional access to the file a patch is written into: a [FileChannel] pair on the phone, a plain file in tests. */
interface PatchIo {
    val size: Long

    /** [length] bytes from [offset]; fewer only when the file ends first. */
    fun read(offset: Long, length: Int): ByteArray

    /** Writes [bytes] at [offset] and says how many landed (anything but `bytes.size` is a failure). */
    fun write(offset: Long, bytes: ByteArray): Int

    fun sync()
}

/** [PatchIo] over one channel to read and one to write (the phone opens the same descriptor twice). */
class ChannelIo(private val input: FileChannel, private val output: FileChannel) : PatchIo {
    override val size: Long get() = input.size()

    override fun read(offset: Long, length: Int): ByteArray {
        val buf = ByteBuffer.allocate(length)
        while (buf.hasRemaining()) {
            if (input.read(buf, offset + buf.position()) < 0) break
        }
        return buf.array().copyOf(buf.position())
    }

    override fun write(offset: Long, bytes: ByteArray): Int {
        val buf = ByteBuffer.wrap(bytes)
        while (buf.hasRemaining()) {
            val n = output.write(buf, offset + buf.position())
            if (n <= 0) break
        }
        return buf.position()
    }

    override fun sync() = output.force(true)
}

/**
 * The write of HEIC patches (and the JPEG orientation) into the original. It trusts nothing it did not just read:
 * every patch's old bytes must be read back whole (a read at the end of the file gives fewer bytes, never zeros, so a
 * 0x00 old byte past the end cannot pass), the file must be the size of the snapshot that was checked, and only then is
 * anything written. A write that throws, stops short or fails to sync puts back everything that landed, the failing
 * patch included (it may have landed in part), newest first. It never throws; [WriteResult.FAILED] means "look at the
 * file" ([RotateEngine] does).
 */
object PatchWrite {
    fun apply(io: PatchIo, patches: List<HeifRotate.Patch>, snapshotSize: Long? = null): WriteResult {
        try {
            if (snapshotSize != null && io.size != snapshotSize) return WriteResult.FAILED
            for (p in patches) {
                val now = io.read(p.offset, p.old.size)
                if (now.size != p.old.size || !now.contentEquals(p.old)) return WriteResult.FAILED
            }
        } catch (_: Exception) {
            return WriteResult.FAILED
        }
        val landed = ArrayList<HeifRotate.Patch>()
        for (p in patches) {
            landed += p
            val wrote = try {
                io.write(p.offset, p.bytes)
            } catch (_: Exception) {
                -1
            }
            if (wrote != p.bytes.size) {
                undo(io, landed)
                return WriteResult.FAILED
            }
        }
        try {
            io.sync()
        } catch (_: Exception) {
            undo(io, landed)
            return WriteResult.FAILED
        }
        return WriteResult.DONE
    }

    private fun undo(io: PatchIo, landed: List<HeifRotate.Patch>) {
        for (p in landed.asReversed()) {
            try {
                io.write(p.offset, p.old)
            } catch (_: Exception) {
                // The engine looks at the file next and says what is left.
            }
        }
        try {
            io.sync()
        } catch (_: Exception) {
        }
    }
}

/** At most one rotate runs at a time: a second tap while one is working does nothing (a double tap is one turn). */
class SingleFlight {
    private val busy = AtomicBoolean(false)

    /** Runs [block], or returns null at once when another call is still running. */
    suspend fun <T> runOrSkip(block: suspend () -> T): T? {
        if (!busy.compareAndSet(false, true)) return null
        try {
            return block()
        } finally {
            busy.set(false)
        }
    }
}
