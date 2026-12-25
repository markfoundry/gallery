package com.markfoundry.gallery

import android.app.Application
import android.content.pm.ApplicationInfo
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.thumbs.MediaThumbFetcher
import com.markfoundry.gallery.ui.thumbs.MediaThumbKeyer

class GalleryApp : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        // Debug and verbose log lines, and whole stack traces, exist only in a debuggable build (log/Log.kt).
        Log.debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // statsblur: the blurred folders are known before the first tile asks for its thumbnail.
        PrivateBlur.init(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(MediaThumbKeyer())
                add(MediaThumbFetcher.Factory())
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
            .build()
}
