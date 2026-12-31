package com.markfoundry.gallery.ui.privacy

/** What the viewer can do with the page it is on. */
enum class PageAction {
    EDIT, CUT_OUT, DETAILS, PRINT, SET_AS, SHARE, OPEN_WITH, MOTION_CHIP, MOTION_COPY,
    FAVORITE, TRASH, MOVE_TO_VAULT, ADD_TO_ALBUM, COPY_OR_MOVE, ROTATE, CONVERT, COMPRESS, BACK_UP,
}

/**
 * One policy for a viewer page that is still covered (`ViewerVeil`, docs/PRIVATE-BLUR.md): the page shows the blurred
 * tile and nothing of the real file, so it offers nothing that would draw the photo (the editor, Cut out, the details
 * with the name, folder, place, people and tags, Print, Set as, the Motion Photo chip and its saved copies) or hand it to
 * another app that draws it (the share sheet and Open with show a preview). What only changes the file or its place stays.
 */
object CoveredPage {
    /**
     * Offered on a covered page: none of them draws the photo or makes it sharp somewhere else. Copy and Move to folder
     * and Rotate are not here: a move takes the photo out of the blurred folder, a copy puts a sharp one in another, and
     * a rotate of a PNG or WebP writes a sharp copy next to it or in Pictures, all without the Vault's lock. Back up is
     * not here either: a covered page is shown first, then backed up (to a drive the copy is a sharp one).
     */
    val KEPT = setOf(PageAction.FAVORITE, PageAction.TRASH, PageAction.MOVE_TO_VAULT, PageAction.ADD_TO_ALBUM)

    fun offers(action: PageAction, covered: Boolean): Boolean = !covered || action in KEPT
}
