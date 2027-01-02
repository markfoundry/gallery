package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider

/** The words of the cloud setup and the cloud rows of Backup. Pure, so the wording is tested (it makes promises about what is sent). */
object CloudText {
    const val OPEN_TITLE = "Back up to the cloud"
    const val OPEN_BUTTON = "Back up to the cloud"
    const val FORM_INTRO = "Photos and videos are encrypted on this phone, then sent to cloud storage of your own at a service that speaks the S3 standard."
    const val TEST = "Test connection"

    /** The one field that keeps the provider's own word: Backblaze, Cloudflare and AWS all call the storage a bucket in their consoles, and the name is copied from there. */
    const val BUCKET_FIELD = "Bucket name"
    const val BUCKET_FIELD_HELP = "The name of the storage in your provider's console"
    const val SHOW_SECRET = "Show"
    const val HIDE_SECRET = "Hide"

    val providers = CloudProvider.entries
    fun providerLabel(p: CloudProvider): String = when (p) {
        CloudProvider.B2 -> "B2"
        CloudProvider.R2 -> "R2"
        CloudProvider.S3 -> "AWS S3"
        CloudProvider.CUSTOM -> "Custom"
    }

    /** The key fields in the words of the provider: Backblaze says "key ID" and "application key", the S3 services "access key ID" and "secret access key". */
    fun keyIdLabel(p: CloudProvider): String = if (p == CloudProvider.B2) "Key ID" else "Access key ID"
    fun secretLabel(p: CloudProvider): String = if (p == CloudProvider.B2) "Application key" else "Secret access key"
    fun keyIdNoun(p: CloudProvider): String = keyIdLabel(p).replaceFirstChar { it.lowercase() }
    fun secretNoun(p: CloudProvider): String = secretLabel(p).replaceFirstChar { it.lowercase() }

    /** The line under Region: when the endpoint carries a region (a Backblaze or AWS host with one in it) that is the one used; otherwise the provider's own default is. */
    fun regionHint(p: CloudProvider, host: String): String =
        p.regionInHost(host)?.let { "Leave empty to take it from the endpoint ($it)" } ?: "Leave empty for ${p.exampleRegion}"

    /** One paragraph of the help under the form; [mono] is a command, drawn on a line of its own in a monospace face. */
    class HelpPart(val text: String, val mono: Boolean = false)

    /** Help under the form: what to create at Backblaze, in the order the website asks, in short paragraphs with the command on its own line. */
    private const val B2_STEPS = "At Backblaze, create a bucket (private), then an application key. The website offers Read and Write, Read Only and Write Only: " +
        "choose Read and Write and restrict it to that one bucket."
    private const val B2_NO_DELETE = "That key can also delete. A key that cannot delete needs the B2 command line:"
    const val B2_COMMAND = "b2 key create --bucket <bucket> <name> listFiles,readFiles,writeFiles"
    private const val B2_ENDPOINT = "The endpoint is on the bucket's page and looks like s3.us-west-004.backblazeb2.com. " +
        "The application key is shown only once: copy it here, with the key ID."
    private const val B2_VERSIONS = "A Backblaze bucket keeps every version of a file, and a key that can write can also hide files, so keep the key to yourself."
    const val B2_HELP = "$B2_STEPS\n$B2_NO_DELETE\n$B2_COMMAND\n$B2_ENDPOINT\n$B2_VERSIONS"

    // Only the secret is shown once (the access key ID stays listed at the provider), so only the secret is said to be.
    private const val R2_ENDPOINT = "The endpoint is your account ID followed by .r2.cloudflarestorage.com, and the region is auto. " +
        "A bucket with the EU jurisdiction uses your account ID followed by .eu.r2.cloudflarestorage.com."
    private const val R2_TOKEN = "Make an API token with Object Read and Write for the one bucket. That token can also delete, so keep it to yourself. " +
        "The secret access key is shown only once: copy it here."
    const val R2_HELP = "$R2_ENDPOINT\n$R2_TOKEN"
    private const val S3_ENDPOINT = "The endpoint is s3 and the bucket's region, like s3.eu-central-1.amazonaws.com."
    private const val S3_KEY = "Use the key of an IAM user that may list, read and write that one bucket and not delete in it. " +
        "The secret access key is shown only once: copy it here."
    const val S3_HELP = "$S3_ENDPOINT\n$S3_KEY"
    const val OTHER_HELP = "Any service that speaks the S3 standard works. Use a key for the one bucket, with rights to list, read and write but not to delete."

