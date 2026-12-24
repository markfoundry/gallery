package com.markfoundry.gallery.settings

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One JSON file in app-private storage. Small enough to read once at start. */
class SettingsStore(context: Context) {
    private val file = File(context.filesDir, "settings.json")
    private val state = MutableStateFlow(AppSettings.fromJson(file.takeIf { it.isFile }?.readText()))

    val flow: StateFlow<AppSettings> = state.asStateFlow()

    fun update(change: (AppSettings) -> AppSettings) {
        val next = change(state.value)
        state.value = next
        val tmp = File(file.parentFile, "settings.json.tmp")
        tmp.writeText(next.toJson())
        tmp.renameTo(file)
    }
}
