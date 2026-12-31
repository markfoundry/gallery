package com.markfoundry.gallery.cloudgrid

import android.content.Context
import com.markfoundry.gallery.data.JsonFileState
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject

/**
 * The moved photos the user removed from Photos ("Remove from Photos"): object ids only. A removed photo leaves the Photos grid and nothing else:
 * it stays in the bucket and in the Cloud library, and no data of it is deleted.
 */
data class CloudHidden(val ids: Set<String> = emptySet()) {
    fun with(more: Collection<String>): CloudHidden = CloudHidden(ids + more.filter(::isId))

    fun without(fewer: Collection<String>): CloudHidden = CloudHidden(ids - fewer.toSet())

    /** Sorted, so saving the same set never changes the file. */
    fun toJson(): String = JSONObject().put("version", VERSION).put("hidden", JSONArray(ids.sorted())).toString()

    companion object {
        const val VERSION = 1

        /** An object id: 64 lower-case hex. Anything else in the file is skipped. */
        fun isId(text: String): Boolean = text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' }

        /** Never throws: a missing or broken file hides nothing. */
        fun fromJsonObject(o: JSONObject?): CloudHidden {
            val list = o?.optJSONArray("hidden") ?: return CloudHidden()
            return CloudHidden((0 until list.length()).mapNotNull { i -> (list.opt(i) as? String)?.takeIf(::isId) }.toSet())
        }
    }
}

/** Where the removed set is saved: `cloud-hidden.json` in the app's own files. One store a process. */
object CloudHiddenStore {
    const val FILE_NAME = "cloud-hidden.json"

    private val shared = ConcurrentHashMap<String, JsonFileState<CloudHidden>>()

    fun of(context: Context): JsonFileState<CloudHidden> {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        return shared.computeIfAbsent(file.absolutePath) { at(file) }
    }

    internal fun at(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<CloudHidden> =
        JsonFileState.ofObject(file, CloudHidden::fromJsonObject, CloudHidden::toJson, "version", CloudHidden.VERSION, writer, healsOnWrite = true)
}
