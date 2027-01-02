package com.markfoundry.gallery.backup

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.BackupText
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.engine.DriveBackup
import com.markfoundry.sealedbucket.backup.cloud.engine.lostFiles
import com.markfoundry.sealedbucket.backup.cloud.engine.planOnEngine
import com.markfoundry.sealedbucket.domain.BackupPlan
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import com.markfoundry.sealedbucket.domain.BackupSkip
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.time.ZoneId
import java.util.Locale

/** Where a backup stands, for the Utilities card and the backup page: nothing here touches the drive. */
data class BackupOverview(
    val configured: Boolean,
    val destName: String = "",
    /** Files in the chosen folders that are not in the ledger yet. */
    val pending: Int = 0,
    val pendingBytes: Long = 0,
    val lastRun: BackupRun? = null,
    /** Files the drive refused for their size, left alone until they change. */
    val skipped: Int = 0,
    /** Adding photos to the Vault is not finished: nothing is backed up until it is. */
    val heldByVault: Boolean = false,
    /** Android lets the app see only some photos and videos ("Selected photos", or photos without videos): the counts are of those alone. */
    val partial: Boolean = false,
    /** Of [pending], the files a run in the background leaves to one with the foreground ([BigFiles]). */
    val bigWaiting: Int = 0,
    /** Of [pending], the new items that may go on mobile data ([MobileData.isNew]); 0 while that is not allowed. */
    val mobileNew: Int = 0,
    /** Of [mobileNew], those that do not fit what is left of today's limit for mobile data. */
    val mobileWaiting: Int = 0,
    /** Files left out of [pending] because their copy was deleted from the cloud on purpose: they are **not** backed up, and the page says so. */
    val removed: Int = 0,
    /** Set when what the bucket lost could not be asked: the counts of what waits are then not known, and are 0. */
    val notKnown: NotKnown? = null,
)

/** Why there is no count: the list of lost files could not be read now, or the library that reads it cannot be used. */
enum class NotKnown { LOST_LIST, LIBRARY }

/** What of the sources waits, by the ledger's rows; null when that is not known, as the engine cannot be used. */
typealias BackupPlanOf = (LedgerFacts, List<BackupSource>) -> BackupPlan?

object BackupStatus {
    /** Works out the overview from the pieces; the Android side below reads them. */
    fun overview(
        config: BackupConfig,
        items: List<MediaItem>,
        records: Map<String, BackupRecord>,
        lastRun: BackupRun?,
        skipped: Map<String, BackupSkip> = emptyMap(),
        held: Boolean = false,
        plan: BackupPlanOf = LEDGER_ALONE,
        big: (List<BackupSource>) -> Int = { 0 },
        /** For the files that wait: how many are new items that may go on mobile data, and how many of those do not fit what is left of today; null while that is not allowed. */
        mobile: (List<BackupSource>) -> Pair<Int, Int>? = { null },
        /** Files whose copy was deleted from the backup on purpose: they do not wait. */
        removed: Map<String, BackupRemoved> = emptyMap(),
    ): BackupOverview {
        if (!config.hasDestination) return BackupOverview(configured = false)
        if (held) return BackupOverview(true, config.destName, lastRun = lastRun, heldByVault = true)
        val made = plan(LedgerFacts(records, skipped, removed), BackupSelection.sources(items, config.albums, insideFolder = config.folderOnThisPhone))
            ?: return BackupOverview(true, config.destName, lastRun = lastRun, notKnown = NotKnown.LIBRARY)
        val onMobile = mobile(made.pending)
        return BackupOverview(true, config.destName, made.pending.size, made.pendingBytes, lastRun, made.skipped, bigWaiting = big(made.pending), mobileNew = onMobile?.first ?: 0, mobileWaiting = onMobile?.second ?: 0, removed = made.removed)
    }

