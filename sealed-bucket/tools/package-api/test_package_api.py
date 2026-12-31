"""Checks for package_api.py: python3 -I -B tools/package-api/test_package_api.py (stdlib only, no files written)."""
import importlib.util
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("package_api", os.path.join(HERE, "package_api.py"))
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)

# The host app's two entry points to "Delete from cloud" (spec/CLOUD_DELETE.md section 12.2, rule 1): the only app files that opt in to the
# package's own API, so the only ones that may import a held-back name. The app's DeleteFromCloudEntryPointsTest and OptInGuardTest keep the
# same two; every other app file is still held to the host list.
ENTRY_POINT_FILES = (
    "app/src/main/kotlin/com/markfoundry/gallery/backup/cloud/removal/CloudDeleteWorker.kt",
    "app/src/main/kotlin/com/markfoundry/gallery/backup/cloud/removal/PhoneCloudDeletes.kt",
)
# What those two may import of the held-back names: the removal writer's and the purge's own declarations (by the file that declares them),
# and the deleted line a put back or an erase hands back. A key, a client or a seal imported there fails as it does anywhere else.
ENTRY_POINT_AREA = ("Purge.kt", "RemovalFiles.kt", "RemovalRules.kt", "Removals.kt")
ENTRY_POINT_ALSO = ("com.markfoundry.sealedbucket.backup.cloud.Tombstone",)


def listed(src):
    """path to (kind, marked) for one synthetic file."""
    return {d.path: (d.kind, d.marked) for d in api.parse("m", "x.kt", src)}


class ParseTest(unittest.TestCase):
    def test_only_what_is_public_all_the_way_out_is_listed(self):
        got = listed(
            "package p\n"
            "class Open(val a: Int, private val b: Int) {\n"
            "    fun call(): Int = a\n"
            "    internal fun hidden() = 1\n"
            "    private val x = 2\n"
            "    override fun toString() = \"\"\n"
            "    companion object {\n"
            "        const val LIMIT = 3\n"
            "    }\n"
            "}\n"
            "internal class Shut {\n"
            "    fun call() = 1\n"
            "}\n"
            "class Made internal constructor(val c: Int)\n"
            "fun top(): Int {\n"
            "    val local = 1\n"
            "    fun inner() = 2\n"
            "    return local\n"
            "}\n"
        )
        self.assertEqual(
            {"Open", "Open()", "Open.a", "Open.call", "Open.LIMIT", "Made", "Made.c", "top"},
            set(got),
        )
        self.assertEqual(("const val", False), got["Open.LIMIT"])

    def test_the_marker_holds_back_the_declaration_and_what_is_inside_it(self):
        got = listed(
            "@SealedBucketInternal\n"
            "object Keys {\n"
            "    fun raw() = 1\n"
            "}\n"
            "object Format {\n"
            "    @SealedBucketInternal\n"
            "    fun seal() = 1\n"
            "    @Synchronized fun open() = 2\n"
            "}\n"
            "@SealedBucketInternal fun range() = true\n"
        )
        self.assertTrue(got["Keys"][1] and got["Keys.raw"][1] and got["Format.seal"][1] and got["range"][1])
        self.assertFalse(got["Format"][1] or got["Format.open"][1])

    def test_braces_in_strings_chars_comments_and_templates_do_not_move_the_depth(self):
        got = listed(
            "object A {\n"
            "    val s = \"{ not a block\"\n"
            "    val t = \"x ${ if (true) { \"}\" } else \"{\" } y\"\n"
            "    val c = '{'\n"
            "    // {\n"
            "    /* { /* } */ { */\n"
            "    val r = \"\"\"{ ${ \"}\" } \"\"\"\n"
            "    fun after() = 1\n"
            "}\n"
            "fun outside() = 2\n"
        )
        self.assertIn("A.after", got)
        self.assertIn("outside", got)

    def test_a_constructor_over_several_lines_lists_its_public_properties(self):
        got = listed(
            "class Reader(\n"
            "    private val make: (stop: () -> Boolean) -> Int,\n"
            "    /** kept */\n"
            "    val stamp: String,\n"
            "    internal val id: String,\n"
            "    val lost: Set<String> = emptySet(),\n"
            ") : AutoCloseable {\n"
            "    fun check(): Int = 1\n"
            "}\n"
        )
        self.assertEqual({"Reader", "Reader()", "Reader.stamp", "Reader.lost", "Reader.check"}, set(got))
        sig = {d.path: d.signature for d in api.parse("m", "x.kt", "class R(val lost: Set<String> = emptySet())\n")}
        self.assertEqual("Set<String>", sig["R.lost"])

    def test_a_class_without_a_body_ends_before_the_next_declaration(self):
        got = listed("class Fresh internal constructor(val header: ByteArray)\n\nfun next() = 1\nobject O {\n    fun inO() = 1\n}\n")
        self.assertEqual({"Fresh", "Fresh.header", "next", "O", "O.inO"}, set(got))


