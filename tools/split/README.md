# tools/split: re-commit the tested tree into the new repos

`recommit.py` turns the tested trunk commit into two new local repositories (`sealed-bucket` and `gallery-app`). Each
manifest row becomes one plain `git commit`, with the machine's gitleaks pre-commit hook on (split plan v2, sections 5 to
8). The script uses no plumbing to make commits, never passes `--no-verify` and never touches `core.hooksPath`. It never
pushes and never creates a remote.

Standard library only. Always run it as `python3 -I tools/split/recommit.py <command> ...` from the trunk worktree.
Exit codes: 0 pass, 1 a gate failed, 2 refused or bad input, 3 a commit was rejected by the hook.

## Step 12, in this order

`<tested>` is the trunk commit that passed the full suite. Scratch files go in the worktree's `tmp/split/`.

1. Gate G again (plan v2 section 3.3). The tag `split-premove` exists and `tools/split/path-map.tsv` holds every move.
   `tools/split/` is itself in `<tested>`, so either a manifest row covers `tools/split/**` (the manifest too, if it is
   committed) or `<tested>` no longer holds the folder. Keep the manifest either committed in `<tested>` or never
   committed, so coverage and the proof read the same tree.
2. Export from the commit, never from the folder (the folder holds `local.properties`, `tmp/`, `build/`):

   ```sh
   mkdir -p tmp/split/export && git archive <tested> | tar -x -C tmp/split/export
   ```

3. `coverage --export tmp/split/export --manifest tools/split/manifest.tsv`
4. `prescan --export tmp/split/export`
5. Resolve the dates and write the manifest that `build` reads. Read the table: every `clamped up` line is a row dated
   later than its own last work, so keep `early` rows rare.

   ```sh
   python3 -I tools/split/recommit.py dates --old-repo . --ref split-premove --manifest tools/split/manifest.tsv \
     --export tmp/split/export --path-map tools/split/path-map.tsv --out tmp/split/resolved.tsv
   ```

6. Build the package first, then the app (its submodule row clones the package from the folder beside it):

   ```sh
   python3 -I tools/split/recommit.py build --export tmp/split/export --manifest tmp/split/resolved.tsv \
     --repo sealed-bucket --dest ~/markLab/sealed-bucket
   python3 -I tools/split/recommit.py build --export tmp/split/export --manifest tmp/split/resolved.tsv \
     --repo gallery-app --dest ~/markLab/gallery-app
   ```

7. Prove both:

   ```sh
   python3 -I tools/split/recommit.py prove --export tmp/split/export --manifest tmp/split/resolved.tsv \
     --repos ~/markLab/sealed-bucket ~/markLab/gallery-app --old-repo . --ref <tested>
   ```

8. Not done by the tool: tag `v0.1.0` in the package; a scratch clone
   `git -c protocol.file.allow=always clone --recurse-submodules ~/markLab/gallery-app tmp/split/clone` that builds and
   passes its suites; then the owner creates the two GitHub repos and pushes the package before the app.

If any step fails, fix the trunk (a new commit, a new export) or the manifest, and run again from step 2. `build` refuses
a folder that is not empty, so delete a half-built repo by its exact path before building it again.

## What each gate means

