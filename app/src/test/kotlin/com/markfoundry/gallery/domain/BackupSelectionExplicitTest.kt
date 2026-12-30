package com.markfoundry.gallery.domain

import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Back up" of a selection takes exactly the chosen files, under the keys an album run gives them ([BackupSelection.explicit]). */
class BackupSelectionExplicitTest {
    private val library = (1L..6L).map { testItem(it) }

    @Test
    fun onlyTheChosenIdsAreTakenWhateverFoldersAreChosen() {
        val picked = BackupSelection.explicit(library, setOf(2L, 5L))
        assertEquals(listOf(2L, 5L), picked.map { it.mediaId })
        assertEquals(listOf("DCIM/Camera/IMG_2.jpg", "DCIM/Camera/IMG_5.jpg"), picked.map { it.key })
    }

    @Test
    fun aChosenFileHasTheSourceAnAlbumRunMakesOfIt() {
        val album = BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS).associateBy { it.mediaId }
        for (s in BackupSelection.explicit(library, setOf(1L, 3L, 6L))) assertEquals(album.getValue(s.mediaId), s)
    }

    @Test
    fun aNameTwoFilesShareGetsTheSameOwnKeyAsInAnAlbumRunEvenWhenOnlyOneIsChosen() {
        val twins = listOf(testItem(7, name = "IMG_1.jpg"), testItem(8, name = "IMG_1.jpg"), testItem(9))
        val album = BackupSelection.sources(twins, BackupSelection.DEFAULT_ALBUMS).associateBy { it.mediaId }
        val one = BackupSelection.explicit(twins, setOf(8L)).single()
        assertEquals("DCIM/Camera/IMG_1.jpg#8", one.key)
        assertEquals(album.getValue(8).key, one.key)
        assertEquals("DCIM/Camera/IMG_9.jpg", BackupSelection.explicit(twins, setOf(9L)).single().key)
    }

    @Test
    fun theTrashAFileFromAnotherAppAndTheBackupsOwnFolderAreNeverTaken() {
        val trashed = testItem(10).copy(expiresSec = 1_900_000_000)
        val handed = testItem(11).copy(id = -11)
        val copy = testItem(12).copy(relativePath = "Pictures/Photos backup/2026/")
        val items = library + listOf(trashed, handed, copy)
        val picked = BackupSelection.explicit(items, setOf(1L, 10L, -11L, 12L), insideFolder = "Pictures/Photos backup")
        assertEquals(listOf(1L), picked.map { it.mediaId })
        assertTrue(BackupSelection.explicit(items, emptySet()).isEmpty())
    }
}
