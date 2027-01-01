package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.ffi.BackupControlPort
import com.markfoundry.sealedbucket.ffi.BackupProgress
import com.markfoundry.sealedbucket.ffi.PauseKind
import com.markfoundry.sealedbucket.ffi.RunNotesPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The run's control and notes as the engine calls them: each answer of the host's passes as it is, and a throw in any crosses with no text of its own. */
class PortGuardTest {
    private val told = mutableListOf<String>()

    private open inner class Control : BackupControlPort {
        override fun stop() = false

        override fun hold() = false

        override fun between() = true

        override fun pausedFor(): PauseKind? = PauseKind.LET_UPLOADS_FINISH

        override fun progress(progress: BackupProgress) {
            told += "progress ${progress.bytesDone} ${progress.bytesSkipped}"
        }

        override fun uploadsAllowed() = 2

        override fun urgentPause(): PauseKind? = PauseKind.END_UPLOADS

        override fun bigUploadsAllowed() = 0

        override fun listRead(bytes: Long) {
            told += "list $bytes"
        }
    }

    private open inner class Notes : RunNotesPort {
        override fun planned(files: Int, bytes: Long, uploads: Int) = Unit

        override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) = Unit

        override fun paused(kind: PauseKind?, held: Boolean) = Unit

        override fun uploadsLimit(allowed: Int, usual: Int) {
            told += "limit $allowed of $usual"
        }

        override fun fileEnded(mediaId: Long, sizeBytes: Long, seconds: Long, outcome: String) = Unit
    }

    @Test
    fun theHostsUploadControlsAndItsNotesPassAsTheyAre() {
        val control = EngineHost.control(Control())
        assertEquals(listOf(2, PauseKind.END_UPLOADS, 0, PauseKind.LET_UPLOADS_FINISH), listOf(control.uploadsAllowed(), control.urgentPause(), control.bigUploadsAllowed(), control.pausedFor()))
        control.listRead(4_096)
        control.progress(BackupProgress(1, 2, 300, 400, "a.jpg", 120))
        EngineHost.notes(Notes()).uploadsLimit(1, 3)
        assertEquals(listOf("list 4096", "progress 300 120", "limit 1 of 3"), told)
    }

    @Test
    fun aThrowInAnUploadControlOrANoteCrossesAsAFixedFailureWithNothingOfItsOwn() {
        val control = EngineHost.control(object : Control() {
            override fun uploadsAllowed(): Int = throw IllegalStateException("/storage/emulated/0/DCIM/private.jpg")

            override fun urgentPause(): PauseKind? = throw IllegalStateException("/storage/emulated/0/DCIM/private.jpg")

            override fun bigUploadsAllowed(): Int = throw IllegalStateException("/storage/emulated/0/DCIM/private.jpg")

            override fun listRead(bytes: Long) = throw IllegalStateException("/storage/emulated/0/DCIM/private.jpg")
        })
        val notes = EngineHost.notes(object : Notes() {
            override fun uploadsLimit(allowed: Int, usual: Int) = throw IllegalStateException("/storage/emulated/0/DCIM/private.jpg")
        })
        val calls = listOf<() -> Any?>({ control.uploadsAllowed() }, { control.urgentPause() }, { control.bigUploadsAllowed() }, { control.listRead(1) }, { notes.uploadsLimit(1, 3) })
        for (call in calls) {
            val thrown = runCatching { call() }.exceptionOrNull()
            assertTrue("$thrown", thrown is PortFailed && thrown.message == "a host port failed" && thrown.stackTrace.isEmpty() && thrown.cause == null)
        }
    }
}
