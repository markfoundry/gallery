package com.markfoundry.gallery.settings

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
    enum class Kind { INTERNET, PHOTOS, LOCATION, MEDIA_MANAGEMENT, BIOMETRIC, NOTIFICATIONS, BACKGROUND, LIBRARY, OTHER }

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
        put(P + "ACCESS_MEDIA_LOCATION", Known(Kind.LOCATION, "Photo locations", "To show where a photo was taken and to group trips; places stay in a local index on this phone"))
        put(P + "MANAGE_MEDIA", Known(Kind.MEDIA_MANAGEMENT, "Media management", "To move and delete without a prompt each time"))
        for (p in listOf("USE_BIOMETRIC", "USE_FINGERPRINT")) put(P + p, Known(Kind.BIOMETRIC, "Fingerprint or face", "To open the Vault"))
        put(P + "POST_NOTIFICATIONS", Known(Kind.NOTIFICATIONS, "Notifications", "Only for a scan you start"))
        // People "Scan now": a foreground service with a notification, and the wake lock WorkManager holds while it runs.
        for (p in listOf("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "FOREGROUND_SERVICE_SPECIAL_USE", "WAKE_LOCK")) {
            put(P + p, Known(Kind.BACKGROUND, "Work in the background", "To finish a scan you start, with a notification"))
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
        Kind.INTERNET, Kind.LOCATION, Kind.BIOMETRIC, Kind.NOTIFICATIONS -> if (row.permissions.any { it in facts.granted }) "Allowed" else "Off"
        Kind.BACKGROUND, Kind.LIBRARY, Kind.OTHER -> null
    }

    /**
     * Things the design lists that this version does not ask for. Shown as plain text, never as permissions, so the
     * page cannot claim what the manifest does not have. Each disappears when its permission is requested.
     */
    fun notYet(requested: List<String>): List<String> = buildList {
        if (P + "POST_NOTIFICATIONS" !in requested) add("Notifications: added when People's Scan now ships, only for a scan you start.")
        if (requested.none { it.startsWith(P + "FOREGROUND_SERVICE") }) add("Work in the background: added with Scan now, to finish a scan you start.")
    }
}
