package com.markfoundry.gallery.ui.viewer

/**
 * Which new taps of the viewer a page gets. A photo in Trash keeps what it had: it opens nothing and edits nothing from
 * Details, so a tap that looks like it should do something never changes a photo that is waiting to be deleted.
 */
internal object DetailsGates {
    /** U02: the title opens Details when the page offers it, the photo is not in Trash and Details is not already open. */
    fun titleOpensDetails(offersDetails: Boolean, inTrash: Boolean, sheetOpen: Boolean): Boolean = offersDetails && !inTrash && !sheetOpen

    /** U01: the date and time lines open "Change date and time" (Edit's dialog) for a photo that is not in Trash. */
    fun dateEditable(inTrash: Boolean): Boolean = !inTrash

    /** U07: a person chip opens that person's page for a photo that is not in Trash. */
    fun personPageOpens(inTrash: Boolean): Boolean = !inTrash
}