    /**
     * Blocking (a ledger query): call it off the main thread. [checkDrive]: also look in the drive's folders for each copy
     * the ledger knows, so a copy deleted there counts as not backed up (the backup page); the Utilities card counts by the
     * ledger alone, since it must not wake a drive. Null when the ledger cannot be read (a full phone, a damaged file).
     */
    fun read(context: Context, config: BackupConfig, items: List<MediaItem>, checkDrive: Boolean = false): BackupOverview? {
        if (!config.hasDestination) return BackupOverview(configured = false)
        // A bucket is counted by the ledger and by what its last check found missing (kept on the phone): listing it on every visit of the page would be a request per file.
        val repository = if (config.isCloud) CloudSession.phoneRepository(context) else null
        val lost = repository?.lostFiles()
        val notKnown = if (repository == null || lost != null) null else if (repository.formatUsable()) NotKnown.LOST_LIST else NotKnown.LIBRARY
        val plan = if (config.isCloud) lost?.let(::withoutLost) else if (checkDrive) config.treeUri?.let { onDrive(context, it) } else null
        // Only a bucket's backup runs in the background slices that leave large files out.
        val watch = if (config.isCloud) BackupWatch.store(context).flow.value else null
        val big: (List<BackupSource>) -> Int = { pending -> watch?.let { BigFiles.count(pending, it, System.currentTimeMillis()) } ?: 0 }
        // Counted only while new items may go on mobile data: which of the files that wait are new, and which of those fit what is left of today.
        val cloud = if (config.isCloud) com.markfoundry.gallery.backup.cloud.CloudStores.config(context).flow.value else null
        val mobile: (List<BackupSource>) -> Pair<Int, Int>? = { pending ->
            if (cloud == null || watch == null || !MobileData.wanted(config, cloud)) null
            else MobileData.take(pending, MobileData.addedOf(items), cloud.mobileConsentAtMs, MobileData.left(MobileData.limitOrDefault(cloud.mobileLimitBytes), watch, MobileData.dayOf(System.currentTimeMillis()))).let { it.fresh to it.waiting }
        }
        val read = readFrom(BackupStores.ledger(context), config, items, VaultImportHold.isOpen(context), plan, big, mobile)
            ?.copy(partial = MediaAccess.current(context) == Access.PARTIAL)
        return if (notKnown == null) read else read?.let { uncounted(it, notKnown) }
    }

    /** [o] without the counts of what waits: the ledger alone would take a lost copy for there. */
    fun uncounted(o: BackupOverview, why: NotKnown): BackupOverview = o.copy(pending = 0, pendingBytes = 0, bigWaiting = 0, mobileNew = 0, mobileWaiting = 0, notKnown = why)

    /** [read] with the pieces handed in. [plan]: one that looks at the destination too; null: the ledger alone. */
    fun readFrom(
        ledger: BackupLedger,
        config: BackupConfig,
        items: List<MediaItem>,
        held: Boolean,
        plan: BackupPlanOf? = null,
        big: (List<BackupSource>) -> Int = { 0 },
        mobile: (List<BackupSource>) -> Pair<Int, Int>? = { null },
    ): BackupOverview? {
        val id = BackupTargetIds.of(config) ?: return BackupOverview(configured = false)
        return try {
            val facts = LedgerFacts.of(ledger, id)
            val records = facts.records
            val lastRun = ledger.lastRun(id)
            val skipped = facts.skipped
            fun by(how: BackupPlanOf) = overview(config, items, records, lastRun, skipped, held, how, big, mobile, facts.removed)
            if (plan == null) {
                by(LEDGER_ALONE)
            } else {
                try {
                    by(plan)
                } catch (e: IOException) {
                    // The drive went away while it was looked at, is full, or could not answer: the ledger's own count is what there is.
                    by(LEDGER_ALONE)
                }
            }
        } catch (e: LedgerFull) {
            null
        } catch (e: SQLiteException) {
            null
        }
    }

    /** A copy in a bucket is "there" unless the bucket's last check found its object missing ([lost]: ids): such a file counts as not backed up while it is still on the phone. Null: nothing is known missing. */
    internal fun cloudPresence(lost: Set<String>): ((BackupRecord) -> Boolean)? =
        if (lost.isEmpty()) null else { record -> record.destPath.removePrefix("o/") !in lost }

    /** What waits by the ledger alone: no destination is looked at. */
    private val LEDGER_ALONE: BackupPlanOf = { facts, sources -> facts.planOnEngine(sources) }

    /** A copy in a bucket counts unless the bucket's last check found its object missing ([lost]: ids): such a file waits again while it is still on the phone. */
    internal fun withoutLost(lost: Set<String>): BackupPlanOf = { facts, sources -> facts.planOnEngine(sources, lost) }

