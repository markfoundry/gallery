package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.ffi.BackupControlPort
import com.markfoundry.sealedbucket.ffi.BackupProgress
import com.markfoundry.sealedbucket.ffi.BackupSource
import com.markfoundry.sealedbucket.ffi.FileStat
import com.markfoundry.sealedbucket.ffi.PauseKind
import com.markfoundry.sealedbucket.ffi.RunNotesPort
import com.markfoundry.sealedbucket.ffi.SourceReaderPort
import com.markfoundry.sealedbucket.ffi.ThumbnailMakerPort

/**
 * A host failure in a port method with no declared error, as the engine sees it. The generated code sends a throw's whole
 * `stackTraceToString()` across as the panic's message, which the engine call then ends with (docs/RUST_WIRING.md, section 3): this one
 * has a fixed text and no stack, so no path, name, key or message of the original crosses.
 */
internal class PortFailed : RuntimeException("a host port failed", null, false, false)

/** [block], any throw in it [PortFailed]: for a port method with no declared error and no safe answer of its own. */
internal inline fun <T> guarded(block: () -> T): T = try {
    block()
} catch (_: Throwable) {
    throw PortFailed()
}

/** The phone's file reader with its [stat] guarded ([read] has a declared error, which carries no text of its own). */
internal class GuardedReader(private val reader: SourceReaderPort) : SourceReaderPort {
    override fun read(source: BackupSource, offset: Long, len: Long): ByteArray? = reader.read(source, offset, len)

    override fun stat(source: BackupSource): FileStat? = guarded { reader.stat(source) }
}

internal class GuardedThumbnails(private val maker: ThumbnailMakerPort) : ThumbnailMakerPort {
    override fun thumbnail(source: BackupSource): ByteArray? = guarded { maker.thumbnail(source) }
}

internal class GuardedControl(private val control: BackupControlPort) : BackupControlPort {
    override fun stop(): Boolean = guarded { control.stop() }

    override fun hold(): Boolean = guarded { control.hold() }

    override fun between(): Boolean = guarded { control.between() }

    override fun pausedFor(): PauseKind? = guarded { control.pausedFor() }

    override fun progress(progress: BackupProgress) = guarded { control.progress(progress) }

    override fun uploadsAllowed(): Int = guarded { control.uploadsAllowed() }

    override fun urgentPause(): PauseKind? = guarded { control.urgentPause() }

    override fun bigUploadsAllowed(): Int = guarded { control.bigUploadsAllowed() }

    override fun listRead(bytes: Long) = guarded { control.listRead(bytes) }
}

internal class GuardedNotes(private val notes: RunNotesPort) : RunNotesPort {
    override fun planned(files: Int, bytes: Long, uploads: Int) = guarded { notes.planned(files, bytes, uploads) }

    override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) = guarded { notes.heartbeat(done, total, bytesDone, inFlight) }

    override fun paused(kind: PauseKind?, held: Boolean) = guarded { notes.paused(kind, held) }

    override fun uploadsLimit(allowed: Int, usual: Int) = guarded { notes.uploadsLimit(allowed, usual) }

    override fun fileEnded(mediaId: Long, sizeBytes: Long, seconds: Long, outcome: String) = guarded { notes.fileEnded(mediaId, sizeBytes, seconds, outcome) }
}