    fun help(p: CloudProvider): String = when (p) {
        CloudProvider.B2 -> B2_HELP
        CloudProvider.R2 -> R2_HELP
        CloudProvider.S3 -> S3_HELP
        CloudProvider.CUSTOM -> OTHER_HELP
    }

    fun helpParts(p: CloudProvider): List<HelpPart> = when (p) {
        CloudProvider.B2 -> listOf(HelpPart(B2_STEPS), HelpPart(B2_NO_DELETE), HelpPart(B2_COMMAND, mono = true), HelpPart(B2_ENDPOINT), HelpPart(B2_VERSIONS))
        CloudProvider.R2 -> listOf(HelpPart(R2_ENDPOINT), HelpPart(R2_TOKEN))
        CloudProvider.S3 -> listOf(HelpPart(S3_ENDPOINT), HelpPart(S3_KEY))
        CloudProvider.CUSTOM -> listOf(HelpPart(OTHER_HELP))
    }

    const val CONSENT_TITLE = "Send encrypted copies to this cloud?"

    /**
     * What goes with the encrypted copies, in one statement (the page's privacy line and the consent sheet say the same words): the key ID, the size and time of each copy, and
     * the folder name, which is part of the address of every request. The provider sees all three; the network on the way does not see the folder name (the connection is
     * encrypted), but the app does not encrypt it, so it must not hold anything private.
     */
    const val WHAT_GOES_WITH_THEM = "With the copies go three things your provider sees: your key ID in each request's signature, how big each copy is and when it arrives, and the folder name you type, which is part of the address of every request. " +
        "The network on the way does not see the folder name (the connection is encrypted), but ${AppInfo.NAME} does not encrypt it, so keep anything private out of it."

    /**
     * Reading the copies back (the Cloud library, a restore) goes under the same permission, and tells the provider what the backups did not: which
     * files are viewed or restored and when, which thumbnails are fetched for the tiles scrolled past, and for a video which parts are read, so
     * roughly which part was watched.
     */
    const val WHAT_READING_SHOWS = "The same permission lets ${AppInfo.NAME} read the copies back, in the Cloud library and for a restore. " +
        "Your provider then also sees which files are viewed or restored, and when, which thumbnails are fetched for the tiles you scroll past, " +
        "the previews of photos Free up space moved off this phone, fetched on Wi-Fi so that the Photos tab can show them, " +
        "and for a video which parts are read, so roughly which part was watched."

    fun consentBody(host: String, bucket: String): String =
        "${AppInfo.NAME} will connect to $host and use your cloud storage named $bucket. Every photo and video is encrypted on this phone before it leaves it. $WHAT_GOES_WITH_THEM " +
            "$WHAT_READING_SHOWS $WHAT_SHARING_WRITES $WHAT_DELETING_SENDS Nothing is sent or read until you allow this."

    /** Delete from cloud (sealed-bucket/spec/CLOUD_DELETE.md section 10) goes under the same switch: the sheet says what is sent for it, and that nothing is erased unasked. */
    const val WHAT_DELETING_SENDS = "And it lets you delete items from the cloud in the Cloud library: requests to delete the items you chose are sent, and nothing is erased unless you ask."

    /** Share links (sealed-bucket/spec/WEB_SHARING.md section 7) write to the bucket under the same switch: the sheet says so, and what a link gives. */
    const val WHAT_SHARING_WRITES = "It also lets you make share links in the Cloud library: each puts one more file in the cloud, encrypted on this phone, " +
        "and gives whoever has the link the original files it holds."

    const val CONSENT_ALLOW = "Allow and test"
    const val CONSENT_ALLOW_SHORT = "Allow"
    const val CANCEL = "Cancel"
    const val TESTING = "Looking at your cloud"
    const val CODE_TITLE = "Your recovery code"
    const val CODE_INTRO = "This code is the only way to open the backup on a new phone. ${AppInfo.NAME} cannot get it back for you, and no one else can open the backup without it. " +
        "Write it down or keep it in a safe place, away from this phone."
    const val CODE_ALSO = "Write these down too. A new phone needs them with the code and your cloud's key."
    const val CONFIRM_LAST_FOUR = "To go on, type the last 4 characters of the code."
    const val LAST_FOUR_MISMATCH = "Those are not the last 4 characters of the code."
    const val CREATE = "Create the backup"
    const val EXISTING_TITLE = "This folder holds a backup"
    const val EXISTING_INTRO = "Type its recovery code to use it from this phone. Nothing in the cloud is changed."
    const val CONTINUE = "Continue"
    const val CODE_FIELD = "Recovery code"
    const val COPIED = "Copied. It is cleared from the clipboard in a minute."
    const val CLIPBOARD_NOTE = "A keyboard may keep its own history of what you copy."

