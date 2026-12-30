package com.markfoundry.sealedbucket.backup.cloud.userdata

import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.oracle.diff.Oracle
import com.markfoundry.sealedbucket.oracle.diff.SealCase
import java.io.File
import java.security.MessageDigest
import java.util.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The kind 6 vectors (`vectors/userdata`, read by the Rust, JS and Swift tests): three batches sealed by the oracle with fixed salts and names,
 * under the master key of `vectors/repo`, so the two `bucket/` folders laid over each other are one repository. **It fails when the committed
 * files are not what the code makes now.** The plaintext is filler: the records of docs/USER_DATA_SYNC.md section 4 are not built. To make
 * them again after a deliberate change: `WRITE_VECTORS=1 ./gradlew :core:test --tests '*UserDataFixturesTest*' --rerun`, then the other ports.
 */
class UserDataFixturesTest {
    private val root = File("../../vectors/userdata")

    @Test
    fun theCommittedVectorsAreWhatTheCodeMakesNow() {
        val made = Fixtures.files()
        if (System.getenv("WRITE_VECTORS") == "1") for ((path, bytes) in made) File(root, path).also { it.parentFile.mkdirs() }.writeBytes(bytes)
        val onDisk = if (root.isDirectory) root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.toSet() else emptySet()
        val diffs = made.filter { (path, bytes) -> !File(root, path).isFile || !File(root, path).readBytes().contentEquals(bytes) }.keys + (onDisk - made.keys)
        assertEquals("vectors/userdata differs from what the code makes: see this test's comment to make it again", emptyList<String>(), diffs.sorted())
    }

    @Test
    fun theVectorsOpenWithThePackagesOwnReaderAndAreWhatTheListingPlanFetches() {
        for (b in Fixtures.batches) {
            assertArrayEquals(b.label, b.plain, UserDataSeal.open(Fixtures.master, b.name, b.sealed))
            assertEquals(b.label, CloudFormat.objectLength(CloudFormat.KIND_USER_DATA, b.plain.size.toLong()), b.sealed.size.toLong())
        }
        val plan = UserDataLook.plan(Fixtures.batches.sortedBy { it.name }.map { UserDataListed(it.name, it.sealed.size.toLong()) })
        assertEquals(3, plan.fetch.size)
        assertEquals(UserDataHealth(), plan.health)
        assertTrue(plan.health.complete)
    }

    @Test
    fun theVectorsAddNoNameThatARepositoryOfVersionOneHas() {
        val repo = File("../../vectors/repo/bucket").walkTopDown().filter { it.isFile }.map { it.relativeTo(File("../../vectors/repo")).invariantSeparatorsPath }.toSet()
        assertTrue("vectors/repo is there", "bucket/repo.json" in repo)
        val ours = Fixtures.files().keys.filter { it.startsWith("bucket/") }
        assertEquals(3, ours.size)
        assertTrue(ours.all { it.startsWith("bucket/u/") && it !in repo })
    }

    private class Batch(val label: String, val name: String, val salt: ByteArray, val plain: ByteArray, val sealed: ByteArray)

    /** Everything fixed: a label's SHA-256 makes each name and salt; the master key is `vectors/repo`'s (WebFixturesTest makes it from the same label). */
    private object Fixtures {
        fun fixed(label: String, n: Int): ByteArray = MessageDigest.getInstance("SHA-256").digest(label.toByteArray()).copyOf(n)

        private fun sha256Hex(b: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(b))

        val master = fixed("web-fixture master", 32)

        private fun batch(label: String, plain: ByteArray): Batch {
            val name = CloudKeys.hex(fixed("userdata-fixture name $label", 16))
            val salt = fixed("userdata-fixture salt $label", CloudFormat.SALT)
            val id = CloudKeys.fromHex(name)!!.copyOf(32)
            return Batch(label, name, salt, plain, Oracle.seal(SealCase(CloudFormat.KIND_USER_DATA, master, id, plain, null, salt, intArrayOf(plain.size), label), salt))
        }

        val batches = listOf(
            batch("empty", ByteArray(0)),
            batch("small", "filler: not a record\n".repeat(20).toByteArray()),
            // One full chunk of 64 KiB and a short one.
            batch("two chunks", ByteArray(70_001).also { Random(6).nextBytes(it) }),
        )

        private const val README = """# vectors/userdata

Kind 6, a batch of user data (docs/USER_DATA_SYNC.md section 2 of the gallery app; spec/FORMAT.md section 4 for the container): `bucket/u/<name>`,
`<name>` 32 lower-case hex characters. The container of a segment: header `GCB`, version 1, kind 6, exponent 16, two zero bytes, the salt;
chunks of 64 KiB; the object's key and authenticated data made with the 16 bytes of the name followed by 16 zero bytes.

The three batches are sealed with the master key of `../repo` (its `expected.json` has the code that opens `../repo/bucket/k`), so
`../repo/bucket` and `bucket` here, laid over each other, are one repository. A reader of version 1 or of format 2 lists `o/`, `t/` and `x/`
only and must give the answers of `../repo/expected.json` with these present.

`expected.json`: for each batch its `name`, `salt` (hex), plaintext `size` and `sha256`, and `objectLength`. The plaintext is filler and means
nothing: the record format is not built. Made by `UserDataFixturesTest` (kotlin/core); all keys here are test-only.
"""

        fun files(): Map<String, ByteArray> {
            val expected = JSONObject()
                .put("about", "Made by UserDataFixturesTest (kotlin/core/src/test, package backup.cloud.userdata). The master key is the one of ../repo. To make them again, run that test with WRITE_VECTORS=1.")
                .put("kind", CloudFormat.KIND_USER_DATA)
                .put("chunkLog2", CloudFormat.chunkLog2(CloudFormat.KIND_USER_DATA))
                .put(
                    "batches",
                    JSONArray(
                        batches.map {
                            JSONObject().put("label", it.label).put("name", it.name).put("salt", CloudKeys.hex(it.salt)).put("size", it.plain.size)
                                .put("sha256", sha256Hex(it.plain)).put("objectLength", it.sealed.size)
                        },
                    ),
                )
            return batches.associate { "bucket/u/" + it.name to it.sealed } + ("expected.json" to expected.toString(1).toByteArray()) + ("README.md" to README.toByteArray())
        }
    }
}
