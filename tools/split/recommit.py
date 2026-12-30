#!/usr/bin/env python3
"""Re-commit the tested package folder into a new repository, one manifest row per commit.

Package-only: the export is the `sealed-bucket/` folder of the tested commit and its root
is the new repository's root. Every commit is a plain `git commit` with the global
pre-commit hook on. Standard library only, run with `python3 -I`. README.md gives the
order and what each gate means. Exit codes: 0 pass, 1 a gate failed, 2 refused or bad
input, 3 a commit was rejected.
"""

import argparse
import datetime as dt
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
from dataclasses import dataclass, field
from pathlib import Path, PurePosixPath

HOOKS_DIR = "/usr/local/share/gitleaks/hooks"
HOOK_CONFIG = "/usr/local/share/gitleaks/gitleaks.toml"
HOOK_EXCEPTION = "/usr/local/share/gitleaks/exception_until"
IDENTITY_REPO = "~/markLab/gallery"
TMP_BASE = Path(__file__).resolve().parents[2] / "tmp" / "recommit"

# The one repository this tool makes, and the folder of the tested commit that holds it.
# The path map speaks in paths of the tested commit, so an export path gets this prefix.
PACKAGE = "sealed-bucket"

VERBS = ("Add", "Fix", "Move", "Remove", "Rename", "Use")
MAX_SUBJECT = 60
DASHES = ("\u2014", "\u2013")
# Built from parts so the tool's own files never hold the words they ban.
BANNED_WORDS = re.compile(
    "|".join(("cla" + "ude", "anthr" + "opic", "co-" + "authored", "gener" + "ated")), re.I)
ALLOW_MARK = b"gitleaks" + b":allow"

# Files that change what the scanner or the hook reports. The hook config also
# skips any path containing "gitleaks.toml", so such a path would never be scanned.
SCANNER_NAMES = {".gitleaksignore", ".gitleaks.toml"}
SCANNER_SUBSTRING = "gitleaks.toml"

# Plan v2 section 7 and the step 12 check: none of these may be tracked.
IGNORED_DIRS = {"tmp", ".build", ".swiftpm", "node_modules", "dist", "target"}
IGNORED_NAMES = {"local.properties", "keystore.properties"}
IGNORED_SUFFIXES = (".jks", ".keystore", ".p12", ".pfx", ".env")

# Variables that would point git somewhere else or change how pathspecs read.
SCRUB_ENV = (
    "GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY",
    "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_LITERAL_PATHSPECS", "GIT_GLOB_PATHSPECS",
    "GIT_NOGLOB_PATHSPECS", "GIT_ICASE_PATHSPECS", "GITLEAKS_CONFIG", "GITLEAKS_CONFIG_TOML",
)
IDENT_ENV = ("GIT_AUTHOR_NAME", "GIT_AUTHOR_EMAIL", "GIT_COMMITTER_NAME", "GIT_COMMITTER_EMAIL")


class Fail(Exception):
    def __init__(self, code, lines=()):
        super().__init__(code)
        self.code = code
        self.lines = [lines] if isinstance(lines, str) else list(lines)


def say(*lines):
    for line in lines:
        print(line, flush=True)


# ---------------------------------------------------------------- processes

def base_env():
    env = {k: v for k, v in os.environ.items() if k not in SCRUB_ENV}
    env["GIT_TERMINAL_PROMPT"] = "0"
    return env


def git(args, cwd=None, env=None, data=None, check=True):
    p = subprocess.run(["git", *args], cwd=cwd, env=env or base_env(), input=data,
                       capture_output=True)
    if check and p.returncode != 0:
        err = p.stderr.decode(errors="replace").strip().splitlines()
        raise Fail(2, f"git {args[0]} failed (exit {p.returncode}): {err[-1] if err else ''}")
    return p


def out(p):
    return p.stdout.decode(errors="replace").strip()


def scratch():
    TMP_BASE.mkdir(parents=True, exist_ok=True)
    return tempfile.TemporaryDirectory(dir=TMP_BASE)


# ---------------------------------------------------------------- manifest

@dataclass(eq=False)
class Row:
    line: int
    repo: str
    subject: str
    new: list
    old: list
    when: str
    date: dt.datetime = None
    own: dt.datetime = None
    files: list = field(default_factory=list)

    @property
    def early(self):
        return self.when == "early"

    def label(self):
        return f"line {self.line} ({self.subject})"


@dataclass
class Manifest:
    rows: list