    /** Shown beside the code when "Show the recovery code" is used. */
    const val SHOW_CODE_TITLE = "Recovery code"
    const val NEEDS_LOCK = "Set a screen lock on this phone to see the recovery code again."
    const val LOCK_PROMPT_TITLE = "Recovery code"
    const val LOCK_PROMPT_TEXT = "Confirm it is you to see the code."

    fun detailLines(config: CloudConfig): List<Pair<String, String>> = buildList {
        add("Endpoint" to config.host)
        add("Region" to config.region)
        add(BUCKET_FIELD to config.bucket)
        if (config.prefix.isNotEmpty()) add("Folder" to config.prefix.trimEnd('/'))
    }

    /** The one switch for the bucket: backups write to it, and the Cloud library and a restore read from it. */
    const val CONSENT_ROW_TITLE = "Connect to this cloud"
    fun consentRowSummary(allowed: Boolean): String =
        if (allowed) "Allowed, for backups and for reading them back. Turn it off to stop anything being sent or read." else "Off. Nothing is sent or read."
    /** A drive was chosen while a bucket is the destination: nothing was changed (leaving a bucket removes its key and the only copy of the recovery code, and is asked for in "Stop using"). */
    const val STOP_USING_FIRST = "This backup goes to the cloud. Use Stop using first: it asks before it removes the key and the recovery code from this phone, and only the recovery code you wrote down can open the old backup. Then choose the drive."

    /** The format layer cannot be used in this build or this run ([com.markfoundry.sealedbucket.backup.cloud.CloudWhy.FORMAT_UNAVAILABLE]): nothing was sent, the key and the code are kept. */
    // Never "install" advice: on Android an older or another build goes on only after an uninstall, which removes the saved key and code.
    const val FORMAT_UNAVAILABLE_TITLE = "Cloud backup is not available in this build"
    const val FORMAT_UNAVAILABLE_BODY = "Nothing was sent. A key and recovery code saved on this phone are kept. Restart the app. Do not uninstall the app or clear its storage: that would remove the saved key and code. Until this is fixed, Stop using and a switch to a drive are refused, so they stay."

    /** Test connection when the format layer cannot be used: nothing was sent and nothing was saved. */
    const val FORMAT_UNAVAILABLE_SETUP_BODY = "Nothing was sent and nothing was saved. Restart the app and try again. If this stays, an update will fix it."

    /** Stop using while the format layer cannot be used: nothing was forgotten, as the key would then look lost. */
    const val FORGET_UNAVAILABLE = "Cloud backup is not available in this build, so Stop using is refused and the key and recovery code stay on this phone. Restart the app. Do not uninstall the app or clear its storage: that would remove them."

    /** The phone had no room for the one write that forgetting a bucket needs: nothing was forgotten. */
    const val COULD_NOT_FORGET = "Could not forget your cloud: the phone has no room. Free up some space and try again."

    /** The key's file did not go when it was asked to: the cloud stays set up. */
    const val KEY_STAYED = "The phone did not delete the saved key. Restart the phone and try again."

    /**
     * Stop using while a run that applies deletes in the cloud did not stop when asked: nothing was forgotten. The backup and a restore were
     * stopped before that was known, so "nothing was changed" would be false: it says what was stopped and what is kept.
     */
    const val DELETE_DID_NOT_STOP = "A delete from your cloud is still being applied and did not stop. The backup and any restore were stopped. " +
        "This cloud is still set up, and its key and your saved requests are kept. Try again in a moment."

    /** Stop using under a restore from the bucket that did not stop when asked: nothing was stopped further or forgotten. */
    const val RESTORE_DID_NOT_STOP = "The restore did not stop. Try again."

    /** The setup page's own Stop using ([com.markfoundry.gallery.backup.cloud.CloudSetupFlow.stopUsing]): a key that does not open or is another backup's, and no cloud set up. */
    const val STOP_USING_KEY = "Stop using the old key"
    const val STOP_USING_KEY_TITLE = "Remove the old key?"
    private const val STOP_USING_KEY_LOSES = "If you remove it, the backup it belongs to can be opened only with the recovery code you wrote down. Its saved list, copies and list of share links on this phone go too. " +
        "Nothing in the cloud is deleted, and links you made keep working until they end. ${ShareLinksText.AFTER_STOP}"
    const val STOP_USING_KEY_BODY = "This phone keeps a backup key that does not open now. That can pass: try again or restart the phone first. $STOP_USING_KEY_LOSES"
    const val STOP_USING_KEY_BODY_ANOTHER = "This phone keeps the key of another backup, and it still opens. $STOP_USING_KEY_LOSES"
    const val STOP_USING_KEY_CONFIRM = "Remove"
    const val STOP_USING_KEY_RUNNING = "Removing the old key. This can take a minute."

