package com.markfoundry.gallery.settings

import com.markfoundry.gallery.data.TagsSql

/**
 * Turns the permissions Android says this app requested (the merged manifest, read at run time from
 * `PackageInfo.requestedPermissions`) into the rows of the Privacy page (design 5.44). Nothing is hard-coded as
 * present or absent: a row exists only for what was requested, the internet permission is reported from the real
 * list, and a permission this file does not know is still listed by its raw name under Other, so a library cannot
 * add one quietly.
 */
object PrivacyReport {
    const val INTERNET = "android.permission.INTERNET"
    private const val P = "android.permission."

    /** What a row is about. Its state on the page comes from [state]. */
    enum class Kind { INTERNET, PHOTOS, AUDIO, LOCATION, MEDIA_MANAGEMENT, BIOMETRIC, NOTIFICATIONS, BACKGROUND, LIBRARY, OTHER }

    /** One row: [permissions] are the requested ones it stands for. */
    data class Row(val kind: Kind, val title: String, val why: String, val permissions: List<String>) {
        /** Rows under "Other": added by libraries or unknown to this file. */
        val other: Boolean get() = kind == Kind.LIBRARY || kind == Kind.OTHER
    }

    private class Known(val kind: Kind, val title: String, val why: String)

    private val photos = setOf(
        P + "READ_MEDIA_IMAGES", P + "READ_MEDIA_VIDEO", P + "READ_MEDIA_VISUAL_USER_SELECTED", P + "READ_EXTERNAL_STORAGE",
    )

