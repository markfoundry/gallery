package com.markfoundry.gallery.settings

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Small JSON files in app-private storage (settings, hidden albums) that survive a crash mid-write, a damaged file and
 * an app downgrade:
 * - a write goes to `<name>.tmp`, is fsynced, then renamed over the file, so the file is always the old or the new one;
 * - a file that cannot be read is renamed to `<name>.bak` and kept, instead of being silently replaced by defaults;
 * - a file written by a newer version of the app is read but never written: writing it would drop what this version
 *   does not know (the store keeps changes in memory for this run and says so in the log).
 */
internal object DurableJson {
    /** What a store found on disk when it started. [readOnly]: never write the file in this run. */
    class Loaded(val text: String?, val readOnly: Boolean, val movedAside: File? = null)

    fun isObject(text: String): Boolean = try {
        JSONObject(text)
        true
    } catch (_: Exception) {
        false
    }

    fun isArray(text: String): Boolean = try {
        JSONArray(text)
        true
    } catch (_: Exception) {
        false
    }

    /** Any JSON value a store writes (object or array): the safe default for a store that does not say. */
    fun isJson(text: String): Boolean = isObject(text) || isArray(text)

    /** True when [text] is an object whose integer [key] is above [current] (a file from a newer version). */
    fun newerThan(text: String, key: String, current: Int): Boolean = try {
        JSONObject(text).optInt(key, current) > current
    } catch (_: Exception) {
        false
    }

    fun backupOf(file: File): File = File(file.parentFile, "${file.name}.bak")

    fun load(file: File, isValid: (String) -> Boolean, isNewer: (String) -> Boolean = { false }): Loaded {
        if (!file.exists()) return Loaded(null, readOnly = false)
        val text = try {
            file.readText()
        } catch (_: IOException) {
            // There but unreadable: leave it alone and do not write over it.
            return Loaded(null, readOnly = true)
        }
        if (!isValid(text)) {
            val bak = backupOf(file)
            // Keep the damaged bytes for rescue; if even the rename fails, do not write over them.
            return if (file.renameTo(bak)) Loaded(null, readOnly = false, movedAside = bak) else Loaded(null, readOnly = true)
        }
        return Loaded(text, readOnly = isNewer(text))
    }

    /** Writes [text] to [file] through a fsynced temporary file and a rename. False when it could not. */
    fun write(file: File, text: String): Boolean {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            tmp.renameTo(file)
        } catch (_: IOException) {
            tmp.delete()
            false
        }
    }
}
