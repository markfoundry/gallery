package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.data.drive.DriveCopyRequest
import com.markfoundry.gallery.data.drive.DriveEntry
import com.markfoundry.gallery.data.drive.DriveKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The file that says what a "Copy to phone" copies (names and ids, no picture) is there only while the copy can still go
 * on: PRIVACY.md says "kept only until it is done". A copy the system stops is run again from it; one the user stopped, or
 * that ended, is not.
 */
class DriveCopyRequestsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val request = DriveCopyRequest(
        "content://com.android.externalstorage.documents/tree/1234-ABCD%3A", "Trips",
        listOf(DriveEntry("1234-ABCD:DCIM/IMG_1.jpg", "IMG_1.jpg", "image/jpeg", 100, 1_000L, DriveKind.PHOTO)),
    )

    private fun written() = DriveCopyRequests.write(tmp.root, request)

    @Test
    fun aRequestIsReadBackAsItWasWritten() {
        written()
        assertEquals(request, DriveCopyRequests.read(tmp.root))
        assertEquals("only the request file is there, no temporary one", listOf("drive-copy-request.json"), tmp.root.list()!!.toList())
    }

    @Test
    fun noFileIsNoRequest() {
        assertNull(DriveCopyRequests.read(tmp.root))
        DriveCopyRequests.clear(tmp.root)
    }

    @Test
    fun aCopyThatEndedLeavesNoRequestBehind() {
        written()
        DriveCopyRequests.finish(tmp.root, cancelled = false, byUser = false)
        assertTrue(tmp.root.list()!!.isEmpty())
    }

    @Test
    fun aCopyTheUserStoppedFromTheNotificationLeavesNoRequestBehind() {
        written()
        DriveCopyRequests.finish(tmp.root, cancelled = true, byUser = true)
        assertTrue("the names of the user's files are not kept for a copy that will not run again", tmp.root.list()!!.isEmpty())
    }

    @Test
    fun aCopyTheSystemStoppedKeepsItsRequestSoItCanRunAgain() {
        written()
        DriveCopyRequests.finish(tmp.root, cancelled = true, byUser = false)
        assertEquals(request, DriveCopyRequests.read(tmp.root))
        assertFalse(tmp.root.list()!!.isEmpty())
    }
}