    private val known: Map<String, Known> = buildMap {
        for (p in photos) put(p, Known(Kind.PHOTOS, "Photos and videos", "To show your library"))
        put(P + "READ_MEDIA_AUDIO", Known(Kind.AUDIO, "Music and audio", "Only for Library > Audio, asked for when you open it"))
        put(P + "ACCESS_MEDIA_LOCATION", Known(Kind.LOCATION, "Photo locations", "To show where a photo was taken and to group trips; places stay in a local index on this phone"))
        put(P + "MANAGE_MEDIA", Known(Kind.MEDIA_MANAGEMENT, "Media management", "To move and delete without a prompt each time"))
        for (p in listOf("USE_BIOMETRIC", "USE_FINGERPRINT")) put(P + p, Known(Kind.BIOMETRIC, "Fingerprint or face", "To open the Vault"))
        put(P + "POST_NOTIFICATIONS", Known(Kind.NOTIFICATIONS, "Notifications", "Only for a scan or backup you start"))
        // People "Scan now" and "Back up now": a foreground service with a notification, and the wake lock WorkManager holds while it runs.
        for (p in listOf("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "FOREGROUND_SERVICE_SPECIAL_USE", "WAKE_LOCK")) {
            put(P + p, Known(Kind.BACKGROUND, "Work in the background", "To finish a scan or backup you start, with a notification"))
        }
        put(P + "ACCESS_NETWORK_STATE", Known(Kind.LIBRARY, "Network status", "Added by a library. Tells only whether the phone is online; without the internet permission the app still cannot connect"))
        put(P + "RECEIVE_BOOT_COMPLETED", Known(Kind.LIBRARY, "Run at start-up", "Added by a library to restart scheduled work after a reboot"))
    }

    private const val INTERNAL_SUFFIX = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"

    /** True when nothing on the list lets the app reach the network. */
    fun offline(requested: List<String>): Boolean = INTERNET !in requested

    /**
     * The permission rows in page order: Internet (only if it is ever requested), then the app's own permissions,
     * then Other. Permissions that mean the same thing to a person (images, videos, selected photos) share one row.
     */
    fun rows(requested: List<String>): List<Row> {
        val byRow = LinkedHashMap<Pair<Kind, String>, MutableList<String>>()
        val whys = HashMap<Pair<Kind, String>, String>()
        for (p in requested.distinct()) {
            val k = when {
                p == INTERNET -> Known(Kind.INTERNET, "Internet", "Requested. This build can connect to the internet")
                p in known -> known.getValue(p)
                p.endsWith(INTERNAL_SUFFIX) -> Known(
                    Kind.LIBRARY, "Internal messages", "Added by an Android library so the app can talk to itself. Other apps cannot use it",
                )
                else -> Known(Kind.OTHER, p.substringAfterLast('.'), "Added by a library. Listed so nothing is hidden")
            }
            val id = k.kind to k.title
            byRow.getOrPut(id) { mutableListOf() } += p
            whys[id] = k.why
        }
        return byRow.map { (id, perms) -> Row(id.first, id.second, whys.getValue(id), perms) }.sortedBy { it.kind.ordinal }
    }

    /** What is true right now, for the state label of a row. */
    data class Facts(
        /** "FULL", "PARTIAL" or "NONE": how much of the library the app can see. */
        val photoAccess: String,
        val granted: Set<String>,
        /** Null where Android has no media management (before 12). */
        val canManageMedia: Boolean?,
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
        // Before Android 13 the storage permission is what lets the app list audio.
        Kind.AUDIO -> if (row.permissions.any { it in facts.granted } || P + "READ_EXTERNAL_STORAGE" in facts.granted) "Allowed" else "Off"
        Kind.INTERNET, Kind.LOCATION, Kind.BIOMETRIC, Kind.NOTIFICATIONS -> if (row.permissions.any { it in facts.granted }) "Allowed" else "Off"
        Kind.BACKGROUND, Kind.LIBRARY, Kind.OTHER -> null
    }

    /** The app's own storage folders: `filesDir`, `noBackupFilesDir`, the SQLite `databases` folder and `cacheDir`. */
    enum class Folder { FILES, NO_BACKUP, DATABASES, CACHE }

    /** The rows of "On this phone only" (design 5.44). */
    enum class StoreGroup { PEOPLE, VAULT, INDEXES, CHOICES, TEMPORARY, SMART_SEARCH }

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
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "androidx.work.workdb", "Android's list of background work, for a scan or backup you start"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "settings.json", "Settings"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "album_prefs.json", "Pinned, hidden and sorted albums"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "virtual_albums.json", "Albums you make and the photos in them"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "date_overrides.json", "Dates you set with \"In Photos only\" (those files are not changed)"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "recent_searches.json", "Recent searches"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "search_prefs.json", "Notes you closed in Search"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "memories.json", "Memories you hid and their covers"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "onboarding.json", "Whether photo access was refused before"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "share", "Copies made to share without location, or a cut-out PNG; the next such share removes any over a day old"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "motion", "Motion Photo clips while they play, only the latest few"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "edit-save-*", "An edit while it is saved, as a copy or over the original"),
        // Owner request 12-25: "Replace original", "Write to the file" and "Remove location" (OriginalBackups).
        Stored(
            StoreGroup.TEMPORARY, Folder.NO_BACKUP, "originals",
            "Exact copies of originals you replaced or wrote a date or location change into, so Undo can put them back. " +
                "Each is deleted after an hour, at the next start, or once a date change has checked out",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "date-write-*", "A photo while a new date is written into it and checked"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "location-*", "A photo while its location is removed and checked"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "copy-*", "A photo or clip while it is copied into a folder"),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "rotate-*", "A photo while its rotation is checked"),
        // Smart search (owner request 12-25): files the user added, and what was made from them on this phone.
        Stored(StoreGroup.SMART_SEARCH, Folder.NO_BACKUP, "smartsearch/models", "The Smart search model files you added (about 150 MB), checked against their fingerprints"),
        Stored(StoreGroup.SMART_SEARCH, Folder.NO_BACKUP, "smartsearch/index.bin", "512 numbers for each photo that describe what is in it, made on this phone"),
        Stored(StoreGroup.SMART_SEARCH, Folder.NO_BACKUP, "smartsearch/state.json", "Whether Smart search indexing is paused"),
        // heicconv: Cleanup "Save space: JPG to HEIC".
        Stored(
            StoreGroup.TEMPORARY, Folder.NO_BACKUP, "heic-convert",
            "The last JPG to HEIC run (which photos, and how far each got) so Undo all and a restart after a crash work, " +
                "and whether this phone can make HEIC",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.CACHE, "heic-convert", "A photo while its HEIC is made and checked, deleted once it is in your library"),
        // Tags (12-25): your own work, kept in the app only and never written into the photos.
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "tag-labels.bin", "Numbers for about 60 everyday words (beach, food, receipt...), made on this phone from the Smart search model, to suggest tags"),
        Stored(StoreGroup.CHOICES, Folder.DATABASES, "tags.db", "Tags, star ratings and colour labels you set on photos (the photo files are not changed)"),
        // Stats and Private blur (statsblur): additive, at the end.
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "stats-index.db", "Camera make, model and lens read from each photo, for Stats"),
        Stored(StoreGroup.INDEXES, Folder.NO_BACKUP, "stats-cache.json", "The last Stats numbers: counts by year and day, folders, formats and cameras"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "private_folders.json", "Folders whose thumbnails are blurred"),
        // Drives and Back up photos (usbbackup): the folders you pointed the app at, and what it copied there.
        Stored(StoreGroup.CHOICES, Folder.FILES, "drives.json", "Drives and folders you added to browse or back up to"),
        Stored(StoreGroup.CHOICES, Folder.FILES, "backup.json", "Where Back up photos puts copies, which folders it takes and how it arranges them"),
        Stored(
            StoreGroup.INDEXES, Folder.NO_BACKUP, "backup-ledger.db",
            "Which photos and videos were copied to your backup folder, and when: names, sizes and where they went. The copies themselves are in the folder you chose",
        ),
        Stored(StoreGroup.TEMPORARY, Folder.NO_BACKUP, "drive-copy-request.json", "The names of the photos and videos a Copy to phone is copying, until it is done"),
    )

    /**
     * The files kept next to [path] that belong to it, counted in its size (review 1225b, P2 13): a JSON store's
     * temp file while it is written and a damaged copy moved aside (`DurableJson`), a database's journal and logs.
     */
    fun companions(path: String): List<String> = when {
        path.endsWith(".json") -> listOf(".tmp", ".bak")
        // The tags database is moved aside (as .bak, then .bak2, .bak3, with its journal files) if it is ever found damaged, never deleted.
        path == "tags.db" -> TagsSql.companionSuffixes
        path.endsWith(".db") || path.endsWith(".workdb") -> listOf("-journal", "-wal", "-shm")
        // The Smart search index is rewritten through a temporary file when it is compacted.
        path == "smartsearch/index.bin" || path == "tag-labels.bin" -> listOf(".tmp")
        else -> emptyList()
    }

    /** What a group's row adds about those files, or null. */
    fun groupNote(group: StoreGroup): String? =
        if (stored.any { it.group == group && it.path.endsWith(".json") }) {
            "Each file may also have a .tmp copy while it is saved, and a .bak copy if it was ever found damaged"
        } else {
            null
        }
}
