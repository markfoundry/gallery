package com.markfoundry.gallery

import android.app.Application
import android.content.pm.ApplicationInfo
import android.text.format.DateFormat
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import com.markfoundry.gallery.actions.TempSweep
import com.markfoundry.gallery.backup.CloudAuto
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteScheduler
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.domain.DatePatterns
import com.markfoundry.gallery.icon.AppIconSwitcher
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.log.LogFile
import com.markfoundry.gallery.perf.MemoryPolicy
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.cloudgrid.CloudGridSession
import com.markfoundry.gallery.ui.cloudlib.CloudThumbKeyer
import com.markfoundry.gallery.ui.cloudlib.CloudSendFiles
import com.markfoundry.gallery.ui.cloudlib.ForegroundSweep
import com.markfoundry.gallery.ui.people.FaceCrops
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.thumbs.MediaThumbFetcher
import com.markfoundry.gallery.ui.thumbs.MediaThumbKeyer
import java.io.File

class GalleryApp : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        // Debug and verbose log lines, and whole stack traces, exist only in a debuggable build (log/Log.kt).
        Log.debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // The log file (log/LogFile): a thread of its own writes it, and the saved "Keep a log file" choice is read there, not here.
        LogFile.install(this) { SettingsStore(this).flow.value.keepLogFile }
        // Dates and times follow the phone's own order for its language and region (domain/DatePatterns.kt).
        DatePatterns.resolver = DatePatterns.Resolver { skeleton, locale -> DateFormat.getBestDateTimePattern(locale, skeleton) }
        Perf.init(this)
        // statsblur: the blurred folders are known before the first tile asks for its thumbnail.
        PrivateBlur.init(this)
        // App icon (docs/ICON.md): any activity of the app starting drops a launcher switch that is waiting out its grace.
        AppIconSwitcher.watchActivityStarts(this)
        // The cloud library: decrypted chunks a killed process left open are deleted, on a thread of their own.
        CloudCaches.sweepAtStart(this)
        // And the saved copies past their time go each time the app comes to the front, by any of its screens (docs/CLOUD_BACKUP.md 13.10).
        ForegroundSweep.watch(this)
        // The automatic cloud backup's work is put in place (or taken away) to fit the settings, off the main thread: after an update of the app, a
        // restore of its data or anything that emptied WorkManager's queue, the next start of the app brings it back.
        CloudAuto.ensure(this)
        // Deletes the user asked for that have not reached the cloud yet, and items whose hold is over: asked for as work that waits for Wi-Fi.
        CloudDeleteScheduler.atStart(this)
        // A send from the Cloud library that the process ended under: its half-made copies go, off the main thread (docs/CLOUD_SEND.md).
        ForegroundSweep.run { CloudSendFiles.sweepLeft(File(cacheDir, CloudSendFiles.WORK_DIR), File(cacheDir, CloudSendFiles.SHARE_DIR), System.currentTimeMillis()) }
        // The working files of a save the process ended under go, a day old, a little after the start and off the main thread (actions/TempSweep).
        TempSweep.afterStart(::getCacheDir)
    }

    /**
     * Memory short, or the app left the screen: the scans let go of what they cache, and the picture caches (the thumbnails
     * and the face crops) shrink by [MemoryPolicy.cacheShare]. Coil by itself empties the thumbnail cache only at BACKGROUND
     * and halves it at RUNNING_LOW; at UI_HIDDEN it does nothing unless told to, and UI_HIDDEN is the only level a process
     * kept alive by a job ever gets on Android 14 and later. The grid reloads what it shows from the system's thumbnail cache.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Perf.onTrim(level)
        val share = MemoryPolicy.cacheShare(level)
        if (share >= 1.0) return
        FaceCrops.trim(share)
        // Only a loader that exists: a process that never drew (a worker's) does not build one to empty it.
        if (!loaderBuilt) return
        SingletonImageLoader.get(this).memoryCache?.let { cache -> if (share <= 0.0) cache.clear() else cache.trimToSize((cache.maxSize * share).toLong()) }
    }

    @Volatile
    private var loaderBuilt = false

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        loaderBuilt = true
        return ImageLoader.Builder(context)
            .components {
                add(MediaThumbKeyer())
                add(MediaThumbFetcher.Factory())
                // The moved photos' tiles in Photos (docs/CLOUD_GRID.md): opened from the sealed thumbnails kept on this phone, in memory only.
                add(CloudThumbKeyer())
                add(CloudGridSession.fetcher(this@GalleryApp))
            }
            // No disk cache, ever: a cloud tile is a decrypted picture, and nothing decrypted is written to the disk (CloudGridRulesTest).
            .diskCache(null)
            // About 18% of the app's memory class (it was 25%): the thumbnails of a few screens, with room for the grid to come
            // back to after the viewer. The viewer's screen-sized photos are kept out of this cache (ZoomableImage). A larger
            // cache only keeps bitmaps the grid has scrolled past, and each is also a texture the GPU holds (docs/EFFICIENCY.md).
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, THUMBNAIL_CACHE_SHARE).build() }
            .build()
    }

    private companion object {
        const val THUMBNAIL_CACHE_SHARE = 0.18
    }
}
