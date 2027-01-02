package com.markfoundry.gallery.backup

import android.content.Context
import android.database.sqlite.SQLiteException
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.gallery.ui.models.DeviceConditions
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.Locale

/** [MobileData] on this phone, for the run that may use mobile data ([BackupRun]): the link, the files it takes, and the count of what it sends. */
internal object MobileRun {
    private const val TAG = "PhotoBackup"

    /** The link now, read through [DeviceConditions], the one place of the app that reads the network. */
    fun link(context: Context): MobileData.Link {
        val app = context.applicationContext
        return MobileData.Link(DeviceConditions.connection(app), DeviceConditions.roaming(app), DeviceConditions.dataSaverBlocks(app))
    }

    /**
     * Whether a mobile run that has come to start goes on. A run that finds Wi-Fi does nothing itself and asks the Wi-Fi backup to look
     * ([CloudAuto.lookOnWifi]): that look waits for the charger as it always does.
     */
    fun mayStart(context: Context, config: BackupConfig): Boolean {
        val app = context.applicationContext
        val no = MobileData.runNo(config, CloudStores.config(app).flow.value, link(app)) ?: return true
        val why = no.name.lowercase(Locale.ROOT)
        Log.i(TAG, "mobile: the run does nothing, why=$why")
        if (no == MobileData.No.ON_WIFI) CloudAuto.lookOnWifi(app)
        return false
    }

    /**
     * Of [covered] (what the backup covers), the files this run takes ([MobileData.plan]), or null when it takes none: nothing is new, or
     * nothing fits what is left of today's limit (told once a day, when no screen shows) or what waits is not known (the backup's list could not be read, or the engine cannot be used).
     */
    fun taken(context: Context, covered: List<BackupSource>, items: List<MediaItem>, target: String, nowMs: Long = System.currentTimeMillis()): List<BackupSource>? {
        val app = context.applicationContext
        val plan = try {
            val ledger = BackupStores.ledger(app)
            MobileData.plan(covered, LedgerFacts.of(ledger, target), items, CloudStores.config(app).flow.value, BackupWatch.store(app).flow.value, MobileData.dayOf(nowMs))
        } catch (e: LedgerFull) {
            Log.w(TAG, "mobile: the backup's list could not be read, nothing is sent")
            return null
        } catch (e: SQLiteException) {
            Log.w(TAG, "mobile: the backup's list could not be read, ${e.javaClass.simpleName}")
            return null
        }
        if (plan == null) {
            Log.w(TAG, "mobile: the backup engine cannot be used, nothing is sent")
            return null
        }
        val files = plan.taken.size
        val waiting = plan.waiting
        Log.i(TAG, "mobile: taking $files new files, $waiting wait for Wi-Fi or tomorrow")
        if (plan.taken.isEmpty() && waiting > 0) BackupTell.tell(app, BackupAlerts.mobileLimit(waiting), nowMs)
        return plan.taken.ifEmpty { null }
    }

    /** The day the count is kept on is brought back from a day far ahead ([MobileData.settled]). Written only when it changes. Blocking. */
    fun settleDay(context: Context, nowMs: Long) {
        val store = BackupWatch.store(context.applicationContext)
        val today = MobileData.dayOf(nowMs)
        if (MobileData.settled(store.flow.value, today) !== store.flow.value) store.update { MobileData.settled(it, today) }
    }

    /** Counts what the run sends against the day it is sent on, unless the phone is on Wi-Fi by then. */
    fun meter(context: Context): MobileMeter {
        val app = context.applicationContext
        val store = BackupWatch.store(app)
        return MobileMeter(
            onWifi = { DeviceConditions.connection(app) == Connection.WIFI },
            add = { sent -> store.update { MobileData.add(it, MobileData.dayOf(System.currentTimeMillis()), sent) } },
        )
    }
}
