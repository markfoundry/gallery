package com.markfoundry.gallery.ui.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The land mask, read from the app's assets once per process (129 KB, a few ms). */
internal object MapAssets {
    @Volatile private var mask: LandMask? = null

    fun cached(): LandMask? = mask

    /** Null when the file is missing or damaged: the map then draws photo dots on an empty canvas. Call off the main thread. */
    fun land(context: Context): LandMask? = mask ?: synchronized(this) {
        mask ?: runCatching { context.applicationContext.assets.open(LandMask.ASSET).use { LandMask.decode(it.readBytes()) } }
            .getOrNull()?.also { mask = it }
    }
}

/** The land mask, null while it is being read. */
@Composable
internal fun rememberLandMask(): LandMask? {
    val context = LocalContext.current
    val mask by produceState(MapAssets.cached()) { value = value ?: withContext(Dispatchers.IO) { MapAssets.land(context) } }
    return mask
}
