"""Tests for recommit.py (package-only) on a synthetic project made in the worktree's tmp folder.

The synthetic old repo is also the export source: its trunk holds an app and a `sealed-bucket/`
folder, and the export is `git archive HEAD:sealed-bucket`, as in the README.

Run: python3 -I -B -m unittest discover -s tools/split/test -v

Every file in the synthetic project is harmless text. The commit hook stays on for every
commit made here and is expected to stay silent. A rejected commit is simulated with a stub
git on PATH, and a scanner finding with a stub gitleaks, so nothing real is ever found.
"""

import ast
import importlib.util
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
TOOL = HERE.parent / "recommit.py"
WORKTREE = HERE.parents[2]

sys.dont_write_bytecode = True  # no __pycache__ beside the tool
spec = importlib.util.spec_from_file_location("recommit", TOOL)
rc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rc)

NAME = "Synthetic Builder"
EMAIL = "builder@example.invalid"
REAL_GIT = shutil.which("git")
SPLIT = "2026-12-29T10:00:00+05:30"

# Old layout: (date, files). A file's text is its number, so every file differs.
HISTORY = [
    ("2026-12-24T10:00:00+05:30", ["docs/FORMAT.md", "docs/SHARING.md"]),
    ("2026-12-24T15:00:00+05:30", ["app/src/cloud/Crypto.kt", "app/src/cloud/Index.kt", "app/src/cloud/Ids.kt"]),
    ("2026-12-25T11:00:00+05:30", ["app/src/cloud/Engine.kt", "app/src/cloud/Queue.kt", "app/src/cloud/Pacer.kt"]),
    ("2026-12-25T18:00:00+05:30", ["web/lib/reader.js", "web/lib/stream.js", "web/test/reader.test.js"]),
    ("2026-12-26T09:00:00+05:30", ["app/src/ui/Grid.kt", "app/src/ui/Viewer.kt", "app/src/ui/Theme.kt"]),
    ("2026-12-26T14:00:00+05:30", ["app/src/vault/Vault.kt", "app/src/vault/VaultCrypto.kt"]),
    ("2026-12-27T10:00:00+05:30", ["web/viewer/index.html", "web/viewer/app/main.js"]),
    ("2026-12-27T16:00:00+05:30", ["tools/b2-check/check.mjs", "tools/play/notes.md"]),
    ("2026-12-28T09:00:00+05:30", ["README.md", ".gitignore", "build.sh", "app/build.gradle.kts",
                                   "docs/PRIVACY.md", "site/index.html"]),
    ("2026-12-28T20:00:00+05:30", ["docs/FORMAT.md"]),
]
MOVES = [
    ("docs/FORMAT.md", "sealed-bucket/spec/FORMAT.md"),
    ("docs/SHARING.md", "sealed-bucket/spec/SHARING.md"),
    ("app/src/cloud/Crypto.kt", "sealed-bucket/kotlin/core/Crypto.kt"),
    ("app/src/cloud/Index.kt", "sealed-bucket/kotlin/core/Index.kt"),
    ("app/src/cloud/Ids.kt", "sealed-bucket/kotlin/core/Ids.kt"),
    ("app/src/cloud/Engine.kt", "sealed-bucket/kotlin/engine/Engine.kt"),
    ("app/src/cloud/Queue.kt", "sealed-bucket/kotlin/engine/Queue.kt"),
    ("app/src/cloud/Pacer.kt", "sealed-bucket/kotlin/engine/Pacer.kt"),
    ("web/lib/reader.js", "sealed-bucket/js/lib/reader.js"),
    ("web/lib/stream.js", "sealed-bucket/js/lib/stream.js"),
    ("web/test/reader.test.js", "sealed-bucket/js/test/reader.test.js"),
    ("tools/b2-check/check.mjs", "sealed-bucket/tools/b2-check/check.mjs"),
]
NEW_AT_SPLIT = ["sealed-bucket/README.md", "sealed-bucket/.gitignore", "sealed-bucket/check.sh"]
EXECUTABLE = {"build.sh", "sealed-bucket/check.sh"}
LINK = ("sealed-bucket/js/viewer-lib", "lib")  # a symlink inside the package, to a folder

PKG_ROWS = [
    ("Add format spec", "spec/**", "docs/FORMAT.md docs/SHARING.md", ""),
    ("Add core format", "kotlin/core/**", "app/src/cloud/Crypto.kt app/src/cloud/Index.kt app/src/cloud/Ids.kt", ""),
    ("Add upload engine", "kotlin/engine/**",
     "app/src/cloud/** !app/src/cloud/Crypto.kt !app/src/cloud/Index.kt !app/src/cloud/Ids.kt", ""),
    ("Add JavaScript reader library", "js/**", "web/lib/** web/test/**", ""),
    ("Add b2-check tool", "tools/**", "tools/b2-check/**", ""),
    ("Add check script and README", "README.md .gitignore check.sh", "", "2026-12-29T11:00:00+05:30"),
]
# Three groups of files, three rows: the small package that the build and prove tests use.
TOY_ROWS = [
    ("Add format spec", "spec/**", "docs/FORMAT.md docs/SHARING.md", ""),
    ("Add Kotlin and JavaScript code", "kotlin/** js/**", "app/src/cloud/** web/lib/** web/test/**", ""),
    ("Add tools and project files", "tools/** README.md .gitignore check.sh", "tools/b2-check/**",
     "2026-12-29T11:00:00+05:30"),
]
PKG_ORDER = ["Add core format", "Add upload engine", "Add JavaScript reader library", "Add b2-check tool",
             "Add format spec", "Add check script and README"]
TOY_ORDER = ["Add Kotlin and JavaScript code", "Add format spec", "Add tools and project files"]
# The files of the package, as the export holds them (the link counts as one).
PACKAGE_FILES = 16


def sh(args, cwd=None, env=None, data=None, check=True):
    p = subprocess.run(args, cwd=cwd, env=env, input=data, capture_output=True, text=True)
    if check and p.returncode != 0:
        raise AssertionError(f"{args[:3]} failed: {p.stderr[-400:]}")
    return p