def subject_problems(subject):
    problems = []
    if len(subject) > MAX_SUBJECT:
        problems.append(f"longer than {MAX_SUBJECT} characters")
    if subject.endswith("."):
        problems.append("ends with a full stop")
    if any(d in subject for d in DASHES):
        problems.append("has a dash character that is not a hyphen")
    words = subject.split(" ")
    if words[0] not in VERBS or len(words) < 2 or not words[1]:
        problems.append("does not start with " + "/".join(VERBS) + " and a space")
    if subject != subject.strip() or "  " in subject:
        problems.append("has extra spaces")
    if BANNED_WORDS.search(subject):
        problems.append("names a tool or a co-author")
    return problems


def parse_date(text):
    try:
        d = dt.datetime.fromisoformat(text)
    except ValueError:
        return None
    return d if d.tzinfo else None


def glob_problems(token):
    g = token[1:] if token.startswith("!") else token
    parts = g.split("/")
    if not g or g.startswith("/") or any(p in ("", ".", "..") for p in parts[:-1]) or parts[-1] in (".", ".."):
        return [f"bad glob {token!r}"]
    if g.endswith("/"):
        return [f"glob {token!r} ends with a slash: write {g}** for a folder"]
    return []


def has_wildcard(g):
    return any(c in g for c in "*?[")


def load_manifest(path):
    rows, problems = [], []
    text = Path(path).read_text(encoding="utf-8")
    for n, raw in enumerate(text.split("\n"), 1):
        if not raw.strip() or raw.startswith("#"):
            continue
        if "\r" in raw:
            problems.append(f"line {n}: carriage return")
            continue
        cells = raw.split("\t")
        if cells[0].startswith("@"):
            problems.append(f"line {n}: {cells[0]} lines are not supported: the export is the {PACKAGE} folder "
                            "and its root is the repo's root")
            continue
        if len(cells) == 4:
            cells.append("")
        if len(cells) != 5:
            problems.append(f"line {n}: needs 4 or 5 tab-separated fields, has {len(cells)}")
            continue
        repo, subject, new, old, when = cells
        row = Row(n, repo, subject, new.split(), old.split(), when.strip())
        where = f"line {n}"
        if repo != PACKAGE:
            problems.append(f"{where}: repo {repo!r}: this tool makes only {PACKAGE}, the app stays in its own repo")
        problems += [f"{where}: subject {p}" for p in subject_problems(subject)]
        if not [g for g in row.new if not g.startswith("!")]:
            problems.append(f"{where}: no new globs")
        if any(g.startswith("submodule:") for g in row.new):
            problems.append(f"{where}: submodule rows are not made by this tool: the gallery commit is done by hand")
        for g in row.new + row.old:
            problems += [f"{where}: {p}" for p in glob_problems(g)]
        if row.old and not [g for g in row.old if not g.startswith("!")]:
            problems.append(f"{where}: old globs are all exclusions")
        if row.when and row.when != "early" and not parse_date(row.when):
            problems.append(f"{where}: fixed date {row.when!r} is not ISO 8601 with an offset")
        if not row.old and not parse_date(row.when):
            problems.append(f"{where}: no old globs and no fixed date, so the row has no date")
        if row.early and not row.old:
            problems.append(f"{where}: an early row needs old globs")
        rows.append(row)
    if not rows:
        problems.append("the manifest has no rows")
    if problems:
        raise Fail(2, ["manifest: " + p for p in problems])
    return Manifest(rows)


def write_manifest(m, path, order):
    lines = ["# Resolved by recommit.py dates. Rows are in commit order with final dates."]
    for r in order:
        lines.append("\t".join((r.repo, r.subject, " ".join(r.new), " ".join(r.old), r.date.isoformat())))
    Path(path).write_text("\n".join(lines) + "\n", encoding="utf-8")


# ---------------------------------------------------------------- export and coverage

def list_tree(root):
    """Map each path under root to 'file', 'exec' or 'link'. A symlink to a folder is one entry."""
    root = Path(root)
    if not root.is_dir():
        raise Fail(2, f"no such folder: {root}")
    found, odd = {}, []
    for dirpath, dirnames, filenames in os.walk(root):
        here = Path(dirpath)
        for name in list(dirnames) + filenames:
            full = here / name
            rel = full.relative_to(root).as_posix()
            if name == ".git":
                odd.append(f"{rel}: a .git entry; export with git archive, not from a checkout")
                if name in dirnames:
                    dirnames.remove(name)
                continue
            mode = os.lstat(full).st_mode
            if stat.S_ISLNK(mode):
                found[rel] = "link"
                if name in dirnames:
                    dirnames.remove(name)
            elif stat.S_ISREG(mode):
                found[rel] = "exec" if mode & 0o111 else "file"
            elif not stat.S_ISDIR(mode):
                odd.append(f"{rel}: not a file, folder or symlink")
    if odd:
        raise Fail(2, odd)
    return found


