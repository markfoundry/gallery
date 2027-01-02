package com.markfoundry.gallery.settings

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.TagsSql
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelConsent
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSiteStore

/**
 * Turns the permissions Android says this app requested (the merged manifest, read at run time from
 * `PackageInfo.requestedPermissions`) into the rows of the Privacy page (design 5.44). Nothing is hard-coded as
 * present or absent: a row exists only for what was requested, the internet permission is reported from the real
 * list (it is there only so model files can be downloaded after the user's consent, docs/models.md), and a permission
 * this file does not know is still listed by its raw name under Other, so a library cannot add one quietly.
 */
object PrivacyReport {
    const val INTERNET = "android.permission.INTERNET"
    private const val P = "android.permission."

    /** What a row is about. Its state on the page comes from [state]. */
    enum class Kind { INTERNET, PHOTOS, LOCATION, MEDIA_MANAGEMENT, BIOMETRIC, NOTIFICATIONS, BACKGROUND, LIBRARY, OTHER }

    /**
     * One row: [permissions] are the requested ones it stands for. [why] is the whole reason; a row whose reason runs long also has a
     * [brief] of one sentence, and the page then shows the brief with the whole reason behind "Details", so nothing is left out.
     */
    data class Row(val kind: Kind, val title: String, val why: String, val permissions: List<String>, val brief: String? = null) {
        /** The line under the title on the page. */
        val line: String get() = brief ?: why


        /** Rows under "Other": added by libraries or unknown to this file. */
        val other: Boolean get() = kind == Kind.LIBRARY || kind == Kind.OTHER
    }

    private class Known(val kind: Kind, val title: String, val why: String, val brief: String? = null)

    private val photos = setOf(
        P + "READ_MEDIA_IMAGES", P + "READ_MEDIA_VIDEO", P + "READ_MEDIA_VISUAL_USER_SELECTED", P + "READ_EXTERNAL_STORAGE",
    )

