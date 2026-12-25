package com.markfoundry.gallery.data.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriveCopyRequestTest {
    private val request = DriveCopyRequest(
        tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ADCIM",
        folderName = "Goa trip",
        entries = listOf(
            DriveEntry("1234-ABCD:DCIM/IMG_1.jpg", "IMG_1.jpg", "image/jpeg", 2_048, 1_700_000_000_000L, DriveKind.PHOTO, providesThumbnail = true),
            DriveEntry("1234-ABCD:DCIM/CLIP.mp4", "CLIP \"1\".mp4", "video/mp4", -1, 0, DriveKind.VIDEO),
        ),
    )

    @Test
    fun aRequestSurvivesBeingSavedAndRead() {
        assertEquals(request, DriveCopyRequest.fromJson(request.toJson()))
    }

    @Test
    fun aMissingOrDamagedOrForeignFileReadsAsNoRequest() {
        assertNull(DriveCopyRequest.fromJson(null))
        assertNull(DriveCopyRequest.fromJson(""))
        assertNull(DriveCopyRequest.fromJson("not json"))
        assertNull(DriveCopyRequest.fromJson("""{"version":99,"tree":"t","folder":"f","entries":[]}"""))
        assertNull(DriveCopyRequest.fromJson("""{"version":1,"tree":"t","folder":"f","entries":[{"id":"a","name":"b","kind":"SOMETHING_NEW"}]}"""))
    }

    @Test
    fun theRequestHoldsNamesAndIdsOnly() {
        val json = request.toJson()
        assertEquals(false, json.contains("bytes"))
        assertEquals(true, json.contains("IMG_1.jpg"))
    }
}
