package com.markfoundry.gallery.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** How much of the library the user has let us see. */
enum class Access { NONE, PARTIAL, FULL }

/**
 * Why access is [Access.PARTIAL]: the user chose which photos to show ([CHOSEN], Android 14 and later), or one of the two
 * kinds is allowed and the other is not (separate switches on Android 13). The second shows every photo or every video:
 * nothing was "selected", and the words must not say so.
 */
enum class PartialKind { CHOSEN, PHOTOS_ONLY, VIDEOS_ONLY }

object MediaAccess {
    /**
     * One request covers every Android version; unused permissions are simply not asked for. InlinedApi: READ_MEDIA_* are string
     * constants that the compiler copies in, and each is used only under its own `sdk >=` branch.
     */
    @Suppress("InlinedApi")
    fun permissionsToRequest(sdk: Int = Build.VERSION.SDK_INT): Array<String> = buildList {
        when {
            sdk >= 34 -> {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
            }
            sdk >= 33 -> {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
            }
            else -> add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        // Without this the GPS in EXIF is redacted.
        add(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }.toTypedArray()

    /** The kind of partial access from the two permissions as granted now ([images], [video]). */
    fun partialKind(images: Boolean, video: Boolean): PartialKind = when {
        images && !video -> PartialKind.PHOTOS_ONLY
        video && !images -> PartialKind.VIDEOS_ONLY
        else -> PartialKind.CHOSEN
    }

    /** [partialKind] of what is granted now; before Android 13 there is one permission and no such state. InlinedApi: as above. */
    @Suppress("InlinedApi")
    fun partialKind(context: Context, sdk: Int = Build.VERSION.SDK_INT): PartialKind {
        if (sdk < 33) return PartialKind.CHOSEN
        fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return partialKind(has(Manifest.permission.READ_MEDIA_IMAGES), has(Manifest.permission.READ_MEDIA_VIDEO))
    }

    /** Check again every time the app resumes: the user can change this in system settings at any moment. InlinedApi: as above. */
    @Suppress("InlinedApi")
    fun current(context: Context, sdk: Int = Build.VERSION.SDK_INT): Access {
        fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return when {
            sdk >= 33 -> when {
                has(Manifest.permission.READ_MEDIA_IMAGES) && has(Manifest.permission.READ_MEDIA_VIDEO) -> Access.FULL
                sdk >= 34 && has("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") -> Access.PARTIAL
                // One of images/video granted: show what we can.
                has(Manifest.permission.READ_MEDIA_IMAGES) || has(Manifest.permission.READ_MEDIA_VIDEO) -> Access.PARTIAL
                else -> Access.NONE
            }
            else -> if (has(Manifest.permission.READ_EXTERNAL_STORAGE)) Access.FULL else Access.NONE
        }
    }
}
