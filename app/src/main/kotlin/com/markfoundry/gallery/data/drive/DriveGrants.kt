package com.markfoundry.gallery.data.drive

import android.content.Context
import com.markfoundry.gallery.data.JsonFileState
import java.io.File
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject

/** A folder or drive the user added with "Add a drive or folder": its tree Uri, what to call it, and when. */
data class DriveGrant(val treeUri: String, val name: String, val addedMs: Long)

/**
 * The drives and folders the user added, in the order added. The system keeps the actual permission
 * (`takePersistableUriPermission`); this list is what the app shows and what it releases when one is removed.
 */
data class DriveGrants(val grants: List<DriveGrant> = emptyList()) {
    fun has(treeUri: String): Boolean = grants.any { it.treeUri == treeUri }

    /** [grant] at the end; a tree that is already there keeps its place, name and date. */
    fun add(grant: DriveGrant): DriveGrants = if (has(grant.treeUri)) this else DriveGrants(grants + grant)

    fun remove(treeUri: String): DriveGrants = if (has(treeUri)) DriveGrants(grants.filterNot { it.treeUri == treeUri }) else this

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put(
            "grants",
            JSONArray().also { a -> grants.forEach { a.put(JSONObject().put("uri", it.treeUri).put("name", it.name).put("at", it.addedMs)) } },
        )
        .toString()

    companion object {
        const val VERSION = 1

        fun fromJsonObject(o: JSONObject?): DriveGrants {
            val array = o?.optJSONArray("grants") ?: return DriveGrants()
            val list = ArrayList<DriveGrant>()
            for (i in 0 until array.length()) {
                val g = array.optJSONObject(i) ?: continue
                val uri = g.optString("uri")
                if (uri.isBlank()) continue
                list += DriveGrant(uri, g.optString("name").ifBlank { TreeIds.defaultName(uri) }, g.optLong("at"))
            }
            return DriveGrants(list.distinctBy { it.treeUri })
        }

        /**
         * The system's permission for [treeUri] may be given back only when no drive in the list and not the backup
         * destination ([backupTree]) still needs it. Giving back a grant the backup writes through would break it.
         */
        fun canRelease(treeUri: String, drives: DriveGrants, backupTree: String?): Boolean = !drives.has(treeUri) && treeUri != backupTree

        /** The name to show: what the provider called it, else [TreeIds.defaultName]. */
        fun nameFor(treeUri: String, providerName: String?): String = providerName?.trim().orEmpty().ifEmpty { TreeIds.defaultName(treeUri) }
    }
}

/** `drives.json` in app-private storage; a file from a newer version is read but never written over. */
object DriveStores {
    @Volatile private var grants: JsonFileState<DriveGrants>? = null

    fun grants(context: Context): JsonFileState<DriveGrants> = grants ?: synchronized(this) {
        grants ?: grantsAt(File(context.applicationContext.filesDir, "drives.json")).also { grants = it }
    }

    internal fun grantsAt(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<DriveGrants> =
        JsonFileState.ofObject(file, DriveGrants::fromJsonObject, DriveGrants::toJson, "version", DriveGrants.VERSION, writer)
}
