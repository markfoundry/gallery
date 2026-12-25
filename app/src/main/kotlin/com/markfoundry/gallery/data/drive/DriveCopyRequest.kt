package com.markfoundry.gallery.data.drive

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What a "Copy to phone" was asked to copy, kept in a small file while it runs so the system can start it again if the app
 * was closed under it (a copy goes on as foreground work, and a list this long does not fit in WorkManager's own input).
 * It holds names and ids of the drive's files, never a picture.
 */
data class DriveCopyRequest(val tree: String, val folderName: String, val entries: List<DriveEntry>) {
    fun toJson(): String {
        val list = JSONArray()
        for (e in entries) {
            list.put(
                JSONObject().put("id", e.docId).put("name", e.name).put("mime", e.mime).put("size", e.sizeBytes)
                    .put("modified", e.modifiedMs).put("kind", e.kind.name).put("thumb", e.providesThumbnail),
            )
        }
        return JSONObject().put("version", VERSION).put("tree", tree).put("folder", folderName).put("entries", list).toString()
    }

    companion object {
        const val VERSION = 1

        /** Null for anything that is not a request this build wrote (a missing, empty or damaged file). */
        fun fromJson(text: String?): DriveCopyRequest? = try {
            val o = JSONObject(text ?: return null)
            if (o.optInt("version") != VERSION) {
                null
            } else {
                val list = o.getJSONArray("entries")
                val entries = (0 until list.length()).map { i ->
                    val e = list.getJSONObject(i)
                    DriveEntry(
                        e.getString("id"), e.getString("name"), e.optString("mime"), e.optLong("size", -1L), e.optLong("modified"),
                        DriveKind.valueOf(e.getString("kind")), e.optBoolean("thumb"),
                    )
                }
                DriveCopyRequest(o.getString("tree"), o.getString("folder"), entries)
            }
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
