package com.markfoundry.gallery.ml

import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the user allowed, and the only thing the gateway asks before it opens a connection. Everything is off until the
 * user says yes: accepting a consent sheet allows that one model ([models]); [allowAll] ("Allow model downloads" in
 * Settings > Privacy) allows every model in the catalogue without asking; [mobileData] lets downloads use mobile data
 * (otherwise they wait for Wi-Fi). Switching [allowAll] off also withdraws the single-model permissions, so "off" always
 * means "ask first". Kept in its own file ([ModelConsentStore]), not in the settings file, so restoring a settings backup
 * can never turn downloads on.
 */
data class ModelConsent(
    val allowAll: Boolean = false,
    val models: Set<String> = emptySet(),
    val mobileData: Boolean = false,
) {
    fun allows(modelId: String): Boolean = allowAll || modelId in models

    fun accept(modelId: String): ModelConsent = copy(models = models + modelId)

    fun revoke(modelId: String): ModelConsent = copy(models = models - modelId)

    fun withAllowAll(on: Boolean): ModelConsent = if (on) copy(allowAll = true) else copy(allowAll = false, models = emptySet())

    fun withMobileData(on: Boolean): ModelConsent = copy(mobileData = on)

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("allowAll", allowAll)
        .put("mobileData", mobileData)
        .put("models", JSONArray(models.sorted()))
        .toString()

    companion object {
        const val VERSION = 1

        /** The consent in [text]; anything that is not a readable consent file means no consent at all. */
        fun fromJson(text: String): ModelConsent = try {
            val json = JSONObject(text)
            val list = json.optJSONArray("models")
            val models = if (list == null) emptySet() else (0 until list.length()).mapNotNull { (list.opt(it) as? String)?.takeIf(String::isNotBlank) }.toSet()
            ModelConsent(
                allowAll = json.opt("allowAll") == true,
                models = models,
                mobileData = json.opt("mobileData") == true,
            )
        } catch (_: Exception) {
            ModelConsent()
        }
    }
}

/**
 * The consent file (`no_backup/model-consent.json`): written through a fsynced temporary file, a damaged file is kept as
 * `.bak` and means no consent, and a file from a newer version of the app is read but never written over.
 */
class ModelConsentStore(private val file: File) {
    private val loaded = DurableJson.loadObject(file, "version", ModelConsent.VERSION)
    private val readOnly = loaded.readOnly
    private val state = MutableStateFlow(loaded.obj?.let { ModelConsent.fromJson(it.toString()) } ?: ModelConsent())

    val flow: StateFlow<ModelConsent> = state.asStateFlow()

    @Synchronized
    fun update(change: (ModelConsent) -> ModelConsent) {
        val next = change(state.value)
        if (next == state.value) return
        state.value = next
        if (readOnly) return
        file.parentFile?.mkdirs()
        DurableJson.write(file, next.toJson())
    }
}