    /** One look at the drive's folders, for one count. */
    private fun onDrive(context: Context, tree: String): BackupPlanOf? = try {
        val target = SafBackupTarget(context, Uri.parse(tree))
        val plan: BackupPlanOf = { facts, sources -> DriveBackup({ target }, AppLog).look().use { it.plan(sources, facts) } }
        plan
    } catch (e: RuntimeException) {
        null
    }

    /** The last backup alone, for Settings, where reading every record would be too much. Blocking. Null when the ledger cannot be read. */
    fun readLastRun(context: Context, config: BackupConfig): BackupRun? = lastRunFrom(BackupStores.ledger(context), config)

    fun lastRunFrom(ledger: BackupLedger, config: BackupConfig): BackupRun? {
        val id = BackupTargetIds.of(config) ?: return null
        return try {
            ledger.lastRun(id)
        } catch (e: LedgerFull) {
            null
        } catch (e: SQLiteException) {
            null
        }
    }

    /** The short line on the Utilities "Back up" tool card: a count leads, so the Dot form can show it as a number. */
    fun toolLine(o: BackupOverview, locale: Locale = Locale.getDefault()): String = when {
        !o.configured -> TOOL_NOT_SET_UP
        o.heldByVault -> "Waiting for the Vault"
        o.notKnown != null -> TOOL_NOT_KNOWN
        o.pending > 0 -> "${com.markfoundry.gallery.domain.SizeFormat.count(o.pending, locale)} to back up"
        // With only some photos visible "Up to date" would speak for photos it cannot see.
        o.partial -> TOOL_PARTIAL
        else -> "Up to date"
    }

    const val TOOL_NOT_SET_UP = "Not set up"
    const val TOOL_NOT_KNOWN = "Could not check"
    const val TOOL_RUNNING = "Backing up now"
    const val TOOL_PARTIAL = "Sees only some photos"

    /** The one line under Settings' "Backup" row. */
    fun settingsLine(configured: Boolean, run: BackupRun?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        if (!configured) NOT_SET_UP else BackupText.lastBackup(run, zone, locale)

    const val NOT_SET_UP = "Copy new photos to a drive, a folder or the cloud"
}

/** How a run's end reads on the backup page. */
data class BackupMessage(val tone: Tone, val title: String, val body: String) {
    enum class Tone { INFO, WARNING, ERROR }
}

object BackupMessages {
    const val VAULT_FIRST = "Finish adding to the Vault first"
    private const val TOO_BIG_BODY = "A drive formatted as FAT32 cannot hold a file over 4 GB. Format it as exFAT, or choose another drive for these."
    private const val TOO_BIG_BODY_CLOUD = "A file over about 604 GB is more than ${AppInfo.NAME} sends to the cloud: it sends a file in at most 9,000 parts of 64 MiB, a limit of the app's and not of your cloud. These stay on the phone."

    /** Shown while an import into the Vault is unfinished, and when a run ended because of it. */
    fun vaultHold() = BackupMessage(
        BackupMessage.Tone.WARNING, VAULT_FIRST,
        "Some photos you chose for the Vault are still in your library. Open the Vault and finish adding them, or leave them there, then back up again. " +
            "Until then nothing is copied, so no photo is backed up without its protection.",
    )

    /** A backup to a folder or drive that did not run, as the library that makes it cannot be used. */
    private fun driveUnusable() = BackupMessage(BackupMessage.Tone.ERROR, UNUSABLE_TITLE, "Nothing was copied. $UNUSABLE_BODY")

    const val UNUSABLE_TITLE = "Backup cannot be used right now"
    const val UNUSABLE_BODY = "Restart the app and try again."

    private fun tooBig(n: Int, cloud: Boolean) = if (n > 0) " " + (if (cloud) TOO_BIG_BODY_CLOUD else TOO_BIG_BODY) else ""

    /** What to tell the user about how [r] ended, or null when it went as hoped and skipped nothing. [dest] is the drive's name. */
    fun finish(r: BackupResult, dest: String, locale: Locale = Locale.getDefault(), cloud: Boolean = false): BackupMessage? {
        val m = finishWithLoss(r, dest, locale, cloud)
        val skipped = duplicates(r, locale)
        // Files left out because their copy was deleted from the cloud are said with a message that is shown anyway, never as a message of their
        // own: they are left out by every run, and a run that went as hoped stays quiet.
        val left = removed(r, locale).takeIf { m != null || skipped != null }
        val more = listOfNotNull(skipped, left).joinToString(" ").ifEmpty { return m }
        return m?.copy(body = m.body + " " + more) ?: BackupMessage(BackupMessage.Tone.INFO, "Backed up", more)
    }

