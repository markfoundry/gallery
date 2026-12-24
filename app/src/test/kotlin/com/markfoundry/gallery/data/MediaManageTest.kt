package com.markfoundry.gallery.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaManageTest {
    @Test
    fun mediaManagementNeedsAndroid12() {
        assertEquals(false, MediaManage.supported(30))
        assertEquals(true, MediaManage.supported(31))
        assertEquals(true, MediaManage.supported(36))
    }

    @Test
    fun accessRequestsMatchTheAndroidVersion() {
        // Android 14+ also asks for "selected photos"; Android 11 to 12 use the old storage permission.
        assertEquals(true, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" in MediaAccess.permissionsToRequest(34))
        assertEquals(false, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" in MediaAccess.permissionsToRequest(33))
        assertEquals(true, "android.permission.READ_EXTERNAL_STORAGE" in MediaAccess.permissionsToRequest(31))
        assertEquals(false, "android.permission.READ_MEDIA_IMAGES" in MediaAccess.permissionsToRequest(30))
        // GPS is always requested, so location is never silently redacted.
        assertEquals(true, MediaAccess.permissionsToRequest(30).contains("android.permission.ACCESS_MEDIA_LOCATION"))
    }
}
