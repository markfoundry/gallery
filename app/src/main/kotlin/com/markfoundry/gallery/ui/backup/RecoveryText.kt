package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.sealedbucket.backup.cloud.engine.CodeVerdict
import com.markfoundry.sealedbucket.backup.cloud.engine.KeptCode

/**
 * The words of the recovery-code safety: the reminder card on Back up photos, the check that the user holds a copy, and the recovery sheet that can be saved as a
 * file or printed. Pure, so the wording is tested. None of it holds the code: the code is put into the sheet by [RecoverySheet], not into a word of this file.
 */
object RecoveryText {
    // The reminder card on Back up photos, until the copy was checked.
    const val CARD_BODY = "Check that you wrote the recovery code down. It is the only way to open this backup on a new phone, and ${AppInfo.NAME} cannot get it back for you. " +
        "Use Show the recovery code below if you need to see it again."
    const val CARD_ACTION = "I wrote it down"
    const val CARD_CONFIRMED = "Thank you. The recovery code was checked."

    // The check: it asks for the screen lock first, then for the last 4 characters or all of the code.
    const val CHECK_PROMPT_TEXT = "Confirm it is you to check the recovery code."
    const val CHECK_TITLE = "Check your copy of the code"
    const val CHECK_BODY = "Type the last 4 characters of the recovery code from the copy you wrote down. Typing all of the code works too."
    const val CHECK_FIELD = "Last 4 characters or all of the code"
    const val CHECK_ACTION = "Check"
    const val CHECK_WRONG = "That is not the recovery code. Look at your copy again."
    const val CHECK_NO_CODE = "The recovery code saved on this phone cannot be read, so it cannot be checked here. Keep the copy you wrote down safe. Setting the backup up again with the whole code checks it, once this phone can keep a key again."
    const val CHECK_UNREADABLE = "The recovery code saved on this phone could not be opened just now, so it was not checked. Try again, or restart the phone. Keep the copy you wrote down safe. If it stays like this and you have the whole code written down, use Stop using, then set the backup up again with it."

    /** What the check says under the box, or null when the code was right. */
    fun problem(verdict: CodeVerdict): String? = when (verdict) {
        CodeVerdict.RIGHT -> null
        CodeVerdict.WRONG -> CHECK_WRONG
        CodeVerdict.NO_CODE -> CHECK_NO_CODE
        CodeVerdict.UNREADABLE -> CHECK_UNREADABLE
        CodeVerdict.UNAVAILABLE -> CloudText.FORMAT_UNAVAILABLE_TITLE + ". " + CloudText.FORMAT_UNAVAILABLE_BODY
    }

    // Showing the code again, when there is none to show.
    const val CODE_OPENING = "Opening the saved code."
    const val CODE_GONE = "The code is not on this phone any more. Use the copy you wrote down."
    const val CODE_UNREADABLE = "The saved code could not be opened just now. Try again, or restart the phone. Use the copy you wrote down. If it stays like this and you have the whole code written down, use Stop using, then set the backup up again with it."

    /** What the dialog says in place of the code; [kept] null while it is read. */
    fun noCode(kept: KeptCode?): String = when (kept) {
        null -> CODE_OPENING
        is KeptCode.Ok, KeptCode.NoCode -> CODE_GONE
        KeptCode.Unreadable -> CODE_UNREADABLE
        KeptCode.Unavailable -> CloudText.FORMAT_UNAVAILABLE_TITLE + ". " + CloudText.FORMAT_UNAVAILABLE_BODY
    }

    // Saving and printing the recovery sheet.
    const val SAVE_AS_FILE = "Save as a file"
    const val PRINT = "Print"
    const val SHEET_SAVED = "Saved the recovery sheet."
    const val SHEET_NOT_SAVED = "Could not save the file. Try another place."
    const val PRINT_FAILED = "Could not open the print screen on this phone."
    const val SHEET_NOTE = "The sheet holds the code and where the backup is, never your cloud's key. It goes only where you choose, and ${AppInfo.NAME} never sends it anywhere. " +
        "Anyone who has the sheet and a key for your cloud can open the backup, and a cloud drive keeps a copy on someone else's computer."
    const val PRINT_NOTE = "Android shows the sheet in its own print screen, which ${AppInfo.NAME} cannot keep out of screenshots."

    // The sheet itself.
    const val SHEET_TITLE = "Recovery sheet for the cloud backup in ${AppInfo.NAME}"
    const val SHEET_CODE_LABEL = "Recovery code"
    const val SHEET_PLACE_LABEL = "Where the backup is"
    const val SHEET_MADE_ON = "Made on"
    const val SHEET_HOW_TO = "To open this backup on a new phone, install ${AppInfo.NAME} and choose Back up to the cloud. Type the details above and a key for your cloud from your provider. " +
        "When the app finds the backup, it asks for the recovery code."
    const val SHEET_NO_KEY = "This sheet does not hold the key for your cloud. Keep that key where you keep your provider's login."
    const val SHEET_PRIVATE = "Keep this sheet private. Anyone who has it and a key for your cloud can open the backup. A cloud drive keeps a copy on someone else's computer."

    /** The name offered by the file picker and by the print job: it says nothing a bystander could use. */
    const val SHEET_FILE_NAME = "${AppInfo.SLUG}-backup-sheet.txt"
    const val PRINT_JOB_NAME = "${AppInfo.SLUG}-backup-sheet"
}
