package com.markfoundry.gallery.ui.open

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The open-with screen is exported and runs with the app's own rights, so a Uri that names the app's own folders or its own file
 * provider, or a file anywhere but shared storage, is dropped before it is shown or passed on, whatever grant the sender gave.
 */
class OwnFilesTest {
    private val pkg = "com.example.gallery"
    private val own = OwnFiles(listOf(File("/data/user/0/$pkg"), File("/data/user_de/0/$pkg")), "$pkg.fileprovider")

    private fun file(path: String, scheme: String = "file") = own.rejects(scheme, null, path)

    @Test
    fun aFileInsideSharedStorageIsAllowed() {
        for (path in listOf(
            "/storage/emulated/0/DCIM/Camera/a.jpg",
            "/sdcard/Pictures/a.png",
            "/storage/1234-5678/DCIM/a.jpg", // a card
            "/STORAGE/Emulated/0/DCIM/a.jpg", // shared storage is case-insensitive
            "/SDCARD/Pictures/a.png",
            "/storage/emulated/0/DCIM/./Camera//a.jpg",
        )) assertFalse(path, file(path))
    }

    @Test
    fun aFileAnywhereButSharedStorageIsRejected() {
        for (path in listOf(
            "/data/user/0/$pkg/files/private_folders.json",
            "/data/user/0/$pkg/cache/a.jpg",
            "/data/user/0/$pkg/no_backup/library.db",
            "/data/user_de/0/$pkg/files/x",
            "/data/data/$pkg/files/x",
            "/data/local/tmp/a.jpg",
            "/data/user/0/other.app/files/a.jpg",
            "/mnt/user/0/primary/DCIM/a.jpg",
            "/proc/self/fd/3", // an open descriptor of this process: it names no file, or a deleted one
            "/proc/12345/fd/5",
            "/proc/thread-self/fd/7",
            "/proc/self/root/data/user/0/$pkg/files/x",
            "/dev/fd/3",
            "/dev/stdin",
            "/system/etc/hosts",
            "storage/emulated/0/a.jpg", // not absolute
            "/",
            "",
        )) assertTrue(path, file(path))
        assertTrue(own.rejects("file", null, null))
        assertTrue(own.rejects("FILE", null, "/data/user/0/$pkg/files/a"))
    }

    @Test
    fun dotsDoNotGetOutOfSharedStorageOrIntoTheAppsFolders() {
        assertTrue(file("/storage/emulated/0/DCIM/../../../../data/user/0/$pkg/files/a"))
        assertTrue(file("/sdcard/../data/user/0/$pkg/files/a"))
        assertTrue(file("/storage/../proc/self/fd/3"))
        // Back inside shared storage after a detour.
        assertFalse(file("/storage/emulated/0/DCIM/../Pictures/a.jpg"))
    }

    @Test
    fun theAppsPrivateFoldersAreRejectedWhateverTheirName() {
        // Also when written as a path of the folder list itself (a MediaStore row's file, for example).
        assertTrue(own.rejectsPath("/data/user/0/$pkg/files/x"))
        assertTrue(own.rejectsPath("/data/user/0/other/../$pkg/files/x"))
        assertTrue(own.rejectsPath("/DATA/USER/0/${pkg.uppercase()}/files/a"))
        assertTrue(own.rejectsPath("/data/user/0/$pkg"))
        assertFalse(own.rejectsPath("/data/user/0/${pkg}x/files/a")) // another package whose name starts the same way
        assertFalse(own.rejectsPath("/storage/emulated/0/DCIM/Camera/a.jpg"))
        assertFalse(own.rejectsPath(null))
    }

