package com.markfoundry.gallery.ml

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloadSchedulerTest {
    @Test
    fun wifiOnlyMeansAnUnmeteredNetwork() {
        val c = ModelDownloadScheduler.constraints(NeededNetwork.WIFI)
        assertEquals(NetworkType.UNMETERED, c.requiredNetworkType)
        assertTrue(c.requiresBatteryNotLow())
    }

    @Test
    fun mobileDataNeverMeansRoaming() {
        // Review 25 Dec, P3: CONNECTED let a download run while roaming, which can cost the user money abroad.
        val c = ModelDownloadScheduler.constraints(NeededNetwork.ANY)
        assertEquals(NetworkType.NOT_ROAMING, c.requiredNetworkType)
        assertTrue(c.requiresBatteryNotLow())
    }
}
