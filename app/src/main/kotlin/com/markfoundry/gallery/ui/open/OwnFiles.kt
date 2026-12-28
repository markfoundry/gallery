package com.markfoundry.gallery.ui.open

import android.content.Context
import android.net.Uri
import com.markfoundry.gallery.data.decodeOrNull
import java.io.File
import java.util.Locale

/**
 * What belongs to this app alone, which another app must never be able to make the standalone viewer show or pass on
 * (review of the core-8 round). The open-with screen is exported and runs with this app's own rights: a `file:` Uri that names
 * a file in the app's private folders (the library index, the Vault, the settings) would be opened with them, and so would a
 * `content:` Uri of the app's own file provider (which needs no grant for the app itself, and which Share and Open with
 * would then hand on with a read grant of their own). Such a Uri is dropped before anything is shown: it is not a file the
 * sender could rightly hand over, whatever grant came with it.
 *
 * [folders] are the app's own folders (private data, device-protected data, and its folders under `Android/data` and
 * `Android/obb`), [authority] its file provider's. A path is compared lexically (`..` and `.` resolved) and as `File`
 * resolves it (symbolic links: `/data/data` is a link to `/data/user/0`), case-insensitively because shared storage is.
 */
internal class OwnFiles(folders: Collection<File>, private val authority: String) {
    private val roots: Set<String> = folders.flatMap { f -> listOfNotNull(normalized(f.path), canonical(f.path)) }.filter { it.length > 1 }.toSet()

    /** True when the Uri [scheme], [host] and decoded [path] (what `Uri` gives) name something of this app's own. */
    fun rejects(scheme: String?, host: String?, path: String?): Boolean = when (scheme?.lowercase(Locale.ROOT)) {
        "file" -> rejectsPath(path)
        "content" -> host != null && host.equals(authority, ignoreCase = true)
        else -> false
    }

    /** True when [uri] is one of this app's own. */
    fun rejects(uri: String): Boolean = Uri.parse(uri).let { rejects(it.scheme, it.host, it.path) }

    /** True when [path] is one of this app's own folders or inside one (also a MediaStore row's file path). */
    fun rejectsPath(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        val candidates = listOfNotNull(normalized(path), canonical(path))
        return candidates.any { c -> roots.any { r -> c == r || c.startsWith("$r/") } }
    }

    companion object {
        /** This app's own folders and file provider, from [context]. */
        fun of(context: Context): OwnFiles {
            val app = context.applicationContext
            val folders = buildList {
                decodeOrNull { add(app.dataDir) } // files, cache, databases, shared_prefs, no_backup, code_cache
                decodeOrNull { add(app.createDeviceProtectedStorageContext().dataDir) }
                decodeOrNull { app.getExternalFilesDirs(null).forEach { d -> d?.parentFile?.let { f -> add(f) } } } // Android/data/<package>
                decodeOrNull { app.externalCacheDirs.forEach { d -> d?.parentFile?.let { f -> add(f) } } }
                decodeOrNull { app.obbDirs.forEach { d -> d?.let { f -> add(f) } } }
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
    }
}
