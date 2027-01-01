# tools/split: re-commit the package folder into its new repo

`recommit.py` turns the `sealed-bucket/` folder of the tested trunk commit into one new local repository, `sealed-bucket`.
Each manifest row becomes one plain `git commit`, with the machine's gitleaks pre-commit hook on (split plan v2, sections
5 to 8). The script uses no plumbing to make commits, never passes `--no-verify` and never writes `core.hooksPath`. It never
pushes and never creates a remote.

The app stays in `markfoundry/gallery` with its real history (owner decision 2026-12-30). This tool makes no app repo, no
submodule and no commit in gallery (the cutover to a submodule was one commit made afterwards: see "The cutover" below). It has one mode and no flag for it: the export root is the package repo's root, and
every row belongs to `sealed-bucket`. A manifest with an `@root` line, a row for another repo or a `submodule:` row is
refused (exit 2), so an old two-repo manifest cannot run by accident.

Standard library only. Always run it as `python3 -I tools/split/recommit.py <command> ...` from the trunk worktree.
Exit codes: 0 pass, 1 a gate failed, 2 refused or bad input, 3 a commit was rejected by the hook.

## Step 12, in this order

`<tested>` is the trunk commit that passed the full suite, with step 11 done: the package folders were moved with `git mv`
into `sealed-bucket/`, which also holds the package's own README, `.gitignore`, licence and check script. Scratch files go
in the worktree's `tmp/split/`.

1. Gate G again (plan v2 section 3.3). The tag `split-premove` exists and `tools/split/path-map.tsv` holds every move.
   `tools/split/` lies outside `sealed-bucket/`, so neither the manifest nor the path map is in the export and no row has to
   cover them.
2. Export the package folder from the commit, never from the working folder (it holds `local.properties`, `tmp/`, `build/`).
   The export root is the folder's content:

   ```sh
   mkdir -p tmp/split/export && git archive <tested>:sealed-bucket | tar -x -C tmp/split/export
   ```

3. `coverage --export tmp/split/export --manifest tools/split/manifest.tsv`
4. `prescan --export tmp/split/export`
5. Resolve the dates and write the manifest that `build` reads. Read the table: every `clamped up` line is a row dated
   later than its own last work, so keep `early` rows rare. The old repo is the trunk repository itself: dates are read at
   `split-premove`, before the moves.

   ```sh
   python3 -I tools/split/recommit.py dates --old-repo . --ref split-premove --manifest tools/split/manifest.tsv \
     --export tmp/split/export --path-map tools/split/path-map.tsv --out tmp/split/resolved.tsv
   ```

6. Build the repo (the folder must not exist or must be empty):

   ```sh
   python3 -I tools/split/recommit.py build --export tmp/split/export --manifest tmp/split/resolved.tsv \
     --dest ~/markLab/sealed-bucket
   ```

7. Prove it:

   ```sh
   python3 -I tools/split/recommit.py prove --export tmp/split/export --manifest tmp/split/resolved.tsv \
     --repo ~/markLab/sealed-bucket --old-repo . --ref <tested>
   ```

8. The owner pushes, from his own terminal (the harness cannot push). The empty repo `markfoundry/sealed-bucket` already
   exists, so he creates no repo. The tool made no remote, so he adds one, then pushes:

   ```sh
   cd ~/markLab/sealed-bucket
   git remote add origin git@github-personal:markfoundry/sealed-bucket.git
   git push -u origin main
   ```

If any step fails, fix the trunk (a new commit, a new export) or the manifest, and run again from step 2. `build` refuses a
folder that is not empty, so delete a half-built repo by its exact path before building it again.

## What this tool does not do

- It does not create the remote or push. Both are the owner's, in step 8.
- It does not tag. A tag such as `v0.1.0` is made by hand after `prove` passes.
- It does not touch gallery, and it does not check that a fresh `git clone --recurse-submodules` of gallery builds and passes
  its suites. Both were done once, by hand: the next section.

## The cutover (done 2027-01-01, gallery commit `134f69ff`)

The package repo is the home of the package. In gallery, `sealed-bucket/` is a git submodule pinned to one of its commits
(`f02d2cc` at the cutover, whose tree was equal to the folder the commit removed), and `.gitmodules` names it by the relative
URL `../sealed-bucket.git`, so it follows wherever gallery's own remote is. Step 13 was run offline: two bare clones side by
side, a fresh `git clone --recurse-submodules` of the gallery one (the relative URL found its sibling), then `assembleDebug`, the
three Kotlin suites, `cargo test --workspace` and `rust/checks/bindings.sh`, with the counts of main.

`final-audit.sh` reads the package from the submodule: it refuses to run when the checkout is missing, changed or not the pinned
commit (the "submodule state" row), and its deleted-test, wording, conflict-marker and gitleaks rows cover the package's files
and the package commits between the base's pin and HEAD's. Day to day use is in `docs/DEVELOPING.md`, "Working with the package
repo".

## What each gate means

