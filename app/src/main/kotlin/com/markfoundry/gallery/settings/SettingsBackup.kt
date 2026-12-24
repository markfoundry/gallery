package com.markfoundry.gallery.settings

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.json.JSONObject

/**
 * Settings to and from a file the user picks. The file is plain JSON so it can be read and kept anywhere:
 * `{"format":"photos-settings","formatVersion":1,"settings":{...}}`. A bare settings.json is accepted too.
 * Import never throws: it returns either the settings to apply or a message that says what is wrong.
 */
object SettingsBackup {
    const val FORMAT = "photos-settings"
    const val FORMAT_VERSION = 1
    const val MIME = "application/json"

    /** Many file managers label .json files as octet-stream or plain text. */
    val OPEN_TYPES = arrayOf("application/json", "application/octet-stream", "text/plain", "text/*")

    /** A real settings file is about 1 KB; anything this big is something else. */
    const val MAX_BYTES = 64 * 1024

    sealed interface Result {
        /** [changed] = how many settings differ from what is on the phone now. [notes] = what was adjusted or skipped. */
        data class Ok(val settings: AppSettings, val changed: Int, val notes: List<String>) : Result
        data class Error(val message: String) : Result
    }

    fun fileName(isoDate: String): String = "photos-settings-$isoDate.json"

    fun export(s: AppSettings): String {
        val all = JSONObject(s.toJson())
        val out = JSONObject()
        out.put("schemaVersion", AppSettings.SCHEMA_VERSION)
        for (setting in SettingsRegistry.settings) out.put(setting.key, all.get(setting.key))
        return JSONObject()
            .put("format", FORMAT)
            .put("formatVersion", FORMAT_VERSION)
            .put("app", "Photos")
            .put("settings", out)
            .toString(2)
    }

    /** Reads at most [MAX_BYTES] + 1, so a huge file is refused without loading it. Null means too large. */
    fun readLimited(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        val chunk = ByteArray(8 * 1024)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            buf.write(chunk, 0, n)
            if (buf.size() > MAX_BYTES) return null
        }
        return buf.toString(Charsets.UTF_8.name()).removePrefix("﻿")
    }

    fun parse(text: String?, current: AppSettings): Result {
        if (text == null || text.length > MAX_BYTES) return Result.Error("This file is too large to be a settings backup.")
        if (text.isBlank()) return Result.Error("This file is empty.")
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return Result.Error("This file is not a settings backup. It could not be read as settings at all.")
        }
        val format = root.optString("format", "")
        if (format.isNotEmpty() && format != FORMAT) return Result.Error("This file belongs to another app, not Photos.")
        val o = root.optJSONObject("settings") ?: root

        val known = SettingsRegistry.settings.associateBy { it.key }
        val present = o.keys().asSequence().toList()
        val recognised = present.filter { it in known }
        if (recognised.isEmpty()) return Result.Error("No Photos settings were found in this file.")

        val notes = mutableListOf<String>()
        val version = o.optInt("schemaVersion", AppSettings.SCHEMA_VERSION)
        val skipped = present.filter { it !in known && it !in SettingsRegistry.internalKeys }
        if (version > AppSettings.SCHEMA_VERSION) {
            notes += "Made by a newer version of Photos. Everything this version understands was imported."
        }
        if (skipped.isNotEmpty()) {
            val names = skipped.take(3).joinToString(", ") + if (skipped.size > 3) " and ${skipped.size - 3} more" else ""
            notes += "Skipped ${plural(skipped.size, "setting")} this version does not have: $names."
        }

        // fromJson does the clamping (and moves files from before schema 3 to this version's looks and accents);
        // only keys that are present and valid replace what is on the phone.
        val parsed = AppSettings.fromJson(o.toString())
        // The same values only clamped, to tell "out of range" apart from what the migration changed on purpose.
        val clamped = if (version < AppSettings.SCHEMA_VERSION) {
            AppSettings.fromJson(JSONObject(o.toString()).put("schemaVersion", AppSettings.SCHEMA_VERSION).toString())
        } else {
            parsed
        }
        var result = current
        for (key in recognised) {
            val setting = known.getValue(key)
            val raw = o.opt(key)
            if (!setting.accepts(raw)) {
                notes += "${setting.title}: \"${shorten(raw)}\" is not a value Photos knows, kept ${setting.label(current)}."
                continue
            }
            // Before schema 3 the accent list was longer; the migration maps those indices.
            if (setting is IntSetting && !(version < 3 && setting === SettingsRegistry.accent)) {
                val wanted = (raw as Number).toLong()
                val got = setting.get(clamped)
                if (wanted != got.toLong()) notes += "${setting.title}: $wanted is out of range, used ${setting.format(got)}."
            }
            result = setting.copy(parsed, result)
        }
        // A file from before schema 3 on a named look gets all of that look (it has no values for the newer keys).
        if (version < 3 && o.has("look") && parsed.look != Look.CUSTOM) result = LookPresets.apply(result, parsed.look)
        // A look the values do not match is recorded as Custom.
        result = LookPresets.normalize(result)
        val changed = SettingsRegistry.settings.count { it.get(result) != it.get(current) }
        return Result.Ok(result, changed, notes)
    }

    private fun shorten(raw: Any?): String = raw.toString().let { if (it.length > 24) it.take(24) + "..." else it }

    fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"
}