| Command | Passes when | Why |
|---|---|---|
| `coverage` | Every export file is matched by exactly one row of its repo. No row matches nothing. No file is on the untracked list (below), no `.gitmodules` is in the export, and no glob names a folder without `**` | Nothing is dropped or added by accident (plan v1 4.2) |
| `prescan` | Both gitleaks scans of the export (the hook's config, then the default rules) report zero findings, with the scanner run from inside the export so paths read as they will in the new repo. No `.gitleaksignore`, `.gitleaks.toml` or path containing `gitleaks.toml`, and no inline allow marker | A clean export cannot trip the hook later, and nothing is passed by an allow-list (plan v2 5.2) |
| `dates` | Every row has a date: `git log -1 --format=%aI <ref> -- <old globs>`, or its fixed date. With `--export` and `--path-map`: each moved file's old path is inside its own row's old globs, and no row's old globs reach a file of another row | Dates come from the area's last real work before the moves (plan v2 8.1) |
| `build` | Every row commits. It refuses to start on: unresolved or backwards dates, a folder that is not empty, an identity in the environment that is not the old repo's, a `git config user.email` in the new repo (or in the submodule checkout) that is not the old repo's, the hook not on. Before each commit it checks that the staged set is exactly the row's files and runs the hook's own scan on it; after each commit it checks the identity, the dates and a clean folder | The hook stays silent on every commit, and a commit says only what the row says (plan v2 5.2, 8.2) |
| `prove` | The new `HEAD^{tree}` equals the tree hashed from the export (for the app: plus the gitlink at the package head and the expected `.gitmodules`), and the export equals the tested commit (`--old-repo` and `--ref` are required). One `%an %ae %cn %ce` line. Every subject keeps the message rules, and no message names a tool, a co-author or a generator, or holds a dash that is not a hyphen. Nothing on the untracked list is tracked. Both gitleaks scans over every commit report zero findings | The pushed history holds exactly the tested files and nothing else (plan v1 4.5, v2 6.3, 7) |

The untracked list: anything under a `tmp`, `.build`, `.swiftpm`, `node_modules`, `dist` or `target` folder; any
`local.properties`, `keystore.properties`, `*.jks`, `*.keystore`, `*.p12`, `*.pfx`, `*.env`; any `.work.*` path.

If a commit is ever rejected, `build` stops at once, prints the file names the hook gave and nothing else from its output,
and exits 3. Do not retry. Report it to the owner.

## Identity

`build` and `prove` read `user.name` and `user.email` from the old repo (`--identity-repo`, default `~/markLab/gallery`),
ignoring any `GIT_CONFIG_*` override in the environment. `build` sets both in the new repo's own config right after
`git init` (and in the submodule checkout's), checks that `git config` now gives that email, and sets the four
`GIT_AUTHOR_*` and `GIT_COMMITTER_*` variables on every commit. Neither address is written in any file here.

## Manifest

UTF-8, one line per row, fields separated by a tab. Blank lines and lines starting with `#` are skipped.

```
@root<TAB><repo><TAB><folder in the export>
<repo><TAB><subject><TAB><new globs><TAB><old globs><TAB><fixed date or early, optional>
```

- `@root` gives a repo its folder in the export (`@root	sealed-bucket	sealed-bucket`). The one repo without `@root` takes
  every other file, from the top of the export.
- New globs are relative to the repo's folder; old globs are paths at `split-premove`. Both are separated by spaces.
  `*` stays inside one folder, `**` crosses folders, `!glob` excludes. Name a folder as `folder/**`.
- Subject: at most 60 characters, no full stop, no dash other than a hyphen, starts with Add, Fix, Move, Remove, Rename
  or Use and a space.
- Fixed date: ISO 8601 with an offset (`2026-12-30T10:00:00+05:30`). Rows made during the split (`vectors/`, `check.sh`,
  the wrapper, `.gitignore`, the submodule row) have no old globs and use their real split date. A fixed date on a row
  with old globs may only move it later; one before its own last work is refused.
- `early`: the row goes just before the row that follows it in the manifest. Rows below it whose dates are then
  earlier are clamped up to its date. No row is ever dated before its own last work.
- Submodule row, in the repo at the top: new globs `submodule:<folder>` where the folder is another repo's `@root`, no
  old globs, a fixed date. It runs `git -c protocol.file.allow=always submodule add ../<repo> <folder>`, so the package
  must already be built in the folder beside the app.

`dates --out` writes the same format with every row in commit order and a fixed date in the last field. `build` takes only
that resolved file.

Order of rows: rows are sorted by date within each repo; equal dates keep the manifest order.

## Path map

`tools/split/path-map.tsv`: one move per line, `old path<TAB>new path`, paths as in the trunk. Each move step appends the
renames of `git diff --name-status -M <before> <after>`. Later lines may move a path that an earlier line moved; the moves
are composed in file order. Files new during the split have no line.

## Tests

```sh
python3 -I -B -m unittest discover -s tools/split/test -v
```

They build a synthetic project of 30 harmless text files in `tmp/`, make every commit with the hook on, and simulate a
rejected commit and a scanner finding with stub `git` and `gitleaks` programs on `PATH`, so nothing real is ever found.
