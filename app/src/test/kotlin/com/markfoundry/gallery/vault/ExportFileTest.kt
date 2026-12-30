package com.markfoundry.gallery.vault

import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportFileTest {
    private val envs = mutableListOf<TestEnv>()

    @After
    fun tearDown() = envs.forEach { it.cleanup() }

    private fun env() = TestEnv().also(envs::add)

    /** A vault with three imported items (one over 1 MiB) and its recovery code. */
    private fun filled(): Triple<Vault, RecoveryCode, FakeLibrary> {
        val (vault, code) = env().created()
        val lib = FakeLibrary()
        val picks = listOf(lib.add(1, bytesOf(50_000, 1)), lib.add(2, bytesOf(1_300_000, 2)), lib.add(3, bytesOf(7, 3)))
        assertEquals(3, runBlocking { vault.importer(lib, lib) { Long.MAX_VALUE }.start(picks) }.moved)
        return Triple(vault, code, lib)
    }

    private fun Vault.exportBytes(phrase: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        val r = exportTo({ out }, { ByteArrayInputStream(out.toByteArray()) }, phrase?.toCharArray())
        assertTrue("$r", r is ExportOutcome.Saved)
        return out.toByteArray()
    }

    private fun Vault.hashes() = store!!.items.value.map { it.sha256 }.toSet()

    @Test
    fun anExportOpensInAFreshInstallWithTheRecoveryCodeAndEveryHashMatches() {
        val (a, code, _) = filled()
        val file = a.exportBytes()
        val (b, _) = env().created(pin = "246813")
        val r = b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Recovery(code))
        assertEquals(FileImportResult.Imported(added = 3, duplicates = 0), r)
        assertEquals(a.hashes(), b.hashes())
        val store = b.store!!
        for (item in store.items.value) {
            assertEquals(item.sha256, store.hashMedia(item.uuid))
            assertEquals("thumb-${item.sourceId}", String(store.readThumb(item.uuid)!!))
        }
        assertEquals(a.store!!.items.value.map { it.name }.toSet(), store.items.value.map { it.name }.toSet())
    }

    @Test
    fun aPassphraseOpensItAndAWrongOneDoesNot() {
        val (a, _, _) = filled()
        val file = a.exportBytes(phrase = "long enough phrase")
        val (b, _) = env().created()
        assertEquals(FileImportResult.WrongSecret, b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Passphrase("long enough phrasf".toCharArray())))
        assertEquals(FileImportResult.WrongSecret, b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Recovery(RecoveryCode.generate())))
        assertEquals(3, (b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Passphrase("long enough phrase".toCharArray())) as FileImportResult.Imported).added)
    }

    /** The file with its header JSON changed by [change] (the body is left as it was). */
    private fun ByteArray.withHeader(change: (org.json.JSONObject) -> Unit): ByteArray {
        val input = java.io.DataInputStream(ByteArrayInputStream(this))
        val magic = ByteArray(8).also(input::readFully)
        val header = org.json.JSONObject(String(ByteArray(input.readInt()).also(input::readFully))).also(change).toString().toByteArray()
        val out = ByteArrayOutputStream()
        java.io.DataOutputStream(out).apply {
            write(magic)
            writeInt(header.size)
            write(header)
            write(input.readBytes())
        }
        return out.toByteArray()
    }

    @Test
    fun aCraftedFileCannotAskForUnboundedKeyDerivationCost() {
        val (a, _, _) = filled()
        val file = a.exportBytes(phrase = "long enough phrase")
        val crafted = listOf(
            file.withHeader { it.getJSONObject("passphrase").put("m", 4 * 1024 * 1024) }, // 4 GiB
            file.withHeader { it.getJSONObject("passphrase").put("t", 1_000_000) },
            file.withHeader { it.getJSONObject("passphrase").put("p", 64) },
        )
        val e = env()
        var derivations = 0
        val kdf = PasswordKdf { pw, salt, params -> derivations++; Argon2id.derive(pw, salt, params) }
        val b = Vault(java.io.File(e.dir, "vault"), VaultPlatform(e.device, null, kdf, TEST_KDF_PARAMS, e.clock, e.durability))
        val draft = (b.beginSetup("246813", "246813") as SetupStart.Ready).draft
        assertTrue(b.finishSetup(draft, draft.recoveryCode.lastFour))
        val before = derivations
        for (bad in crafted) {
            assertNull(b.exportInfo { ByteArrayInputStream(bad) })
            val r = b.importFile({ ByteArrayInputStream(bad) }, ExportSecret.Passphrase("long enough phrase".toCharArray()))
            assertTrue("$r", r is FileImportResult.Damaged)
        }
        assertEquals(before, derivations) // refused from the header, before any key derivation
        assertTrue(b.store!!.items.value.isEmpty())
    }

    @Test
    fun withoutAPassphraseOnlyTheRecoveryCodeOpensIt() {
        val (a, _, _) = filled()
        val file = a.exportBytes()
        val (b, _) = env().created()
        assertEquals(FileImportResult.WrongSecret, b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Passphrase("anything at all".toCharArray())))
    }

    @Test
    fun countsAreReadableWithoutASecret() {
        val (a, _, _) = filled()
        val info = a.exportInfo { ByteArrayInputStream(a.exportBytes(phrase = "long enough phrase")) }!!
        assertEquals(3, info.items)
        assertEquals(1_350_007, info.bytes)
        assertTrue(info.hasPassphrase)
        assertNull(a.exportInfo { ByteArrayInputStream(bytesOf(5_000, 4)) })
    }

    @Test
    fun aChangedByteInTheHeaderOrBodyOrACutFileIsRefusedAndAddsNothing() {
        val (a, code, _) = filled()
        val file = a.exportBytes()
        val (b, _) = env().created()
        val headerFlip = file.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() }
        val bodyFlip = file.copyOf().also { it[it.size - 200_000] = (it[it.size - 200_000].toInt() xor 1).toByte() }
        val lastFlip = file.copyOf().also { it[it.size - 5] = (it[it.size - 5].toInt() xor 1).toByte() }
        val cut = file.copyOf(file.size - 1_000)
        for ((name, bytes) in listOf("header" to headerFlip, "body" to bodyFlip, "end" to lastFlip, "cut" to cut)) {
            val r = b.importFile({ ByteArrayInputStream(bytes) }, ExportSecret.Recovery(code))
            assertTrue("$name: $r", r is FileImportResult.Damaged || r is FileImportResult.WrongSecret)
            assertTrue("$name added items", b.store!!.items.value.isEmpty())
            assertTrue("$name left files", b.dir.list()!!.none { it.endsWith(".bin") && it != "index.bin" })
        }
    }

    @Test
    fun importingTwiceOrIntoTheSameVaultSkipsDuplicatesByHash() {
        val (a, code, _) = filled()
        val file = a.exportBytes()
        assertEquals(FileImportResult.Imported(0, 3), a.importFile({ ByteArrayInputStream(file) }, ExportSecret.Recovery(code)))
        val (b, _) = env().created()
        b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Recovery(code))
        assertEquals(FileImportResult.Imported(0, 3), b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Recovery(code)))
        assertEquals(3, b.store!!.items.value.size)
    }

    @Test
    fun lastExportChangesOnlyAfterTheReadBackCheckPasses() {
        val (a, _, _) = filled()
        assertEquals(0L, a.config.value.lastExportMs)
        val out = ByteArrayOutputStream()
        val broken = a.exportTo({ out }, { ByteArrayInputStream(out.toByteArray().copyOf(out.size() - 10)) })
        assertTrue("$broken", broken is ExportOutcome.Failed)
        assertEquals(0L, a.config.value.lastExportMs)
        a.exportBytes()
        assertTrue(a.config.value.lastExportMs > 0)
        assertEquals(3, a.config.value.lastExportItems)
    }

    @Test
    fun aDamagedVaultItemFailsTheExport() {
        val (a, _, _) = filled()
        val item = a.store!!.items.value.first { it.sizeBytes > 1_000_000 }
        val file = a.store!!.mediaFile(item.uuid)
        val before = file.readBytes()
        file.flipByte(500_000, 2)
        assertTrue("the damage step must change the file", !before.contentEquals(file.readBytes()))
        val out = ByteArrayOutputStream()
        assertTrue(a.exportTo({ out }, { ByteArrayInputStream(out.toByteArray()) }) is ExportOutcome.Failed)
    }

    @Test
    fun theDamageStepChangesTheByteEvenWhenTheNextOneMatches() {
        // The old step (seek, then write(read() xor m)) wrote to the next byte: here that is already 0x02, so the
        // file stayed the same and the test that relies on damage passed or failed by chance.
        val f = env().dir.resolve("flip.bin").apply { writeBytes(byteArrayOf(0x00, 0x02, 0x07)) }
        f.flipByte(0, 2)
        assertTrue(f.readBytes().contentEquals(byteArrayOf(0x02, 0x02, 0x07)))
    }

    @Test
    fun stoppingAnExportSaysSo() {
        val (a, _, _) = filled()
        val out = ByteArrayOutputStream()
        assertEquals(ExportOutcome.Stopped, a.exportTo({ out }, { ByteArrayInputStream(out.toByteArray()) }, shouldStop = { true }))
        assertEquals(0L, a.config.value.lastExportMs)
    }

    @Test
    fun anEmptyVaultExportsAndImports() {
        val (a, code) = env().created()
        val file = a.exportBytes()
        val (b, _) = env().created()
        assertEquals(FileImportResult.Imported(0, 0), b.importFile({ ByteArrayInputStream(file) }, ExportSecret.Recovery(code)))
    }

    @Test
    fun theExportHasNoPlainTextNamesOrBytes() {
        val (a, _, lib) = filled()
        val file = a.exportBytes()
        val probe = env().dir.resolve("probe.pvault").apply { writeBytes(file) }
        assertTrue(!probe.containsBytes("IMG_2".toByteArray()))
        assertTrue(!probe.containsBytes(lib.files.getValue(2).copyOfRange(1000, 1032)))
    }

    @Test
    fun theReminderShowsUntilTheFirstExportAndAgainAfterFiftyNewItems() {
        val item = VaultItem("u", "n", "image/jpeg", false, 1, "s", 0, 0, 0, 0, "", "", false, importedMs = 100, hasThumb = false)
        assertTrue(!VaultConfig().exportReminderDue(emptyList()))
        assertTrue(VaultConfig().exportReminderDue(listOf(item)))
        val exported = VaultConfig(lastExportMs = 150)
        assertTrue(!exported.exportReminderDue(listOf(item)))
        val later = List(50) { item.copy(uuid = "u$it", importedMs = 200) }
        assertTrue(exported.exportReminderDue(later))
        assertTrue(!exported.exportReminderDue(later.drop(1)))
    }
}