    /** "2 files were not backed up because they were deleted from the cloud.", or null when none were (sealed-bucket/spec/CLOUD_DELETE.md section 5.4). */
    fun removed(r: BackupResult, locale: Locale = Locale.getDefault()): String? = when {
        r.removed <= 0 -> null
        r.removed == 1 -> "1 file was not backed up because it was deleted from the cloud."
        else -> "${BackupText.files(r.removed, locale)} were not backed up because they were deleted from the cloud."
    }

    /** "3 files were already in the bucket and were skipped (4.2 MB).", or null when none were (sealed-bucket/spec/DEDUP.md section 5). */
    fun duplicates(r: BackupResult, locale: Locale = Locale.getDefault()): String? = when {
        r.duplicates <= 0 -> null
        r.duplicates == 1 -> "1 file was already in the cloud and was skipped (${SizeFormat.bytes(r.duplicateBytes, locale)})."
        else -> "${BackupText.files(r.duplicates, locale)} were already in the cloud and were skipped (${SizeFormat.bytes(r.duplicateBytes, locale)})."
    }

    private fun finishWithLoss(r: BackupResult, dest: String, locale: Locale, cloud: Boolean): BackupMessage? {
        val base = finishWithoutLoss(r, dest, locale, cloud)
        if (r.lost <= 0 && r.damaged <= 0) return base
        // What the bucket's own list names and the bucket no longer holds is never left out of the words, whatever else the run did.
        val (title, body) = lossWords(r)
        return if (base == null) {
            BackupMessage(BackupMessage.Tone.WARNING, title, body)
        } else {
            BackupMessage(base.tone, base.title, base.body + " Also: $title. $body")
        }
    }

    /**
     * Two different things, each said only as far as it is true: files the bucket lacks (a file that is still on this phone is copied again by
     * the next backup; one that is not stays lost), and index parts that cannot be read (the files are still in the bucket; their list is rebuilt
     * from the files' own records, up to 500 per run, and the next run goes on until every file is back in it).
     */
    private fun lossWords(r: BackupResult): Pair<String, String> {
        val gone = if (r.lost > 0) "${r.lost} ${if (r.lost == 1) "file" else "files"} in the cloud ${if (r.lost == 1) "is" else "are"} missing or unreadable" else null
        val goneBody = "One that is still on this phone is copied again by the next backup, one that is not stays missing. Check your cloud in your provider's account: it may still hold older versions of what is missing."
        val list = if (r.damaged > 0) "The cloud backup's list of files is incomplete (${r.damaged} ${if (r.damaged == 1) "part of it" else "parts of it"} cannot be read)" else null
        val listBody = "The files themselves are not affected: ${AppInfo.NAME} puts what the list lacks back into it from the files' own records, up to 500 each time you back up, until every file is back in it. This note stays, because the missing part cannot be replaced."
        return when {
            gone != null && list != null -> gone to "$goneBody $list. $listBody"
            gone != null -> gone to goneBody
            else -> list!! to listBody
        }
    }