def ignore_problem(path):
    parts = path.split("/")
    name = parts[-1]
    if any(p in IGNORED_DIRS for p in parts[:-1]):
        return "inside a folder that must stay untracked"
    if name in IGNORED_NAMES or name.endswith(IGNORED_SUFFIXES):
        return "a file that must stay untracked"
    if any(p.startswith(".work.") for p in parts):
        return "a deploy work folder"
    return None


def scanner_problem(path):
    name = path.rsplit("/", 1)[-1]
    if name in SCANNER_NAMES or SCANNER_SUBSTRING in path:
        return "changes what the secret scanner reports"
    return None


def matches(path, row):
    p = PurePosixPath(path)
    pos = [g for g in row.new if not g.startswith("!")]
    neg = [g[1:] for g in row.new if g.startswith("!")]
    return any(p.full_match(g) for g in pos) and not any(p.full_match(g) for g in neg)


def folder_names(paths):
    names = set()
    for p in paths:
        parts = p.split("/")
        for i in range(1, len(parts)):
            names.add("/".join(parts[:i]))
    return names


def coverage(m, export):
    """Give each row its files. Returns (tree, problems); tree maps export path to kind."""
    tree = list_tree(export)
    problems = []
    for path in sorted(tree):
        if path == ".gitmodules" or path.endswith("/.gitmodules"):
            problems.append(f"{path}: the package has no submodules, so no .gitmodules")
        why = ignore_problem(path)
        if why:
            problems.append(f"{path}: {why}")
    for row in m.rows:
        row.files = []
    folders = folder_names(tree)
    for row in m.rows:
        for g in row.new:
            bare = g.lstrip("!")
            if not has_wildcard(bare) and bare in folders:
                problems.append(f"{row.label()}: glob {g!r} names a folder: write {bare}/**")
    for rel in sorted(tree):
        hits = [r for r in m.rows if matches(rel, r)]
        if not hits:
            problems.append(f"{PACKAGE}: {rel}: matched by no row")
        elif len(hits) > 1:
            problems.append(f"{PACKAGE}: {rel}: matched by more than one row: "
                            + ", ".join(f"line {r.line}" for r in hits))
        else:
            hits[0].files.append(rel)
    for row in m.rows:
        if not row.files:
            problems.append(f"{row.label()}: matches no file")
    if not tree:
        problems.append(f"{PACKAGE}: no files in the export")
    return tree, problems


# ---------------------------------------------------------------- secret scan

