package com.markfoundry.gallery

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.thumbs.MediaThumbFetcher
import com.markfoundry.gallery.ui.thumbs.MediaThumbKeyer

class GalleryApp : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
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