    private val known: Map<String, Known> = buildMap {
        for (p in photos) put(p, Known(Kind.PHOTOS, "Photos and videos", "To show your library"))
        put(P + "ACCESS_MEDIA_LOCATION", Known(Kind.LOCATION, "Photo locations", "To show where a photo was taken and to group trips; places stay in a local index on this phone"))
        put(P + "MANAGE_MEDIA", Known(Kind.MEDIA_MANAGEMENT, "Media management", "To move and delete without a prompt each time"))
        for (p in listOf("USE_BIOMETRIC", "USE_FINGERPRINT")) put(P + p, Known(Kind.BIOMETRIC, "Fingerprint or face", "To open the Vault"))
        put(P + "POST_NOTIFICATIONS", Known(Kind.NOTIFICATIONS, "Notifications", "To show the progress of a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download", brief = NOTIFICATIONS_BRIEF))
        // The ten foreground uses (docs/play/PERMISSIONS.md section 5): the three Scan now, a conversion in Cleanup, Convert or Compress of a selection, a model
        // download, a backup, Copy to phone, the Free up space check and a restore from the cloud backup. A foreground service with a notification, and the wake lock WorkManager holds while it runs.
        for (p in listOf("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "FOREGROUND_SERVICE_MEDIA_PROCESSING", "FOREGROUND_SERVICE_SPECIAL_USE", "RUN_USER_INITIATED_JOBS", "WAKE_LOCK")) {
            put(P + p, Known(Kind.BACKGROUND, "Work in the background", "To keep a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download going after you leave the app, with a notification while it runs in the foreground", brief = BACKGROUND_BRIEF))
        }
        // Model downloads (owner decision 12-25): the connection, and WorkManager's wait for Wi-Fi. One row, one reason.
        for (p in listOf("INTERNET", "ACCESS_NETWORK_STATE")) put(P + p, Known(Kind.INTERNET, "Internet", INTERNET_WHY, brief = INTERNET_BRIEF))
        put(P + "RECEIVE_BOOT_COMPLETED", Known(Kind.LIBRARY, "Run at start-up", "Added by a library to restart scheduled work after a reboot"))
    }

    private const val INTERNET_WHY = "For model downloads you allow, which wait for Wi-Fi unless you allow mobile data, and for a cloud backup you set up and allow, encrypted on this phone first: a backup waits for an unmetered network, or uses mobile data for new items only after you allow it, and reading it back (the cloud library, a restore) uses mobile data only after you allow it, " +
        "and for the share links you make, through that cloud and, only if you set one up and allow it, a share service of your own"

    /** One sentence each for the rows whose whole reason is a list: the page shows these, and the whole reason behind "Details". */
    const val INTERNET_BRIEF = "For model downloads, your cloud backup and its share links, only when you allow them"
    const val NOTIFICATIONS_BRIEF = "To show the progress of long work, such as a scan, a backup or a download"
    const val BACKGROUND_BRIEF = "To keep long work going after you leave the app, with a notification"

    private const val INTERNAL_SUFFIX = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"

    /** True when INTERNET is not among [requested]: such a build can reach the network in no way at all. */
    fun offline(requested: List<String>): Boolean = INTERNET !in requested

    /** The statement card on the Privacy page, from the installed app's real permission list. [connects]: it can reach the network. */
    data class Statement(val title: String, val body: String, val connects: Boolean, val shareLinks: String? = null) {
        /** The one line the card shows. With a connection the whole statement ([body], [shareLinks]) is behind "Details"; without one the body is the line. */
        val promise: String get() = if (connects) PROMISE else body
    }

    /** The card's one line. Each thing it names is said in full in [HONEST_SENTENCE] and [SHARE_PARAGRAPH], one tap away. */
    const val PROMISE = "Connects only for what you allow: model downloads, your own cloud backup and share links."

    /** What a backup request does carry, said next to the promise that nothing identifies the user (sealed-bucket/spec/FORMAT.md section 9): the pages that make the promise say it too. */
    const val KEY_ID_CLAUSE = " A backup request carries the key ID of your cloud's key, in its signature, because your provider needs it to check the request; the application key itself is never sent."

    /** The folder name is part of the address of each request, so the provider sees it and the app does not encrypt it: said in the same statement, as the pages say it. */
    const val FOLDER_CLAUSE = " The folder name you give the backup is part of the address of each request: your provider sees it and the network on the way does not (the connection is encrypted), but ${AppInfo.NAME} does not encrypt it, so keep anything private out of it."

    /**
     * What a share link adds to the promise (sealed-bucket/spec/WEB_SHARING.md section 7), said next to it as the key ID is: the file it puts in the bucket, where the
     * link itself goes, and what a share service of the user's own is sent.
     */
    const val SHARE_CLAUSE = " Each share link you make puts one more file in that cloud, encrypted on this phone, and goes only where you copy or send it. Only if you also set up " +
        "a share service of your own and allow it, ${AppInfo.NAME} sends that service the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo; " +
        "each request carries your owner token, so the service knows it is you."

    const val HONEST_SENTENCE = "${AppInfo.NAME} can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to cloud storage of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone.$KEY_ID_CLAUSE$FOLDER_CLAUSE$SHARE_CLAUSE"

    /**
     * The one honest paragraph on share links (sealed-bucket/spec/WEB_SHARING.md sections 3, 7 and 8), on the Privacy page under the statement and, in the same words,
     * in PRIVACY.md, the README, the privacy policy and the site: what a link gives and to whom, what the provider and the share service learn, and that a
     * link made without the service cannot be cancelled early.
     */
    const val SHARE_PARAGRAPH = "A share link you make in the Cloud library gives whoever has it, and any service that carries it (mail, chat, a keyboard that syncs its clipboard), " +
        "the original files it holds, with their names and dates and, if a photo or a video holds one, the place it was taken: they can keep them and send the link on. " +
        "Opening a link shows your cloud's address, name and folder, and your provider sees which shared files are read, when, and from which internet address. " +
        "Your share service, if you set one up, learns each link's id, the ids of its items and when it ends, and, when a link is opened, which of its items are fetched, when, " +
        "and the internet addresses of the people who open it; never a file name, a decryption key or a photo. It holds a read-only key of your cloud that can read every " +
        "encrypted file under the backup's folder but decrypt none of them, and opening a link made with it shows that key's ID. A link made without the service shows your " +
        "backup key's ID instead (never the application key) and cannot be cancelled early: it works until its end, at most 7 days. Cancelling a link cannot take back a file " +
        "someone already saved."

    /**
     * What a model download itself sends (the owner's words of 25 Dec 2026), and then every connection the app makes, in the words of About's Network
     * row (AboutText): the "Allow all model downloads?" dialog must not say downloads are the only ones while a cloud backup can connect too.
     */
    const val DOWNLOAD_SENTENCE = "A model download never sends your photos, data or any identifier. The only connections ${AppInfo.NAME} makes are a model download you allowed and, " +
        "only if you set them up and allow them, a cloud backup to storage of your own and a share service of your own."

    fun statement(requested: List<String>): Statement =
        if (offline(requested)) {
            Statement("No internet permission", "This build cannot connect to anything. Model files can only be added from a folder.", connects = false)
        } else {
            Statement("Internet for model downloads and your own cloud backup", HONEST_SENTENCE, connects = true, shareLinks = SHARE_PARAGRAPH)
        }

    /** The line under Privacy on the Settings home: what the consent says right now. */
    fun summary(requested: List<String>, consent: ModelConsent): String = when {
        offline(requested) -> "No internet permission"
        consent.allowAll -> "Model downloads on"
        allowedModels(consent) == 0 -> "Model downloads off"
        allowedModels(consent) == 1 -> "Model downloads allowed for 1 model"
        else -> "Model downloads allowed for ${allowedModels(consent)} models"
    }

    /** How many models of the catalogue the user allowed one by one (grants for files the catalogue no longer has count for nothing). */
    fun allowedModels(consent: ModelConsent): Int = ModelCatalog.all.count { it.consentKey in consent.models }

    /**
     * The permission rows in page order: Internet first, then the app's own permissions, then Other. Permissions that mean the same thing to a person (images, videos, selected photos) share one row.
     */
    fun rows(requested: List<String>): List<Row> {
        val byRow = LinkedHashMap<Pair<Kind, String>, MutableList<String>>()
        val whys = HashMap<Pair<Kind, String>, Known>()
        for (p in requested.distinct()) {
            val k = when {
                p in known -> known.getValue(p)
                p.endsWith(INTERNAL_SUFFIX) -> Known(
                    Kind.LIBRARY, "Internal messages", "Added by an Android library so the app can talk to itself. Other apps cannot use it",
                )
                else -> Known(Kind.OTHER, p.substringAfterLast('.'), "Added by a library. Listed so nothing is hidden")
            }
            val id = k.kind to k.title
            byRow.getOrPut(id) { mutableListOf() } += p
            whys[id] = k
        }
        return byRow.map { (id, perms) -> Row(id.first, id.second, whys.getValue(id).why, perms, whys.getValue(id).brief) }.sortedBy { it.kind.ordinal }
    }

    /** What is true right now, for the state label of a row. */
    data class Facts(
        /** "FULL", "PARTIAL" or "NONE": how much of the library the app can see. */
        val photoAccess: String,
        val granted: Set<String>,
        /** Null where Android has no media management (before 12). */
        val canManageMedia: Boolean?,
        /** What the user allowed for model downloads, for the Internet row. */
        val downloads: ModelConsent = ModelConsent(),
    )

    /** "Allowed", "Selected photos", "On", "Off", or null for rows without a state of their own. */
    fun state(row: Row, facts: Facts): String? = when (row.kind) {
        Kind.PHOTOS -> when (facts.photoAccess) {
            "FULL" -> "Allowed"
            "PARTIAL" -> "Selected photos"
            else -> "Off"
        }
        Kind.MEDIA_MANAGEMENT -> when (facts.canManageMedia) {
            null -> "Needs Android 12"
            true -> "On"
            false -> "Off"
        }
        // The permission is always granted when it is requested; what the user can change is the consent for downloads.
        Kind.INTERNET -> if (row.permissions.any { it in facts.granted }) downloadsState(facts.downloads) else "Off"
        Kind.LOCATION, Kind.BIOMETRIC, Kind.NOTIFICATIONS -> if (row.permissions.any { it in facts.granted }) "Allowed" else "Off"
        Kind.BACKGROUND, Kind.LIBRARY, Kind.OTHER -> null
    }

    private fun downloadsState(consent: ModelConsent): String = when {
        consent.allowAll -> "Downloads on"
        allowedModels(consent) == 0 -> "Downloads off"
        allowedModels(consent) == 1 -> "1 model allowed"
        else -> "${allowedModels(consent)} models allowed"
    }

    /**
     * The app's own storage folders: `filesDir`, `noBackupFilesDir`, the SQLite `databases` folder, `cacheDir` and
     * [SHARED_PREFS] (`shared_prefs`, where `getSharedPreferences` keeps its `.xml` files), and
     * [EXTERNAL_FILES], the app's own folder on shared storage (`Android/data/<package>/files`), where only the log file is.
     */
    enum class Folder { FILES, NO_BACKUP, DATABASES, CACHE, SHARED_PREFS, EXTERNAL_FILES }

    /** The rows of "On this phone only" (design 5.44). */
    enum class StoreGroup { PEOPLE, VAULT, INDEXES, CHOICES, TEMPORARY, SMART_SEARCH, MODELS, LIVE_TEXT, LOG }

    /** One file or folder the app keeps: [path] under [folder] (a trailing `*` is a name made at run time). */
    data class Stored(val group: StoreGroup, val folder: Folder, val path: String, val what: String)

    /**
     * Everything the app writes in its own storage, none of it backed up by Android (the backup rules exclude every
     * domain). `StoredDataTest` reads the source for every file the app makes and fails when one is not here.
     */
    val stored: List<Stored> = listOf(
        Stored(StoreGroup.PEOPLE, Folder.NO_BACKUP, "people", "Face vectors and names (encrypted), face boxes, and the People switch"),
        Stored(StoreGroup.VAULT, Folder.NO_BACKUP, "vault", "Encrypted photos and videos, their encrypted list and the locked keys"),
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "library-index.db", "A copy of Android's photo list for a fast start: names, folders, sizes, dates"),
        Stored(StoreGroup.INDEXES, Folder.DATABASES, "cleanup_index.db", "Fingerprints of photos, to find duplicates, similar shots and blur"),
        Stored(StoreGroup.INDEXES, Folder.FILES, "places/locations.bin", "Where photos were taken, read from the photos, for Trips"),
        // WorkManager keeps its database in no_backup/ from Android 6 on (this app needs 11).
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "androidx.work.workdb", "Android's list of background work: scans, conversions and compresses, backups, restores from a cloud backup, Free up space checks, copies from a drive and model downloads"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "settings.json", "Settings, and whether the first-run steps (the question about the smart features, the tour) were shown"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "album_prefs.json", "Pinned, hidden and sorted albums"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "virtual_albums.json", "Albums you make and the photos in them"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "date_overrides.json", "Dates you set with \"In ${AppInfo.NAME} only\" (those files are not changed)"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "recent_searches.json", "Recent searches"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "search_prefs.json", "Notes you closed in Search"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "memories.json", "Memories you hid and their covers"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "onboarding.json", "Whether photo access was refused before"),
        Stored(StoreGroup.CHOICES, Folder.SHARED_PREFS, "grid_hints.xml", "Two one-time hints: whether the scroller's tip was shown, and whether you said no to Lift subject. Nothing about a photo"),
        Stored(StoreGroup.INDEXES, Folder.FILES, "profileInstalled", "A note from Android's profile installer that this app's start-up profile was installed, so it starts faster. Nothing about a photo"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "share", "Copies made to share without location, or a cut-out PNG, or the log file, or what Send from the cloud backup got ready, decrypted; any over a day old is removed the next time you open the app, and Clear log removes the log's"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "motion", "Motion Photo clips while they play, only the latest few"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "edit-save-*", "An edit while it is saved, as a copy or over the original"),
        // Owner request 12-25: "Replace original", "Write to the file" and "Remove location" (OriginalBackups).
        Stored(
            StoreGroup.TEMPORARY, Folder.NO_BACKUP, "originals",
            "Exact copies of originals you replaced or wrote a date or location change into, so Undo can put them back. " +
                "While a change is being written, a copy of the new version is kept beside the original too, and goes with the change. " +
                "Each is deleted an hour after the edit was written, at the next start if the app was closed, or once a date change has checked out. " +
                "One that could not be settled (the photo cannot be read, location access is off, or a copy could not be saved) stays until it can, " +
                "or for 30 days when the photo cannot be read, after a copy of it is saved. " +
                "After an unfinished change a copy of the photo as it was can be saved next to it, with its location",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "date-write-*", "A photo while a new date is written into it and checked"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "location-*", "A photo while its location is removed and checked"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "copy-*", "A photo or clip while it is copied into a folder"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "rotate-*", "A photo while its rotation is checked"),
        // Efficiency (owner request 12-25): a scan that paused for a warm phone or low memory remembers how long it waits.
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "perf/scan-state.json", "Why a scan is paused (a warm phone, low memory, battery) and how long it waits before it looks again; gone once the scan runs"),
        Stored(
            StoreGroup.TEMPORARY, Folder.NO_BACKUP, "rotate-journal",
            "A note of the few bytes a Rotate is about to change in a photo, so a rotate the app was stopped in can be put right; " +
                "deleted when the turn is done or put back, and after a month at the latest",
        ),
        // Smart search (owner request 12-25): files the user added, and what was made from them on this phone.
        Stored(
            StoreGroup.SMART_SEARCH, Folder.NO_BACKUP, "smartsearch/models",
            "The Smart search model files you downloaded or added (about 150 MB), checked against their fingerprints; a download that is not finished is kept here until it is",
        ),
        Stored(StoreGroup.SMART_SEARCH, Folder.NO_BACKUP, "smartsearch/index.bin", "512 numbers for each photo that describe what is in it, made on this phone"),
        Stored(StoreGroup.SMART_SEARCH, Folder.NO_BACKUP, "smartsearch/state.json", "Whether Smart search indexing is paused"),
        // heicconv: Cleanup "Save space: JPG to HEIC".
        Stored(
            StoreGroup.TEMPORARY, Folder.NO_BACKUP, "heic-convert",
            "The last JPG to HEIC run (which photos, and how far each got) so Undo all and a restart after a crash work, " +
                "and whether this phone can make HEIC",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "heic-convert", "A photo while its HEIC is made and checked, deleted once it is in your library"),
        // heicsingle: "Convert to HEIC..." and "Compress..." on one photo or a selection.
        Stored(
            StoreGroup.TEMPORARY, Folder.NO_BACKUP, "heic-convert/single.jsonl",
            "The one-photo or selection conversion that is running (which photos, and how far each got), so a restart after a crash puts it right; deleted when it ends",
        ),
        Stored(
            StoreGroup.TEMPORARY, Folder.CACHE, "heic-convert/single-preview",
            "The test HEIC the Convert sheet makes to show its true size, deleted when the sheet closes or the conversion uses it",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "heic-convert/single", "A photo while its HEIC or its smaller copy is made and checked, deleted once it is in your library"),
        // Tags (12-25): your own work, kept in the app only and never written into the photos.
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "tag-labels.bin", "Numbers for about 60 everyday words (beach, food, receipt...), made on this phone from the Smart search model, to suggest tags"),
        Stored(StoreGroup.CHOICES, Folder.DATABASES, "tags.db", "Tags, star ratings and colour labels you set on photos (the photo files are not changed)"),
        // Stats and Private blur (statsblur): additive, at the end.
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "stats-index.db", "Camera make, model and lens read from each photo, for Stats"),
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "stats-cache.json", "The last Stats numbers: counts by year and day, folders, formats and cameras"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "private_folders.json", "Folders whose thumbnails are blurred"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "cloud-hidden.json", "The photos in your cloud that you removed from Photos, by their ids in the cloud. No name and no picture. Emptied when you stop using that cloud"),
        // Drives and Back up photos (usbbackup): the folders you pointed the app at, and what it copied there.
        Stored(StoreGroup.CHOICES, Folder.FILES, "drives.json", "Drives and folders you added to browse or back up to"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "backup.json", "Where Back up photos puts copies, which folders it takes and how it arranges them"),
        // Cloud backup (27 Dec 2026, docs/CLOUD_BACKUP.md): the choices, and in no_backup the sealed key, the sealed index journal and the bookkeeping.
        Stored(StoreGroup.CHOICES, Folder.FILES, "cloud.json", "Where the cloud backup goes (endpoint, region, bucket name, folder), which cloud you allowed, the charging rule, whether it backs up automatically, how much room the cloud library's saved copies may take and whether you checked your copy of the recovery code. No key and no code"),
        Stored(StoreGroup.TEMPORARY, Folder.FILES, "backup-watch.json", "What the backup remembers so it does not repeat itself: when it last told you of each kind of pause or failure, when it last started by itself, when you last stopped it, when Android last cut it short, since when files wait and when one was last copied, how often it failed in a row, and for large files that could not finish in the background their numbers in the library, how often each was cut and the size it learnt from them. Times, counts and numbers only"),
        Stored(StoreGroup.VAULT, Folder.NO_BACKUP, "cloud-secrets.bin", "The cloud backup's key ID, application key, recovery code and the master key that opens the backed-up files, sealed with a key that never leaves this phone's secure hardware"),
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "cloud-index.journal", "Entries of files just sent to the cloud backup that are not in its encrypted list yet, each one encrypted"),
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "cloud-state.json", "The cloud backup's bookkeeping: unfinished uploads, when its list was last checked against the cloud, files found missing, the next list number. Nothing secret"),
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "cloud-library", "The cloud backup's list as last read from the cloud, each part still encrypted as it came, so the cloud library opens without reading it all again. With it, still encrypted too, the short records of files the cloud holds that its list does not name yet. Gone with Clear saved copies and Stop using"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "cloud-thumbs", "Thumbnails seen in the cloud library and the previews of photos you moved to your cloud, still encrypted as they came from the cloud, at most 256 MB, the ones not seen for longest going first and those of the last week's photos last (a note beside them says which those are and when they were taken). Gone with Clear saved copies and Stop using"),
        // Saved copies (docs/CLOUD_BACKUP.md 13.9): what was opened, kept as the bucket's own encrypted bytes, so it opens again with no download.
        Stored(
            StoreGroup.TEMPORARY, Folder.CACHE, "cloud-media",
            "Copies of the photos and videos you open from the cloud library, still encrypted as they came from the cloud (never decrypted on the phone's storage), so they open again without downloading, offline too: " +
                "each goes by the next time you open the app once 24 hours have passed since you last opened it (7 days for photos and videos taken in the last week), at most the size you choose (2 GB unless you change it) in all and never so much that the phone has less than 1 GB free. " +
                "A note beside them says when each was taken and last opened. Gone with Clear saved copies and Stop using",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "cloud-open", "A photo too big to open in memory, open from the cloud backup now, decrypted; deleted when it is closed, at the next start and with Stop using"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "cloud-send", "A photo or video while Send from the cloud backup gets it ready, decrypted; deleted when it is ready, on Cancel, on a failure and at the next start"),
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "cloud-restore.json", "A restore from the cloud backup, from the tap until its card is cleared (it stays after the restore ends, for that card and Try again): which backed-up files (by their encrypted id, never a name), how far each is, and the hidden file each one is written into. While it runs its steps are kept beside it in a .log file, which holds the same and no more. Gone with Clear and Stop using"),
        // Delete from cloud (DeleteNotes): the app's own notes beside the package's queue. Object ids, sizes, counts and times only.
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "cloud-delete-notes.json", "What this phone notes of the deletes you asked for in the cloud library: the size of each item, whether it is a video, when it was taken, whether it was private and a mark that tells its folder again, not its name (by its id in the cloud, never a name), what the last delete did, as counts, why it did not finish, when the cloud was last checked for items to erase, and which deleted items were erased or left alone. Nothing in it can delete anything. Gone with Stop using"),
        // Delete from cloud, the package's own two files of each place (RepoFiles.removalQueue, RepoFiles.removalRecords): `cloud-removals-<place>.json`,
        // sealed, and `cloud-removed-<place>.json`, plain. StoredDataTest reads the package's file names for these two rows.
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "cloud-removals-*", "The deletes, erases and put backs you asked for in the cloud library that have not been sent to your cloud yet, encrypted with a key of the cloud backup: which items (by their id in the cloud, never a name), what was asked for each and when. One file for each cloud you use. It stays on this phone. Gone once the requests are done, and with Stop using"),
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "cloud-removed-*", "What this phone remembers of erasing the items you deleted in your cloud, not encrypted: which items (by their id in the cloud, never a name) it erased, left alone or put back, with the times of their deletion, and, once a run found that your cloud's key cannot erase files, the key ID of that key (never the application key). One file for each cloud you use. It stays on this phone. Gone with Stop using"),
        // Share links (sealed-bucket/spec/WEB_SHARING.md section 7): the links this phone made and the share site, both of the destination, both gone with Stop using.
        Stored(
            StoreGroup.VAULT, Folder.NO_BACKUP, "cloud-shares.json",
            "The share links you made from the cloud library, encrypted with the cloud backup's master key: each whole link (so Copy gives back the same link), " +
                "when it was made and ends, how many photos and videos it holds and whether it was cancelled, never a file name. Gone with Stop using, which does not end the links",
        ),
        Stored(
            StoreGroup.VAULT, Folder.NO_BACKUP, "share-site.bin",
            "The address of your share site, the host you allowed for your share service and its owner token, sealed with a key that never leaves this phone's secure hardware. Gone with Stop using",
        ),
        Stored(
            StoreGroup.INDEXES, Folder.NO_BACKUP, "backup-ledger.db",
            "Which photos and videos were copied to your backup folder, and when: names, sizes and where they went. The copies themselves are in the folder you chose",
        ),
        // Free up space: what was checked, moved to Trash and freed, and where its only copy is. Never cleared with the backup's list.
        Stored(
            StoreGroup.INDEXES, Folder.NO_BACKUP, "freeup",
            "Free up space: which photos and videos were checked against their copy, moved to Trash or freed, and where their copy is (with the drive's name): names, folders, sizes, dates and fingerprints, no photos; and when the app last moved something else to Trash (one time)",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "drive-copy-request.json", "The names of the photos and videos a Copy to phone is copying, until it is done"),
        Stored(
            StoreGroup.TEMPORARY, Folder.NO_BACKUP, "backup-selected.log",
            "The photos and videos you chose with Back up on a selection: names, folders, sizes, dates and Android's ids, the backup destination they were for and where each copy is. " +
                "Kept after they are backed up until eight newer selections have finished and the list is next written again, or until Remove from list, Stop using or another destination. No photos",
        ),
        // Model downloads (owner decision 12-25): the other models, and which downloads you allowed.
        Stored(
            StoreGroup.MODELS, Folder.NO_BACKUP, "models",
            "Model files you downloaded: Live Text (about 16 MB) and Cut out subject (4.6 MB), checked against their fingerprints; a download that is not finished is kept here until it is",
        ),
        Stored(StoreGroup.MODELS, Folder.NO_BACKUP, "model-consent.json", "Which model downloads you allowed (by model and file list, so a model whose files change asks again), and whether they may use mobile data"),
        // Live Text (12-25): the words found in photos, made on this phone with the two downloaded model files.
        Stored(
            StoreGroup.LIVE_TEXT, Folder.NO_BACKUP, "livetext",
            "The words Live Text found in your photos, as plain text, for each photo's id and when it last changed, and whether indexing is paused",
        ),
        // The log file (12-29): what the app did, as counts, ids and reasons. In the app's own folder on shared storage so a computer can read it over USB.
        Stored(
            StoreGroup.LOG, Folder.EXTERNAL_FILES, "logs",
            "The log file: what ${AppInfo.NAME} did, a line each, as counts, ids and reasons, never a file, folder or place name; a release build never writes an error's message, a debug build can. Two files, the last 2 MB in all. " +
                "A computer can read them over USB or adb; other apps cannot",
        ),
        Stored(StoreGroup.LOG, Folder.FILES, "logs", "The log file, kept here instead when the app's own folder on shared storage is not available"),
    )

    /**
     * The files kept next to [path] that belong to it, counted in its size (review 1225b, P2 13): a JSON store's
     * temp file while it is written and a damaged copy moved aside (`DurableJson`), a database's journal and logs.
     */
    fun companions(path: String): List<String> = when {
        // The list of links and the share site are sealed whole and put in place through a temporary file; neither is ever moved aside.
        path == ShareList.FILE || path == ShareSiteStore.FILE -> listOf(".tmp")
        // A going restore adds its steps to a log beside the queue instead of writing the queue again (docs/CLOUD_BACKUP.md 13.19).
        path == "cloud-restore.json" -> listOf(".tmp", ".bak", ".log")
        path.endsWith(".json") -> listOf(".tmp", ".bak")
        // A preferences file is copied to .bak while it is rewritten, and the copy goes once the write is done.
        path.endsWith(".xml") -> listOf(".bak")
        // The tags database is moved aside (as .bak, then .bak2, .bak3, with its journal files) if it is ever found damaged, never deleted.
        path == "tags.db" -> TagsSql.companionSuffixes
        path.endsWith(".db") || path.endsWith(".workdb") -> listOf("-journal", "-wal", "-shm")
        // The Smart search index is rewritten through a temporary file when it is compacted.
        path == "smartsearch/index.bin" || path == "tag-labels.bin" -> listOf(".tmp")
        else -> emptyList()
    }

    /** What a group's row adds about those files, or null. */
    fun groupNote(group: StoreGroup): String? =
        if (stored.any { it.group == group && ".bak" in companions(it.path) }) {
            "Each file may also have a .tmp copy while it is saved, and a .bak copy if it was ever found damaged"
        } else {
            null
        }
}
