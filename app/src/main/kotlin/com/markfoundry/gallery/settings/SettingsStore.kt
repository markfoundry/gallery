package com.markfoundry.gallery.settings

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

/**
 * One JSON file in app-private storage. Small enough to read once at start. Changes show at once; the file is
 * written off the main thread, and a burst of changes (a slider drag) becomes one write of the latest value.
 */
class SettingsStore(context: Context) {
    private val file = File(context.filesDir, "settings.json")
    private val state = MutableStateFlow(LookPresets.normalize(AppSettings.fromJson(file.takeIf { it.isFile }?.readText())))
    private val pending = AtomicReference<AppSettings?>(null)

    val flow: StateFlow<AppSettings> = state.asStateFlow()

    fun update(change: (AppSettings) -> AppSettings) {
        val next = state.updateAndGet { LookPresets.normalize(change(it)) }
        if (pending.getAndSet(next) == null) writer.execute { pending.getAndSet(null)?.let(::write) }
    }

    private fun write(s: AppSettings) {
        try {
            val tmp = File(file.parentFile, "settings.json.tmp")
            tmp.writeText(s.toJson())
            if (!tmp.renameTo(file)) Log.w(TAG, "write: rename failed, settings kept in memory only")
        } catch (e: Exception) {
            Log.w(TAG, "write: could not save settings", e)
        }
    }

    private companion object {
        const val TAG = "SettingsStore"

        /** One writer for the process, so two stores never write the same file at once. */
        val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "settings-writer").apply { isDaemon = true } }
    }
}
