package com.markfoundry.gallery.ui.backup

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.ui.Modifier
import androidx.core.app.NotificationManagerCompat
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.MobileData
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.gallery.ui.models.DeviceConditions
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.settings.NavRow
import com.markfoundry.gallery.ui.theme.Spacing

/** The phone as [KeepGoing] needs it, read when asked (the page reads it each time it comes back to the front). */
internal object KeepGoingPhone {
    /** A few calls to the system: off the main thread. */
    fun read(context: Context): KeepGoing.Phone {
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        return KeepGoing.Phone(
            batterySaver = power?.isPowerSaveMode == true,
            // Unknown reads as fine: the card never says something is wrong on a guess.
            unrestricted = power?.isIgnoringBatteryOptimizations(app.packageName) ?: true,
            notifications = NotificationManagerCompat.from(app).areNotificationsEnabled(),
            mobileDataOnly = DeviceConditions.connection(app) == Connection.MOBILE,
            samsung = KeepGoing.isSamsung(Build.MANUFACTURER),
            mobileAllowed = MobileData.wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value),
        )
    }

    /** The app's own page in Android's settings (its permissions and battery use). */
    fun openAppSettings(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        } catch (e: ActivityNotFoundException) {
            // No settings screen at all: there is no page to open.
        }
    }

    /** Opens the system screen where [blocker] is changed. The app's own settings page is the way back when a phone has no such screen. */
    fun open(context: Context, blocker: KeepGoing.Blocker) {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        val intent = when (blocker) {
            KeepGoing.Blocker.BATTERY_SAVER -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            KeepGoing.Blocker.MOBILE_DATA, KeepGoing.Blocker.MOBILE_DATA_NEW_ONLY -> Intent(Settings.ACTION_WIFI_SETTINGS)
            KeepGoing.Blocker.NOT_UNRESTRICTED -> details
            KeepGoing.Blocker.NOTIFICATIONS_OFF -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            try {
                context.startActivity(details)
            } catch (e2: ActivityNotFoundException) {
                // No settings screen at all: nothing to open.
            }
        }
    }
}

/** The group "Keep backups going": one line that says how many things are in the way (and a phone maker's own steps), then a row for each. */
internal fun LazyListScope.keepGoingItems(phone: KeepGoing.Phone, onOpen: (KeepGoing.Blocker) -> Unit) {
    val blockers = KeepGoing.blockers(phone)
    item(key = "keep-going") { GroupLabel(KeepGoing.TITLE, Modifier.padding(top = Spacing.sm)) }
    item(key = "keep-going-summary") {
        Banner(
            text = listOfNotNull(KeepGoing.summary(blockers), KeepGoing.makerSteps(phone)).joinToString("\n"),
            icon = Icons.Outlined.Info,
            tone = BannerTone.NEUTRAL,
        )
    }
    blockers.forEachIndexed { i, b ->
        item(key = "keep-going-" + b.name) {
            NavRow(title = b.title, summary = b.body, shape = segmentShape(i, blockers.size), onClick = { onOpen(b) }, trailingText = b.button)
        }
    }
}