def commit_env(when, email=EMAIL):
    env = os.environ.copy()
    env.update({"GIT_AUTHOR_NAME": NAME, "GIT_AUTHOR_EMAIL": email, "GIT_COMMITTER_NAME": NAME,
                "GIT_COMMITTER_EMAIL": email, "GIT_AUTHOR_DATE": when, "GIT_COMMITTER_DATE": when})
    return env


def commit(repo, paths, subject, when=SPLIT, email=EMAIL, force=False):
    """Every fixture commit runs the hook's scan on the staged set first and commits only on exit 0."""
    sh(["git", "add", *(["-f"] if force else []), "--", *paths], cwd=repo)
    scan = sh(["gitleaks", "protect", "--staged", "--config", rc.HOOK_CONFIG, "--no-banner", "--redact"],
              cwd=repo, check=False)
    if scan.returncode != 0:
        raise AssertionError(f"staged scan exit {scan.returncode} in a fixture repo; nothing committed")
    sh(["git", "commit", "-q", "-m", subject], cwd=repo, env=commit_env(when, email))


def tool(*args, env=None):
    p = subprocess.run([sys.executable, "-I", str(TOOL), *map(str, args)], capture_output=True, text=True,
                       env=env or os.environ.copy())
    return p.returncode, p.stdout + p.stderr


def manifest_text(pkg=PKG_ROWS):
    lines = ["# synthetic manifest"]
    lines += ["\t".join(("sealed-bucket", *r)) for r in pkg]
    return "\n".join(lines) + "\n"


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    return path


class Fixture:
    """The synthetic old repo, the export of its package folder at the moved commit, a path map and a manifest."""

    def __init__(self):
        (WORKTREE / "tmp").mkdir(exist_ok=True)
        self.root = Path(tempfile.mkdtemp(prefix="recommit-test-", dir=WORKTREE / "tmp"))
        self.old = self.root / "old"
        sh(["git", "init", "-q", "-b", "main", str(self.old)])
        sh(["git", "config", "user.name", NAME], cwd=self.old)
        sh(["git", "config", "user.email", EMAIL], cwd=self.old)
        number = 0
        for when, paths in HISTORY:
            for p in paths:
                number += 1
                text = "#!/bin/sh\necho synthetic\n" if p in EXECUTABLE else f"Synthetic text {number}.\n"
                f = write(self.old / p, text)
                if p in EXECUTABLE:
                    f.chmod(0o755)
            commit(self.old, paths, f"Add step {number}", when)
        sh(["git", "tag", "split-premove"], cwd=self.old)
        for old, new in MOVES:
            (self.old / new).parent.mkdir(parents=True, exist_ok=True)
            sh(["git", "mv", old, new], cwd=self.old)
        for p in NEW_AT_SPLIT:
            number += 1
            f = write(self.old / p, "#!/bin/sh\necho checks\n" if p in EXECUTABLE else f"Synthetic text {number}.\n")
            if p in EXECUTABLE:
                f.chmod(0o755)
        os.symlink(LINK[1], self.old / LINK[0])
        commit(self.old, NEW_AT_SPLIT + [LINK[0]], "Move the package into its folder", SPLIT)
        diff = sh(["git", "diff", "--name-status", "-M", "split-premove", "HEAD"], cwd=self.old).stdout
        moves = [line.split("\t")[1:] for line in diff.splitlines() if line.startswith("R")]
        self.path_map = write(self.root / "path-map.tsv",
                              "# old\tnew\n" + "".join(f"{a}\t{b}\n" for a, b in moves))
        self.export = self.make_export("export")
        self.manifest = write(self.root / "manifest.tsv", manifest_text())

    def make_export(self, name):
        dest = self.root / name
        dest.mkdir()
        sh(["sh", "-c", f'git -C "{self.old}" archive HEAD:sealed-bucket | tar -x -C "{dest}"'])
        return dest

    def copy_export(self, name):
        dest = self.root / name
        shutil.copytree(self.export, dest, symlinks=True)
        return dest

    def resolved(self, name="resolved.tsv", manifest=None):
        out = self.root / name
        code, text = tool("dates", "--old-repo", self.old, "--ref", "split-premove", "--manifest",
                          manifest or self.manifest, "--export", self.export, "--path-map", self.path_map,
                          "--out", out)
        assert code == 0, text
        return out

    def stub_dir(self, name, script):
        d = self.root / name
        d.mkdir()
        f = write(d / Path(name).name.split("-")[0], script)
        f.chmod(0o755)
        return d

    def stub_env(self, stub, **extra):
        env = os.environ.copy()
        env["PATH"] = f"{stub}{os.pathsep}{env['PATH']}"
        env.update(extra)
        return env


FX = None


def setUpModule():
    global FX
    FX = Fixture()


def tearDownModule():
    if FX is not None:
        shutil.rmtree(FX.root)


def head_count(repo):
    p = sh(["git", "rev-list", "--count", "HEAD"], cwd=repo, check=False)
    return int(p.stdout) if p.returncode == 0 else 0


class SubjectRules(unittest.TestCase):
    def test_good_subjects_pass(self):
        for s in ("Add format spec", "Fix pacing after a pause", "Move engine to the package",
                  "Remove the old check", "Rename the core module", "Use sealed-bucket as a submodule",
                  "Add " + "x" * 56):
            self.assertEqual(rc.subject_problems(s), [], s)

    def test_each_rule_bites(self):
        cases = {
            "Add " + "x" * 57: "longer than",
            "Add format spec.": "full stop",
            "Add spec \u2014 and vectors": "dash",
            "Add spec \u2013 and vectors": "dash",
            "Added format spec": "does not start",
            "Update format spec": "does not start",
            "add format spec": "does not start",
            "Add": "does not start",
            "Add  format spec": "extra spaces",
            "Add " + "gener" + "ated notes": "names a tool",
            "Add notes from " + "Cla" + "ude": "names a tool",
        }
        for subject, why in cases.items():
            problems = rc.subject_problems(subject)
            self.assertTrue(any(why in p for p in problems), f"{subject!r}: {problems}")

    def test_manifest_rejects_a_bad_subject(self):
        bad = [("Added format spec",) + PKG_ROWS[0][1:]] + PKG_ROWS[1:]
        path = write(FX.root / "bad-subject.tsv", manifest_text(pkg=bad))
        code, text = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(code, 2)
        self.assertIn("does not start", text)


