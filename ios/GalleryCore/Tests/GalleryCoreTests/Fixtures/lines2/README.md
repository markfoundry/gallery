# Format 2 lines (plaintext)

Known answers for the line and view rules of format 2 (docs/CLOUD_DELETE.md sections 3.2 to 3.5): tombstones, and the live, held and due ids an index
gives at a clock. Plaintext only: no sealing and no keys. **Written by hand from the spec**, not made by any implementation.

- `lines.json`: `cases`, each `{name, line, verdict, ...}`. `line` is one content line of a segment after its first line. `verdict` is `tombstone` (with
  `id`, `at` and `pa`), `entry` (with `id`), `newer` (skipped, not damage) or `damage`.
- `merge.json`: `cases`, each `{name, now, segments, live, held, due, damage, purgeable}` and in some cases `holders`.
  - `segments` are in the order the bucket lists them. Each is the lines of one segment's plaintext, the header first, to be joined with one `\n`, or `null`
    for a segment that does not open.
  - `live` is `{id, at, n, h256}` of the entry shown (`h256` null when there is none); `held` and `due` are `{id, at, pa}` of the winning tombstone. All three are
    sorted by id.
  - `damage` is `unreadable`, `gaps` and `badLines`, counted as CLOUD_BACKUP.md section 5 counts them.
  - `purgeable` is the due ids when all three counts are 0, and empty otherwise: the index conditions of a purge (CLOUD_DELETE.md section 6.1), before any listing.
  - `holders` gives, for each hash, the live ids whose merged `h256` it is, smallest first (as `ContentIds` answers): a held or due id is never a holder.
- Every expected integer, and `now`, is a decimal string: a JSON reader that makes doubles loses digits past 2^53, and one case has a `pa` of the largest 64-bit integer.
- The files are ASCII; other characters (a byte order mark, a no-break space, U+2028) are JSON escapes. Invalid UTF-8 is not here: it makes a whole segment
  unreadable, not a line.
- Ids are one hex character repeated 64 times (and `0123456789abcdef` four times); hashes are `1`, `2` or `3` repeated.
- The shared cases are shared content (two ids with one hash, DEDUP.md). Chunks are never shared between objects.
- A `-0` is left out on purpose: readers disagree on it today (CLOUD_DELETE.md section 17, Q12).

**Check:** `node tools/vectors/lines2.mjs` (Node only, no packages) is a reference of the rules: it reads both files, checks every case and exits 1 on any failure.
Each reader (Kotlin, Swift, the viewer, Rust) runs both files in its own tests. It is not part of `tools/vectors/check.sh` yet.

A changed case is a changed spec: edit the spec first, then the case by hand, then run the checker. Never copy a reader's output into a case.
