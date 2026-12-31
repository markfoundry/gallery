package com.markfoundry.gallery.ui.models

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.FailureKind
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.WorkFailure
import com.markfoundry.gallery.settings.PrivacyReport
import java.text.NumberFormat
import java.util.Locale

/** Which button a failed download offers: Download (the permission is gone, so the sheet comes first), Try again, or none. */
enum class FailureButton { DOWNLOAD, TRY_AGAIN, NONE }

/**
 * Every word of the model download screens, as plain functions of the state, so the copy is unit tested and cannot say more
 * (or less) than the code does: the consent sheet (what is fetched, from where, what is sent, what is checked), the state
 * of a model, the failures, and the Settings rows. Sizes are decimal ("155 MB", as Android's own storage screens).
 */
object ModelsText {
    const val DOWNLOAD = "Download"
    const val NOT_NOW = "Not now"
    const val CANCEL = "Cancel"
    const val RETRY = "Try again"
    const val DOWNLOAD_NOW_ON_MOBILE = "Download now on mobile data"

    const val SENT = "What is sent: plain GET requests, at least one for each file (more when the source passes the download on to another " +
        "server, or when a download resumes: it then sends back the ETag or date the server gave for that file). No account, no cookies, " +
        "no identifier of you or your phone, and nothing about your photos. The server can see your phone's IP address, as any website can."

    /** The one line of [SENT] the sheet shows; [SENT] itself, with the technical words, is behind [TECHNICAL]. */
    const val SENT_BRIEF = "Nothing about you, your phone or your photos is sent. The server can see your phone's IP address, as any website can."
    const val TECHNICAL = "Technical details"

    const val CHECKED = "What is checked: ${AppInfo.NAME} keeps a file only if its size and SHA-256 fingerprint are exactly the ones listed here. " +
        "Any other file is deleted and nothing is installed."

    const val OFF_WITHDRAWS = "This is one switch for every model. Turning it off also withdraws the permissions you gave on earlier prompts, so each model asks again."

    const val DELETE_ALL_TITLE = "Delete all downloaded models?"

    const val ALLOW_TITLE = "Allow all model downloads?"
    const val ALLOW_CONFIRM = "Allow"
    const val ASK_AGAIN = "Ask first again"
    const val DELETE = "Delete"
    const val DELETE_ALL = "Delete all models"

    fun sheetTitle(model: CatalogModel) = "Download the ${model.title}?"

    /** "vision_model_quantized.onnx: 89,117,001 bytes, SHA-256 583fd1110a51", one per file. */
    fun fileLines(model: CatalogModel, locale: Locale): List<String> {
        val nf = NumberFormat.getIntegerInstance(locale)
        return model.files.map { "${it.name}: ${nf.format(it.bytes)} bytes, SHA-256 ${it.sha256Prefix}" }
    }

    /** "155 MB in 5 files (155,008,975 bytes)". */
    fun totalLine(model: CatalogModel, locale: Locale): String {
        val n = model.files.size
        return "${SizeFormat.bytes(model.totalBytes, locale)} in $n ${if (n == 1) "file" else "files"} (${NumberFormat.getIntegerInstance(locale).format(model.totalBytes)} bytes)"
    }

    /** "Source: huggingface.co. It may pass the download to a server of *.hf.co or *.huggingface.co." */
    fun sourceLine(model: CatalogModel): String {
        val from = "Source: ${model.hosts.joinToString(", ")}."
        return if (model.cdnHosts.isEmpty()) from else "$from It may pass the download to a server of ${model.cdnHosts.joinToString(" or ")}."
    }

    fun licenceLine(model: CatalogModel) = "Licence: ${model.licenceName}."

    fun networkLine(mobileData: Boolean): String =
        if (mobileData) {
            "It uses Wi-Fi or mobile data (never while roaming), and waits while the battery is low."
        } else {
            "It waits for Wi-Fi and for the battery not to be low. You can use mobile data for this file from its row afterwards."
        }

