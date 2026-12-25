package com.markfoundry.gallery.actions

/** What the snackbar and the dialog say about a rotate, in plain words (owner request 12-25). */
object RotateText {
    fun rotatedInPlace(format: String): String = if (format == "JPEG") "Rotated" else "Rotated, still $format, same size"

    fun copySaved(format: String): String = if (format == "JPEG") "Saved a rotated copy" else "Saved a rotated copy as $format"

    fun failed(): String = "Could not rotate. The file could not be changed."

    /** A write broke half way and the old bytes could not be put back: the owner must look at the photo. */
    fun notRestored(): String = "Could not rotate, and the photo may be half turned. Open it and check it."

    /** The dialog that offers a JPEG copy, only ever shown when nothing that keeps the format worked. */
    class Offer(val title: String, val body: String, val confirm: String, val dismiss: String)

    fun offer(format: String, why: String): Offer {
        val loss = if (format == "PNG") " and transparent areas turn white" else ""
        return Offer(
            title = "Rotate as a JPEG copy?",
            body = "$why A JPEG copy keeps the picture but is a different format$loss. The original stays as it is.",
            confirm = "Save as JPEG copy",
            dismiss = "Cancel",
        )
    }
}