    private fun finishWithoutLoss(r: BackupResult, dest: String, locale: Locale, cloud: Boolean): BackupMessage? {
        val name = dest.ifBlank { "the drive" }
        fun files(n: Int) = BackupText.files(n, locale)
        fun were(n: Int) = if (n == 1) "was" else "were"
        return when (val end = r.end) {
            BackupEnd.Complete -> when {
                r.failed == 0 && r.skipped == 0 -> null
                r.failed == 0 -> BackupMessage(
                    BackupMessage.Tone.WARNING, "${if (r.skipped == 1) "1 file is" else "${files(r.skipped)} are"} too big for ${if (cloud) "the cloud" else "this drive"}",
                    "${if (cloud) TOO_BIG_BODY_CLOUD else TOO_BIG_BODY} Everything else was copied.",
                )
                r.failed == 1 -> BackupMessage(
                    BackupMessage.Tone.WARNING, "1 file could not be copied",
                    "It is still in the not-backed-up count. Back up again to try it once more." + tooBig(r.skipped, cloud),
                )
                else -> BackupMessage(
                    BackupMessage.Tone.WARNING, "${files(r.failed)} could not be copied",
                    "They are still in the not-backed-up count. Back up again to try them once more." + tooBig(r.skipped, cloud),
                )
            }
            is BackupEnd.Refused -> BackupMessage(
                BackupMessage.Tone.ERROR, "Not enough room on $name",
                "This backup needs ${com.markfoundry.gallery.domain.SizeFormat.bytes(end.needed, locale)} and the drive has " +
                    "${com.markfoundry.gallery.domain.SizeFormat.bytes(end.free, locale)} free. Choose fewer folders or free up space on the drive.",
            )
            BackupEnd.DriveFull -> BackupMessage(
                BackupMessage.Tone.ERROR, if (dest.isBlank()) "The drive is full" else "$name is full",
                if (r.copied > 0) {
                    "${files(r.copied)} ${were(r.copied)} copied before it filled up. Free up space on the drive and back up again to go on."
                } else {
                    "Free up space on the drive and back up again."
                },
            )
            BackupEnd.Unavailable -> BackupMessage(
                BackupMessage.Tone.ERROR, if (dest.isBlank()) "The drive was disconnected" else "$name was disconnected",
                if (r.copied > 0) {
                    "${files(r.copied)} ${were(r.copied)} copied before it stopped. Plug it back in and back up again to go on. Nothing was lost."
                } else {
                    "Plug it back in and try again."
                },
            )
            BackupEnd.NoAccess -> BackupMessage(
                BackupMessage.Tone.ERROR, "${AppInfo.NAME} can no longer write to ${if (dest.isBlank()) "the drive" else name}",
                "Android took the permission back. Choose the folder or drive again.",
            )
            BackupEnd.Held -> vaultHold()
            BackupEnd.PhoneFull -> BackupMessage(
                BackupMessage.Tone.ERROR, "Not enough room on this phone",
                "${AppInfo.NAME} needs a little room on this phone to keep its list of what is copied. " +
                    (if (r.copied > 0) "${files(r.copied)} ${were(r.copied)} copied before it ran out. " else "") +
                    "Free up some space and back up again to go on.",
            )
            BackupEnd.ReadOnly -> BackupMessage(
                BackupMessage.Tone.ERROR, if (dest.isBlank()) "The drive is write-protected" else "$name is write-protected",
                "Switch off the lock on the card or drive, then back up again. Or choose another folder or drive.",
            )
            BackupEnd.NoLibraryAccess -> BackupMessage(
                BackupMessage.Tone.ERROR, "${AppInfo.NAME} cannot read your photos and videos",
                "Allow Photos to see photos and videos in the phone's settings, then back up again.",
            )
            // The one ending a drive's run has of these: the library that makes the backup cannot be used.
            is BackupEnd.Cloud -> if (!cloud && end.why == CloudWhy.FORMAT_UNAVAILABLE) driveUnusable() else cloud(end.why, r, locale)
            BackupEnd.Stopped -> BackupMessage(
                BackupMessage.Tone.INFO, "Stopped",
                if (r.copied > 0) "${files(r.copied)} ${were(r.copied)} copied. Back up again to go on from there." else "Back up again whenever you like.",
            )
        }
    }

