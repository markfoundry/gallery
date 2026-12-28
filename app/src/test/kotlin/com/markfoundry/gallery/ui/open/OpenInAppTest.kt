package com.markfoundry.gallery.ui.open

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.IndexRow
import com.markfoundry.gallery.domain.PrivateFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/** "Open in <app>" on the standalone viewer: which handed-over files get the button, decided from the library's own row. */
class OpenInAppTest {
    private val photo = "content://media/external/images/media/42"

    private fun row(
        id: Long = 42,
        path: String = "DCIM/Camera/",
        bucket: String = "Camera",
        hidden: Boolean = false,
        expires: Long = 0,
    ) = IndexRow(id, false, "image/jpeg", "a.jpg", 0, 1, 2, 3, 1, 1, 0, bucket, path, false, expires, 1, hidden = hidden)

    private fun offered(uri: String = photo, access: Access = Access.FULL, row: IndexRow? = row(), folders: PrivateFolders = PrivateFolders()) =
        OpenInApp.offered(uri, access, row, folders)

    @Test
    fun aLibraryPhotoWithFullAccessGetsTheButton() {
        assertEquals(42L, offered())
        assertEquals(7L, offered("content://media/external_primary/video/media/7", row = row(id = 7)))
        assertEquals(12L, offered("content://com.android.providers.media.documents/document/image%3A12", row = row(id = 12)))
    }

    @Test
    fun theLabelNamesTheAppOnlyThroughAppInfo() {
        assertEquals("Open in ${AppInfo.NAME}", OpenInApp.label())
    }

    @Test
    fun withoutFullAccessThereIsNoButton() {
        assertNull(offered(access = Access.PARTIAL))
        assertNull(offered(access = Access.NONE))
    }

    @Test
    fun aFileThatIsNotInTheLibraryHasNoButton() {
        assertNull(offered(row = null)) // the library's query found no such row (trashed, not a photo or video, gone)
        assertNull(offered(row = row(id = 43))) // a row that is not the one asked for
        assertNull(offered(row = row(hidden = true))) // an untyped file in a hidden folder
        assertNull(offered(row = row(expires = 1_900_000_000))) // in the Trash
    }

    @Test
    fun anotherProvidersFileAndTheVaultsOwnFilesHaveNoButton() {
        for (uri in listOf(
            "content://com.whatsapp.provider.media/item/42",
            "content://media/picker/0/com.android.providers.media.photopicker/media/42",
            "content://com.markfoundry.gallery.fileprovider/vault/42",
            "file:///sdcard/DCIM/Camera/a.jpg",
            "content://media/external/audio/media/42",
        )) assertNull(uri, offered(uri))
    }

    @Test
    fun aPhotoOfAFolderMarkedPrivateNeverGetsTheButton() {
        val private = PrivateFolders(keys = setOf("DCIM/Private/"))
        assertNull(offered(row = row(path = "DCIM/Private/", bucket = "Private"), folders = private))
        // Also while the blur is lifted for this session: the folder is still the user's private one.
        assertNull(offered(row = row(path = "DCIM/Private/", bucket = "Private"), folders = private.reveal(true)))
        // The folder key is the bucket name when the path is unknown.
        assertNull(offered(row = row(path = "", bucket = "Hidden bucket"), folders = PrivateFolders(keys = setOf("Hidden bucket"))))
        // Another folder of the same library is fine.
        assertEquals(42L, offered(row = row(path = "DCIM/Camera/"), folders = private))
    }

    private fun code(path: String) = java.io.File("src/main/kotlin/com/markfoundry/gallery/$path").readLines()
        .filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }.joinToString("\n") { it.substringBefore("//") }

    @Test
    fun theButtonIsTheViewersCharcoalPillWithItsTestTagOnTheButtonItself() {
        val screen = code("ui/open/OpenWithScreen.kt")
        // Over the black viewer, in the viewer toolbar's own colours (a surface-coloured pill is white there in the light theme).
        assertTrue(screen.contains("onBlack = true"))
        assertTrue(screen.contains("testTag = OpenInApp.TAG"))
        assertFalse("the tag is on the button, not on the toolbar around it", screen.contains("Modifier.testTag(OpenInApp.TAG)"))
        val toolbars = code("ui/components/Toolbars.kt")
        val bar = toolbars.substring(toolbars.indexOf("fun ScreenToolbar("), toolbars.indexOf("private fun GalleryFloatingToolbar("))
        assertTrue(bar.contains("toolbarContainerColor = if (dot) Color.Black else ViewerPill, toolbarContentColor = Color.White"))
        assertTrue(bar.contains("modifier = if (a.testTag != null) Modifier.testTag(a.testTag) else Modifier"))
        // A text button keeps Material's own 48 dp touch target (TouchTargetLintTest watches for a smaller one) and shows the label.
        assertTrue(bar.contains("Text(dotCase(a.label)"))
    }
}
