package com.markfoundry.gallery.ui.open

import android.content.Context
import android.net.Uri
import com.markfoundry.gallery.data.decodeOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.util.Locale

/**
 * What belongs to this app alone, which another app must never be able to make the standalone viewer show or pass on
 * (review of the core-8 round). The open-with screen is exported and runs with this app's own rights: a `file:` Uri that names
 * a file in the app's private folders (the library index, the Vault, the settings) would be opened with them, and so would a
 * `content:` Uri of the app's own file provider (which needs no grant for the app itself, and which Share and Open with
 * would then hand on with a read grant of their own). Such a Uri is dropped before anything is shown: it is not a file the
 * sender could rightly hand over, whatever grant came with it.
 *
 * A `file:` Uri is allowed only inside shared storage ([shared]: `/storage/...`, `/sdcard/...`), and only when both the path as written
 * and the path as the file system resolves it (`..` resolved, symbolic links followed) are there: `/proc/self/fd/3` (an open
 * descriptor of this process, which resolves to itself when the file behind it was deleted or has no name), `/data/...`, and a link
 * from shared storage into the app's own folders all fall outside it. [folders] (the app's private data and its device-protected
 * copy) are checked as well, and [authority] is the app's file provider's. Paths are compared case-insensitively because shared
 * storage is.
 */
internal class OwnFiles(folders: Collection<File>, private val authority: String, private val shared: List<String> = SHARED_STORAGE) {
    private val roots: Set<String> = folders.flatMap { f -> listOfNotNull(normalized(f.path), canonical(f.path)) }.filter { it.length > 1 }.toSet()

    /** True when the Uri [scheme], [host] and decoded [path] (what `Uri` gives) are not something the screen may open. */
    fun rejects(scheme: String?, host: String?, path: String?): Boolean = when (scheme?.lowercase(Locale.ROOT)) {
        "file" -> rejectsFile(path)
        "content" -> host != null && host.equals(authority, ignoreCase = true)
        else -> false
    }

    /** True when [uri] is not something the screen may open. */
    fun rejects(uri: String): Boolean = Uri.parse(uri).let { rejects(it.scheme, it.host, it.path) }

    /** A `file:` path is opened only from shared storage, as written and as resolved, and never from the app's own folders. */
    fun rejectsFile(path: String?): Boolean {
        if (path.isNullOrEmpty()) return true
        val written = normalized(path)
        val resolved = resolved(path) ?: return true
        return !inShared(written) || !inShared(resolved) || rejectsPath(path)
    }

    /** True when [path] is one of this app's own folders or inside one (also a MediaStore row's file path). */
    fun rejectsPath(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        val candidates = listOfNotNull(normalized(path), canonical(path))
        return candidates.any { c -> roots.any { r -> c == r || c.startsWith("$r/") } }
    }

    private fun inShared(path: String): Boolean = shared.any { path.startsWith(it) }

    companion object {
        /** Where a `file:` Uri may point (lower case, with the trailing slash). */
        val SHARED_STORAGE = listOf("/storage/", "/sdcard/")

        /**
         * This app's own private folders and file provider, from [context]. Reads the file system (it resolves links), so not on the main
         * thread, and once for all the items of a request. The app's folder under `Android/data` is in it (only the log file is there,
         * log/LogFile); `Android/obb` is not: the app never uses it, and asking for it would create it.
         */
        fun of(context: Context): OwnFiles {
            val app = context.applicationContext
            val folders = buildList {
                decodeOrNull { add(app.dataDir) } // files, cache, databases, shared_prefs, no_backup, code_cache
                decodeOrNull { add(app.createDeviceProtectedStorageContext().dataDir) }
                decodeOrNull { app.getExternalFilesDir(null)?.let { add(it) } } // the log file's folder, on shared storage
            }
            return OwnFiles(folders, "${app.packageName}.fileprovider")
        }

        /** [path] with `.` and `..` resolved without touching the disk, lower case, no trailing slash. */
        fun normalized(path: String): String {
            val parts = ArrayList<String>()
            for (part in path.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    else -> parts += part
                }
            }
            return (if (path.startsWith("/")) "/" else "") + parts.joinToString("/").lowercase(Locale.ROOT)
        }

        private fun canonical(path: String): String? = decodeOrNull { normalized(File(path).canonicalPath) }

        /**
         * Where [path] really is: every link followed. A link that leads nowhere (the file behind it is deleted, or it is a pipe or a
         * descriptor with no name: `/proc/self/fd/3` then resolves to itself) is null, because `File` would keep the link's own
         * path as the answer. Nothing there at all is a file that is gone: its own path, and reading it fails.
         */
        private fun resolved(path: String): String? = decodeOrNull {
            val at = File(path).toPath()
            try {
                normalized(at.toRealPath().toString())
            } catch (_: NoSuchFileException) {
                if (Files.exists(at, LinkOption.NOFOLLOW_LINKS)) null else normalized(File(path).canonicalPath)
            }
        }
    }
}
