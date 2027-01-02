package com.markfoundry.gallery.backup

import android.database.sqlite.SQLiteException
import com.markfoundry.gallery.backup.MobileData.No
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.engine.planOnEngine
import java.time.ZoneId
import java.util.Locale

/** What the mobile backup's look reads from the phone besides what the Wi-Fi backup's reads ([CloudAutoEnv]). */
internal interface MobileEnv : CloudAutoEnv {
    /** The link now: the network, roaming, Data Saver. */
    fun link(): MobileData.Link

    /** Starts the run that may use mobile data for the bucket [forTarget] and remembers [nowMs] as its last start. */
    fun startMobile(forTarget: String, nowMs: Long)
}

/**
 * The look of "Back up new items on mobile data": taken soon after new photos and about every six hours by work that waits for a network that
 * is not roaming and a battery that is not low ([CloudAuto]), and for no charger. The link is asked before anything is read. On Wi-Fi it does
 * nothing at all: starting a backup there is the Wi-Fi backup's, which waits for the charger. What holds that backup holds this one too (a run
 * going, a restore, a Stop of the user's, battery saver), through the same rule with the charger and the network taken as given.
 */
internal class CloudMobileLook(private val env: MobileEnv, private val zone: ZoneId = ZoneId.systemDefault()) {
    /** Null when it started a run, else why it did not. */
    fun look(nowMs: Long): No? {
        val config = env.config()
        val cloud = env.cloud()
        if (!MobileData.wanted(config, cloud)) return No.OFF
        val target = config.cloudTarget ?: return No.OFF
        MobileData.linkNo(env.link())?.let { return it }
        val phone = env.phone().copy(charging = true, unmetered = true)
        val canRead = env.canRead()
        val active = env.active()
        val restoring = env.restoring()
        val watch = env.watch()
        fun held(pending: Int, last: BackupFinish?): Boolean {
            val no = BackupAutoRule.cloudStart(true, true, cloud.allowed, canRead, phone, pending, active, restoring, false, last, watch.lastMobileStartMs, nowMs, watch.userStopAtMs, MobileCuts.holdAt(watch)) ?: return false
            val why = no.name.lowercase(Locale.ROOT)
            Log.i(TAG, "mobile: no start, held=$why")
            return true
        }
        // First with what costs nothing, as the Wi-Fi backup's look does.
        if (held(pending = 1, last = null)) return No.HELD
        try {
            val items = env.items() ?: return No.HELD
            // Null while a Vault import is unfinished.
            val sources = env.sources(config, items) ?: return No.HELD
            val ledger = env.ledger()
            val pending = LedgerFacts.of(ledger, target).planOnEngine(sources)?.pending ?: run {
                Log.w(TAG, "mobile: the backup engine cannot be used, no look this time")
                return No.HELD
            }
            // The run starts in the background: what such a run leaves out is not a reason to start one.
            // Nor is a file that a mobile slice was cut in: sent again it would only use up the day's limit ([MobileCuts]).
            val today = MobileData.dayOf(nowMs, zone)
            val can = MobileCuts.left(BigFiles.forRun(pending, watch, background = !env.foreground(), nowMs), watch, today)
            val left = MobileData.left(MobileData.limitOrDefault(cloud.mobileLimitBytes), watch, today)
            val plan = MobileData.take(can, MobileData.addedOf(items), cloud.mobileConsentAtMs, left)
            if (plan.fresh == 0) return No.NOTHING_NEW
            if (plan.taken.isEmpty()) {
                // New items wait only because of the limit: said once a day at most, and the page says it too.
                env.tell(BackupAlerts.mobileLimit(plan.waiting), nowMs)
                return No.LIMIT
            }
            if (held(plan.taken.size, ledger.lastFinish(target))) return No.HELD
            val files = plan.taken.size
            Log.i(TAG, "mobile: on mobile data and $files new files fit today's limit, starting a backup")
            env.startMobile(target, nowMs)
            return null
        } catch (e: LedgerFull) {
            Log.w(TAG, "mobile: the backup's list could not be read, no look this time")
        } catch (e: SQLiteException) {
            Log.w(TAG, "mobile: the backup's list could not be read, ${e.javaClass.simpleName}")
        }
        return No.HELD
    }

    private companion object {
        const val TAG = "PhotoBackup"
    }
}
