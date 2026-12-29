package com.markfoundry.gallery.settings

import com.markfoundry.gallery.AppInfo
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
        /**
         * [changed] = how many settings differ from what is on the phone now. [notes] = what was adjusted or skipped.
         * [newer] = the file came from a newer version of the app.
         */
        data class Ok(val settings: AppSettings, val changed: Int, val notes: List<String>, val newer: Boolean = false) : Result
        data class Error(val message: String) : Result
    }

    /** One line of the restore preview: "Columns  4 -> 3". */
    data class Change(val key: String, val title: String, val from: String, val to: String)

    /**
     * Settings nothing reads (People and the Vault keep their own state; Android sets the Trash time): left out of an
     * export, and ignored in an old file that has them, so a restore never shows a change that changes nothing.
     */
    val NOT_BACKED_UP: Set<String> = setOf("peopleEnabled", "vaultLockAfterSec", "vaultBiometric", "trashRetentionDays")

    /** The settings a backup carries, in screen order. */
    val backedUp: List<Setting<*>> get() = SettingsRegistry.settings.filter { it.key !in NOT_BACKED_UP }

    /** What a restore preview lists and counts: the backed-up settings without the legacy ones nothing reads. */
    private val previewed: List<Setting<*>> get() = backedUp.filter { it.key !in SettingsRegistry.legacyKeys }

    const val NOT_A_FILE = "This is not a ${AppInfo.NAME} settings file."
    const val NEWER = "This file is from a newer version of ${AppInfo.NAME}. Settings it does not know are skipped."
    const val ALREADY = "These settings are already in use."

    /** Every setting whose value differs between [current] and [incoming], in screen order, as words. */
    fun changes(current: AppSettings, incoming: AppSettings): List<Change> =
        previewed.filter { it.get(current) != it.get(incoming) }.map { s ->
            val title = if (s === SettingsRegistry.sortDescending) "Order" else s.title
            Change(s.key, title, describe(s, current), describe(s, incoming))
        }

    private fun describe(s: Setting<*>, v: AppSettings): String = when (s) {
        SettingsRegistry.look -> SettingsIndex.lookName(v)
        SettingsRegistry.sortDescending -> if (v.sortDescending) SettingsIndex.descendingTitle(v.sortKey) else "Oldest first"
        is IntSetting -> words(s, s.get(v))
        else -> s.label(v)
    }

    /** "8 columns", "6 dp", "120%": a number with the unit it needs to make sense on its own. */
    fun words(s: IntSetting, v: Int): String = s.format(v) + when (s.unit) {
        "dp" -> " dp"
        "columns" -> " columns"
        else -> ""
    }

    fun fileName(isoDate: String): String = "photos-settings-$isoDate.json"

    fun export(s: AppSettings): String {
        val all = JSONObject(s.toJson())
        val out = JSONObject()
        out.put("schemaVersion", AppSettings.SCHEMA_VERSION)
        for (setting in backedUp) out.put(setting.key, all.get(setting.key))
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
        return buf.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
    }

    fun parse(text: String?, current: AppSettings): Result {
        if (text == null || text.length > MAX_BYTES) return Result.Error("$NOT_A_FILE It is too large.")
        if (text.isBlank()) return Result.Error("$NOT_A_FILE It is empty.")
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return Result.Error("$NOT_A_FILE It could not be read as settings.")
        }
        val format = root.optString("format", "")
        if (format.isNotEmpty() && format != FORMAT) return Result.Error("$NOT_A_FILE It belongs to another app.")
        val o = root.optJSONObject("settings") ?: root

        val known = SettingsRegistry.settings.associateBy { it.key }
        val present = o.keys().asSequence().toList()
        val recognised = present.filter { it in known }
        if (recognised.isEmpty()) return Result.Error("$NOT_A_FILE It has no ${AppInfo.NAME} settings in it.")

        val notes = mutableListOf<String>()
        val version = o.optInt("schemaVersion", AppSettings.SCHEMA_VERSION)
        val skipped = present.filter { it !in known && it !in SettingsRegistry.internalKeys && it !in SettingsRegistry.retiredKeys }
        val newer = version > AppSettings.SCHEMA_VERSION
        if (skipped.isNotEmpty()) {
            val names = skipped.take(3).joinToString(", ") + if (skipped.size > 3) " and ${skipped.size - 3} more" else ""
            notes += "Skipped ${plural(skipped.size, "setting")} this version does not have: $names."
        }

        // fromJson does the clamping (and moves files from before schema 3 to this version's looks and accents, and
        // from before schema 5 to wallpaper colours off); only keys that are present and valid replace what is on the
        // phone, so an old file that has no dynamicColor key leaves the phone's choice alone.
        val parsed = AppSettings.fromJson(o.toString())
        // The same values only clamped, to tell "out of range" apart from what the migration changed on purpose.
        val clamped = if (version < AppSettings.SCHEMA_VERSION) {
            AppSettings.fromJson(JSONObject(o.toString()).put("schemaVersion", AppSettings.SCHEMA_VERSION).toString())
        } else {
            parsed
        }
        var result = current
        for (key in recognised) {
            if (key in NOT_BACKED_UP) continue
            val setting = known.getValue(key)
            val raw = o.opt(key)
            // Magazine is gone: a file from before schema 6 that names it restores as Classic (the migration put its values there).
            val retiredLook = version < 6 && setting === SettingsRegistry.look && raw == SettingsMigration.RETIRED_LOOK
            if (retiredLook) {
                notes += "${setting.title}: Magazine is no longer one of the looks, used ${setting.label(parsed)}."
            } else if (!setting.accepts(raw)) {
                notes += "${setting.title}: \"${shorten(raw)}\" is not a value ${AppInfo.NAME} knows, kept ${setting.label(current)}."
                continue
            }
            // Before schema 3 the accent list was longer; the migration maps those indices.
            if (setting is IntSetting && !(version < 3 && setting === SettingsRegistry.accent)) {
                val wanted = (raw as Number).toLong()
                val got = setting.get(clamped)
                if (wanted != got.toLong()) notes += "${setting.title}: $wanted is out of range, used ${words(setting, got)}."
            }
            result = setting.copy(parsed, result)
        }
        // Before schema 4 there was no style: every such file is in the Standard one, whatever the phone uses now
        // (review 1225b, P2 10: restoring onto Dot otherwise kept Dot and read as Custom).
        if (version < 4 && !o.has(SettingsRegistry.uiStyle.key)) result = result.copy(uiStyle = UiStyle.STANDARD)
        // A file from before the autoplay choice: its old switch decides it, as on the phone (SettingsMigration).
        if (!o.has(SettingsRegistry.videoAutoplayMode.key) && o.has(SettingsRegistry.videoAutoplay.key)) {
            result = result.copy(videoAutoplayMode = parsed.videoAutoplayMode)
        }
        // A file from before schema 3 on a named look gets all of that look (it has no values for the newer keys).
        if (version < 3 && o.has("look") && parsed.look != Look.CUSTOM) result = LookPresets.apply(result, parsed.look)
        // A look the values do not match is recorded as Custom.
        result = LookPresets.normalize(result)
        val changed = previewed.count { it.get(result) != it.get(current) }
        return Result.Ok(result, changed, notes, newer)
    }

    private fun shorten(raw: Any?): String = raw.toString().let { if (it.length > 24) it.take(24) + "..." else it }

    fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"

    /**
     * What "Reset all settings" and an undo put on the phone: [target] for every setting, this phone's bookkeeping
     * (welcome shown, media management offer answered, the smart features step answered, the tour card and tour done) from
     * [now], so a reset or an undo never asks or offers them again.
     */
    fun keepBookkeeping(target: AppSettings, now: AppSettings): AppSettings = target.copy(
        manageMediaPrompted = now.manageMediaPrompted,
        onboardingDone = now.onboardingDone,
        smartFeaturesAsked = now.smartFeaturesAsked,
        tourOfferDismissed = now.tourOfferDismissed,
        tourSeen = now.tourSeen,
    )
}