    /** A temporary "shared storage" with a private folder beside it, and an [OwnFiles] that treats exactly that as shared storage. */
    private fun withShared(block: (shared: File, private: File, guard: OwnFiles) -> Unit) {
        val base = Files.createTempDirectory("ownfiles").toFile()
        try {
            val shared = File(base, "storage/emulated/0").apply { mkdirs() }
            val private = File(base, "data/$pkg/files").apply { mkdirs() }
            val roots = listOf(shared.path, shared.canonicalPath).map { OwnFiles.normalized(it) + "/" }.distinct()
            block(shared, private, OwnFiles(listOf(File(base, "data/$pkg")), "$pkg.fileprovider", roots))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun aLinkFromSharedStorageIsJudgedByWhereItLeads() = withShared { shared, private, guard ->
        val secret = File(private, "index.db").apply { writeText("x") }
        val photo = File(shared, "a.jpg").apply { writeText("x") }
        assertFalse(guard.rejectsFile(photo.path))
        // Into the app's own folder: the path as written is in shared storage, the path as resolved is not.
        Files.createSymbolicLink(File(shared, "innocent.jpg").toPath(), secret.toPath())
        assertTrue(guard.rejectsFile(File(shared, "innocent.jpg").path))
        // Into a folder of the app, by its folder.
        Files.createSymbolicLink(File(shared, "folder").toPath(), private.toPath())
        assertTrue(guard.rejectsFile(File(shared, "folder/index.db").path))
        // Out of shared storage into a place that is not the app's either (the app's own list does not name it): still out.
        val elsewhere = File(private.parentFile.parentFile, "elsewhere/x.jpg").apply { parentFile.mkdirs(); writeText("x") }
        Files.createSymbolicLink(File(shared, "out.jpg").toPath(), elsewhere.toPath())
        assertTrue(guard.rejectsFile(File(shared, "out.jpg").path))
        // The other way: written outside shared storage, resolving into it. The path as written has to be there too.
        val way = File(private.parentFile.parentFile, "way")
        Files.createSymbolicLink(way.toPath(), shared.toPath())
        assertTrue(guard.rejectsFile(File(way, "a.jpg").path))
        // Within shared storage it is just another photo.
        Files.createSymbolicLink(File(shared, "same.jpg").toPath(), photo.toPath())
        assertFalse(guard.rejectsFile(File(shared, "same.jpg").path))
        // A link that leads nowhere outside shared storage (the file behind it is gone, or it is a pipe or a descriptor with no name)
        // still resolves to a path outside it, and so is rejected.
        Files.createSymbolicLink(File(shared, "gone.jpg").toPath(), File(private.parentFile, "missing-file").toPath())
        assertTrue(guard.rejectsFile(File(shared, "gone.jpg").path))
        Files.createSymbolicLink(File(shared, "fd.jpg").toPath(), File("/proc/self/fd/3").toPath())
        assertTrue(guard.rejectsFile(File(shared, "fd.jpg").path))
        // A deleted file inside shared storage is still just a path there (reading it fails).
        photo.delete()
        assertFalse(guard.rejectsFile(photo.path))
    }

    @Test
    fun anOpenDescriptorOfThisProcessIsRejectedEvenWhenItsFileWasDeleted() {
        assumeTrue("needs /proc", File("/proc/self/fd").isDirectory)
        val file = File.createTempFile("ownfiles", ".bin").apply { writeText("x") }
        FileInputStream(file).use {
            val fd = File("/proc/self/fd").listFiles()!!.first { link -> runCatching { link.canonicalPath == file.canonicalPath }.getOrDefault(false) }
            file.delete()
            // The descriptor now resolves to itself (a deleted file has no path), so only a rule on where it is can stop it.
            assertTrue(fd.path, own.rejectsFile(fd.path))
            assertTrue(fd.path, file(fd.path))
        }
    }

    @Test
    fun theLogFilesFolderOnSharedStorageIsTheAppsOwnToo() {
        val withLog = OwnFiles(listOf(File("/data/user/0/$pkg"), File("/storage/emulated/0/Android/data/$pkg/files")), "$pkg.fileprovider")
        for (path in listOf(
            "/storage/emulated/0/Android/data/$pkg/files/logs/gallery-log-0.txt",
            "/storage/emulated/0/android/data/$pkg/files/logs/gallery-log-1.txt",
            "/storage/emulated/0/DCIM/../Android/data/$pkg/files/logs/gallery-log-0.txt",
        )) assertTrue(path, withLog.rejectsFile(path))
        // Another app's folder there, and the photos beside it, are not this app's.
        assertFalse(withLog.rejectsFile("/storage/emulated/0/Android/data/other.app/files/a.jpg"))
        assertFalse(withLog.rejectsFile("/storage/emulated/0/DCIM/Camera/a.jpg"))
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
    fun theFoldersAreNormalisedWithoutTouchingTheDisk() {
        assertEquals("/a/b", OwnFiles.normalized("/a/./b/"))
        assertEquals("/a", OwnFiles.normalized("/a/b/.."))
        assertEquals("/", OwnFiles.normalized("/../.."))
        assertEquals("/data/user/0/x", OwnFiles.normalized("/Data/User/0/X"))
    }

    /** A context that answers only what [OwnFiles.of] asks of the app: its folders and its package. */
    private class Phone(private val data: String, private val shared: File?) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "com.example.gallery"
        override fun getDataDir(): File = File(data)
        override fun createDeviceProtectedStorageContext(): Context = Phone("/data/user_de/0/com.example.gallery", null)
        override fun getExternalFilesDir(type: String?): File? = shared
    }

    @Test
    fun theGuardTheAppBuildsFromItsContextKnowsTheFolderOfTheLogToo() {
        val appPkg = "com.example.gallery"
        val guard = OwnFiles.of(Phone("/data/user/0/$appPkg", File("/storage/emulated/0/Android/data/$appPkg/files")))
        assertTrue(guard.rejectsFile("/data/user/0/$appPkg/files/private_folders.json"))
        assertTrue(guard.rejectsFile("/data/user_de/0/$appPkg/files/x"))
        assertTrue("the log, which is on shared storage", guard.rejectsFile("/storage/emulated/0/Android/data/$appPkg/files/logs/gallery-log-0.txt"))
        assertFalse(guard.rejectsFile("/storage/emulated/0/DCIM/Camera/a.jpg"))
        // A phone with no shared storage has no such folder to refuse, and the others still stand.
        assertTrue(OwnFiles.of(Phone("/data/user/0/$appPkg", null)).rejectsFile("/data/user/0/$appPkg/cache/a.jpg"))
    }
}
