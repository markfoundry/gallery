package com.markfoundry.sealedbucket.backup.cloud.userdata

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal

/**
 * Kind 6, a batch of user data (docs/USER_DATA_SYNC.md section 2): `u/<32 lower-case hex>`, the container of a segment (chunks of 64 KiB, a
 * fresh salt every write), sealed with the master key, its name in its key and its authentication as a segment's is:
 * `HKDF(M, salt, "gcb1/obj" || 0x06 || name16 || 16 zero bytes)`. This is the format layer only: what a batch's plaintext holds is not
 * read here, and nothing in the package writes one yet. The limits are checked before anything is opened.
 */
internal object UserDataSeal {
    /** Where the batches are, under the repository's folder. No reader of version 1 or of format 2 lists it. */
    const val PREFIX = "u/"

    /** The most a batch's plaintext may be: 1 MiB, sixteen chunks. A writer starts another batch before it; a reader opens nothing longer. */
    const val MAX_PLAIN = 1024 * 1024

    /** The length of a batch of [MAX_PLAIN] bytes: an object listed as longer is never fetched. */
    val MAX_OBJECT: Long = CloudFormat.objectLength(CloudFormat.KIND_USER_DATA, MAX_PLAIN.toLong())

    /** The most names one read of `u/` takes from the listing (ten pages); more are left, and the read says it was cut. */
    const val MAX_LISTED = 10_000

    private const val NAME_HEX = 32

    /** Exactly 32 lower-case hex characters: what follows `u/` in a batch's key. Anything else under `u/` is a stray. */
    fun isName(name: String): Boolean = name.length == NAME_HEX && name.all { it in '0'..'9' || it in 'a'..'f' }

    private fun id32(name: String): ByteArray = (if (isName(name)) CloudIndex.segmentId(name) else null) ?: throw CloudCryptoException("not a batch's name")

    fun seal(master: ByteArray, name: String, plain: ByteArray): ByteArray {
        require(plain.size <= MAX_PLAIN) { "a batch holds at most $MAX_PLAIN bytes" }
        return CloudSeal.seal(master, CloudFormat.KIND_USER_DATA, id32(name), plain)
    }

    /**
     * The plaintext of the batch [name]. [CloudCryptoException] for anything else: a name that is not one, an object longer than the biggest
     * batch (refused before anything is opened), another kind or exponent, another name or key, a cut, reordered or changed chunk.
     */
    fun open(master: ByteArray, name: String, bytes: ByteArray): ByteArray {
        val id = id32(name)
        if (bytes.size > MAX_OBJECT) throw CloudCryptoException("longer than a batch can be")
        return CloudSeal.open(master, CloudFormat.KIND_USER_DATA, id, bytes)
    }
}

/**
 * What a read of `u/` could not take, counts only. **It is a value of its own and never part of [com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth]**:
 * damage under `u/` says nothing about the list of photos, so it must not call that list incomplete, and it never pauses a purge or Free up space.
 */
internal data class UserDataHealth(
    /** Batches that do not open (another key, a changed byte), or whose length is not one the format makes. */
    val unreadable: Int = 0,
    /** Objects listed as longer than [UserDataSeal.MAX_OBJECT]: never fetched. */
    val tooLong: Int = 0,
    /** Objects under `u/` whose name is not 32 lower-case hex characters: left alone, never fetched. */
    val strays: Int = 0,
    /** The listing held more than [UserDataSeal.MAX_LISTED] batches: the rest were not looked at. */
    val cut: Boolean = false,
) {
    /** Every batch that was listed could be taken. Strays are someone else's and do not count against it. */
    val complete: Boolean get() = unreadable == 0 && tooLong == 0 && !cut
}

/** One listed object under `u/`: its name after the prefix, and its length. */
internal class UserDataListed(val name: String, val size: Long)

/** The listing of `u/` sorted into what a reader may fetch and what it leaves, before any object is asked for. No request is made here. */
internal object UserDataLook {
    class Plan(val fetch: List<UserDataListed>, val health: UserDataHealth)

    /** [listed] in the order the provider gave it (ascending by key). Names are taken in that order up to [UserDataSeal.MAX_LISTED]. */
    fun plan(listed: List<UserDataListed>): Plan {
        val fetch = ArrayList<UserDataListed>()
        var unreadable = 0
        var tooLong = 0
        var strays = 0
        var cut = false
        for (o in listed) {
            when {
                !UserDataSeal.isName(o.name) -> strays++
                fetch.size + unreadable + tooLong >= UserDataSeal.MAX_LISTED -> cut = true
                o.size > UserDataSeal.MAX_OBJECT -> tooLong++
                CloudFormat.plainLength(CloudFormat.KIND_USER_DATA, o.size) < 0 -> unreadable++
                else -> fetch += o
            }
        }
        return Plan(fetch, UserDataHealth(unreadable, tooLong, strays, cut))
    }
}
