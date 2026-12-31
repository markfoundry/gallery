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

    @Test
    fun roamingIsTheLackOfTheNotRoamingCapability() {
        assertTrue(DeviceConditions.roamingOf(notRoaming = false))
        assertEquals(false, DeviceConditions.roamingOf(notRoaming = true))
        val text = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/models/DeviceConditions.kt" }.second)
        assertTrue(text.contains("roamingOf(notRoaming = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING))"))
    }

    @Test
    fun dataSaverBlocksOnlyWhenItIsOnAndTheAppIsNotExcepted() {
        assertTrue(DeviceConditions.dataSaverBlocksOf(android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED))
        assertEquals(false, DeviceConditions.dataSaverBlocksOf(android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED))
        assertEquals(false, DeviceConditions.dataSaverBlocksOf(android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED))
        assertEquals(false, DeviceConditions.dataSaverBlocksOf(0))
        val text = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/models/DeviceConditions.kt" }.second)
        assertTrue("read, never changed or asked for", text.contains("dataSaverBlocksOf(manager.restrictBackgroundStatus)"))
        for (no in listOf("ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS", "registerNetworkCallback", "registerDefaultNetworkCallback", "requestNetwork", "bindProcessToNetwork")) {
            assertEquals("$no in DeviceConditions", false, text.contains(no))
        }
    }

    /** The network is read in this one file: the backup that may use mobile data asks here, and nowhere else. */
    @Test
    fun theMobileBackupReadsTheNetworkOnlyThroughThisFile() {
        val files = com.markfoundry.gallery.SourceScan.appFiles()
        val naming = files.filter { (_, f) -> com.markfoundry.gallery.SourceScan.code(f).let { "NET_CAPABILITY_NOT_ROAMING" in it || "restrictBackgroundStatus" in it || "RESTRICT_BACKGROUND_STATUS" in it } }.map { it.first }
        assertEquals(listOf("ui/models/DeviceConditions.kt"), naming)
    }
}
