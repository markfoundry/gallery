package com.markfoundry.gallery

import android.content.pm.ServiceInfo
import android.os.Build

/**
 * The foreground service type each kind of long work asks for. From Android 15 every type has its own time a day (six hours in
 * twenty-four for `dataSync`, the same for `mediaProcessing`), counted for the whole app: a scan must not spend the hours a backup or a
 * restore needs. The manifest declares both types on WorkManager's foreground service ([ForegroundTypesTest]).
 */
object ForegroundTypes {
    /** Moving files: a backup, a restore, a copy from a drive, a model download, the check of Free up space. */
    const val TRANSFER = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

    /**
     * Work on photos on the phone itself: the People, Smart search and Live Text scans and the converters. `mediaProcessing` where the type
     * exists (Android 15, API 35); before that there is no such type and no daily limit, so it stays `dataSync`.
     */
    fun media(sdk: Int = Build.VERSION.SDK_INT): Int =
        if (sdk >= Build.VERSION_CODES.VANILLA_ICE_CREAM) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
}