    /** The words on the model's primary button: "Resume" when part of it is already here, else its size as a person says it. */
    fun downloadLabel(model: CatalogModel, partialBytes: Long): String =
        if (partialBytes > 0) "Resume" else downloadLabelRounded(model)

    /** "Download (about 150 MB)". */
    fun downloadLabelRounded(model: CatalogModel): String = "Download (${aboutSize(model)})"

    /** The model's size as a person says it, the one string every row and button uses for a model that is not here: "about 150 MB". */
    fun aboutSize(model: CatalogModel): String = "about ${roundedMb(model.totalBytes)} MB"

    private fun roundedMb(bytes: Long): Long {
        val mb = bytes / 1_000_000.0
        return if (mb >= 100) (mb / 10).toLong() * 10 else Math.round(mb)
    }

    fun percent(done: Long, total: Long): Int = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 100)

    /** A spoken progress line that changes every 10 percent, so TalkBack is not flooded. */
    fun spoken(ui: ModelUi.Downloading): String = "Downloading ${percent(ui.done, ui.total) / 10 * 10} percent"

    /** The line under a model: where it stands. [bytesOnDisk]: what it holds on disk (for Ready), [partialBytes]: an unfinished download. */
    fun stateLine(ui: ModelUi, model: CatalogModel, bytesOnDisk: Long, locale: Locale, partialBytes: Long = 0): String = when (ui) {
        ModelUi.Ready -> "Downloaded. ${SizeFormat.bytes(if (bytesOnDisk > 0) bytesOnDisk else model.totalBytes, locale)} on this phone"
        is ModelUi.Missing -> when {
            ui.have > 0 -> "${ui.have} of ${ui.of} files are here. Download gets the rest"
            partialBytes > 0 -> "Not downloaded. ${aboutSize(model).replaceFirstChar { it.uppercase() }}. ${SizeFormat.bytes(partialBytes, locale)} of it is already here"
            else -> "Not downloaded. ${aboutSize(model).replaceFirstChar { it.uppercase() }}"
        }
        is ModelUi.Corrupt -> "A file is damaged (${ui.names.joinToString(", ")}). Delete the model and download it again"
        is ModelUi.Waiting -> if (ui.onMobile) "Waiting for a connection" else "Waiting for Wi-Fi"
        is ModelUi.Retrying -> "The connection dropped. Trying again soon"
        is ModelUi.Downloading -> "Downloading ${percent(ui.done, ui.total)}%: ${SizeFormat.bytes(ui.done, locale)} of ${SizeFormat.bytes(ui.total, locale)}"
        is ModelUi.Failed -> failureLine(ui.failure, model, locale)
    }

    fun failureLine(f: WorkFailure, model: CatalogModel, locale: Locale): String = when (f.kind) {
        FailureKind.NO_SPACE -> "Not enough free space. It needs about ${SizeFormat.bytes(f.needed, locale)} and ${SizeFormat.bytes(f.free, locale)} is free. Free some space and try again."
        FailureKind.HASH -> "${f.name.ifEmpty { "A file" }} did not match its fingerprint, so it was deleted. Nothing was installed. The file on the server may have changed."
        FailureKind.SIZE -> "${f.name.ifEmpty { "A file" }} on the server is not the size ${AppInfo.NAME} expects, so nothing was kept."
        FailureKind.HTTP -> when {
            f.code == 404 -> "The server no longer has the file (404). Update ${AppInfo.NAME} and try again."
            f.code == 408 || f.code == 429 || f.code in 500..599 -> "The server is busy (${f.code}). Try again later."
            else -> "The server answered ${f.code}, not the file."
        }
        FailureKind.NETWORK -> "The connection failed. Check it and try again."
        FailureKind.HOST -> "${AppInfo.NAME} refused the address, because it is not one of the download sources it lists."
        FailureKind.STORAGE -> "The file could not be saved on this phone."
        FailureKind.NO_CONSENT -> "Downloads are off. Say yes on the next prompt, or turn on Allow model downloads in Settings > Privacy."
        FailureKind.BAD_ANSWER -> "The server's answer could not be used, so the download stopped. Nothing was installed. Try again later."
    }

    /** The button a failed download shows. [retryAny]: a screen with no other way forward (Cut out) offers another try for every failure. */
    fun failureButton(f: WorkFailure, retryAny: Boolean = false): FailureButton = when {
        f.kind == FailureKind.NO_CONSENT -> FailureButton.DOWNLOAD
        retryAny || canRetry(f) -> FailureButton.TRY_AGAIN
        else -> FailureButton.NONE
    }

    /** Whether the failure is one a second attempt can fix; the others only say what happened. */
    fun canRetry(f: WorkFailure): Boolean = when (f.kind) {
        FailureKind.HTTP -> f.code == 408 || f.code == 429 || f.code in 500..599
        FailureKind.HOST, FailureKind.NO_CONSENT -> false
        FailureKind.NETWORK, FailureKind.NO_SPACE, FailureKind.STORAGE, FailureKind.HASH, FailureKind.SIZE, FailureKind.BAD_ANSWER -> true
    }

    fun allowLine(allowAll: Boolean, allowed: Int): String =
        if (allowAll) {
            "On. ${AppInfo.NAME} downloads the model files its features need, from the sources named in Privacy, without asking. $OFF_WITHDRAWS"
        } else {
            "Off. ${AppInfo.NAME} asks before it downloads each model file." + if (allowed > 0) " Allowed so far: $allowed." else ""
        }

    /** The one sentence under "Allow model downloads". It does not repeat the switch; while on, [allowLine] is behind "Details". */
    fun allowBrief(allowAll: Boolean, allowed: Int): String =
        if (allowAll) {
            "Downloads model files without asking. Turning it off makes each model ask again"
        } else {
            "${AppInfo.NAME} asks before it downloads each model file" + if (allowed > 0) ". Allowed so far: $allowed" else ""
        }

    /** What turning "Allow model downloads" on means, before it is on: which sources, and that nothing about the user is sent. */
    fun allowBody(): String {
        val sources = ModelCatalog.all.flatMap { it.hosts }.distinct().joinToString(" and ")
        val servers = ModelCatalog.all.flatMap { it.cdnHosts }.distinct().joinToString(", ")
        return "${AppInfo.NAME} will download the model files its features need without asking each time, from $sources and the download servers " +
            "they hand the files to ($servers). ${PrivacyReport.DOWNLOAD_SENTENCE} " +
            "Turning it off again withdraws the permissions you gave on earlier prompts, so each model asks again."
    }

    /** The line under Smart search's model while files picked from a folder are being copied in. */
    const val COPYING_FILES = "Copying the files you chose. Download is back when that is done"

    fun mobileLine(on: Boolean): String = if (on) "Downloads may use mobile data, but never while roaming" else "Downloads wait for Wi-Fi"

    fun deleteTitle(model: CatalogModel) = "Delete the ${model.title}?"

    /**
     * What Delete does. Deleting a model also withdraws the permission given for it, so the next use asks on the sheet again;
     * [allowAll] ("Allow model downloads" is on) is the exception, by that switch's own words, so the sentence is left out then.
     */
    fun deleteBody(model: CatalogModel, bytes: Long, locale: Locale, allowAll: Boolean = false): String {
        val size = SizeFormat.bytes(bytes, locale)
        val asks = if (allowAll) "" else ", and ${AppInfo.NAME} asks first"
        return if (model.id == ModelCatalog.CLIP.id) {
            "The $size of this model are deleted. Smart search stops until you download or add the files again$asks. The index is kept."
        } else {
            "The $size of this model are deleted. ${model.requiredFor.joinToString(" and ") { it.title }} stops until you download it again$asks."
        }
    }

    fun deleteAllBody(bytes: Long, locale: Locale, allowAll: Boolean = false): String {
        val asks = if (allowAll) "" else ", and ${AppInfo.NAME} asks first"
        return "Deletes ${SizeFormat.bytes(bytes, locale)} of model files. Features that need them stop until you download them again$asks. Your photos are not touched."
    }
}
