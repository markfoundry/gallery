package com.markfoundry.gallery.settings

/**
 * Turns the permissions Android says this app requested (the merged manifest, read at run time) into plain
 * words. Nothing is hard-coded as "absent": Internet is reported from the real list, and a permission this file
 * does not know is still listed by its raw name, so a new library cannot add one quietly.
 */
object PrivacyReport {
    const val INTERNET = "android.permission.INTERNET"

    enum class Kind { PHOTOS, SPECIAL, LIBRARY, NETWORK, UNKNOWN }

    data class Line(val permission: String, val title: String, val why: String, val kind: Kind, val requested: Boolean)

    private data class Known(val title: String, val why: String, val kind: Kind)

    private val known = mapOf(
        "android.permission.READ_MEDIA_IMAGES" to Known("Photos", "To show your pictures. Changes always go through Android.", Kind.PHOTOS),
        "android.permission.READ_MEDIA_VIDEO" to Known("Videos", "To show and play your videos.", Kind.PHOTOS),
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to Known(
            "Selected photos only", "Lets you share just some photos with the app instead of all of them (Android 14 and newer).", Kind.PHOTOS,
        ),
        "android.permission.READ_EXTERNAL_STORAGE" to Known(
            "Storage, Android 12 and older", "How older Android versions give access to photos. Not used on newer phones.", Kind.PHOTOS,
        ),
        "android.permission.ACCESS_MEDIA_LOCATION" to Known(
            "Photo locations", "To read where a photo was taken. Without it Android removes the GPS from photo details.", Kind.PHOTOS,
        ),
        "android.permission.MANAGE_MEDIA" to Known(
            "Media management", "Special access you switch on yourself: move to Trash and edit without a prompt for every photo.", Kind.SPECIAL,
        ),
        "android.permission.ACCESS_NETWORK_STATE" to Known(
            "Network status",
            "Added by the video player library. It can only tell whether the phone is online. Without the internet permission the app still cannot connect.",
            Kind.LIBRARY,
        ),
        "android.permission.WAKE_LOCK" to Known(
            "Keep awake", "Added by the video player library: stops the phone sleeping while a video plays.", Kind.LIBRARY,
        ),
    )

    private const val INTERNAL_SUFFIX = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"

    /** [requested] = PackageInfo.requestedPermissions. Internet first, then photos, special access, the rest. */
    fun lines(requested: List<String>): List<Line> {
        val internet = INTERNET in requested
        val head = Line(
            INTERNET, "Internet",
            if (internet) "Requested. This build can connect to the internet." else "Not requested. The app cannot go online, so nothing can leave this phone.",
            Kind.NETWORK, internet,
        )
        val rest = requested.distinct().filter { it != INTERNET }.map { p ->
            val k = known[p]
            when {
                k != null -> Line(p, k.title, k.why, k.kind, true)
                p.endsWith(INTERNAL_SUFFIX) -> Line(
                    p, "Internal messages", "Added by an Android library. Only this app can use it, to talk to itself; other apps cannot.",
                    Kind.LIBRARY, true,
                )
                else -> Line(p, p.substringAfterLast('.'), "Added by a library. Listed so nothing is hidden.", Kind.UNKNOWN, true)
            }
        }.sortedBy { it.kind.ordinal }
        return listOf(head) + rest
    }

    /** True when nothing on the list lets the app reach the network. */
    fun offline(requested: List<String>): Boolean = INTERNET !in requested
}
