package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * What Settings > Back up photos remembers: the destination (a tree the user picked, and its name), which folders to take,
 * how to arrange them there, and whether to start when the app opens with the drive in. Kept in its own file, not in
 * [com.markfoundry.gallery.settings.AppSettings]: a settings file saved on one phone must not carry the Uri of a drive
 * that is on another.
 */
data class BackupConfig(
    val treeUri: String? = null,
    val destName: String = "",
    val albums: Set<String> = BackupSelection.DEFAULT_ALBUMS,
    val arrangement: BackupArrangement = BackupArrangement.BY_DATE,
    /** "Back up when I open the app and the drive is there": off until the user turns it on. */
    val autoOnOpen: Boolean = false,
    /**
     * The ledger id of a cloud destination (its host, bucket and folder; see [com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud]), or
     * null. The destination is a drive or the cloud, never both: choosing one forgets the other. Where the bucket is and what was
     * allowed is in [CloudConfig]; this only says that the cloud is the destination.
     */
    val cloudTarget: String? = null,
) {
    val hasDestination: Boolean get() = treeUri != null || cloudTarget != null

    val isCloud: Boolean get() = cloudTarget != null

    /**
     * The folder the backup writes into when it is on this phone's own storage ("BackupTest/Trips/Photos backup"), else
     * null. It is the backup's own folder under the picked one, never the picked one itself: choosing DCIM or the whole
     * phone must not hide the Camera folder. Its copies carry a `.nomedia` file and are not in the library; anything
     * of that folder that is (an older copy, a scanner that ran first) is left out of what is backed up.
     */
    val folderOnThisPhone: String?
        get() {
            val tree = treeUri ?: return null
            if (!TreeIds.isPhoneStorage(tree)) return null
            val picked = TreeIds.treeDocumentId(tree)?.let(TreeIds::pathOf)?.trim('/') ?: return null
            return if (picked.isEmpty()) BackupLayout.FOLDER else "$picked/${BackupLayout.FOLDER}"
        }

    /**
     * Choosing the folder [tree] as the destination ends whatever was going or waiting for the old one: a run to another folder, and a
     * run or a queued start for the cloud (which waits under the cloud's own rules and must not go on under a drive's).
     */
    fun endsWorkWhenChangedTo(tree: String): Boolean = (treeUri != null && treeUri != tree) || cloudTarget != null

    /**
     * A drive cannot be chosen while a bucket is the destination: leaving a bucket removes its key and **the only copy of its recovery code** from this phone, which
     * only "Stop using" does, after its confirmation. (No screen offers a drive while a bucket is chosen; this is what refuses if one ever does.) A setup of **another**
     * bucket is refused for the same reason ([com.markfoundry.gallery.backup.cloud.CloudSetupFlow]: keeping it writes over the one file that holds the key and the code);
     * only a setup for the same place (new keys for it) goes through.
     */
    val needsStopUsingBeforeADrive: Boolean get() = cloudTarget != null

    /** A new destination; the other choices stay. */
    fun withDestination(uri: String, name: String): BackupConfig = copy(treeUri = uri, destName = name, cloudTarget = null)

    /** The cloud is the destination now (and a drive is not). */
    fun withCloud(target: String, name: String): BackupConfig = copy(treeUri = null, destName = name, cloudTarget = target)

    /** No destination any more; which folders, the arrangement and the open-the-app choice stay for the next one. */
    fun withoutDestination(): BackupConfig = copy(treeUri = null, destName = "", cloudTarget = null)

    /** [album] ticked or unticked (compared without case or the last slash). */
    fun toggled(album: String): BackupConfig {
        val key = BackupSelection.normal(album)
        val has = albums.any { BackupSelection.normal(it) == key }
        return copy(albums = if (has) albums.filterNot { BackupSelection.normal(it) == key }.toSet() else albums + album)
    }

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("tree", treeUri ?: "")
        .put("name", destName)
        .put("albums", JSONArray().also { a -> albums.forEach { a.put(it) } })
        .put("layout", arrangement.name)
        .put("auto", autoOnOpen)
        .put("cloud", cloudTarget ?: "")
        .toString()

    companion object {
        const val VERSION = 1

        fun fromJsonObject(o: JSONObject?): BackupConfig {
            if (o == null) return BackupConfig()
            val folders = o.optJSONArray("albums")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.toSet() }
            return BackupConfig(
                treeUri = o.optString("tree").takeIf { it.isNotBlank() },
                destName = o.optString("name"),
                albums = folders ?: BackupSelection.DEFAULT_ALBUMS,
                arrangement = BackupArrangement.of(o.optString("layout")),
                autoOnOpen = o.optBoolean("auto", false),
                cloudTarget = o.optString("cloud").takeIf { it.isNotBlank() },
            )
        }
    }
}
