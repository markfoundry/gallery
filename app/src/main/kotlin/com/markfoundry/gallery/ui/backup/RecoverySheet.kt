package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * What a new phone needs to open the backup, apart from the bucket's key: the recovery code and where the backup is (endpoint, region, bucket, folder). It is built
 * from the code and the destination's settings only, so no key can get into it. One value serves the file and the print, so they cannot differ.
 * It is made when the user asks to save or print, handed to the system's picker or print service and not kept: the app writes it nowhere else.
 */
internal class RecoverySheet private constructor(
    val title: String,
    val code: String,
    val place: List<Pair<String, String>>,
    val madeOn: String,
    val notes: List<String>,
) {
    /** The sheet as plain text, for the file. */
    fun text(): String = buildString {
        appendLine(title)
        appendLine()
        appendLine(RecoveryText.SHEET_CODE_LABEL)
        appendLine(code)
        appendLine()
        appendLine(RecoveryText.SHEET_PLACE_LABEL)
        for ((name, value) in place) appendLine("$name: $value")
        appendLine()
        appendLine("${RecoveryText.SHEET_MADE_ON} $madeOn")
        for (note in notes) {
            appendLine()
            appendLine(note)
        }
    }

    companion object {
        fun of(code: CloudCode, config: CloudConfig, made: LocalDate, locale: Locale = Locale.getDefault()): RecoverySheet = RecoverySheet(
            title = RecoveryText.SHEET_TITLE,
            code = code.text,
            place = CloudText.detailLines(config),
            madeOn = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(made),
            notes = listOf(RecoveryText.SHEET_HOW_TO, RecoveryText.SHEET_NO_KEY, RecoveryText.SHEET_PRIVATE),
        )
    }
}
