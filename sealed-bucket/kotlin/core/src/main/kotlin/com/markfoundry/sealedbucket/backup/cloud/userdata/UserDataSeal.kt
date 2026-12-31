package com.markfoundry.sealedbucket.backup.cloud.userdata

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.S3Client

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

    /** The most batches one read of `u/` takes; more are left, and the read says it was cut. */
    const val MAX_LISTED = 10_000

    /**
     * The most names of any sort one read of `u/` takes from the listing, strays counted: twice [MAX_LISTED]. A folder filled with
     * names that are no batch's cannot make a reader list for ever; the read stops there and says it was cut.
     */
    const val MAX_NAMES = 2 * MAX_LISTED

    /** The names asked for in one listing request, and the most of a page that is read whatever came. */
    const val LIST_PAGE = 1000

    /** The most listing requests of one read (a provider may answer with short pages; an honest one needs [MAX_NAMES] / [LIST_PAGE]). */
    const val MAX_LIST_PAGES = 100

    /** A continuation token longer than this is not one, and ends the listing. */
    const val MAX_TOKEN = 1024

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
    /** Objects listed as longer than [UserDataSeal.MAX_OBJECT] (never fetched), and, for a reader, a batch whose body went past that limit though it was listed shorter. */
    val tooLong: Int = 0,
    /** Objects under `u/` whose name is not 32 lower-case hex characters: left alone, never fetched. */
    val strays: Int = 0,
    /** The listing held more than [UserDataSeal.MAX_LISTED] batches or [UserDataSeal.MAX_NAMES] names, or did not end as a listing does: the rest was not looked at. */
    val cut: Boolean = false,
) {
    /** Every batch that was listed could be taken. Strays are someone else's and do not count against it. */
    val complete: Boolean get() = unreadable == 0 && tooLong == 0 && !cut
}

/** One listed object under `u/`: its name after the prefix, and its length. */
internal class UserDataListed(val name: String, val size: Long)

/**
 * The listing of `u/` sorted into what a reader may fetch and what it leaves, before any object is asked for, and the two requests a reader
 * of `u/` makes, each with its limit. Nothing in the package calls this yet.
 */
internal object UserDataLook {
    class Plan(val fetch: List<UserDataListed>, val health: UserDataHealth)

    /** Sorts names as they come, in the provider's order (ascending by key), and stops taking them at [UserDataSeal.MAX_NAMES] of any sort. */
    private class Sorter {
        val fetch = ArrayList<UserDataListed>()
        var unreadable = 0
        var tooLong = 0
        var strays = 0
        var names = 0
        var cut = false

        /** False when the limit on names is reached: [o] was not taken and nothing more should be offered. */
        fun take(o: UserDataListed): Boolean {
            if (names >= UserDataSeal.MAX_NAMES) {
                cut = true
                return false
            }
            names++
            when {
                !UserDataSeal.isName(o.name) -> strays++
                fetch.size + unreadable + tooLong >= UserDataSeal.MAX_LISTED -> cut = true
                o.size > UserDataSeal.MAX_OBJECT -> tooLong++
                CloudFormat.plainLength(CloudFormat.KIND_USER_DATA, o.size) < 0 -> unreadable++
                else -> fetch += o
            }
            return true
        }

        fun plan() = Plan(fetch, UserDataHealth(unreadable, tooLong, strays, cut))
    }

    /** [listed] in the order the provider gave it. A stray counts toward [UserDataSeal.MAX_NAMES] as a batch does. */
    fun plan(listed: List<UserDataListed>): Plan {
        val sorter = Sorter()
        for (o in listed) if (!sorter.take(o)) break
        return sorter.plan()
    }

    /**
     * The listing of `u/` read a page at a time through [list] (`S3Client.list` or `CloudReader.list` of [UserDataSeal.PREFIX], given the
     * page size and the token), bounded whatever the bucket sends: at most [UserDataSeal.LIST_PAGE] names of a page are read, and the
     * listing ends, cut, at [UserDataSeal.MAX_NAMES] names, at [UserDataSeal.MAX_LIST_PAGES] requests, at a token too long to be one or at
     * a token it gave before, or when a page says more follow and gives no token. A reader never uses `listAll` here. It fails towards
     * `cut`: a bucket holding exactly [UserDataSeal.MAX_NAMES] names whose provider still hands a token for an empty last page is called
     * cut though nothing was left out.
     */
    fun look(list: (maxKeys: Int, token: String?) -> S3Client.Page): Plan {
        val sorter = Sorter()
        val tokens = HashSet<String>()
        var pages = 0
        var token: String? = null
        listing@ do {
            val page = list(UserDataSeal.LIST_PAGE, token)
            pages++
            if (page.objects.size > UserDataSeal.LIST_PAGE) sorter.cut = true
            for (k in 0 until minOf(page.objects.size, UserDataSeal.LIST_PAGE)) {
                val o = page.objects[k]
                // A key that is not under `u/` (a provider that ignores the prefix) is a stray like any other.
                val name = if (o.key.startsWith(UserDataSeal.PREFIX)) o.key.substring(UserDataSeal.PREFIX.length) else ""
                if (!sorter.take(UserDataListed(name, o.size))) break@listing
            }
            token = page.next
            // More names follow and there is no token to ask for them with: not a whole read, whatever came so far.
            if (page.unfinished) sorter.cut = true
            if (token != null && (token.length > UserDataSeal.MAX_TOKEN || pages >= UserDataSeal.MAX_LIST_PAGES || sorter.names >= UserDataSeal.MAX_NAMES || !tokens.add(token))) {
                sorter.cut = true
                token = null
            }
        } while (token != null)
        return sorter.plan()
    }

    /**
     * The bytes of the batch [name] through [get] (`S3Client.get` or `CloudReader.get`, given the key and the most bytes to read): never
     * more than [UserDataSeal.MAX_OBJECT] of them, whatever the listing said its length was. Null when it is not there.
     */
    fun fetch(name: String, get: (key: String, limit: Int) -> ByteArray?): ByteArray? {
        if (!UserDataSeal.isName(name)) throw CloudCryptoException("not a batch's name")
        return get(UserDataSeal.PREFIX + name, UserDataSeal.MAX_OBJECT.toInt())
    }
}
