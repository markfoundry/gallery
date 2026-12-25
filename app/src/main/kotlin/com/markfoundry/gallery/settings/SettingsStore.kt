package com.markfoundry.gallery.settings

import android.content.Context
import com.markfoundry.gallery.log.Log
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

/**
 * One JSON file in app-private storage. Small enough to read once at start. Changes show at once; the file is
 * written off the main thread, and a burst of changes (a slider drag) becomes one write of the latest value.
 * Durability ([DurableJson]): fsync then rename; a damaged file is kept as `settings.json.bak`; a file from a newer
 * version of the app is never written over (changes last until the app closes).
 */
class SettingsStore internal constructor(private val file: File, private val writer: Executor) {
    constructor(context: Context) : this(File(context.filesDir, "settings.json"), SHARED_WRITER)

    private val loaded = DurableJson.load(file, DurableJson::isObject) { DurableJson.newerThan(it, "schemaVersion", AppSettings.SCHEMA_VERSION) }
    private val state = MutableStateFlow(LookPresets.normalize(AppSettings.fromJson(loaded.text)))
    private val pending = AtomicReference<AppSettings?>(null)

    val flow: StateFlow<AppSettings> = state.asStateFlow()

    init {
        loaded.movedAside?.let { Log.w(TAG, "init: settings file could not be read, kept as ${it.name}; using defaults") }
        if (loaded.readOnly) Log.w(TAG, "init: settings file is from a newer version or unreadable; it will not be written")
    }

    fun update(change: (AppSettings) -> AppSettings) {
        val next = state.updateAndGet { LookPresets.normalize(change(it)) }
        if (loaded.readOnly) return
        if (pending.getAndSet(next) == null) writer.execute { pending.getAndSet(null)?.let(::write) }
    }

    private fun write(s: AppSettings) {
        if (!DurableJson.write(file, s.toJson())) Log.w(TAG, "write: could not save settings, kept in memory only")
    }

    private companion object {
        const val TAG = "SettingsStore"

        /** One writer for the process, so two stores never write the same file at once. */
        val SHARED_WRITER: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "settings-writer").apply { isDaemon = true } }
    }
}