class ManifestRules(unittest.TestCase):
    def check(self, rows_pkg, needle, code=2):
        path = write(FX.root / "m-rule.tsv", manifest_text(pkg=rows_pkg))
        got, text = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(got, code, text)
        self.assertIn(needle, text)

    def test_a_row_without_a_date_source_fails(self):
        self.check([PKG_ROWS[0][:2] + ("", "")] + PKG_ROWS[1:], "has no date")

    def test_a_bad_fixed_date_fails(self):
        self.check([PKG_ROWS[0][:3] + ("2026-12-29",)] + PKG_ROWS[1:], "not ISO 8601 with an offset")

    def test_a_folder_glob_needs_stars(self):
        self.check([("Add format spec", "spec/", "docs/FORMAT.md docs/SHARING.md", "")] + PKG_ROWS[1:],
                   "ends with a slash")

    def test_a_row_for_another_repo_is_refused(self):
        text = manifest_text(pkg=PKG_ROWS) + "\t".join(("gallery-app", *PKG_ROWS[0])) + "\n"
        path = write(FX.root / "app-row.tsv", text)
        code, out = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(code, 2, out)
        self.assertIn("this tool makes only sealed-bucket", out)

    def test_root_and_submodule_lines_are_refused(self):
        root = write(FX.root / "root-line.tsv", "@root\tsealed-bucket\tsealed-bucket\n" + manifest_text())
        code, out = tool("coverage", "--export", FX.export, "--manifest", root)
        self.assertEqual(code, 2, out)
        self.assertIn("@root lines are not supported", out)
        sub = PKG_ROWS + [("Use the package as a submodule", "submodule:sealed-bucket", "", "2026-12-29T12:00:00+05:30")]
        path = write(FX.root / "submodule-row.tsv", manifest_text(pkg=sub))
        code, out = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(code, 2, out)
        self.assertIn("submodule rows are not made by this tool", out)

    def test_path_map_composes_moves(self):
        f = write(FX.root / "chain.tsv", "# moves\na/x.txt\tb/x.txt\nb/x.txt\tc/x.txt\nd.txt\te.txt\n")
        self.assertEqual(rc.load_path_map(f), {"c/x.txt": "a/x.txt", "e.txt": "d.txt"})


class Coverage(unittest.TestCase):
    def test_every_file_in_exactly_one_row(self):
        code, text = tool("coverage", "--export", FX.export, "--manifest", FX.manifest)
        self.assertEqual(code, 0, text)
        self.assertIn(f"sealed-bucket: {PACKAGE_FILES} files in 6 rows", text)
        self.assertIn(f"every one of {PACKAGE_FILES} files", text)

    def test_an_unmatched_file_fails(self):
        pkg = PKG_ROWS[:5] + [("Add check script and README", "README.md .gitignore", "", PKG_ROWS[5][3])]
        path = write(FX.root / "unmatched.tsv", manifest_text(pkg=pkg))
        code, text = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(code, 1)
        self.assertIn("sealed-bucket: check.sh: matched by no row", text)

    def test_a_double_matched_file_fails(self):
        pkg = PKG_ROWS[:4] + [("Add b2-check tool", "tools/** js/test/**", "tools/b2-check/**", "")] + PKG_ROWS[5:]
        path = write(FX.root / "double.tsv", manifest_text(pkg=pkg))
        code, text = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(code, 1)
        self.assertIn("sealed-bucket: js/test/reader.test.js: matched by more than one row", text)

    def test_a_row_that_matches_nothing_fails(self):
        pkg = PKG_ROWS + [("Add nothing at all", "nothing/**", "", "2026-12-29T11:30:00+05:30")]
        path = write(FX.root / "empty.tsv", manifest_text(pkg=pkg))
        code, text = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(code, 1)
        self.assertIn("matches no file", text)

    def test_a_bare_folder_name_fails(self):
        pkg = PKG_ROWS[:3] + [("Add JavaScript reader library", "js", "web/lib/** web/test/**", "")] + PKG_ROWS[4:]
        path = write(FX.root / "bare.tsv", manifest_text(pkg=pkg))
        code, text = tool("coverage", "--export", FX.export, "--manifest", path)
        self.assertEqual(code, 1)
        self.assertIn("names a folder", text)

    def test_exclusions_split_a_folder(self):
        f = rc.Row(1, "r", "Add x", ["a/**", "!a/b/**"], [], "")
        self.assertTrue(rc.matches("a/c.txt", f))
        self.assertTrue(rc.matches("a/.hidden", f))
        self.assertFalse(rc.matches("a/b/c.txt", f))
        self.assertFalse(rc.matches("ab/c.txt", f))

    def test_a_planted_untracked_file_fails(self):
        export = FX.copy_export("export-planted-props")
        write(export / "local.properties", "sdk.dir=/nowhere\n")
        code, text = tool("coverage", "--export", export, "--manifest", FX.manifest)
        self.assertEqual(code, 1)
        self.assertIn("local.properties: a file that must stay untracked", text)

    def test_an_export_with_gitmodules_fails(self):
        export = FX.copy_export("export-gitmodules")
        write(export / ".gitmodules", "synthetic\n")
        code, text = tool("coverage", "--export", export, "--manifest", FX.manifest)
        self.assertEqual(code, 1)
        self.assertIn("the package has no submodules", text)

    def test_the_whole_tree_instead_of_the_folder_fails(self):
        whole = FX.root / "export-whole"
        whole.mkdir()
        sh(["sh", "-c", f'git -C "{FX.old}" archive HEAD | tar -x -C "{whole}"'])
        code, text = tool("coverage", "--export", whole, "--manifest", FX.manifest)
        self.assertEqual(code, 1)
        self.assertIn("sealed-bucket: app/src/ui/Grid.kt: matched by no row", text)

    def test_the_link_is_one_entry(self):
        tree = rc.list_tree(FX.export)
        self.assertEqual(tree["js/viewer-lib"], "link")
        self.assertEqual(tree["check.sh"], "exec")
        self.assertFalse(any(p.startswith("js/viewer-lib/") for p in tree))


