package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.PrivateFolders

/**
 * A place the Map is opened on from a photo's details (route `map/at/{lat}/{lon}`). Floats, as the places the map draws
 * are, so the dot that holds the photo is the one at this place.
 */
data class MapFocus(val lat: Float, val lon: Float) {
    /** The route's two path segments. [Float.toString] never uses the phone's decimal comma, so [parse] reads it back. */
    fun path(): String = "map/at/$lat/$lon"

    companion object {
        /** The place [lat], [lon], or null when it is not a point on Earth (a photo can carry any number in its file). */
        fun of(lat: Double, lon: Double): MapFocus? =
            if (lat.isFinite() && lon.isFinite() && lat in -MAX_LAT..MAX_LAT && lon in -MAX_LON..MAX_LON) MapFocus(lat.toFloat(), lon.toFloat()) else null

        /** What a route's two arguments say, or null for anything that is not a place (a link or a restored state is not trusted). */
        fun parse(lat: String?, lon: String?): MapFocus? = of(lat?.toDoubleOrNull() ?: return null, lon?.toDoubleOrNull() ?: return null)

        /**
         * Whether the Map may be opened on [item]'s place at [lat], [lon], and if not what to say instead. The Map leaves
         * hidden albums and blurred folders off (a place is a picture of the photo, docs/PRIVATE-BLUR.md) and has no photo
         * of the Trash, so the details row does not hand those over either: the same [MapHub.hiddenFor] decides both.
         * A video goes to its place with no dot of its own (the map does not read places of videos).
         */
        fun offer(item: MediaItem, lat: Double, lon: Double, hidden: Set<String>, folders: PrivateFolders): Offer {
            val at = of(lat, lon)
            return when {
                at == null -> Offer.Refused(NOT_A_PLACE)
                item.expiresSec > 0 -> Offer.Refused(IN_TRASH)
                Albums.keyOf(item) in MapHub.hiddenFor(hidden, folders) -> Offer.Refused(LEFT_OFF)
                else -> Offer.Open(at)
            }
        }

        const val IN_TRASH = "Photos in Trash are not on the map"
        const val LEFT_OFF = "Hidden and blurred albums are left off the map"
        const val NOT_A_PLACE = "This place cannot be shown on the map"

        private const val MAX_LAT = 90.0
        private const val MAX_LON = 180.0
    }

    /** The answer of [offer]: go to the place, or say [say] and stay. */
    sealed interface Offer {
        data class Open(val at: MapFocus) : Offer
        data class Refused(val say: String) : Offer
    }
}
