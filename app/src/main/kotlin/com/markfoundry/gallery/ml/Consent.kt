package com.markfoundry.gallery.ml

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** People is off until the user reads the consent screen and taps "Turn on People". */
enum class ConsentState { NOT_ASKED, DECLINED, ENABLED }

/**
 * People's own small settings. Kept outside the face database (so reading them never creates it) and
 * outside AppSettings (the foundation owns that file). When AppSettings gains `peopleEnabled`, bind it here.
 */
data class PeoplePrefs(
    val consent: ConsentState = ConsentState.NOT_ASKED,
    /** Background scans wait for the charger (People settings, default on). "Scan now" ignores it. */
    val onlyWhileCharging: Boolean = true,
) {
    val enabled: Boolean get() = consent == ConsentState.ENABLED

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("consent", consent.name)
        .put("onlyWhileCharging", onlyWhileCharging)
        .toString()

    companion object {
        const val VERSION = 1

        /** Never throws: a missing or broken file means "not asked", so nothing scans by accident. */
        fun fromJson(text: String?): PeoplePrefs {
            val o = try {
                JSONObject(text ?: return PeoplePrefs())
            } catch (_: Exception) {
                return PeoplePrefs()
            }
            return PeoplePrefs(
                consent = ConsentState.entries.firstOrNull { it.name == o.optString("consent") } ?: ConsentState.NOT_ASKED,
                onlyWhileCharging = o.optBoolean("onlyWhileCharging", true),
            )
        }
    }
}

/** The opt-in state machine. Scanning is allowed only in [ConsentState.ENABLED]. */
object Consent {
    fun turnOn(p: PeoplePrefs) = p.copy(consent = ConsentState.ENABLED)

    /** "Not now" or Back on the consent screen. Never turns People off once it is on. */
    fun notNow(p: PeoplePrefs) = if (p.enabled) p else p.copy(consent = ConsentState.DECLINED)

    /** After "Delete all face data" is confirmed (also what turning the switch off does). */
    fun turnedOff(p: PeoplePrefs) = p.copy(consent = ConsentState.DECLINED)

    fun canScan(p: PeoplePrefs) = p.enabled

    /** The consent screen shows whenever People is not on (first visit and after "Not now" alike). */
    fun showConsent(p: PeoplePrefs) = !p.enabled
}

/** [PeoplePrefs] in one JSON file. Writes are synchronous so "off" is on disk before data is deleted. */
class PeoplePrefsFile(private val file: File) {
    private val state = MutableStateFlow(PeoplePrefs.fromJson(file.takeIf { it.isFile }?.readText()))
    val flow: StateFlow<PeoplePrefs> = state.asStateFlow()
    val value: PeoplePrefs get() = state.value

    @Synchronized
    fun update(change: (PeoplePrefs) -> PeoplePrefs): PeoplePrefs {
        val next = change(state.value)
        if (next != state.value) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(next.toJson())
            if (!tmp.renameTo(file)) throw java.io.IOException("PeoplePrefsFile: could not save")
            state.value = next
        }
        return next
    }
}
