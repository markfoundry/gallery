package com.markfoundry.gallery.ui.models

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** The network the phone is on right now, as far as the downloads care: an unmetered one (what they wait for), another one, or none. */
enum class Connection { WIFI, MOBILE, NONE }

/**
 * What WorkManager's two constraints for a model download wait on, read from the phone: an unmetered network and a battery
 * that is not low. WorkManager does not say which one a queued download is waiting for, so the screens ask the phone
 * (the same two facts WorkManager's own trackers read). Nothing here polls: a value is read when asked for, and the
 * battery is a flow of the system's own "low" and "okay" broadcasts that exists only while someone collects it.
 */
object DeviceConditions {
    fun connection(context: Context): Connection {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return Connection.NONE
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return Connection.NONE
        return connectionOf(
            internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }

    /**
     * The network from its capabilities. One Android has not validated (a captive portal's sign-in page, with no internet behind it) is none: the
     * bucket's reads and a restore tapped on it would wait on it and show "going" with no progress, and a download would not get far either.
     */
    internal fun connectionOf(internet: Boolean, validated: Boolean, unmetered: Boolean): Connection = when {
        !internet || !validated -> Connection.NONE
        unmetered -> Connection.WIFI
        else -> Connection.MOBILE
    }

    /**
     * The network the phone is on is a roaming one (mobile data away from the home network). With no network there is nothing to say, and
     * the answer is no. Read when asked, like [connection]: for the backup that may use mobile data, which never does while roaming.
     */
    fun roaming(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return roamingOf(notRoaming = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING))
    }

    internal fun roamingOf(notRoaming: Boolean): Boolean = !notRoaming

    /**
     * Data Saver is on and keeps this app off mobile data in the background (the user has not put the app on Data Saver's own list of
     * exceptions). Only read, to say so on the Back up page: nothing here asks for an exception or works around it.
     */
    fun dataSaverBlocks(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return dataSaverBlocksOf(manager.restrictBackgroundStatus)
    }

    /** [status]: `ConnectivityManager.getRestrictBackgroundStatus`. Off, or on with this app excepted, blocks nothing. */
    internal fun dataSaverBlocksOf(status: Int): Boolean = status == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED

    /** The system's "battery low" state (WorkManager's `requiresBatteryNotLow` waits while it is true; API 28 and up has the flag). */
    fun batteryLow(context: Context): Boolean =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true

    /** The battery state now, then every change the system announces. Registered while collected, nothing otherwise. */
    fun batteryLowFlow(context: Context): Flow<Boolean> = callbackFlow {
        val app = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(intent.action == Intent.ACTION_BATTERY_LOW)
            }
        }
        app.registerReceiver(receiver, IntentFilter().apply { addAction(Intent.ACTION_BATTERY_LOW); addAction(Intent.ACTION_BATTERY_OKAY) })
        trySend(batteryLow(app))
        awaitClose { app.unregisterReceiver(receiver) }
    }.distinctUntilChanged()
}