def run_gitleaks(target, cwd, config, label):
    """Run one gitleaks scan. Returns findings as (rule, file, line, commit). Fails closed."""
    exe = shutil.which("gitleaks", path=base_env().get("PATH"))
    if not exe:
        raise Fail(2, "gitleaks is not on PATH")
    with scratch() as td:
        report = Path(td) / "report.json"
        cmd = [exe, *target, "--no-banner", "--no-color", "--redact", "--log-level", "error",
               "--exit-code", "1", "--report-format", "json", "--report-path", str(report)]
        if config:
            cmd += ["--config", config]
        p = subprocess.run(cmd, cwd=cwd, env=base_env(), capture_output=True)
        try:
            data = json.loads(report.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            data = None
    usable = isinstance(data, list) and p.returncode in (0, 1) and (p.returncode == 0) == (len(data) == 0)
    if not usable:
        raise Fail(1, f"gitleaks {label}: no usable result (exit {p.returncode}), treated as a finding")
    return [(str(d.get("RuleID")), str(d.get("File")), str(d.get("StartLine")), str(d.get("Commit", ""))[:12])
            for d in data]


def scan_passes(target, cwd, what):
    """Both scans of plan v2 5.2: the hook's config, then the default rules."""
    problems = []
    for config, label in ((HOOK_CONFIG, "hook config"), (None, "default rules")):
        found = run_gitleaks(target, cwd, config, f"{label} on {what}")
        say(f"  gitleaks {label}: {len(found)} finding(s) ({what})")
        problems += [f"gitleaks {label}: rule {r}, file {f}, line {ln}" + (f", commit {c}" if c else "")
                     for r, f, ln, c in found]
    return problems


def prescan(export):
    tree = list_tree(export)
    problems = []
    for path, kind in sorted(tree.items()):
        why = scanner_problem(path)
        if why:
            problems.append(f"{path}: {why}")
        if kind != "link" and ALLOW_MARK in (Path(export) / path).read_bytes():
            problems.append(f"{path}: holds an inline scanner allow marker")
    v = subprocess.run([shutil.which("gitleaks", path=base_env().get("PATH")) or "gitleaks", "version"],
                       capture_output=True, env=base_env())
    say(f"prescan: {len(tree)} files, gitleaks {out(v) or 'unknown'}")
    problems += scan_passes(["dir", "."], export, "the export")
    return problems


# ---------------------------------------------------------------- dates

def pathspecs(globs):
    return [f":(exclude,glob){g[1:]}" if g.startswith("!") else f":(glob){g}" for g in globs]


def old_match(path, globs):
    p = PurePosixPath(path)
    pos = [g for g in globs if not g.startswith("!")]
    neg = [g[1:] for g in globs if g.startswith("!")]
    return any(p.full_match(g) for g in pos) and not any(p.full_match(g) for g in neg)


def load_path_map(path):
    """Compose the moves in file order. Returns final path -> path at the old ref."""
    current = {}
    for n, raw in enumerate(Path(path).read_text(encoding="utf-8").split("\n"), 1):
        if not raw.strip() or raw.startswith("#"):
            continue
        cells = raw.split("\t")
        if len(cells) != 2 or not all(cells):
            raise Fail(2, f"path map line {n}: needs old<TAB>new")
        old, new = cells
        current[new] = current.pop(old, old)
    return current


def resolve_dates(m, old_repo, ref, export, path_map):
    problems = []
    sha = out(git(["rev-parse", "--verify", "--end-of-options", ref + "^{commit}"], cwd=old_repo))
    at_ref = set(out(git(["ls-tree", "-r", "-z", "--name-only", sha], cwd=old_repo)).split("\0")) - {""}
    ref_folders = folder_names(at_ref)
    for row in m.rows:
        if not row.old:
            row.own = parse_date(row.when)
            continue
        for g in row.old:
            bare = g.lstrip("!")
            if not has_wildcard(bare) and bare in ref_folders:
                problems.append(f"{row.label()}: old glob {g!r} names a folder: write {bare}/**")
        if not any(old_match(p, row.old) for p in at_ref):
            problems.append(f"{row.label()}: old globs match no file at {ref}")
            continue
        text = out(git(["log", "-1", "--format=%aI", sha, "--", *pathspecs(row.old)], cwd=old_repo))
        found = parse_date(text)
        if not found:
            problems.append(f"{row.label()}: no commit touches its old globs")
            continue
        fixed = parse_date(row.when)
        if fixed and fixed < found:
            problems.append(f"{row.label()}: fixed date {row.when} is before its last real work {text}")
        row.own = max(fixed, found) if fixed else found
    problems += path_map_problems(m, export, path_map, at_ref, ref)
    if problems:
        raise Fail(1, problems)
    return clamp(sorted_rows(list(m.rows)))


def path_map_problems(m, export, path_map, at_ref, ref):
    """Each moved file's old path must sit inside its own row's old globs, and a row's old globs may
    reach no file but its own. The export root is the PACKAGE folder of the tested commit and the path map speaks
    in paths of the tested commit, so an export path is looked up as PACKAGE/<path>."""
    _, problems = coverage(m, export)
    if problems:
        return problems
    to_old = load_path_map(path_map)
    to_new = {old: new for new, old in to_old.items()}
    owner = {f"{PACKAGE}/{rel}": row for row in m.rows for rel in row.files}
    for path, row in owner.items():
        old = to_old.get(path, path)
        if old in at_ref and row.old and not old_match(old, row.old):
            problems.append(f"{row.label()}: {path} was {old} at {ref}, outside the row's old globs")
        if old in at_ref and not row.old:
            problems.append(f"{row.label()}: {path} has history at {ref} but the row has no old globs")
    for row in m.rows:
        if not row.old:
            continue
        for old in sorted(p for p in at_ref if old_match(p, row.old)):
            other = owner.get(to_new.get(old, old))
            if other is None:
                problems.append(f"{row.label()}: old globs reach {old}, which is not a file of the package "
                                "(it stays in the app, it is gone, or its move is missing from the path map): "
                                "exclude it with !, or add its move to the path map")
            elif other is not row:
                problems.append(f"{row.label()}: old globs reach {old}, a file of line {other.line}")
    return problems


def sorted_rows(rows):
    """Ascending by date, ties in manifest order. An early row goes just before its manifest successor."""
    order = sorted((r for r in rows if not r.early), key=lambda r: (r.own, r.line))
    for i in range(len(rows) - 1, -1, -1):
        r = rows[i]
        if r.early:
            if i + 1 >= len(rows):
                raise Fail(2, f"manifest: {r.label()}: an early row needs a row after it")
            order.insert(order.index(rows[i + 1]), r)
    return order


def clamp(order):
    """Dates ascend down the history. A row is only ever moved later, never before its own work."""
    last = None
    for r in order:
        r.date = r.own if last is None or r.own >= last else last
        last = r.date
    return order


# ---------------------------------------------------------------- build

def identity(repo):
    """The identity the old repo commits with. Read without config from the environment, so an
    override there makes the new repo's check fail instead of agreeing with itself."""
    repo = Path(os.path.expanduser(repo))
    if not (repo / ".git").exists():
        raise Fail(2, f"no git repo at {repo} to read the identity from")
    env = {k: v for k, v in base_env().items() if not k.startswith("GIT_CONFIG")}
    name = out(git(["config", "--get", "user.name"], cwd=repo, env=env, check=False))
    email = out(git(["config", "--get", "user.email"], cwd=repo, env=env, check=False))
    if not name or not email:
        raise Fail(2, f"no user.name or user.email in {repo}")
    return name, email


def set_identity(where, name, email):
    git(["config", "user.name", name], cwd=where)
    git(["config", "user.email", email], cwd=where)
    got = (out(git(["config", "--get", "user.name"], cwd=where, check=False)),
           out(git(["config", "--get", "user.email"], cwd=where, check=False)))
    if got != (name, email):
        raise Fail(2, f"refused: git config in {where} says {got[1] or 'no email'}, expected {email}. "
                      "Something overrides the repo config (GIT_CONFIG_* in the environment?).")


def place(src, dst, kind):
    dst.parent.mkdir(parents=True, exist_ok=True)
    if kind == "link":
        os.symlink(os.readlink(src), dst)
    else:
        shutil.copyfile(src, dst)
        os.chmod(dst, 0o755 if kind == "exec" else 0o644)


def hook_file_names(blob, known):
    """Only the file names from the hook's report. Anything else in its output stays unprinted."""
    names = []
    for line in blob.decode(errors="replace").splitlines():
        hit = re.match(r"\s*File\s*:\s*(.*?)\s*(\|\s*Line\b.*)?$", line)
        if hit:
            name = hit.group(1)
            names.append(name if name in known else "(a name not in this row)")
    return names


def hook_exception_active(path=HOOK_EXCEPTION, now=None):
    """The machine's hook skips its scan while this file holds a time that has not come yet."""
    try:
        until = int(Path(path).read_text(encoding="utf-8").strip())
    except (OSError, ValueError):
        return False
    return (time.time() if now is None else now) < until


def hook_state(where):
    """Why the global pre-commit hook would not run for `where`, or None when it is on. Git leaves no
    trace of a hook run, so this is the evidence there is: the effective hooks folder is the hook's own,
    its pre-commit is executable, and the repo does not set a hooks folder of its own."""
    effective = out(git(["config", "--get", "core.hooksPath"], cwd=where, check=False))
    local = out(git(["config", "--local", "--get", "core.hooksPath"], cwd=where, check=False))
    if os.path.realpath(effective or "-") != os.path.realpath(HOOKS_DIR):
        return "core.hooksPath is not the hook's folder"
    if not os.access(Path(HOOKS_DIR) / "pre-commit", os.X_OK):
        return "the hook's pre-commit is not executable"
    if local:
        return "the repo sets core.hooksPath itself"
    return None


def staged(dest):
    raw = git(["diff", "--cached", "--name-only", "--no-renames", "-z"], cwd=dest).stdout
    return {os.fsdecode(p) for p in raw.split(b"\0") if p}


def check_resolved(rows):
    """build and prove read only the file that dates --out wrote: every row dated, dates never backwards."""
    bad = [r.label() for r in rows if not parse_date(r.when)]
    if bad:
        raise Fail(2, ["rows without a resolved date (run dates --out first):"] + bad)
    for a, b in zip(rows, rows[1:]):
        if parse_date(b.when) < parse_date(a.when):
            raise Fail(2, f"dates go backwards at {b.label()} (run dates --out first)")


def build(m, export, dest, identity_repo):
    rows = m.rows
    check_resolved(rows)
    name, email = identity(identity_repo)
    for k in IDENT_ENV:
        want = email if k.endswith("EMAIL") else name
        if os.environ.get(k) not in (None, want):
            raise Fail(2, f"refused: {k} in the environment is not the expected identity")
    dest = Path(dest).absolute()
    if dest.exists() and (not dest.is_dir() or any(dest.iterdir())):
        raise Fail(2, f"refused: {dest} exists and is not empty")

    tree, problems = coverage(m, export)
    if problems:
        raise Fail(1, ["coverage failed:"] + problems)
    problems = prescan(export)
    if problems:
        raise Fail(1, ["prescan failed, nothing committed:"] + problems)

    dest.mkdir(parents=True, exist_ok=True)
    git(["init", "-q", "-b", "main", str(dest)])
    set_identity(dest, name, email)
    if hook_state(dest):
        raise Fail(2, f"refused: the commit hook is not on for {dest}")
    if hook_exception_active():
        raise Fail(2, "refused: a timed hook exception is active, so the hook would skip its scan; "
                      "build again when it has ended")

    for n, row in enumerate(rows, 1):
        env = base_env()
        env.update({"GIT_AUTHOR_NAME": name, "GIT_AUTHOR_EMAIL": email, "GIT_COMMITTER_NAME": name,
                    "GIT_COMMITTER_EMAIL": email, "GIT_AUTHOR_DATE": row.when, "GIT_COMMITTER_DATE": row.when})
        for rel in row.files:
            place(Path(export) / rel, dest / rel, tree[rel])
        listing = b"".join(os.fsencode(p) + b"\0" for p in row.files)
        git(["add", "--pathspec-from-file=-", "--pathspec-file-nul"], cwd=dest,
            env={**env, "GIT_LITERAL_PATHSPECS": "1"}, data=listing)
        want = set(row.files)
        if staged(dest) != want:
            raise Fail(2, f"row {n}: the staged set is not the row's files; stopped before committing")
        # The hook's own scan of the staged set, run first: a finding stops here, before
        # `git commit` could run the hook and post it.
        found = run_gitleaks(["protect", "--staged"], dest, HOOK_CONFIG, f"staged scan of row {n}")
        if found:
            raise Fail(1, [f"build: row {n}, {row.label()}: the staged scan found {len(found)} finding(s). "
                           "Nothing committed."] + [f"  rule {r}, file {f}, line {ln}" for r, f, ln, _ in found])
        p = subprocess.run(["git", "commit", "-q", "-m", row.subject], cwd=dest, env=env, capture_output=True)
        if p.returncode != 0:
            names = hook_file_names(p.stdout + p.stderr, want)
            raise Fail(3, [f"build: row {n}, {row.label()}: the commit was rejected (exit {p.returncode}). "
                           "Stopped. Nothing was retried.",
                           "build: files named by the hook: " + (", ".join(names) if names else "none")])
        check_commit(dest, row, name, email)
        say(f"  [{n}/{len(rows)}] {row.when}  {row.subject}  ({len(want)} paths)")
    head = out(git(["rev-parse", "HEAD"], cwd=dest))
    say(f"build: {PACKAGE}: {len(rows)} commits, head {head[:12]}")


def check_commit(dest, row, name, email):
    fields = out(git(["log", "-1", "--format=%an%x00%ae%x00%cn%x00%ce%x00%aI%x00%cI"], cwd=dest)).split("\0")
    when = parse_date(row.when)
    if fields[:4] != [name, email, name, email] or {parse_date(f) for f in fields[4:]} != {when}:
        raise Fail(2, f"{row.label()}: the commit has the wrong identity or date; stopped")
    if out(git(["status", "--porcelain", "--untracked-files=all"], cwd=dest)):
        raise Fail(2, f"{row.label()}: files left over after the commit; stopped")


# ---------------------------------------------------------------- prove

def expected_tree(db, export_root, paths, extra=()):
    """Hash export files into a scratch object store and write the tree, without a commit."""
    index = Path(db).parent / f"index-{os.getpid()}"
    env = {**base_env(), "GIT_INDEX_FILE": str(index)}
    if index.exists():
        index.unlink()
    raw = ["--git-dir", str(db), "-c", "core.filemode=true", "-c", "core.symlinks=true",
           "-c", "core.autocrlf=false"]
    git([*raw, "--work-tree", str(export_root), "update-index", "--add", "-z", "--stdin"], env=env,
        data=b"".join(os.fsencode(p) + b"\0" for p in sorted(paths)))
    for mode, sha, path in extra:
        git([*raw, "update-index", "--add", "--cacheinfo", f"{mode},{sha},{path}"], env=env)
    tree = out(git([*raw, "write-tree"], env=env))
    index.unlink()
    return tree


def tree_diff(db, a, b):
    lines = out(git(["--git-dir", str(db), "diff-tree", "-r", "--name-status", a, b])).splitlines()
    return [f"    {line}" for line in lines[:50]] + (["    ..."] if len(lines) > 50 else [])


def scratch_db(td, alternates):
    db = Path(td) / "proof.git"
    git(["init", "-q", "--bare", str(db)])
    (db / "objects" / "info" / "alternates").write_text("\n".join(alternates) + "\n", encoding="utf-8")
    return db


def objects_dir(repo):
    return out(git(["rev-parse", "--path-format=absolute", "--git-path", "objects"], cwd=repo))


def prove(m, export, where, identity_repo, old_repo, ref):
    check_resolved(m.rows)
    name, email = identity(identity_repo)
    tree, problems = coverage(m, export)
    if problems:
        raise Fail(1, ["coverage failed:"] + problems)
    export, where = Path(export).absolute(), Path(where).absolute()
    toplevel = git(["rev-parse", "--show-toplevel"], cwd=where, check=False)
    if toplevel.returncode != 0 or os.path.realpath(out(toplevel)) != os.path.realpath(where):
        raise Fail(2, f"no git repo at {where}")
    # The export must be the tested commit's package folder itself, so an edit after `git archive`
    # cannot pass.
    failures = prove_export(export, tree, old_repo, ref)
    say(f"prove: {PACKAGE} at {where}")
    failures += [f"{PACKAGE}: {p}" for p in prove_repo(m, export, tree, where, name, email)]
    if failures:
        raise Fail(1, ["prove failed:"] + failures)
    say("prove: all checks passed")


def prove_export(export, tree, old_repo, ref):
    commit = out(git(["rev-parse", "--verify", "--end-of-options", ref + "^{commit}"], cwd=old_repo))
    folder = git(["rev-parse", "--verify", "--quiet", "--end-of-options", f"{commit}:{PACKAGE}"],
                 cwd=old_repo, check=False)
    want = out(folder)
    if folder.returncode != 0 or out(git(["cat-file", "-t", want], cwd=old_repo, check=False)) != "tree":
        raise Fail(2, f"{ref} has no {PACKAGE}/ folder to compare the export with")
    with scratch() as td:
        db = scratch_db(td, [objects_dir(old_repo)])
        got = expected_tree(db, export, tree)
        ok = got == want
        say(f"  export equals {ref}:{PACKAGE}: {'yes' if ok else 'NO'}")
        return [] if ok else [f"the export is not the tree of {ref}:{PACKAGE}:"] + tree_diff(db, want, got)


def prove_repo(m, export, tree, where, name, email):
    failures = []
    with scratch() as td:
        db = scratch_db(td, [objects_dir(where)])
        want = expected_tree(db, export, tree)
        got = out(git(["rev-parse", "HEAD^{tree}"], cwd=where))
        ok = want == got
        say(f"  tree of HEAD equals the export: {'yes' if ok else 'NO'}")
        if not ok:
            failures += ["tree differs (expected, then actual):"] + tree_diff(db, want, got)
    if out(git(["status", "--porcelain", "--untracked-files=all"], cwd=where)):
        failures.append("the working folder is not clean")

    failures += prove_commits(m, where, name, email)

    words = []
    for entry in out(git(["log", "--format=%h%x00%s%x00%B%x01"], cwd=where)).split("\x01"):
        if not entry.strip():
            continue
        short, subject, body = entry.strip("\n").split("\0", 2)
        bad = subject_problems(subject)
        if BANNED_WORDS.search(body) or any(d in body for d in DASHES):
            bad.append("the message has a banned word or dash")
        words += [f"words: commit {short}: {b}" for b in bad]
    say(f"  messages clean: {'yes' if not words else 'NO'}")
    failures += words

    tracked = [p for p in out(git(["ls-tree", "-r", "-z", "--name-only", "HEAD"], cwd=where)).split("\0") if p]
    ignored = [f"ignore: {p}: {ignore_problem(p) or scanner_problem(p)}" for p in tracked
               if ignore_problem(p) or scanner_problem(p)]
    say(f"  nothing tracked that must stay untracked: {'yes' if not ignored else 'NO'}")
    failures += ignored

    why = hook_state(where)
    say(f"  the commit hook was on for the repo: {'yes' if not why else 'NO'}")
    if why:
        failures.append(f"hook: {why}")
    remotes = out(git(["remote"], cwd=where))
    say(f"  no remote is set: {'yes' if not remotes else 'NO'}")
    if remotes:
        failures.append("remote: the repo has a remote; this tool never makes one")

    failures += scan_passes(["git", "."], where, f"every commit of {PACKAGE}")
    failures += scan_final_tree(where)
    return failures


def prove_commits(m, where, name, email):
    """One plain commit per row, in manifest order: its subject, dates and changed paths are the row's,
    none is empty, and every one carries the expected author and committer."""
    fmt = "%H%x00%P%x00%an %ae %cn %ce%x00%aI%x00%cI%x00%s"
    log = out(git(["log", "--reverse", "--topo-order", f"--format={fmt}"], cwd=where))
    commits = [line.split("\0") for line in log.split("\n") if line]
    expected = f"{name} {email} {name} {email}"
    failures = []
    if len(commits) != len(m.rows):
        failures.append(f"history: {len(commits)} commits, the manifest has {len(m.rows)} rows")
    wrong = 0
    shape = []
    for i, (sha, parents, ident, adate, cdate, subject) in enumerate(commits):
        short = sha[:12]
        wrong += ident != expected
        if len(parents.split()) != (0 if i == 0 else 1):
            shape.append(f"history: commit {short} is not a plain commit on one line of history")
        raw = git(["diff-tree", "--root", "-r", "--no-commit-id", "--name-only", "--no-renames", "-z", sha],
                  cwd=where).stdout
        paths = {os.fsdecode(p) for p in raw.split(b"\0") if p}
        if not paths:
            shape.append(f"empty: commit {short} ({subject}) changes no path")
        if i < len(m.rows):
            row = m.rows[i]
            if subject != row.subject:
                shape.append(f"history: commit {short} is {subject!r}, row {i + 1} is {row.subject!r}")
            if {parse_date(adate), parse_date(cdate)} != {parse_date(row.when)}:
                shape.append(f"history: commit {short} is not dated {row.when} on both lines")
            if paths and paths != set(row.files):
                shape.append(f"history: commit {short} does not change exactly the files of {row.label()}")
    say(f"  one plain commit per row, none empty: {'yes' if not failures and not shape else 'NO'} "
        f"({len(commits)} commits, {len(m.rows)} rows)")
    say(f"  one identity on every commit: {'yes' if not wrong else 'NO'}")
    if wrong:
        failures.append(f"identity: {wrong} of {len(commits)} commits do not carry the expected author and committer")
    return failures + shape


def scan_final_tree(where):
    """Both gitleaks scans of the files of HEAD as a plain folder, from inside it."""
    with scratch() as td:
        folder = Path(td) / "tree"
        folder.mkdir()
        data = git(["archive", "--format=tar", "HEAD"], cwd=where).stdout
        p = subprocess.run(["tar", "-x", "-C", str(folder)], input=data, capture_output=True)
        if p.returncode != 0:
            raise Fail(2, f"tar failed to unpack HEAD of {where}")
        return scan_passes(["dir", "."], folder, f"the final tree of {PACKAGE}")


# ---------------------------------------------------------------- cli

def main(argv=None):
    ap = argparse.ArgumentParser(prog="recommit.py", description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("coverage", help="every export file is matched by exactly one row")
    c.add_argument("--export", required=True)
    c.add_argument("--manifest", required=True)
    s = sub.add_parser("prescan", help="both gitleaks scans of the export, zero findings")
    s.add_argument("--export", required=True)
    d = sub.add_parser("dates", help="resolve, sort and clamp row dates")
    d.add_argument("--old-repo", required=True)
    d.add_argument("--ref", required=True)
    d.add_argument("--manifest", required=True)
    d.add_argument("--export", required=True)
    d.add_argument("--path-map", required=True)
    d.add_argument("--out")
    b = sub.add_parser("build", help=f"make the {PACKAGE} repo, one plain commit per row")
    b.add_argument("--export", required=True)
    b.add_argument("--manifest", required=True)
    b.add_argument("--dest", required=True)
    b.add_argument("--identity-repo", default=IDENTITY_REPO)
    p = sub.add_parser("prove", help="tree hash, identity, words, ignore and secret checks")
    p.add_argument("--export", required=True)
    p.add_argument("--manifest", required=True)
    p.add_argument("--repo", required=True, metavar="DIR", help=f"the built {PACKAGE} repository")
    p.add_argument("--identity-repo", default=IDENTITY_REPO)
    p.add_argument("--old-repo", required=True)
    p.add_argument("--ref", required=True, help="the tested commit the export came from")
    a = ap.parse_args(argv)
    try:
        run(a)
    except Fail as f:
        say(*f.lines)
        return f.code
    return 0


def run(a):
    if a.cmd == "prescan":
        problems = prescan(a.export)
        if problems:
            raise Fail(1, ["prescan failed:"] + problems)
        say("prescan: clean")
        return
    m = load_manifest(a.manifest)
    if a.cmd == "coverage":
        tree, problems = coverage(m, a.export)
        say(f"coverage: {PACKAGE}: {sum(len(r.files) for r in m.rows)} files in {len(m.rows)} rows")
        if problems:
            raise Fail(1, ["coverage failed:"] + problems)
        say(f"coverage: every one of {len(tree)} files is in exactly one row")
    elif a.cmd == "dates":
        order = resolve_dates(m, a.old_repo, a.ref, a.export, a.path_map)
        for r in order:
            note = "" if r.date == r.own else f"\tclamped up from {r.own.isoformat()}"
            say(f"{r.repo}\t{r.date.isoformat()}\t{r.subject}{note}")
        if a.out:
            write_manifest(m, a.out, order)
            say(f"dates: wrote {a.out}")
    elif a.cmd == "build":
        build(m, a.export, a.dest, a.identity_repo)
    elif a.cmd == "prove":
        prove(m, a.export, a.repo, a.identity_repo, a.old_repo, a.ref)


if __name__ == "__main__":
    sys.exit(main())
