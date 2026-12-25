package com.markfoundry.gallery.data.drive

import android.database.Cursor
import com.markfoundry.gallery.domain.FormatKind
import com.markfoundry.gallery.domain.FormatSupport
import java.io.IOException
import java.util.Locale

/**
 * The rows of a DocumentsContract children query as a [DriveFolder]. Reads columns by name (a provider may leave the
 * optional ones out), skips rows without an id or a name and hidden names (a leading dot), and sorts: folders first,
 * then photos and videos, each in natural order ("IMG_2" before "IMG_10"). Other files are only counted. The caller
 * closes the cursor.
 */
object DocumentRows {
    // The values of DocumentsContract.Document.COLUMN_* and MIME_TYPE_DIR, written out so this file runs in unit tests.
    private const val ID = "document_id"
    private const val NAME = "_display_name"
    private const val MIME = "mime_type"
    private const val SIZE = "_size"
    private const val MODIFIED = "last_modified"
    const val DIR_MIME = "vnd.android.document/directory"

    /** The columns the query asks for. */
    val columns: Array<String> = arrayOf(ID, NAME, MIME, SIZE, MODIFIED)

    fun read(c: Cursor): DriveFolder {
        val iId = c.getColumnIndex(ID)
        val iName = c.getColumnIndex(NAME)
        val iMime = c.getColumnIndex(MIME)
        val iSize = c.getColumnIndex(SIZE)
        val iModified = c.getColumnIndex(MODIFIED)
        val entries = ArrayList<DriveEntry>()
        var other = 0
        while (c.moveToNext()) {
            val id = if (iId >= 0) c.getString(iId) else null
            val name = if (iName >= 0) c.getString(iName) else null
            if (id.isNullOrEmpty() || name.isNullOrBlank() || name.startsWith('.')) continue
            val mime = if (iMime >= 0 && !c.isNull(iMime)) c.getString(iMime).orEmpty() else ""
            val size = if (iSize >= 0 && !c.isNull(iSize)) c.getLong(iSize) else -1L
            val modified = if (iModified >= 0 && !c.isNull(iModified)) c.getLong(iModified) else 0L
            val kind = when {
                mime == DIR_MIME -> DriveKind.FOLDER
                FormatSupport.kindOf(mime, name) == FormatKind.IMAGE -> DriveKind.PHOTO
                FormatSupport.kindOf(mime, name) == FormatKind.VIDEO -> DriveKind.VIDEO
                else -> DriveKind.OTHER
            }
            if (kind == DriveKind.OTHER) other++ else entries += DriveEntry(id, name, mime, size, modified, kind)
        }
        entries.sortWith(compareBy<DriveEntry> { if (it.kind == DriveKind.FOLDER) 0 else 1 }.thenComparator { a, b -> natural(a.name, b.name) })
        return DriveFolder(entries, other)
    }

    /**
     * Case-insensitive order in which runs of digits compare as numbers; 0 only for names that match ignoring case.
     * Ties fall back to the exact text so a sort is stable and total.
     */
    fun natural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val x = a[i]
            val y = b[j]
            if (x.isDigit() && y.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length.compareTo(nb.length)
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                val c = x.lowercaseChar().compareTo(y.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }
}

/** What went wrong with a drive, in the two ways the screen tells apart. */
object DriveErrors {
    /**
     * A refused read ([SecurityException], also as the cause of another) means the grant was taken back. Anything else, a
     * missing cursor included (a provider answers a gone root with none), means the drive is not there now.
     */
    fun classify(t: Throwable?): DriveProblem {
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth++ < 6) {
            if (e is SecurityException) return DriveProblem.NO_ACCESS
            e = e.cause
        }
        return DriveProblem.NOT_CONNECTED
    }

    /** True for the failures a reader may meet while a drive is pulled mid-read. */
    fun isDriveFailure(t: Throwable): Boolean = t is IOException || t is SecurityException || t is IllegalStateException || t is IllegalArgumentException
}
