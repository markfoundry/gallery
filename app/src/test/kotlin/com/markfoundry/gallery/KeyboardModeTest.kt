package com.markfoundry.gallery

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The keyboard and the screens that make room for it. Every screen draws edge to edge and pads for the keyboard itself
 * (`imePadding`). With no mode named, Android pans a window that has no scrolling View (a Compose window has none) and
 * still reports the keyboard's height, so a field moved twice and the top bar left the screen. `adjustResize` is the
 * mode in which an edge-to-edge window is only told the height.
 */
class KeyboardModeTest {
    private val android = "http://schemas.android.com/apk/res/android"

    @Test
    fun everyActivityLeavesTheKeyboardToItsScreens() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val nodes = doc.getElementsByTagName("activity")
        val activities = (0 until nodes.length).map { nodes.item(it) as Element }
        assertTrue("the manifest names its activities", activities.size >= 3)
        for (activity in activities) {
            assertEquals(activity.getAttributeNS(android, "name"), "adjustResize", activity.getAttributeNS(android, "windowSoftInputMode"))
        }
    }

    @Test
    fun everyActivityDrawsEdgeToEdge() {
        for (rel in listOf("MainActivity.kt", "ui/open/OpenWithActivity.kt", "ui/open/PickActivity.kt")) {
            val code = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
            assertTrue(rel, code.contains("enableEdgeToEdge("))
        }
    }
}
