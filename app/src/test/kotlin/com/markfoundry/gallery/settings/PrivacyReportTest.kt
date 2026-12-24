package com.markfoundry.gallery.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyReportTest {
    /** Exactly what the merged debug manifest requests today (media3 adds network state and wake lock). */
    private val merged = listOf(
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VIDEO",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.ACCESS_MEDIA_LOCATION",
        "android.permission.MANAGE_MEDIA",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.WAKE_LOCK",
        "com.markfoundry.gallery.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    )

    @Test
    fun internetComesFirstAndSaysNotRequested() {
        val lines = PrivacyReport.lines(merged)
        assertEquals("Internet", lines.first().title)
        assertFalse(lines.first().requested)
        assertTrue(lines.first().why.startsWith("Not requested"))
        assertTrue(PrivacyReport.offline(merged))
    }

    @Test
    fun everyRequestedPermissionIsListedInPlainWords() {
        val lines = PrivacyReport.lines(merged)
        assertEquals(merged.size + 1, lines.size)
        assertEquals(merged.toSet(), lines.drop(1).map { it.permission }.toSet())
        // Nothing falls through to the raw-name fallback today.
        assertTrue(lines.none { it.kind == PrivacyReport.Kind.UNKNOWN })
        val network = lines.first { it.permission.endsWith("ACCESS_NETWORK_STATE") }
        assertTrue(network.why.contains("cannot connect"))
        assertEquals("Internal messages", lines.first { it.permission.endsWith("NOT_EXPORTED_PERMISSION") }.title)
        // Photo permissions come before library extras.
        val kinds = lines.drop(1).map { it.kind.ordinal }
        assertEquals(kinds.sorted(), kinds)
    }

    @Test
    fun anUnknownPermissionIsShownByName() {
        val lines = PrivacyReport.lines(merged + "android.permission.READ_CONTACTS")
        val unknown = lines.single { it.kind == PrivacyReport.Kind.UNKNOWN }
        assertEquals("READ_CONTACTS", unknown.title)
    }

    @Test
    fun internetIsReportedHonestlyIfItEverAppears() {
        val lines = PrivacyReport.lines(merged + PrivacyReport.INTERNET)
        assertTrue(lines.first().requested)
        assertTrue(lines.first().why.startsWith("Requested"))
        assertFalse(PrivacyReport.offline(merged + PrivacyReport.INTERNET))
        assertEquals(1, lines.count { it.permission == PrivacyReport.INTERNET })
    }
}
