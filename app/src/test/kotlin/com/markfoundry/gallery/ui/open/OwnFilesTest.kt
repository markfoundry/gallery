package com.markfoundry.gallery.ui.open

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The open-with screen is exported and runs with the app's own rights, so a Uri that names the app's own folders or its own file
 * provider is dropped before it is shown or passed on, whatever grant the sender gave (core-8 round review).
 */
class OwnFilesTest {
    private val pkg = "com.example.gallery"
    private val own = OwnFiles(
        listOf(File("/data/user/0/$pkg"), File("/data/user_de/0/$pkg"), File("/storage/emulated/0/Android/data/$pkg"), File("/storage/emulated/0/Android/obb/$pkg")),
        "$pkg.fileprovider",
    )

    private fun file(path: String, scheme: String = "file") = own.rejects(scheme, null, path)

    @Test
    fun aFileInsideTheAppsPrivateFoldersIsRejected() {
        for (path in listOf(
            "/data/user/0/$pkg/files/private_folders.json",
            "/data/user/0/$pkg/cache/a.jpg",
            "/data/user/0/$pkg/no_backup/library.db",
            "/data/user/0/$pkg/databases/x",
            "/data/user_de/0/$pkg/files/x",
            "/storage/emulated/0/Android/data/$pkg/files/Pictures/a.jpg",
            "/storage/emulated/0/Android/data/$pkg/cache/b.jpg",
            "/storage/emulated/0/Android/obb/$pkg/main.obb",
        )) assertTrue(path, file(path))
        // The folder itself, and the scheme in any case.
        assertTrue(file("/data/user/0/$pkg"))
        assertTrue(own.rejects("FILE", null, "/data/user/0/$pkg/files/a"))
    }

    @Test
    fun dotsAndCaseDoNotGetAroundIt() {
        assertTrue(file("/storage/emulated/0/DCIM/../../../../data/user/0/$pkg/files/a"))
        assertTrue(file("/data/user/0/$pkg/./files//a"))
        assertTrue(file("/data/user/0/other/../$pkg/files/a"))
        // Shared storage is case-insensitive.
        assertTrue(file("/storage/emulated/0/ANDROID/Data/$pkg/files/a"))
        assertTrue(file("/DATA/USER/0/${pkg.uppercase()}/files/a"))
    }

    @Test
    fun otherFilesAndLookAlikeNamesAreNotRejected() {
        for (path in listOf(
            "/storage/emulated/0/DCIM/Camera/a.jpg",
            "/sdcard/Pictures/a.png",
            "/data/user/0/${pkg}x/files/a", // another package whose name starts the same way
            "/data/user/0/com.example/files/a",
            "/storage/emulated/0/Android/data/other.app/files/a.jpg",
            "/",
            "",
        )) assertFalse(path, file(path))
        assertFalse(own.rejects("file", null, null))
    }

    @Test
    fun aSymbolicLinkIntoTheAppsFoldersIsFollowed() {
        val base = Files.createTempDirectory("ownfiles").toFile()
        try {
            val real = File(base, "real/data/$pkg/files").apply { mkdirs() }
            val secret = File(real, "index.db").apply { writeText("x") }
            val link = File(base, "link")
            Files.createSymbolicLink(link.toPath(), File(base, "real/data").toPath())
            val guarded = OwnFiles(listOf(File(base, "real/data/$pkg")), "$pkg.fileprovider")
            assertTrue(guarded.rejectsPath(secret.path))
            // The same file through the link: the plain path does not start with the app's folder, the resolved one does.
            assertTrue(guarded.rejectsPath(File(link, "$pkg/files/index.db").path))
            assertFalse(guarded.rejectsPath(File(base, "real/other.jpg").path))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun theAppsOwnFileProviderIsRejectedWhateverTheGrant() {
        assertTrue(own.rejects("content", "$pkg.fileprovider", "/vault/42"))
        assertTrue(own.rejects("CONTENT", "${pkg.uppercase()}.FILEPROVIDER", "/x"))
        // Other providers, MediaStore included, are not the app's own.
        for (host in listOf("media", "com.android.providers.media.documents", "com.android.externalstorage.documents", "com.whatsapp.provider.media", "$pkg.fileproviderx", "x.$pkg.fileprovider")) {
            assertFalse(host, own.rejects("content", host, "/a"))
        }
        assertFalse(own.rejects("content", null, "/a"))
        // Only file: and content: Uris reach the screen; anything else is none of this check's business.
        assertFalse(own.rejects("https", "$pkg.fileprovider", "/data/user/0/$pkg/files/a"))
    }

    @Test
    fun aMediaStoreRowWhoseFileIsInTheAppsFoldersIsRejected() {
        assertTrue(own.rejectsPath("/storage/emulated/0/Android/data/$pkg/files/Pictures/a.jpg"))
        assertFalse(own.rejectsPath("/storage/emulated/0/DCIM/Camera/a.jpg"))
        assertFalse(own.rejectsPath(null))
    }

    @Test
    fun theFoldersAreNormalisedWithoutTouchingTheDisk() {
        assertEquals("/a/b", OwnFiles.normalized("/a/./b/"))
        assertEquals("/a", OwnFiles.normalized("/a/b/.."))
        assertEquals("/", OwnFiles.normalized("/../.."))
        assertEquals("/data/user/0/x", OwnFiles.normalized("/Data/User/0/X"))
    }
}