    /** The words for a cloud destination that cannot be used (or is full): what is wrong, and what to do. */
    fun cloud(why: com.markfoundry.sealedbucket.backup.cloud.CloudWhy, r: BackupResult, locale: Locale = Locale.getDefault()): BackupMessage {
        val before = if (r.copied > 0) "${BackupText.files(r.copied, locale)} ${if (r.copied == 1) "was" else "were"} copied before it stopped. " else ""
        return when (why) {
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.WRONG_KEY -> BackupMessage(
                BackupMessage.Tone.ERROR, "Your cloud refused the key",
                before + "Check the key ID and the application key, that the key may use this cloud, and that the endpoint and the phone's date and time are right. Then back up again.",
            )
            // Never "set up again": the key and the code are on the phone, and setting up or Stop using would only lose them.
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.FORMAT_UNAVAILABLE -> BackupMessage(
                BackupMessage.Tone.ERROR, com.markfoundry.gallery.ui.backup.CloudText.FORMAT_UNAVAILABLE_TITLE, com.markfoundry.gallery.ui.backup.CloudText.FORMAT_UNAVAILABLE_BODY,
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_SECRETS -> BackupMessage(
                BackupMessage.Tone.ERROR, "The saved key cannot be used",
                "${AppInfo.NAME} cannot use the key and the recovery code it saved on this phone for this cloud (a phone that was reset or restored loses them, and a setup that was cut short can leave an empty key), so nothing was sent. A key that does not open for a moment often opens again: try again, or restart the phone. If that does not help, use Stop using in Backup, then set up this cloud again with your key and the recovery code. If it says the backup's key is empty, delete what it uploaded (anyone who can read your cloud can read those files) or choose another, empty folder, and set up a new backup.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.BAD_FOLDER -> BackupMessage(
                BackupMessage.Tone.ERROR, "The folder name cannot be used",
                "The folder name saved for this cloud has a part that ${AppInfo.NAME} uses for its own files (o, t, x, k, s or repo.json), so nothing was sent. Set up this cloud again in Backup with another folder name.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.CLOCK -> BackupMessage(
                BackupMessage.Tone.ERROR, "The date and time do not fit: the phone's, or the server's certificate",
                before + "Your cloud refuses requests from a clock that is minutes out, and a secure connection fails when the dates of the server's certificate do not fit the phone's date and time. " +
                    "It is the phone's date and time or the server's certificate (out of date, or not valid yet). To tell which: the phone's is wrong if its clock shows the wrong time or date, so set the date and time to automatic and back up again. " +
                    "If the clock is right, open your cloud's address in the phone's browser: a warning there about the certificate is the server's, and only its owner can renew it.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.BAD_REPOSITORY -> BackupMessage(
                BackupMessage.Tone.ERROR, "This folder holds something else",
                "The key file in this folder is not one ${AppInfo.NAME} wrote (it is far too big), so nothing was read or changed. Use another folder in your cloud.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.UNVERIFIABLE_ETAG -> BackupMessage(
                BackupMessage.Tone.ERROR, "This cloud's answers cannot be checked",
                before + "${AppInfo.NAME} compares the fingerprint (the ETag) your cloud answers with what it sent. This cloud answered a different one every time for the same bytes, though the copy it holds is the right size, " +
                    "so a damaged copy could not be told from a good one and the backup stopped. The cause is this provider's fingerprint or something on the way that changes the data. " +
                    "Try another endpoint or another provider. The tries may have left copies of the file in the cloud, which your provider bills for: delete them with its own tools.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NEWER_FORMAT -> BackupMessage(
                BackupMessage.Tone.ERROR, "This backup was made by a newer ${AppInfo.NAME}",
                "Update ${AppInfo.NAME} to read or add to it. Nothing was changed in the cloud.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_BUCKET -> BackupMessage(
                BackupMessage.Tone.ERROR, "There is no storage with that bucket name",
                "Check the bucket name and the endpoint, and that the key is for this cloud. Then back up again.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION -> BackupMessage(
                BackupMessage.Tone.ERROR, "Could not reach the cloud",
                before + "Check the connection, then try again. A backup goes on from where it stopped.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NOT_ALLOWED -> BackupMessage(
                BackupMessage.Tone.ERROR, "Cloud backup is not allowed",
                "${AppInfo.NAME} sends nothing to the cloud until you allow it. Allow this cloud in Backup, then back up again.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.FULL -> BackupMessage(
                BackupMessage.Tone.ERROR, "Your cloud is full or over its limit",
                before + "Free up space, or raise the limit in your account with the provider. Then back up again to go on.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.WRONG_ENDPOINT -> BackupMessage(
                BackupMessage.Tone.ERROR, "The endpoint or the region looks wrong",
                "The address sent the request somewhere else, or did not accept it. Check the endpoint and the region in Backup.",
            )
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.WRONG_CODE -> BackupMessage(
                BackupMessage.Tone.ERROR, "This cloud holds a different backup",
                "It does not open with this phone's recovery code, or its marker is gone. Use another folder in your cloud, or set up again with the recovery code of the backup that is there.",
            )
        }
    }
}