class ChangedTest(unittest.TestCase):
    def test_a_stale_page_names_the_rows_it_lacks_and_the_ones_it_has_wrongly(self):
        old = "head\n| `a` |\n| `b` |\n"
        new = "head\n| `a` |\n| `c` |\n"
        self.assertEqual(["-| `b` |", "+| `c` |"], api.changed(old, new))
        self.assertEqual([], api.changed(new, new))

    def test_a_long_difference_is_cut_with_a_count(self):
        rows = api.changed("", "".join(f"r{i}\n" for i in range(45)))
        self.assertEqual(41, len(rows))
        self.assertEqual("... and 5 more", rows[-1])


class TreeTest(unittest.TestCase):
    """Known answers on this tree (split step 7e, 8a: a run's target comes from Repository, 8f: the narrowing): the marker pass and what the app still calls."""

    @classmethod
    def setUpClass(cls):
        cls.decls = api.collect()
        cls.host = {d.path for d in cls.decls if not d.marked}
        cls.held = {d.path for d in cls.decls if d.marked}

    def test_what_the_app_still_calls_is_on_the_host_list(self):
        for path in ("Repository()", "Repository.library", "Repository.clearSaved", "LibraryVisit", "RestoreSession.stamp", "ShareList.all", "ServiceRegistrar",
                     "HttpResponse.finalUrl", "UploadSlots.SMALL_BELOW", "BucketGateway()"):
            self.assertIn(path, self.host)

    def test_stage_f_holds_back_the_client_the_parts_and_the_making_and_hides_what_only_the_core_uses(self):
        # Step 8 F: what only the package's modules and tests use is held back; what only the core uses is internal (not listed at all).
        for path in ("S3Client", "BucketBackupTarget", "CloudReader()", "CloudReader.withMaster", "LibraryVisit()", "LibraryParts", "LibraryOpen",
                     "Repository.reader", "Repository.libraryParts", "RestoreList", "LibraryRestoreList", "LocalMatch", "ChunkBucket", "ShareCreator",
                     "ShareList()", "ShareList.add", "ServiceRegistrar()"):
            self.assertIn(path, self.held)
            self.assertNotIn(path, self.host)
        everything = self.host | self.held
        for path in ("Repository.whyNot", "RestoreSession()", "RestoreSession.bucket", "RestoreOpen.Ready()", "PhoneCopies", "QueueGone", "HeadMayBeOld", "ShareListUnreadable"):
            self.assertNotIn(path, everything)

    def test_the_marked_members_are_held_back_and_the_narrowed_ones_are_gone(self):
        for path in ("CloudFormat.openMeta", "CloudKeys.journal", "CloudReader.withKeys", "CloudSeal.seal", "Gcm.seal", "hkdfSha256", "Utf8.strict", "contentRangeStarts"):
            self.assertIn(path, self.held)
            self.assertNotIn(path, self.host)
        everything = self.host | self.held
        for path in ("CloudReader.checkRefusal", "CloudReader.reasonOf", "CloudOriginals.reasonOf", "CloudChunks.ask", "CloudChunks.check", "Rng", "Rng.bytes"):
            self.assertNotIn(path, everything)

    def test_a_host_sets_up_through_bucket_setup(self):
        # Step 8 B: CloudSetup keeps its result types for a host; its steps take a client and a raw key, so only the package calls them.
        for path in ("CloudSetup.probe", "CloudSetup.create", "CloudSetup.writeMarker", "CloudSetup.open", "CloudCode.generate"):
            self.assertIn(path, self.held)
            self.assertNotIn(path, self.host)
        for path in ("BucketSetup()", "BucketSetup.attempt", "SetupAttempt.newKeys", "SetupAttempt.heldBefore", "SetupKeys.discard", "CloudSetup.Probe", "CloudSetup.Created"):
            self.assertIn(path, self.host)

    def test_both_modules_are_read(self):
        self.assertEqual({"kotlin/core", "kotlin/transport-jdk"}, {d.module for d in self.decls})

    def test_every_package_name_the_app_imports_is_on_the_host_list(self):
        # The app compiles against the package and names no marker outside ENTRY_POINT_FILES, so each import of a package declaration
        # is something a host may call: one missing from the list, or held back, is a reading of the sources this script gets wrong
        # (or an app file reaching the package's internals). Which imports are the package's is found by a plain text search for
        # top-level declarations, not by the parser under test.
        listed = {d.file.rsplit("/", 1)[0].replace("/", ".") + "." + d.path: d.marked for d in self.decls if not d.path.endswith("()")}
        declared_in = {d.file.rsplit("/", 1)[0].replace("/", ".") + "." + d.path: d.file.rsplit("/", 1)[1] for d in self.decls}
        # A top-level extension is listed under its receiver (`BackupFinish.shownIfWrittenAt`) and imported by its own name.
        for d in self.decls:
            if d.kind in ("fun", "val", "var") and "." in d.path and f" {d.path}" in d.signature:
                listed.setdefault(d.file.rsplit("/", 1)[0].replace("/", ".") + "." + d.path.rsplit(".", 1)[1], d.marked)
        top = re.compile(r"(?m)^(?:@\S+\s+)*(?:[a-z]+\s+)*(?:class|interface|object|fun|val|var|typealias)\s+(?:<[^>]*>\s*)?(?:[\w?]+\.)?(\w+)")
        tops = set()
        for module in api.MODULES:
            base = api.ROOT / module / api.MAIN
            for f in base.rglob("*.kt"):
                pkg = f.parent.relative_to(base).as_posix().replace("/", ".")
                tops |= {(pkg, m.group(1)) for m in top.finditer(f.read_text(encoding="utf-8"))}
        # The host is the app whose folder holds the package (sealed-bucket/ in the gallery app); the package alone has none to read.
        host = api.ROOT.parent
        if not (host / "app/src/main").is_dir():
            self.skipTest("no host app around the package")
        seen, bad, entry = 0, [], []
        for src in ("app/src/main", "app/src/debug"):
            for f in sorted((host / src).rglob("*.kt")):
                for imp in re.findall(r"(?m)^import\s+(com\.markfoundry\.sealedbucket\.[\w.]+)", f.read_text(encoding="utf-8")):
                    segs = imp.split(".")
                    at = next((i for i in range(len(segs) - 1, 0, -1) if (".".join(segs[:i]), segs[i]) in tops), None)
                    if at is None:
                        continue
                    seen += 1
                    known = [p for p in (".".join(segs[: k + 1]) for k in range(at, len(segs))) if p in listed]
                    rel = f.relative_to(host).as_posix()
                    if ".".join(segs[: at + 1]) not in listed:
                        bad.append(f"{rel}: {imp}")
                    elif listed[known[-1]]:
                        (entry if rel in ENTRY_POINT_FILES else bad).append(f"{rel}: {known[-1]}")
        self.assertEqual([], bad)
        # The exception is for two files that are there and use it: a rename or a move fails here instead of leaving a dead name on the list.
        for rel in ENTRY_POINT_FILES:
            self.assertTrue((host / rel).is_file(), rel)
        self.assertEqual(set(ENTRY_POINT_FILES), {e.split(": ")[0] for e in entry})
        # And it is no wider than the deletion's own declarations.
        outside = [e for e in entry if declared_in[e.split(": ")[1]] not in ENTRY_POINT_AREA and e.split(": ")[1] not in ENTRY_POINT_ALSO]
        self.assertEqual([], outside)
        self.assertGreater(seen, 100)

    def test_the_page_is_current(self):
        page = (api.ROOT / api.PAGE).read_text(encoding="utf-8")
        self.assertEqual(api.page(self.decls), page, "run: python3 -I -B tools/package-api/package_api.py --write")


if __name__ == "__main__":
    unittest.main()
