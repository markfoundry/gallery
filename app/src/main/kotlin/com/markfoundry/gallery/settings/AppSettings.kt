package com.markfoundry.gallery.settings

import org.json.JSONObject

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class Granularity { DAY, MONTH, YEAR }

/**
 * Every visual and behavioural choice lives here, with a default on each field.
 * Stored as one JSON file. [SCHEMA_VERSION] only goes up; [fromJson] reads old files and falls back to defaults.
 */
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val amoled: Boolean = false,
    val dynamicColor: Boolean = true,
    val accent: Int = 0,
    val columnsPortrait: Int = 4,
    val columnsLandscape: Int = 6,
    val spacingDp: Int = 2,
    val grouping: Granularity = Granularity.MONTH,
    /** True once the one-time offer for media management access has been answered (either way). */
    val manageMediaPrompted: Boolean = false,
) {
    fun toJson(): String = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("themeMode", themeMode.name)
        .put("amoled", amoled)
        .put("dynamicColor", dynamicColor)
        .put("accent", accent)
        .put("columnsPortrait", columnsPortrait)
        .put("columnsLandscape", columnsLandscape)
        .put("spacingDp", spacingDp)
        .put("grouping", grouping.name)
        .put("manageMediaPrompted", manageMediaPrompted)
        .toString()

    companion object {
        const val SCHEMA_VERSION = 1
        const val MIN_COLUMNS = 2
        const val MAX_COLUMNS = 8

        /** Never throws: a missing, old or corrupt file gives defaults for whatever cannot be read. */
        fun fromJson(text: String?): AppSettings {
            val d = AppSettings()
            val o = try {
                JSONObject(text ?: return d)
            } catch (_: Exception) {
                return d
            }
            return AppSettings(
                themeMode = enumOr(o.optString("themeMode"), d.themeMode),
                amoled = o.optBoolean("amoled", d.amoled),
                dynamicColor = o.optBoolean("dynamicColor", d.dynamicColor),
                accent = o.optInt("accent", d.accent).coerceAtLeast(0),
                columnsPortrait = o.optInt("columnsPortrait", d.columnsPortrait).coerceIn(MIN_COLUMNS, MAX_COLUMNS),
                columnsLandscape = o.optInt("columnsLandscape", d.columnsLandscape).coerceIn(MIN_COLUMNS, MAX_COLUMNS),
                spacingDp = o.optInt("spacingDp", d.spacingDp).coerceIn(0, 8),
                grouping = enumOr(o.optString("grouping"), d.grouping),
                manageMediaPrompted = o.optBoolean("manageMediaPrompted", d.manageMediaPrompted),
            )
        }

        private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: fallback
    }
}
