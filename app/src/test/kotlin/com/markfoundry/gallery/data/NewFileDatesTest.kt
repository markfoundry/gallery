package com.markfoundry.gallery.data

import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review 1225b, P2 4 (owner decision 25 Dec): a new file made from a photo (Copy to folder, a rotated copy, an edited
 * save, Vault Move out) carries only a date the user set in Photos or the camera recorded, never an estimate.
 */
class NewFileDatesTest {
    private val ms = 1_700_000_000_000L

    @Test
    fun onlyASetOrARecordedDateGoesIntoANewFile() {
        val base = testItem(1, takenMs = ms)
        assertEquals(ms, base.copy(dateSource = DateSource.TAKEN).fileDateMs)
        assertEquals(ms, base.copy(dateSource = DateSource.SET).fileDateMs)
        for (estimate in listOf(DateSource.FILENAME, DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN, DateSource.SET_ESTIMATE)) {
            assertEquals(estimate.name, 0L, base.copy(dateSource = estimate).fileDateMs)
        }
    }

    @Test
    fun theCamerasOwnDateIsOnlyATakenOne() {
        val base = testItem(1, takenMs = ms)
        assertEquals(ms, base.copy(dateSource = DateSource.TAKEN).cameraDateMs)
        assertEquals(0L, base.copy(dateSource = DateSource.SET).cameraDateMs)
        assertEquals(0L, base.copy(dateSource = DateSource.MODIFIED).cameraDateMs)
    }
}
