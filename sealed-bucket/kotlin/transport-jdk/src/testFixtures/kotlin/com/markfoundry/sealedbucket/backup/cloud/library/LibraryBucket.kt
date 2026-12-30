package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored

/** The index segments in a rig's bucket ([LibraryKit] makes their content): put there straight, removed, read back, and the requests about them. */
object LibraryBucket {
    /** What the bucket holds for the segment called [name]: [plain] sealed as the writer seals it, for that name. */
    fun sealed(rig: CloudRig, name: String, plain: ByteArray): ByteArray = CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain)

    /** Puts the segment [name] in the bucket (straight into the fake server: not a request). Returns its sealed bytes. */
    fun put(rig: CloudRig, name: String, plain: ByteArray): ByteArray = sealed(rig, name, plain).also { rig.server.objects[rig.prefix + "x/" + name] = Stored(it, emptyMap()) }

    fun put(rig: CloudRig, name: String, seq: Int, entries: List<CloudEntry>, replaces: List<Int> = emptyList()): ByteArray = put(rig, name, LibraryKit.plain(seq, entries, replaces))

    fun remove(rig: CloudRig, name: String) {
        rig.server.objects.remove(rig.prefix + "x/" + name)
    }

    fun bytesOf(rig: CloudRig, name: String): ByteArray = rig.server.objects.getValue(rig.prefix + "x/" + name).bytes

    /** Every segment object of the bucket: the name and its bytes. */
    fun segments(rig: CloudRig): Map<String, ByteArray> = rig.server.objects.filterKeys { it.startsWith(rig.prefix + "x/") }.entries.associate { it.key.removePrefix(rig.prefix + "x/") to it.value.bytes }

    fun clearSegments(rig: CloudRig) {
        rig.server.objects.keys.removeIf { it.startsWith(rig.prefix + "x/") }
    }

    /** The requests that wrote, hid or deleted anything. */
    fun writes(rig: CloudRig) = rig.server.requests.filter { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" }

    /** The listing requests of `x/` and the reads of one segment. */
    fun lists(rig: CloudRig) = rig.server.requests.filter { it.method == "GET" && it.key.isEmpty() && it.param("list-type") == "2" }

    fun segmentGets(rig: CloudRig) = rig.server.requests("GET", "x/")
}
