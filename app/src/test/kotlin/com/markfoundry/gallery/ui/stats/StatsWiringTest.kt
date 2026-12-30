package com.markfoundry.gallery.ui.stats

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.domain.CleanupKind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Size row on Stats opens Cleanup's large files (U06): the route, and how the row says so. */
class StatsWiringTest {
    private val entry = SourceScan.code(File(SourceScan.main, "ui/stats/StatsEntry.kt"))
    private val screen = SourceScan.code(File(SourceScan.main, "ui/stats/StatsScreen.kt"))

    @Test
    fun theSizeRowsRouteResolvesBackToLargeFiles() {
        val route = largeFilesRoute()
        assertTrue(route.startsWith("cleanup/"))
        assertEquals(CleanupKind.LARGE, CleanupKind.fromRoute(route.removePrefix("cleanup/")))
    }

    @Test
    fun statsEntryOpensThatRouteAndNoOtherCategory() {
        assertEquals(1, SourceScan.calls(entry, "onOpenRoute").size)
        assertTrue(entry.contains("onLargeFiles = { onOpenRoute(largeFilesRoute()) }"))
        assertEquals(listOf("CleanupKind.LARGE"), Regex("""CleanupKind\.\w+""").findAll(entry.substringAfter("internal fun largeFilesRoute")).map { it.value }.toList())
    }

    @Test
    fun theSizeRowIsNamedOnceForTalkBack() {
        val size = SourceScan.calls(screen, "ValueRow").single { it.second.first() == "\"Size\"" }.second
        // The click label says what a double tap does, so the spoken line does not say it again.
        assertTrue(size.contains("onClickLabel = \"Open large files\""))
        assertFalse(size[2].contains("Opens"))
        assertTrue(size.contains("onClick = if (t.bytes > 0) onLargeFiles else null"))
    }
}
