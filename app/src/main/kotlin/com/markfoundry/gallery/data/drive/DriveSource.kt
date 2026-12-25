package com.markfoundry.gallery.data.drive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.markfoundry.gallery.log.Log

/**
 * Reads a drive or folder the user granted (a tree Uri from the system folder picker) through DocumentsContract: a
 * children query per folder, never MediaStore. Every failure is a [DriveProblem], never a crash: a drive pulled out
 * mid-browse answers with no cursor, a grant taken back with a [SecurityException].
 */
object DriveSource {
    private const val TAG = "DriveSource"

    /** The document id of the tree's root folder, as the picker gave it. */
    fun rootDocId(tree: String): String = DocumentsContract.getTreeDocumentId(Uri.parse(tree))

    /** The Uri of [docId] inside [tree], which the app can open with the grant it holds for the tree. */
    fun documentUri(tree: String, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree), docId)

    /** What is in the folder [parentDocId] of [tree]. Blocking: call it off the main thread. */
    fun children(context: Context, tree: String, parentDocId: String): DriveListing = try {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(Uri.parse(tree), parentDocId)
        val cursor = context.contentResolver.query(uri, DocumentRows.columns, null, null, null)
        if (cursor == null) {
            Log.w(TAG, "children: no cursor for the folder, the drive is not there")
            DriveListing.Problem(DriveProblem.NOT_CONNECTED)
        } else {
            cursor.use { DriveListing.Ok(DocumentRows.read(it)) }
        }
    } catch (e: Exception) {
        Log.w(TAG, "children: could not read the folder, ${e.javaClass.simpleName}")
        DriveListing.Problem(DriveErrors.classify(e))
    }

    /** The name the provider gives the tree's root folder (a card's label, the folder's name), or null. */
    fun rootName(context: Context, tree: String): String? = try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree), rootDocId(tree))
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (e: Exception) {
        Log.w(TAG, "rootName: could not read the root folder's name, ${e.javaClass.simpleName}")
        null
    }

    /** True when the tree's root folder answers: the drive is plugged in and the grant works. */
    fun isReachable(context: Context, tree: String): Boolean = try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree), rootDocId(tree))
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count > 0 } == true
    } catch (e: Exception) {
        false
    }
}

/** The system's permanent permission for a tree: taken when the user picks it, given back when it is removed. */
object SafGrants {
    private const val TAG = "SafGrants"

    /** Keeps the permission across restarts; [write] only for the backup destination. False when the system refused. */
    fun take(context: Context, tree: String, write: Boolean): Boolean {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        return try {
            context.contentResolver.takePersistableUriPermission(Uri.parse(tree), flags)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "take: the system would not keep the permission, ${e.javaClass.simpleName}")
            false
        }
    }

    /** Gives the permission back; the caller checks [DriveGrants.canRelease] first. */
    fun release(context: Context, tree: String) {
        try {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(tree),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "release: nothing to give back, ${e.javaClass.simpleName}")
        }
    }

    fun canRead(context: Context, tree: String): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri.toString() == tree && it.isReadPermission }

    fun canWrite(context: Context, tree: String): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri.toString() == tree && it.isReadPermission && it.isWritePermission }
}
