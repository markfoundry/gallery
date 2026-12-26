package com.markfoundry.gallery.ui.onboarding

import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.SmartSetup
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.gallery.ui.models.ModelsText
import java.util.Locale

/**
 * Every word of the "One download for the smart features" step (design onboarding-v2), as plain values and functions of the
 * state, so a unit test can read them. The size and the sources are worked out from the catalogue, never typed in.
 */
object SmartSetupCopy {
    const val HEADLINE = "One download for the smart features"

    /** What the download gives, in the order of the three models' queue is not implied: this is the order a person reads. */
    val LINES = listOf("Search by what is in a photo", "Live Text from photos", "Lift a subject")

    const val HOW_WIFI = "On Wi-Fi, in the background. Keep using the app."
    const val HOW_ANY_NETWORK = "On Wi-Fi or mobile data, in the background. Keep using the app."
    const val SENT = "No photo or data is ever sent."

    const val DOWNLOAD_WIFI = "Download on Wi-Fi"
    const val DOWNLOAD = ModelsText.DOWNLOAD
    const val NOT_NOW = ModelsText.NOT_NOW
    const val DETAILS = "Details"
    const val CHANGE = "Change this any time in Settings > Privacy > Downloaded models."

    const val ON_MOBILE = "You are on mobile data. The download waits for Wi-Fi."
    const val LOW_BATTERY = "The battery is low. The download waits until the phone has some charge."

    /** The title of the read-only sheet behind "Details". */
    const val DETAILS_TITLE = "What the download holds"
    const val DETAILS_CLOSE = "Close"

    /** "About 175 MB": the catalogue's sizes added up. */
    fun size(models: List<CatalogModel> = ModelCatalog.all, locale: Locale = Locale.getDefault()): String = SmartSetup.sizeLine(models, locale)

    /**
     * Where the files come from: the hosts the catalogue fetches from, and that they pass the download on to servers of their
     * own (the Details sheet names them, per model). Never the hosts alone: that would read as the only servers contacted.
     */
    fun sources(models: List<CatalogModel> = ModelCatalog.all): String = "From ${SmartSetup.hostsText(models)}, and the download servers they hand the files to."

    /** [mobileAllowed]: "Download on mobile data" is on in Settings, so the download does not wait for Wi-Fi. */
    fun how(mobileAllowed: Boolean): String = if (mobileAllowed) HOW_ANY_NETWORK else HOW_WIFI

    fun downloadLabel(mobileAllowed: Boolean): String = if (mobileAllowed) DOWNLOAD else DOWNLOAD_WIFI

    /** One TalkBack item: the size and how it goes, "About 175 MB. On Wi-Fi, in the background. Keep using the app." */
    fun sizeAndHow(mobileAllowed: Boolean, models: List<CatalogModel> = ModelCatalog.all, locale: Locale = Locale.getDefault()): String =
        "${size(models, locale)}. ${how(mobileAllowed)}"

    /**
     * What the download will wait for, said before the tap: mobile data (unless the person allowed it for downloads) and a low
     * battery. Nothing when it can start at once. The button never changes: the helper only tells the truth about the wait.
     */
    fun helpers(connection: Connection, batteryLow: Boolean, mobileAllowed: Boolean): List<String> = buildList {
        if (connection == Connection.MOBILE && !mobileAllowed) add(ON_MOBILE)
        if (batteryLow) add(LOW_BATTERY)
    }
}
