package com.markfoundry.gallery.ui.open

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * core-8: a photo another app opens with this app shows in a standalone viewer that Back closes to the sender. That holds
 * only while the screen has no task affinity and is a document of its own on every start (a start never lands in the app's own
 * task, nor on top of an earlier photo's task), and leaves no dead recent-apps card behind; and while the
 * activity never hands the photo to the main screen by itself (which would start the app's own task on top of the sender).
 * The one way on is the user's "Open in <app>" button ([OpenInApp]), which starts the main screen through `AppLaunch`.
 */
class OpenWithTaskTest {
    private val android = "http://schemas.android.com/apk/res/android"

    private fun openWith(): Element {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val activities = doc.getElementsByTagName("activity")
        return (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(android, "name") == ".ui.open.OpenWithActivity" }
    }

    @Test
    fun theViewerIsADocumentOfItsOwnWithoutAffinityAndLeavesNoDeadCard() {
        val activity = openWith()
        assertTrue("android:taskAffinity must be present and empty", activity.hasAttributeNS(android, "taskAffinity"))
        assertEquals("", activity.getAttributeNS(android, "taskAffinity"))
        // Every start is a task of its own. Without this a second photo opened while the first is up (Home between, or `am start`) was put
        // on top of the task whose root is this same activity, and Back from it showed the first photo instead of the sender.
        assertEquals("always", activity.getAttributeNS(android, "documentLaunchMode"))
        // A task whose screen has finished is not kept in the recent-apps list: an empty one stayed there and opened this screen with nothing to show.
        assertEquals("true", activity.getAttributeNS(android, "autoRemoveFromRecents"))
        // singleTask and singleInstance bring an existing task of the app to the front (and clear what is above the viewer).
        assertFalse(activity.hasAttributeNS(android, "launchMode"))
        assertFalse(activity.hasAttributeNS(android, "allowTaskReparenting"))
        assertEquals("true", activity.getAttributeNS(android, "exported"))
    }

    @Test
    fun theActivityNeverStartsTheMainScreenOrAnyOtherTask() {
        val source = code("OpenWithActivity.kt")
        assertNotNull(source)
        for (banned in listOf("MainActivity", "startActivity", "FLAG_ACTIVITY", "PendingOpen", "TaskStackBuilder")) {
            assertFalse("$banned in OpenWithActivity.kt", source.contains(banned))
        }
        assertFalse(File("src/main/kotlin/com/markfoundry/gallery/ui/open/PendingOpen.kt").exists())
    }

    @Test
    fun theOnlyWayToTheMainScreenIsTheUsersOpenInButton() {
        val screen = code("OpenWithScreen.kt")
        assertFalse("MainActivity in OpenWithScreen.kt", screen.contains("MainActivity"))
        assertFalse("FLAG_ACTIVITY in OpenWithScreen.kt", screen.contains("FLAG_ACTIVITY"))
        // One start of the app: inside the function the button's click calls, which finishes this screen only when the start worked.
        assertEquals(1, Regex("""AppLaunch\.viewerIntent\(""").findAll(screen).count())
        val handler = screen.substring(screen.indexOf("private fun openInApp("))
        assertTrue(handler.contains("AppLaunch.viewerIntent(context, libraryId)"))
        assertTrue(handler.contains("if (started) onClose()"))
        // The button's label names the app through AppInfo only.
        assertTrue(code("OpenInApp.kt").contains("\"Open in \${AppInfo.NAME}\""))
    }

    @Test
    fun theAppsOwnFilesAreDroppedBeforeAnythingIsShownOrHandedOn() {
        val screen = code("OpenWithScreen.kt")
        // Built once, off the main thread (inside the IO block), and the filtered list is the only one that is read (the first file
        // at once, the rest a few at a time): nothing the screen shows or Share and Open with hand on was ever a rejected Uri.
        val block = screen.substring(screen.indexOf("withContext(Dispatchers.IO) {"), screen.indexOf("val list = opened"))
        assertEquals(1, Regex("""OwnFiles\.of\(""").findAll(screen).count())
        assertTrue(block.contains("val own = OwnFiles.of(context)"))
        assertTrue(block.contains("own to incoming.filterNot { own.rejects(it.uri) }"))
        assertTrue(block.contains("OpenResolve.all(theirs, ResolveWork, late = ::unanswered) { i, inc -> resolve(context, inc, i, own) }"))
        // The one call that reads a file, and the one use of the raw list.
        assertEquals(1, Regex("""resolve\(context,""").findAll(screen).count())
        assertEquals(1, Regex("""incoming\.""").findAll(screen).count())
        // The activity hands the screen the raw list and builds nothing itself (no file system on the main thread).
        val activity = code("OpenWithActivity.kt")
        assertFalse(activity.contains("OwnFiles"))
        assertTrue(activity.contains("OpenWithScreen(incoming,"))
        // A MediaStore row that points into the app's folders is dropped when the screen reads it, and an unreadable item offers no Share.
        assertTrue(screen.contains("own.rejectsPath(data)"))
        assertTrue(screen.contains("if (!current.gone && CoveredPage.offers(PageAction.SHARE, currentCovered))"))
        assertTrue(screen.contains("if (!current.gone && CoveredPage.offers(PageAction.OPEN_WITH, currentCovered))"))
    }

    // The source of a file of this folder with its comments left out, so a rule cannot be satisfied (or broken) by a sentence.
    private fun code(file: String): String =
        File("src/main/kotlin/com/markfoundry/gallery/ui/open/$file").readLines()
            .filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }
            .joinToString("\n") { it.substringBefore("//") }
}
