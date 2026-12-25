package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.domain.OrganizeFixtures
import com.markfoundry.gallery.domain.PrivateFolders
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateBlurTest {
    private val now = Executor { it.run() }
    private val diary = OrganizeFixtures.item(2, path = "Pictures/Diary/", bucket = "Diary")

    private fun withStore(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("private-folders").toFile()
        try {
            block(File(dir, PrivateFoldersStore.FILE_NAME))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aMarkedFolderIsBlurredAtOnceAndSurvivesARestart() = withStore { file ->
        val blur = PrivateBlur(PrivateFoldersStore.at(file, now))
        assertFalse(blur.current.isBlurred(diary))
        blur.setBlurred("Pictures/Diary/", true)
        assertTrue(blur.current.isBlurred(diary))

        val after = PrivateBlur(PrivateFoldersStore.at(file, now))
        assertTrue(after.current.isBlurred(diary))
        assertFalse("a reveal is never saved", after.current.revealed)
    }

    @Test
    fun revealingNeverTouchesTheFile() = withStore { file ->
        val blur = PrivateBlur(PrivateFoldersStore.at(file, now))
        blur.setBlurred("Pictures/Diary/", true)
        val saved = file.readText()
        blur.reveal(true)
        assertFalse(blur.current.isBlurred(diary))
        assertTrue(blur.current.isMarkedFolder("Pictures/Diary/"))
        assertEquals(saved, file.readText())
        blur.reveal(false)
        assertTrue(blur.current.isBlurred(diary))
    }

    @Test
    fun leavingTheAppBlursAgain() = withStore { file ->
        val blur = PrivateBlur(PrivateFoldersStore.at(file, now))
        blur.setBlurred("Pictures/Diary/", true)
        blur.reveal(true)
        blur.onBackground()
        assertTrue(blur.current.isBlurred(diary))
    }

    @Test
    fun unblurringTheLastFolderEndsTheRevealToo() = withStore { file ->
        val blur = PrivateBlur(PrivateFoldersStore.at(file, now))
        blur.setBlurred("Pictures/Diary/", true)
        blur.reveal(true)
        blur.setBlurred("Pictures/Diary/", false)
        assertFalse(blur.current.any)
        assertFalse(blur.current.revealed)
    }

    @Test
    fun aFileFromANewerAppIsReadButNeverWrittenOver() = withStore { file ->
        file.writeText("""{"version":99,"folders":["Pictures/Diary/"]}""")
        val blur = PrivateBlur(PrivateFoldersStore.at(file, now))
        assertTrue(blur.current.isBlurred(diary))
        blur.setBlurred("DCIM/Camera/", true)
        assertEquals("""{"version":99,"folders":["Pictures/Diary/"]}""", file.readText())
    }

    private fun PrivateFolders.isMarkedFolder(key: String) = isMarked(key)
}