class Dates(unittest.TestCase):
    def table(self, manifest, export=None, path_map=None):
        return tool("dates", "--old-repo", FX.old, "--ref", "split-premove", "--manifest", manifest,
                    "--export", export or FX.export, "--path-map", path_map or FX.path_map)

    def rows(self, text):
        out = []
        for line in text.splitlines():
            cells = line.split("\t")
            if len(cells) in (3, 4):
                out.append((cells[0], cells[1], cells[2]))
        return out

    def test_dates_come_from_old_paths_and_ascend(self):
        code, text = self.table(FX.manifest)
        self.assertEqual(code, 0, text)
        rows = self.rows(text)
        self.assertEqual([r[2] for r in rows], PKG_ORDER)
        dates = {r[2]: r[1] for r in rows}
        self.assertEqual(dates["Add format spec"], "2026-12-28T20:00:00+05:30")
        self.assertEqual(dates["Add core format"], "2026-12-24T15:00:00+05:30")
        self.assertEqual(dates["Add upload engine"], "2026-12-25T11:00:00+05:30")
        self.assertEqual(dates["Add b2-check tool"], "2026-12-27T16:00:00+05:30")
        self.assertEqual(dates["Add check script and README"], "2026-12-29T11:00:00+05:30")
        parsed = [rc.parse_date(r[1]) for r in rows]
        self.assertEqual(parsed, sorted(parsed))
        self.assertNotIn("clamped", text)

    def test_the_old_repo_is_the_export_source_and_the_moves_are_after_the_ref(self):
        # The export comes from HEAD of the same repository the dates are read from, where every file
        # now sits under sealed-bucket/. The dates still come from split-premove, before the moves.
        head = sh(["git", "log", "-1", "--format=%aI"], cwd=FX.old).stdout.strip()
        self.assertEqual(rc.parse_date(head), rc.parse_date(SPLIT))
        code, text = self.table(FX.manifest)
        self.assertEqual(code, 0, text)
        self.assertNotIn(SPLIT, text)

    def test_equal_dates_keep_manifest_order(self):
        # Crypto, Index and Ids were committed together; the manifest lists Index and Ids first.
        pkg = [PKG_ROWS[0],
               ("Add index and ids", "kotlin/core/Index.kt kotlin/core/Ids.kt",
                "app/src/cloud/Index.kt app/src/cloud/Ids.kt", ""),
               ("Add crypto", "kotlin/core/Crypto.kt", "app/src/cloud/Crypto.kt", "")] + PKG_ROWS[2:]
        path = write(FX.root / "ties.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 0, text)
        got = [r[2] for r in self.rows(text)]
        self.assertLess(got.index("Add index and ids"), got.index("Add crypto"))
        dates = {r[2]: r[1] for r in self.rows(text)}
        self.assertEqual(dates["Add index and ids"], dates["Add crypto"])

    def test_an_early_row_moves_up_and_later_rows_are_clamped(self):
        pkg = [PKG_ROWS[0][:3] + ("early",)] + PKG_ROWS[1:]
        path = write(FX.root / "early.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 0, text)
        got = [(r[2], r[1]) for r in self.rows(text)]
        self.assertEqual(got[0], ("Add format spec", "2026-12-28T20:00:00+05:30"))
        self.assertEqual(got[1][0], "Add core format")
        for subject, when in got[1:5]:
            self.assertEqual(when, "2026-12-28T20:00:00+05:30", subject)
        self.assertEqual(got[5], ("Add check script and README", "2026-12-29T11:00:00+05:30"))
        self.assertIn("Add core format\tclamped up from 2026-12-24T15:00:00+05:30", text)
        self.assertNotIn("Add check script and README\tclamped", text)

    def test_no_row_is_dated_before_its_own_work(self):
        pkg = [PKG_ROWS[0], PKG_ROWS[1][:3] + ("2026-12-24T09:00:00+05:30",)] + PKG_ROWS[2:]
        path = write(FX.root / "too-early.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 1)
        self.assertIn("is before its last real work", text)

    def test_a_later_fixed_date_is_kept(self):
        pkg = [PKG_ROWS[0], PKG_ROWS[1][:3] + ("2026-12-24T16:00:00+05:30",)] + PKG_ROWS[2:]
        path = write(FX.root / "later.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 0, text)
        self.assertIn(("sealed-bucket", "2026-12-24T16:00:00+05:30", "Add core format"), self.rows(text))

    def test_old_globs_that_match_nothing_fail(self):
        pkg = [PKG_ROWS[0][:2] + ("docs/NOPE.md", "")] + PKG_ROWS[1:]
        path = write(FX.root / "nope.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 1)
        self.assertIn("old globs match no file", text)

    def test_path_map_check_passes(self):
        # README.md and .gitignore exist at the top at split-premove (the app's own); the package's
        # copies are new at the split. A lookup without the sealed-bucket/ prefix would call them
        # files with history that the row has no old globs for.
        code, text = self.table(FX.manifest)
        self.assertEqual(code, 0, text)

    def test_dates_need_the_export_and_the_path_map(self):
        code, text = tool("dates", "--old-repo", FX.old, "--ref", "split-premove", "--manifest", FX.manifest)
        self.assertEqual(code, 2)
        self.assertIn("--export", text)

    def test_a_moved_file_outside_its_old_globs_fails(self):
        pkg = PKG_ROWS[:2] + [("Add upload engine", "kotlin/engine/**",
                               "app/src/cloud/Engine.kt app/src/cloud/Queue.kt", "")] + PKG_ROWS[3:]
        path = write(FX.root / "missing-old.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 1)
        self.assertIn("kotlin/engine/Pacer.kt was app/src/cloud/Pacer.kt", text)

    def test_old_globs_that_reach_an_app_file_fail(self):
        pkg = [("Add format spec", "spec/**", "docs/**", "")] + PKG_ROWS[1:]
        path = write(FX.root / "leak-app.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 1)
        self.assertIn("old globs reach docs/PRIVACY.md, which is not a file of the package", text)

    def test_old_globs_that_reach_another_row_fail(self):
        pkg = [("Add format spec", "spec/**", "docs/FORMAT.md docs/SHARING.md app/src/cloud/Pacer.kt", "")] + PKG_ROWS[1:]
        path = write(FX.root / "leak-row.tsv", manifest_text(pkg=pkg))
        code, text = self.table(path)
        self.assertEqual(code, 1)
        self.assertIn("old globs reach app/src/cloud/Pacer.kt, a file of line 4", text)

    def test_resolved_manifest_has_final_order_and_dates(self):
        out = FX.resolved("resolved-check.tsv")
        m = rc.load_manifest(out)
        self.assertEqual([r.subject for r in m.rows], PKG_ORDER)
        self.assertTrue(all(rc.parse_date(r.when) for r in m.rows))
        self.assertEqual({r.repo for r in m.rows}, {"sealed-bucket"})


def gitleaks_stub(code, report):
    body = json.dumps(report)
    return ("#!/bin/sh\n[ \"$1\" = version ] && { echo stub; exit 0; }\n"
            "while [ $# -gt 0 ]; do [ \"$1\" = --report-path ] && R=\"$2\"; shift; done\n"
            + (f"printf '%s' '{body}' > \"$R\"\n" if report is not None else "")
            + f"exit {code}\n")


class Prescan(unittest.TestCase):
    def test_the_synthetic_export_is_clean(self):
        code, text = tool("prescan", "--export", FX.export)
        self.assertEqual(code, 0, text)
        self.assertIn("gitleaks hook config: 0 finding(s)", text)
        self.assertIn("gitleaks default rules: 0 finding(s)", text)

    def test_a_finding_fails_and_prints_only_where(self):
        finding = [{"RuleID": "synthetic-rule", "File": "spec/FORMAT.md", "StartLine": 3,
                    "Secret": "REDACTED", "Match": "REDACTED"}]
        stub = FX.stub_dir("gitleaks-finding", gitleaks_stub(1, finding))
        code, text = tool("prescan", "--export", FX.export, env=FX.stub_env(stub))
        self.assertEqual(code, 1, text)
        self.assertIn("rule synthetic-rule, file spec/FORMAT.md, line 3", text)
        self.assertNotIn("REDACTED", text)

    def test_an_unusable_scan_fails_closed(self):
        cases = {"gitleaks-crash": (2, None), "gitleaks-liar": (0, [{"RuleID": "x", "File": "y"}]),
                 "gitleaks-empty": (1, [])}
        for name, (code, report) in cases.items():
            stub = FX.stub_dir(name, gitleaks_stub(code, report))
            got, text = tool("prescan", "--export", FX.export, env=FX.stub_env(stub))
            self.assertEqual(got, 1, f"{name}: {text}")
            self.assertIn("no usable result", text, name)

    def test_scanner_control_files_and_allow_markers_fail(self):
        export = FX.copy_export("export-scanner")
        write(export / ".gitleaksignore", "synthetic\n")
        write(export / "kotlin" / "gitleaks.toml", "synthetic\n")
        write(export / "notes.md", "a line # " + "gitleaks" + ":allow\n")
        code, text = tool("prescan", "--export", export)
        self.assertEqual(code, 1)
        self.assertIn(".gitleaksignore: changes what the secret scanner reports", text)
        self.assertIn("kotlin/gitleaks.toml: changes what the secret scanner reports", text)
        self.assertIn("notes.md: holds an inline scanner allow marker", text)


class Built(unittest.TestCase):
    """The small package (three rows) built once with the hook on, then proved."""

    @classmethod
    def setUpClass(cls):
        cls.manifest = write(FX.root / "toy.tsv", manifest_text(pkg=TOY_ROWS))
        cls.resolved = FX.resolved("resolved-toy.tsv", manifest=cls.manifest)
        cls.pkg = FX.root / "out" / "sealed-bucket"
        cls.log = tool("build", "--export", FX.export, "--manifest", cls.resolved, "--dest", cls.pkg,
                       "--identity-repo", FX.old)

    def prove(self, *extra, export=None, repo=None, manifest=None, env=None):
        return tool("prove", "--export", export or FX.export, "--manifest", manifest or self.resolved,
                    "--repo", repo or self.pkg, "--identity-repo", FX.old, "--old-repo", FX.old,
                    "--ref", "HEAD", *extra, env=env)

    def test_prove_needs_the_tested_commit(self):
        code, text = tool("prove", "--export", FX.export, "--manifest", self.resolved, "--repo", self.pkg,
                          "--identity-repo", FX.old)
        self.assertEqual(code, 2)
        self.assertIn("--old-repo", text)

    def test_prove_needs_the_resolved_manifest(self):
        code, text = self.prove(manifest=FX.manifest)
        self.assertEqual(code, 2, text)
        self.assertIn("rows without a resolved date", text)

    def test_the_build_passes_and_the_hook_stays_silent(self):
        code, text = self.log
        self.assertEqual(code, 0, text)
        self.assertNotIn("rejected", text)
        self.assertNotIn("ecret", text)
        self.assertNotIn("BLOCKED", text.upper())
        self.assertIn("sealed-bucket: 3 commits", text)

    def test_the_hook_was_on(self):
        hooks = sh(["git", "rev-parse", "--git-path", "hooks"], cwd=self.pkg).stdout.strip()
        self.assertEqual(os.path.realpath(hooks), os.path.realpath(rc.HOOKS_DIR))

    def test_commits_follow_the_resolved_order_dates_and_identity(self):
        m = rc.load_manifest(self.resolved)
        log = sh(["git", "log", "--reverse", "--format=%s%x09%aI%x09%cI%x09%an %ae %cn %ce"], cwd=self.pkg)
        got = [line.split("\t") for line in log.stdout.strip().splitlines()]
        self.assertEqual([g[0] for g in got], TOY_ORDER)
        self.assertEqual([g[0] for g in got], [r.subject for r in m.rows])
        for g, r in zip(got, m.rows):
            self.assertEqual(rc.parse_date(g[1]), rc.parse_date(r.when))
            self.assertEqual(rc.parse_date(g[2]), rc.parse_date(r.when))
            self.assertEqual(g[3], f"{NAME} {EMAIL} {NAME} {EMAIL}")

    def test_modes_and_links_survive(self):
        tree = sh(["git", "ls-tree", "-r", "HEAD"], cwd=self.pkg).stdout
        modes = {line.split("\t")[1]: line.split()[0] for line in tree.splitlines()}
        self.assertEqual(modes["js/viewer-lib"], "120000")
        self.assertEqual(modes["check.sh"], "100755")
        self.assertEqual(modes["README.md"], "100644")
        self.assertEqual(len(modes), PACKAGE_FILES)

    def test_prove_passes(self):
        code, text = self.prove()
        self.assertEqual(code, 0, text)
        self.assertIn("export equals HEAD:sealed-bucket: yes", text)
        self.assertIn("tree of HEAD equals the export: yes", text)
        self.assertIn("one identity on every commit: yes", text)
        self.assertIn("all checks passed", text)

    def test_a_changed_file_fails_the_tree_proof(self):
        export = FX.copy_export("export-changed")
        write(export / "spec" / "FORMAT.md", "Changed text.\n")
        code, text = self.prove(export=export)
        self.assertEqual(code, 1)
        self.assertIn("sealed-bucket: tree differs", text)
        self.assertIn("M\tspec/FORMAT.md", text)
        self.assertIn("the export is not the tree of HEAD:sealed-bucket", text)

    def test_a_lost_exec_bit_fails_the_tree_proof(self):
        export = FX.copy_export("export-mode")
        (export / "check.sh").chmod(0o644)
        code, text = self.prove(export=export)
        self.assertEqual(code, 1)
        self.assertIn("sealed-bucket: tree differs", text)
        self.assertIn("M\tcheck.sh", text)

    def test_a_lost_link_fails_the_tree_proof(self):
        export = FX.copy_export("export-link")
        (export / LINK[0].removeprefix("sealed-bucket/")).unlink()
        write(export / LINK[0].removeprefix("sealed-bucket/"), LINK[1])
        code, text = self.prove(export=export)
        self.assertEqual(code, 1)
        self.assertIn("sealed-bucket: tree differs", text)
        self.assertIn("js/viewer-lib", text)

    def copy(self, name):
        dest = FX.root / name
        shutil.copytree(self.pkg.parent, dest, symlinks=True)
        return dest / "sealed-bucket"

    def test_a_planted_local_properties_fails_the_ignore_check(self):
        pkg = self.copy("planted")
        write(pkg / "local.properties", "sdk.dir=/nowhere\n")
        commit(pkg, ["local.properties"], "Add local settings", force=True)
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1)
        self.assertIn("sealed-bucket: ignore: local.properties: a file that must stay untracked", text)

    def test_banned_words_and_a_second_identity_fail(self):
        pkg = self.copy("words")
        write(pkg / "spec" / "NOTES.md", "Notes.\n")
        commit(pkg, ["spec/NOTES.md"], "Add " + "gener" + "ated notes", email="other@example.invalid")
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1)
        self.assertIn("names a tool or a co-author", text)
        self.assertIn("sealed-bucket: identity: 1 of 4 commits do not carry", text)


    # ---- prove fails, one reason at a time, on copies of the built repo

    def amend(self, repo, paths, author=None, committer_email=EMAIL):
        """Rewrite the last commit (same subject and dates), so only the one thing under test differs."""
        when = rc.load_manifest(self.resolved).rows[-1].when
        sh(["git", "add", "--", *paths], cwd=repo)
        scan = sh(["gitleaks", "protect", "--staged", "--config", rc.HOOK_CONFIG, "--no-banner", "--redact"],
                  cwd=repo, check=False)
        self.assertEqual(scan.returncode, 0)
        args = ["git", "commit", "-q", "--amend", "--no-edit"] + ([f"--author={author}"] if author else [])
        sh(args, cwd=repo, env=commit_env(when, committer_email))

    def test_one_changed_byte_in_the_built_tree_fails(self):
        pkg = self.copy("one-byte")
        text = (pkg / "README.md").read_text()
        (pkg / "README.md").write_text(text[:-2] + "X\n")
        self.amend(pkg, ["README.md"])
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1, text)
        self.assertIn("sealed-bucket: tree differs", text)
        self.assertIn("M\tREADME.md", text)
        self.assertIn("one identity on every commit: yes", text)

    def test_a_file_missing_from_the_manifest_fails(self):
        trimmed = write(FX.root / "uncovered.tsv", self.resolved.read_text().replace(
            "README.md .gitignore check.sh", "README.md .gitignore"))
        code, text = self.prove(manifest=trimmed)
        self.assertEqual(code, 1, text)
        self.assertIn("coverage failed", text)
        self.assertIn("sealed-bucket: check.sh: matched by no row", text)

    def test_a_row_with_no_file_fails(self):
        extra = "sealed-bucket\tAdd an empty step\tempty/**\t\t2026-12-30T10:00:00+05:30\n"
        padded = write(FX.root / "empty-row.tsv", self.resolved.read_text() + extra)
        code, text = self.prove(manifest=padded)
        self.assertEqual(code, 1, text)
        self.assertIn("(Add an empty step): matches no file", text)

    def test_an_empty_commit_fails(self):
        pkg = self.copy("empty-commit")
        sh(["git", "commit", "-q", "--allow-empty", "-m", "Add an empty step"], cwd=pkg,
           env=commit_env("2026-12-30T10:00:00+05:30"))
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1, text)
        self.assertIn("empty: commit", text)
        self.assertIn("changes no path", text)
        self.assertIn("history: 4 commits, the manifest has 3 rows", text)
        self.assertIn("tree of HEAD equals the export: yes", text)

    def test_a_wrong_author_fails(self):
        pkg = self.copy("wrong-author")
        self.amend(pkg, [], author="Other Person <other@example.invalid>")
        self.assertEqual(sh(["git", "log", "-1", "--format=%ae %ce"], cwd=pkg).stdout.strip(),
                         f"other@example.invalid {EMAIL}")
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1, text)
        self.assertIn("sealed-bucket: identity: 1 of 3 commits do not carry the expected author and committer", text)
        self.assertIn("tree of HEAD equals the export: yes", text)

    def test_a_commit_that_is_not_its_row_fails(self):
        pkg = self.copy("not-its-row")
        sh(["git", "commit", "-q", "--amend", "-m", "Add something else"], cwd=pkg,
           env=commit_env("2026-12-29T12:30:00+05:30"))
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1, text)
        self.assertIn("is 'Add something else', row 3 is 'Add tools and project files'", text)
        self.assertIn("is not dated 2026-12-29T11:00:00+05:30 on both lines", text)

    def test_commits_that_swap_the_files_of_two_rows_fail(self):
        swapped = self.resolved.read_text().replace("spec/**", "@@").replace("kotlin/** js/**", "spec/**") \
            .replace("@@", "kotlin/** js/**")
        path = write(FX.root / "swapped.tsv", swapped)
        code, text = self.prove(manifest=path)
        self.assertEqual(code, 1, text)
        self.assertIn("does not change exactly the files of line 2 (Add Kotlin and JavaScript code)", text)
        self.assertIn("tree of HEAD equals the export: yes", text)

    def test_a_wrong_committer_fails(self):
        pkg = self.copy("wrong-committer")
        self.amend(pkg, [], committer_email="other@example.invalid")
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1, text)
        self.assertIn("sealed-bucket: identity: 1 of 3 commits", text)

    def test_a_merge_fails(self):
        pkg = self.copy("merged")
        env = commit_env("2026-12-29T12:00:00+05:30")
        sh(["git", "checkout", "-q", "-b", "side", "HEAD~1"], cwd=pkg)
        write(pkg / "spec" / "SIDE.md", "Side text.\n")
        commit(pkg, ["spec/SIDE.md"], "Add a side file", "2026-12-29T11:30:00+05:30")
        sh(["git", "checkout", "-q", "main"], cwd=pkg)
        # Stop before the merge commit and make it with a plain commit, so the hook runs on it.
        sh(["git", "merge", "-q", "--no-ff", "--no-commit", "side"], cwd=pkg, env=env)
        sh(["git", "commit", "-q", "-m", "Add the side file by merge"], cwd=pkg, env=env)
        code, text = self.prove(repo=pkg)
        self.assertEqual(code, 1, text)
        self.assertIn("is not a plain commit on one line of history", text)

    def stub_git(self, name, effective=None, local=None, remote=None):
        """A git on PATH that hands everything to the real git except these read-only answers, so a
        test never changes core.hooksPath or adds a remote, not even in a scratch copy."""
        script = "#!/bin/sh\n"
        if effective is not None:
            script += ('if [ "$1" = config ] && [ "$2" = --get ] && [ "$3" = core.hooksPath ]; then '
                       f'echo "{effective}"; exit 0; fi\n')
        if local is not None:
            script += ('if [ "$1" = config ] && [ "$2" = --local ] && [ "$3" = --get ] && '
                       f'[ "$4" = core.hooksPath ]; then echo "{local}"; exit 0; fi\n')
        if remote is not None:
            script += f'if [ "$1" = remote ] && [ $# -eq 1 ]; then echo "{remote}"; exit 0; fi\n'
        return FX.stub_dir(name, script + f'exec "{REAL_GIT}" "$@"\n')

    def test_a_hook_that_was_off_fails(self):
        stub = self.stub_git("git-prove-hook-off", effective="/elsewhere")
        code, text = self.prove(env=FX.stub_env(stub))
        self.assertEqual(code, 1, text)
        self.assertIn("sealed-bucket: hook: core.hooksPath is not the hook's folder", text)

    def test_a_repo_that_sets_its_own_hooks_folder_fails(self):
        stub = self.stub_git("git-prove-hook-own", local=rc.HOOKS_DIR)
        code, text = self.prove(env=FX.stub_env(stub))
        self.assertEqual(code, 1, text)
        self.assertIn("sealed-bucket: hook: the repo sets core.hooksPath itself", text)

    def test_a_remote_fails(self):
        stub = self.stub_git("git-prove-remote", remote="origin")
        code, text = self.prove(env=FX.stub_env(stub))
        self.assertEqual(code, 1, text)
        self.assertIn("sealed-bucket: remote: the repo has a remote", text)

    def test_a_folder_that_is_not_a_repo_is_refused(self):
        plain = FX.root / "plain-folder"
        plain.mkdir()
        code, text = self.prove(repo=plain)
        self.assertEqual(code, 2, text)
        self.assertIn("no git repo at", text)

    def test_the_final_tree_is_scanned(self):
        finding = [{"RuleID": "synthetic-rule", "File": "spec/FORMAT.md", "StartLine": 3}]
        stub = FX.stub_dir("gitleaks-final", gitleaks_stub(1, finding))
        code, text = tool("prove", "--export", FX.export, "--manifest", self.resolved, "--repo", self.pkg,
                          "--identity-repo", FX.old, "--old-repo", FX.old, "--ref", "HEAD", env=FX.stub_env(stub))
        self.assertEqual(code, 1, text)
        self.assertIn("(the final tree of sealed-bucket)", text)
        self.assertIn("rule synthetic-rule, file spec/FORMAT.md, line 3", text)

    # ---- the guarantees that hold for every run

    def test_the_built_repo_has_no_remote_and_no_hooks_folder_of_its_own(self):
        self.assertEqual(sh(["git", "remote"], cwd=self.pkg).stdout.strip(), "")
        own = sh(["git", "config", "--local", "--get", "core.hooksPath"], cwd=self.pkg, check=False)
        self.assertNotEqual(own.returncode, 0)

    def test_the_tool_never_pushes_adds_a_remote_skips_the_hook_or_sets_the_hooks_folder(self):
        tree = ast.parse(TOOL.read_text(encoding="utf-8"))
        words = {"push", "fetch", "pull", "clone", "--no-verify", "-n", "--no-hooks"}
        for node in ast.walk(tree):
            if isinstance(node, ast.List):
                parts = [e.value for e in node.elts if isinstance(e, ast.Constant) and isinstance(e.value, str)]
                self.assertFalse(words & set(parts), parts)
                if "remote" in parts:
                    self.assertEqual(parts, ["remote"], "only listing remotes is allowed")
                if "core.hooksPath" in parts:
                    self.assertIn("--get", parts, "core.hooksPath may only be read")
            if isinstance(node, ast.Constant) and isinstance(node.value, str):
                self.assertNotIn("hooksPath=", node.value)
                self.assertNotIn("--no-verify", node.value)


