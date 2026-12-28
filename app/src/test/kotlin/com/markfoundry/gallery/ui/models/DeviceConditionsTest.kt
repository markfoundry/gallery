package com.markfoundry.gallery.ui.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceConditionsTest {
    /** Review of 28 Dec: a captive portal's Wi-Fi counted as Wi-Fi, so a restore tapped on it was queued and showed "going" with no progress. */
    @Test
    fun aNetworkAndroidHasNotValidatedIsNone() {
        assertEquals(Connection.WIFI, DeviceConditions.connectionOf(internet = true, validated = true, unmetered = true))
        assertEquals(Connection.MOBILE, DeviceConditions.connectionOf(internet = true, validated = true, unmetered = false))
        assertEquals("a captive portal's Wi-Fi", Connection.NONE, DeviceConditions.connectionOf(internet = true, validated = false, unmetered = true))
        assertEquals(Connection.NONE, DeviceConditions.connectionOf(internet = true, validated = false, unmetered = false))
        assertEquals(Connection.NONE, DeviceConditions.connectionOf(internet = false, validated = true, unmetered = true))
        val text = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/models/DeviceConditions.kt" }.second)
        assertTrue("read from the active network's capabilities", text.contains("validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),"))
    }
}
