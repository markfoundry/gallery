package com.markfoundry.gallery.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.annotation.ChecksSdkIntAtLeast

enum class ManageStatus { UNSUPPORTED, ALLOWED, NOT_ALLOWED }

/**
 * "Media management" special access (Android 12+). With it, moving to trash, moving and editing
 * photos need no system dialog per file. Without it (declined, or Android 11) the app falls back to
 * the system confirmation dialogs, so every feature still works.
 */
object MediaManage {
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supported(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.S

    fun isGranted(context: Context): Boolean = supported() && MediaStore.canManageMedia(context)

    fun status(granted: Boolean, sdk: Int = Build.VERSION.SDK_INT): ManageStatus = when {
        !supported(sdk) -> ManageStatus.UNSUPPORTED
        granted -> ManageStatus.ALLOWED
        else -> ManageStatus.NOT_ALLOWED
    }

    /**
     * Opens the system page where the user switches it on for this app. InlinedApi: the action is a string the compiler copies in; on
     * Android 11 no activity answers it, and every caller falls back to [appDetailsIntent] when the start fails (`tryStart`).
     */
    @Suppress("InlinedApi")
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${context.packageName}"))

    /** The app's page in system settings (permissions, storage), for changing photo access. */
    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
}