class HookException(unittest.TestCase):
    def test_a_future_time_means_the_hook_skips_its_scan(self):
        f = write(FX.root / "exception-future", "2000\n")
        self.assertTrue(rc.hook_exception_active(f, now=1999))
        self.assertFalse(rc.hook_exception_active(f, now=2000))
        self.assertFalse(rc.hook_exception_active(f, now=2001))

    def test_no_file_or_a_bad_file_means_the_hook_is_on(self):
        self.assertFalse(rc.hook_exception_active(FX.root / "exception-missing", now=1))
        f = write(FX.root / "exception-bad", "soon\n")
        self.assertFalse(rc.hook_exception_active(f, now=1))


class BuildRefusals(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.resolved = FX.resolved("resolved-refusals.tsv")

    def build(self, dest, env=None, manifest=None):
        return tool("build", "--export", FX.export, "--manifest", manifest or self.resolved,
                    "--dest", dest, "--identity-repo", FX.old, env=env)

    def test_a_wrong_email_from_env_config_is_refused(self):
        dest = FX.root / "refused-config" / "sealed-bucket"
        env = os.environ.copy()
        env.update({"GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "user.email",
                    "GIT_CONFIG_VALUE_0": "wrong@example.invalid"})
        code, text = self.build(dest, env=env)
        self.assertEqual(code, 2, text)
        self.assertIn("refused: git config", text)
        self.assertEqual(head_count(dest), 0)

    def test_a_wrong_author_in_env_is_refused(self):
        dest = FX.root / "refused-author" / "sealed-bucket"
        env = os.environ.copy()
        env["GIT_AUTHOR_EMAIL"] = "wrong@example.invalid"
        code, text = self.build(dest, env=env)
        self.assertEqual(code, 2, text)
        self.assertIn("refused: GIT_AUTHOR_EMAIL", text)
        self.assertFalse(dest.exists())

    def test_a_non_empty_dest_is_refused(self):
        dest = FX.root / "busy"
        write(dest / "file.txt", "here\n")
        code, text = self.build(dest)
        self.assertEqual(code, 2)
        self.assertIn("exists and is not empty", text)

    def test_unresolved_dates_are_refused(self):
        code, text = self.build(FX.root / "unresolved" / "sealed-bucket", manifest=FX.manifest)
        self.assertEqual(code, 2)
        self.assertIn("without a resolved date", text)

    def test_backwards_dates_are_refused(self):
        rows = [r[:3] + ("2026-12-29T11:00:00+05:30",) for r in PKG_ROWS]
        rows[1] = rows[1][:3] + ("2026-12-24T11:00:00+05:30",)
        path = write(FX.root / "backwards.tsv", manifest_text(pkg=rows))
        code, text = self.build(FX.root / "backwards" / "sealed-bucket", manifest=path)
        self.assertEqual(code, 2)
        self.assertIn("dates go backwards", text)

    def test_a_row_that_would_make_an_empty_commit_is_refused(self):
        extra = "sealed-bucket\tAdd an empty step\tempty/**\t\t2026-12-30T10:00:00+05:30\n"
        padded = write(FX.root / "empty-row-build.tsv", self.resolved.read_text() + extra)
        dest = FX.root / "empty-row" / "sealed-bucket"
        code, text = self.build(dest, manifest=padded)
        self.assertEqual(code, 1, text)
        self.assertIn("(Add an empty step): matches no file", text)
        self.assertFalse(dest.exists())

    def test_a_hook_that_is_off_is_refused(self):
        stub = FX.stub_dir("git-hooks-off", (
            "#!/bin/sh\n"
            "if [ \"$1\" = config ] && [ \"$2\" = --get ] && [ \"$3\" = core.hooksPath ]; then\n"
            "  echo /elsewhere; exit 0\nfi\n"
            f"exec \"{REAL_GIT}\" \"$@\"\n"))
        dest = FX.root / "hooks-off" / "sealed-bucket"
        code, text = self.build(dest, env=FX.stub_env(stub))
        self.assertEqual(code, 2, text)
        self.assertIn("the commit hook is not on", text)
        self.assertEqual(head_count(dest), 0)

    def test_a_staged_finding_stops_before_the_commit(self):
        finding = json.dumps([{"RuleID": "synthetic-rule", "File": "kotlin/core/Crypto.kt", "StartLine": 2}])
        stub = FX.stub_dir("gitleaks-staged", (
            "#!/bin/sh\n[ \"$1\" = version ] && { echo stub; exit 0; }\nMODE=\"$1\"\n"
            "while [ $# -gt 0 ]; do [ \"$1\" = --report-path ] && R=\"$2\"; shift; done\n"
            f"if [ \"$MODE\" = protect ]; then printf '%s' '{finding}' > \"$R\"; exit 1; fi\n"
            "printf '[]' > \"$R\"; exit 0\n"))
        dest = FX.root / "staged-finding" / "sealed-bucket"
        code, text = self.build(dest, env=FX.stub_env(stub))
        self.assertEqual(code, 1, text)
        self.assertIn("the staged scan found 1 finding(s). Nothing committed.", text)
        self.assertIn("rule synthetic-rule, file kotlin/core/Crypto.kt, line 2", text)
        self.assertEqual(head_count(dest), 0)

    def test_a_rejected_commit_stops_at_once(self):
        counter = FX.root / "commit-calls.txt"
        masked = "S" + "ecret      : " + "ab" + "cd" + "*" * 8
        stub = FX.stub_dir("git-rejects", (
            "#!/bin/sh\n"
            "for a in \"$@\"; do\n"
            "  if [ \"$a\" = commit ]; then\n"
            f"    echo call >> \"{counter}\"\n"
            "    echo '  Secrets found:'\n"
            f"    echo '  {masked}'\n"
            "    echo '  File        : kotlin/core/Crypto.kt  |  Line: 2'\n"
            "    echo '  File        : somewhere/else.txt  |  Line: 9'\n"
            "    exit 1\n"
            "  fi\n"
            "done\n"
            f"exec \"{REAL_GIT}\" \"$@\"\n"))
        dest = FX.root / "rejected" / "sealed-bucket"
        code, text = self.build(dest, env=FX.stub_env(stub))
        self.assertEqual(code, 3, text)
        self.assertIn("the commit was rejected (exit 1). Stopped. Nothing was retried.", text)
        self.assertIn("files named by the hook: kotlin/core/Crypto.kt, (a name not in this row)", text)
        self.assertNotIn("abcd", text)
        self.assertNotIn("somewhere", text)
        self.assertEqual(counter.read_text().count("call"), 1)
        self.assertEqual(head_count(dest), 0)


if __name__ == "__main__":
    unittest.main()
