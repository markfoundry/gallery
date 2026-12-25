package com.markfoundry.gallery.actions

import com.markfoundry.gallery.edit.SaveNote

/** What the snackbar and the dialog say about a rotate, in plain words (owner request 12-25). */
object RotateText {
    fun rotatedInPlace(format: String): String = if (format == "JPEG") "Rotated" else "Rotated, still $format, same size"

    /** [locationReadable] false: the app may not read the photo's location, so a copy has none (the editor says the same, SaveNote). */
    fun copySaved(format: String, locationReadable: Boolean = true): String {
        val line = if (format == "JPEG") "Saved a rotated copy" else "Saved a rotated copy as $format"
        return if (locationReadable) line else "$line. ${SaveNote.LOCATION_NOT_READABLE.text}"
    }

    fun failed(): String = "Could not rotate. The file could not be changed."

    /** A tap on Rotate while another rotate (of any photo) is still working. */
    fun stillRotating(): String = "Still rotating the last photo"

    /** A write broke half way and the old bytes could not be put back: the owner must look at the photo. */
    fun notRestored(): String = "Could not rotate, and the photo may be half turned. Open it and check it."

    /** Which copy a yes to an [Offer] makes. */
    enum class OfferKind { JPEG_COPY, HEIC_COPY }

    /** A dialog that asks before a copy that is not a plain turn of the file is made. Cancel leaves everything as it was. */
    class Offer(val kind: OfferKind, val title: String, val body: String, val confirm: String, val dismiss: String)

    /** The JPEG copy, only ever shown when nothing that keeps the format worked. */
    fun offer(format: String, why: String): Offer {
        val loss = if (format == "PNG") " and transparent areas turn white" else ""
        return Offer(
            kind = OfferKind.JPEG_COPY,
            title = "Rotate as a JPEG copy?",
            body = "$why A JPEG copy keeps the picture but is a different format$loss. The original stays as it is.",
            confirm = "Save as JPEG copy",
            dismiss = "Cancel",
        )
    }

    /**
     * A HEIC the lossless turn refused (a layout it cannot turn whole): the only way left is to decode and encode it
     * again. It says what that costs before anything is made; [canReadLocation] false adds that the location will not carry.
     */
    fun heicOffer(canReadLocation: Boolean): Offer {
        val location = if (canReadLocation) "" else " Its location is lost too, because Photos may not read it."
        return Offer(
            kind = OfferKind.HEIC_COPY,
            title = "Rotate as a new HEIC copy?",
            body = "Photos can't turn this HEIC by its rotation flag, because of how the file is built. " +
                "It can save a rotated copy that is encoded again, at about the same size, but the copy loses what the encoder " +
                "does not carry: an HDR gain map or tone map, depth and other extra images, the embedded thumbnail, colours beyond 8-bit sRGB, " +
                "and other metadata such as XMP and maker notes.$location " +
                "The copy is a new photo: favourites, tags and albums stay on the original. The original stays as it is.",
            confirm = "Save as HEIC copy",
            dismiss = "Cancel",
        )
    }
}