    /** The switch of the automatic cloud backup ([com.markfoundry.gallery.backup.BackupAutoRule.cloudStart]): on unless the user turns it off. */
    const val AUTO_TITLE = "Back up automatically while charging on Wi-Fi"

    /** The switch's own line: the title says when, this says how often. What else makes it wait is in the sheet ([autoSummary]). */
    fun autoLine(on: Boolean): String = if (on) "On. It looks about every six hours, and soon after new photos arrive." else AUTO_OFF
    private const val AUTO_ON = "Starts by itself when the phone is charging on an unmetered network (usually Wi-Fi) and there are new photos. It looks about every six hours, and soon after new photos arrive. It waits while battery saver is on, and after the phone was restarted it waits until you open ${AppInfo.NAME} once."

    /** For a phone set up before the automatic backup, when no notice could say it. */
    const val AUTO_ON_BANNER = "Automatic backup is on: ${AppInfo.NAME} backs up to your cloud by itself while the phone charges on Wi-Fi. The switch \"$AUTO_TITLE\" below turns it off."
    const val AUTO_ON_OK = "OK"

    /** On the last step of the setup, when the switch is on (a bucket set up again keeps the user's off): a new backup starts without a press. */
    const val STARTS_BY_ITSELF = "When this is done, the backup starts by itself whenever the phone is charging on Wi-Fi, the first one too. A switch in Backup turns that off."
    private const val AUTO_OFF = "Off. A backup starts only when you tap Back up now."

    fun autoSummary(on: Boolean): String = if (on) AUTO_ON else AUTO_OFF

    const val CHARGING_TITLE = "Only while charging"

    /** The switch's own line. The app's own starts wait for the charger either way, so off speaks only of Back up now. */
    fun chargingLine(on: Boolean): String = if (on) "On. Backups on Wi-Fi wait for the charger." else "Off. Back up now also runs on battery."
    const val CHARGING_SUMMARY = "Cloud backups wait for an unmetered network (usually Wi-Fi) and for the charger. Turn this off to back up on battery as well."

    /** sealed-bucket/spec/DEDUP.md section 5: on by default, and only exact copies are skipped. */
    const val DUPLICATES_TITLE = "Skip files already backed up"
    const val DUPLICATES_SUMMARY = "Only identical files are skipped: one whose exact bytes are in the cloud already is not sent again."

    /**
     * Without Photo locations a backup sends, and so compares, the copy with the location blanked: a photo with no place still matches, one whose copy
     * in the bucket has its place (stored while the permission was given, on any phone) does not. The page has no button for it, so none is named.
     */
    const val DUPLICATES_NO_LOCATIONS = "Without Photo locations, photos are compared with their place left out, so a photo whose copy in the cloud keeps its place is uploaded again."

    /** The switch's line, with a second one while it is on and the Photo locations permission is missing. */
    fun duplicatesSummary(on: Boolean, placesHidden: Boolean): String = if (on && placesHidden) "$DUPLICATES_SUMMARY\n$DUPLICATES_NO_LOCATIONS" else DUPLICATES_SUMMARY
    const val SHOW_CODE_ROW = "Show the recovery code"
    const val SHOW_CODE_SUMMARY = "Asks for your screen lock first"
    const val FORGET_TITLE = "Stop using this cloud"

    /** The row's own line; everything that is forgotten is listed in the question it opens and in the sheet. */
    const val FORGET_LINE = "What is in your cloud stays there."
    const val FORGET_SUMMARY = "${AppInfo.NAME} forgets your cloud, its key, the code, its list of copies and its share links on this phone. What is in your cloud stays there."

    fun forgetDialog(name: String): String =
        "${AppInfo.NAME} forgets $name on this phone: its key, the recovery code and the master key, the notes of what was copied, what was waiting to be added to the cloud backup's index, " +
            "the Cloud library's saved list, thumbnails and copies of the photos and videos you opened, and the list of share links you made with your share site and its owner token. " +
            "A restore that has not finished stops there: what it put back stays, and the hidden files it " +
            "had not finished writing are deleted. Nothing else is deleted on this phone, and nothing in the cloud. Without your written copy of the code the backup cannot be opened again."
}