| Command | Passes when | Why |
|---|---|---|
| `coverage` | Every export file is matched by exactly one row. No row matches no file. No file is on the untracked list (below), no `.gitmodules` is in the export, and no glob names a folder without `**` | No file is dropped or added by accident, and no row would make an empty commit (plan v1 4.2) |
| `prescan` | Both gitleaks scans of the export (the hook's config, then the default rules) report zero findings, with the scanner run from inside the export so paths read as they will in the new repo. No `.gitleaksignore`, `.gitleaks.toml` or path containing `gitleaks.toml`, and no inline allow marker | A clean export cannot trip the hook later, and no finding is passed by an allow-list (plan v2 5.2) |
| `dates` | Every row has a date: `git log -1 --format=%aI <ref> -- <old globs>`, or its fixed date. `--export` and `--path-map` are required. Each export file is looked up in the path map as `sealed-bucket/<path>` (the path map speaks in trunk paths), and its old path must be inside its own row's old globs. A row's old globs may reach no file that is not a package file (it stays in the app, it is gone, or its move is missing from the path map: exclude it with `!` or add the move) and no file of another row | Dates come from the area's last real work before the moves (plan v2 8.1), and an app commit cannot move a package row's date |
| `build` | Every row commits. It refuses to start on: unresolved or backwards dates, a folder that is not empty, an identity in the environment that is not the old repo's, a `git config user.email` in the new repo that is not the old repo's, the hook not on, a timed hook exception active (the hook would skip its scan). Before each commit it checks that the staged set is exactly the row's files and runs the hook's own scan on it; after each commit it checks the identity, the dates and a clean folder | The hook stays silent on every commit, and a commit says only what the row says (plan v2 5.2, 8.2) |
| `prove` | The manifest is the resolved one. The export equals `<tested>:sealed-bucket` (`--old-repo` and `--ref` are required) and the new `HEAD^{tree}` equals the tree hashed from the export: every file, mode and content. One plain commit per row, in order, with the row's subject, dates and changed files; none empty; no merge. Every commit has the expected author and committer. Every subject keeps the message rules, and no message names a tool, a co-author or a generator, or holds a dash that is not a hyphen. No file on the untracked list is tracked. The hook was on for the repo, and no remote is set. Both gitleaks scans report zero findings over every commit and over the files of HEAD unpacked as a plain folder | The pushed history holds exactly the tested files and no other file (plan v1 4.5, v2 6.3, 7) |

Git keeps no record of a hook run, so `prove` cannot see the past. It checks what can be checked afterwards: the effective
`core.hooksPath` is the hook's folder, its `pre-commit` is executable, the repo sets no hooks folder of its own, and the
hook's own scan passes on every commit. `build` is what makes the hook run: it refuses to start with the hook off or under an
exception, and it runs the hook's own scan on each staged set before `git commit` runs the hook itself.

The untracked list: anything under a `tmp`, `.build`, `.swiftpm`, `node_modules`, `dist` or `target` folder; any
`local.properties`, `keystore.properties`, `*.jks`, `*.keystore`, `*.p12`, `*.pfx`, `*.env`; any `.work.*` path.

If a commit is ever rejected, `build` stops at once, prints the file names the hook gave and no other line of its output,
and exits 3. Do not retry. Report it to the owner.

## Identity

`build` and `prove` read `user.name` and `user.email` from the old repo (`--identity-repo`, default `~/markLab/gallery`,
which is now the same repository as `--old-repo`), ignoring any `GIT_CONFIG_*` override in the environment. `build` sets both
in the new repo's own config right after `git init`, checks that `git config` now gives that email, and sets the four
`GIT_AUTHOR_*` and `GIT_COMMITTER_*` variables on every commit. `prove` requires that author and committer on every commit
are that one identity. Neither address is written in any file here.

## Manifest

UTF-8, one line per row, fields separated by a tab. Blank lines and lines starting with `#` are skipped.

```
sealed-bucket<TAB><subject><TAB><new globs><TAB><old globs><TAB><fixed date or early, optional>
```

- The first field is always `sealed-bucket`; anything else is refused.
- New globs are relative to the export root, which is the package folder. Old globs are paths at `split-premove`. Both are
  separated by spaces. `*` stays inside one folder, `**` crosses folders, `!glob` excludes. Name a folder as `folder/**`.
- Subject: at most 60 characters, no full stop, no dash other than a hyphen, starts with Add, Fix, Move, Remove, Rename
  or Use and a space.
- Fixed date: ISO 8601 with an offset (`2026-12-30T10:00:00+05:30`). Rows made during the split (`vectors/`, `check.sh`,
  the wrapper, `.gitignore`) have no old globs and use their real split date. A fixed date on a row with old globs may only
  move it later; one before its own last work is refused.
- `early`: the row goes just before the row that follows it in the manifest. Rows below it whose dates are then
  earlier are clamped up to its date. No row is ever dated before its own last work.

`dates --out` writes the same format with every row in commit order and a fixed date in the last field. `build` and `prove`
take only that resolved file.

Order of rows: rows are sorted by date; equal dates keep the manifest order.

## Path map

`tools/split/path-map.tsv`: one move per line, `old path<TAB>new path`, paths as in the trunk (so the new paths of the
package start with `sealed-bucket/`). Each move step appends the renames of `git diff --name-status -M <before> <after>`.
Later lines may move a path that an earlier line moved; the moves are composed in file order. Files new during the split
have no line.

## Tests

```sh
python3 -I -B -m unittest discover -s tools/split/test -v
```

They build a synthetic trunk of harmless text files in `tmp/` (an app, and a `sealed-bucket/` folder with a link and an
executable), export the folder as above, build a three-row package with every commit made with the hook on, and prove it.
Prove is also run against copies of the built repo that differ in one way each. A rejected commit and a scanner finding are
simulated with stub `git` and `gitleaks` programs on `PATH`, so no real secret is ever found.
